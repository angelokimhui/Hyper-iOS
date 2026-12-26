/* SPDX-License-Identifier: MIT */
/*
 * Host network + Wi-Fi bridge for takeover mode.
 *
 * - Publishes network-v4 and network-dns beside the guest root while holding
 *   network-dns.lock, exactly like iDroid's NetworkLink does from the app.
 * - Connects to iKernel's --wifi-socket link as the host client, mirroring the
 *   live wlan0 association/scan table with IDWF/IDWS records.
 */
#include "hostlinks.h"

#include <arpa/inet.h>
#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define REPORT_MAGIC 0x46574449u  /* IDWF */
#define SCAN_MAGIC 0x53574449u    /* IDWS */
#define CMD_MAGIC 0x43574449u     /* IDWC */
#define MAX_SCAN_RESULTS 64
#define SCAN_ENTRY_BYTES 564

enum {
  SEC_UNKNOWN = 0,
  SEC_OPEN = 1,
  SEC_WEP = 2,
  SEC_WPA2_PSK = 3,
  SEC_WPA3_SAE = 4,
  SEC_EAP = 5,
};

struct Route {
  int present;
  char iface[IFNAMSIZ];
  uint32_t addr, mask, gw, flags;  /* addr/mask/gw network order; flags host order */
};

struct ScanResult {
  int32_t rssi;
  uint32_t freq;
  uint16_t cap;
  uint8_t sec;
  uint8_t ssid_len;
  uint8_t ssid[32];
  uint8_t bssid[6];
};

static uint64_t now_ms(void) {
  struct timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return (uint64_t)ts.tv_sec * 1000u + (uint64_t)ts.tv_nsec / 1000000u;
}

static char *run_cmd(const char *cmd) {
  FILE *f = popen(cmd, "r");
  if (!f) return NULL;
  size_t cap = 16384, len = 0;
  char *buf = malloc(cap);
  if (!buf) {
    pclose(f);
    return NULL;
  }
  for (;;) {
    if (len + 4096 + 1 > cap) {
      cap *= 2;
      if (cap > 4 * 1024 * 1024) break;
      char *next = realloc(buf, cap);
      if (!next) break;
      buf = next;
    }
    size_t n = fread(buf + len, 1, cap - len - 1, f);
    len += n;
    if (n == 0) break;
  }
  buf[len] = 0;
  pclose(f);
  return buf;
}

static int read_iface_flags(const char *name, short *flags) {
  int s = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
  if (s < 0) return -1;
  struct ifreq ifr;
  memset(&ifr, 0, sizeof ifr);
  snprintf(ifr.ifr_name, sizeof ifr.ifr_name, "%s", name);
  int rc = ioctl(s, SIOCGIFFLAGS, &ifr);
  if (rc == 0) *flags = ifr.ifr_flags;
  close(s);
  return rc;
}

static int iface_exists(const char *name) {
  char path[64];
  snprintf(path, sizeof path, "/sys/class/net/%s", name);
  return access(path, F_OK) == 0;
}

static int parse_ip_token(const char *p, struct in_addr *out) {
  char tok[64];
  int i = 0;
  while (p && *p && !isspace((unsigned char)*p) && i + 1 < (int)sizeof tok) tok[i++] = *p++;
  tok[i] = 0;
  return i && inet_pton(AF_INET, tok, out) == 1;
}

static void read_route(struct Route *r) {
  memset(r, 0, sizeof *r);
  char *out = run_cmd("/system/bin/ip -4 route get 8.8.8.8 2>/dev/null");
  if (!out) return;
  if (!strstr(out, "unreachable") && !strstr(out, "prohibit") && !strstr(out, "Network is")) {
    const char *dev = strstr(out, " dev ");
    if (dev) {
      dev += 5;
      size_t i = 0;
      while (dev[i] && !isspace((unsigned char)dev[i]) && i + 1 < sizeof r->iface) {
        r->iface[i] = dev[i];
        i++;
      }
      r->iface[i] = 0;
      if (strcmp(r->iface, "lo") && strcmp(r->iface, "dummy0") && r->iface[0]) {
        struct in_addr gw = {0}, src = {0};
        const char *via = strstr(out, " via ");
        if (via) parse_ip_token(via + 5, &gw);
        const char *sp = strstr(out, " src ");
        if (sp) parse_ip_token(sp + 5, &src);
        r->gw = gw.s_addr;
        uint32_t addr = 0, mask = 0;
        struct ifaddrs *list = NULL;
        if (getifaddrs(&list) == 0) {
          uint32_t fallback_addr = 0, fallback_mask = 0;
          for (struct ifaddrs *it = list; it; it = it->ifa_next) {
            if (!it->ifa_addr || it->ifa_addr->sa_family != AF_INET) continue;
            if (strcmp(it->ifa_name, r->iface) != 0) continue;
            uint32_t a = ((struct sockaddr_in *)it->ifa_addr)->sin_addr.s_addr;
            uint32_t m = it->ifa_netmask ? ((struct sockaddr_in *)it->ifa_netmask)->sin_addr.s_addr : 0;
            if (!fallback_addr) {
              fallback_addr = a;
              fallback_mask = m;
            }
            if (src.s_addr && a == src.s_addr) {
              addr = a;
              mask = m;
            }
          }
          freeifaddrs(list);
          if (!addr) {
            addr = fallback_addr;
            mask = fallback_mask;
          }
        }
        if (!addr && src.s_addr) {
          addr = src.s_addr;
          mask = htonl(0xffffffffu);
        }
        if (addr) {
          r->addr = addr;
          r->mask = mask;
          unsigned idx = if_nametoindex(r->iface);
          uint32_t flags = 4 | 32;  /* transport known, cost known */
          if (!strncmp(r->iface, "wlan", 4) || !strncmp(r->iface, "p2p", 3)) flags |= 2;
          else if (!strncmp(r->iface, "rmnet", 5) || !strncmp(r->iface, "ccmni", 5) ||
                   !strncmp(r->iface, "pdp", 3)) {
            flags |= 8 | 64;  /* cellular, metered */
          } else if (!strncmp(r->iface, "eth", 3)) {
            flags |= 16;
          }
          if (idx > 0 && idx <= 0xffffffu) flags |= idx << 8;
          r->flags = flags | 1;  /* default route */
          r->present = 1;
        }
      }
    }
  }
  free(out);
}

static int read_dns_for_iface(const char *iface, char *out, size_t cap) {
  out[0] = 0;
  char *dump = run_cmd("/system/bin/dumpsys dnsresolver 2>/dev/null");
  if (!dump) return 0;
  char block_servers[4][64] = {{0}};
  int block_count = 0;
  int block_match = 0, block_private = 0;
  char chosen[4][64] = {{0}};
  int chosen_count = 0;
  int have_chosen = 0;

  #define FINISH_DNS_BLOCK() do { \
    if (block_match && !block_private && !have_chosen) { \
      for (int _i = 0; _i < block_count; _i++) \
        snprintf(chosen[_i], sizeof chosen[0], "%s", block_servers[_i]); \
      chosen_count = block_count; \
      have_chosen = 1; \
    } \
    block_count = 0; block_match = 0; block_private = 0; \
  } while (0)

  int in_dns = 0;
  char *save = NULL;
  for (char *line = strtok_r(dump, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
    if (!strncmp(line, "NetId:", 6)) {
      FINISH_DNS_BLOCK();
      in_dns = 0;
      if (have_chosen) break;
      continue;
    }
    int indented = line[0] == ' ' || line[0] == '\t';
    if (!indented) {
      in_dns = 0;
      continue;
    }
    if (strstr(line, "Interface names:")) {
      if (strstr(line, iface)) block_match = 1;
      in_dns = 0;
    } else if (strstr(line, "Private DNS mode:")) {
      /* Takeover keeps the plaintext resolvers too: netd's dnsproxyd may outlive
       * system_server, but publishing the block's DNS servers keeps UDP fallback and
       * idroid-dns working if the Android resolver state goes away. */
      block_private = 0;
      in_dns = 0;
    } else if (strstr(line, "DNS servers:")) {
      in_dns = 1;
    } else if (in_dns) {
      const char *p = line;
      while (*p == ' ' || *p == '\t') p++;
      char token[96];
      int i = 0;
      while (*p && !isspace((unsigned char)*p) && i + 1 < (int)sizeof token) token[i++] = *p++;
      token[i] = 0;
      struct in_addr v4;
      if (inet_pton(AF_INET, token, &v4) == 1) {
        int dup = 0;
        for (int k = 0; k < block_count; k++) if (!strcmp(block_servers[k], token)) dup = 1;
        if (!dup && block_count < 4) snprintf(block_servers[block_count++], sizeof block_servers[0], "%s", token);
      } else {
        struct in6_addr v6;
        if (inet_pton(AF_INET6, token, &v6) != 1) in_dns = 0;
      }
    }
  }
  FINISH_DNS_BLOCK();
  #undef FINISH_DNS_BLOCK
  if (have_chosen) {
    size_t used = 0;
    for (int i = 0; i < chosen_count; i++) {
      int n = snprintf(out + used, cap - used, "%s\n", chosen[i]);
      if (n <= 0 || (size_t)n >= cap - used) break;
      used += (size_t)n;
    }
  }
  free(dump);
  return 0;
}

static void write_if_changed(const char *dir, const char *name, const uint8_t *data, size_t len,
                             uint8_t **last, size_t *last_len) {
  if (*last && *last_len == len && (!len || memcmp(*last, data, len) == 0)) return;
  char tmp[600], dst[600];
  snprintf(tmp, sizeof tmp, "%s/.%s.tmp.%ld", dir, name, (long)getpid());
  snprintf(dst, sizeof dst, "%s/%s", dir, name);
  FILE *f = fopen(tmp, "wb");
  if (!f) {
    fprintf(stderr, "net: cannot write %s: %s\n", tmp, strerror(errno));
    return;
  }
  size_t wr = len ? fwrite(data, 1, len, f) : 0;
  if (fclose(f) != 0 || wr != len || rename(tmp, dst) != 0) {
    unlink(tmp);
    return;
  }
  free(*last);
  *last = malloc(len ? len : 1);
  if (*last) {
    if (len) memcpy(*last, data, len);
    *last_len = len;
  }
}

/* ---------- Wi-Fi link ---------- */

static int hexval(int c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

static int parse_mac(const char *s, uint8_t out[6]) {
  int v[6];
  if (sscanf(s, "%x:%x:%x:%x:%x:%x", &v[0], &v[1], &v[2], &v[3], &v[4], &v[5]) != 6) return 0;
  for (int i = 0; i < 6; i++) {
    if (v[i] < 0 || v[i] > 255) return 0;
    out[i] = (uint8_t)v[i];
  }
  return 1;
}

static size_t unescape_iw_ssid(const char *src, uint8_t *dst, size_t cap) {
  size_t n = 0;
  while (*src && n < cap) {
    if (*src == '\\') {
      if (src[1] == 'x' && hexval(src[2]) >= 0 && hexval(src[3]) >= 0) {
        dst[n++] = (uint8_t)((hexval(src[2]) << 4) | hexval(src[3]));
        src += 4;
        continue;
      }
      if (src[1] == '\\') {
        dst[n++] = '\\';
        src += 2;
        continue;
      }
    }
    dst[n++] = (uint8_t)*src++;
  }
  return n;
}

static int parse_scan_dump(const char *text, struct ScanResult *out, int max) {
  int count = 0;
  int have = 0;
  struct ScanResult cur;
  memset(&cur, 0, sizeof cur);
  int rsn = 0, wpa = 0, sae = 0, psk = 0, eap = 0, privacy = 0;
  int in_rsn = 0, in_wpa = 0;
  char *copy = strdup(text ? text : "");
  if (!copy) return 0;
  char *save = NULL;
  char *line = strtok_r(copy, "\n", &save);
  while (line) {
    if (!strncmp(line, "BSS ", 4)) {
      if (have && cur.ssid_len > 0 && cur.freq >= 2400 && cur.freq <= 7200 && count < max) {
        uint8_t sec = SEC_OPEN;
        if (sae) sec = SEC_WPA3_SAE;
        else if (eap) sec = SEC_EAP;
        else if (rsn || wpa) sec = SEC_WPA2_PSK;
        else if (privacy) sec = SEC_WEP;
        cur.sec = sec;
        cur.cap = cur.cap;
        out[count++] = cur;
      }
      memset(&cur, 0, sizeof cur);
      have = 1;
      rsn = wpa = sae = psk = eap = privacy = 0;
      in_rsn = in_wpa = 0;
      parse_mac(line + 4, cur.bssid);
      have = 1;
    } else if (have) {
      const char *trimmed = line;
      while (*trimmed == ' ' || *trimmed == '\t') trimmed++;
      if (!strncmp(line, "\t", 1) || line[0] == ' ' || line[0] == '\t') {
        if (in_rsn) {
          if (strstr(trimmed, "Authentication suites:") || strstr(trimmed, "Group cipher:") ||
              strstr(trimmed, "Pairwise ciphers:")) {
            if (strstr(trimmed, "SAE")) sae = 1;
            if (strstr(trimmed, "PSK")) psk = 1;
            if (strstr(trimmed, "EAP") || strstr(trimmed, "802.1X")) eap = 1;
          }
          if (strstr(trimmed, "WPA:") || strstr(trimmed, "WMM:")) in_rsn = 0;
        }
        if (in_wpa) {
          if (strstr(trimmed, "Authentication suites:") || strstr(trimmed, "Group cipher:") ||
              strstr(trimmed, "Pairwise ciphers:")) {
            if (strstr(trimmed, "PSK")) psk = 1;
            if (strstr(trimmed, "EAP") || strstr(trimmed, "802.1X")) eap = 1;
          }
          if (strstr(trimmed, "RSN:") || strstr(trimmed, "WMM:") || strstr(trimmed, "HT ")) in_wpa = 0;
        }
      }
      if (!strncmp(trimmed, "freq:", 5)) {
        cur.freq = (uint32_t)(atof(trimmed + 5) + 0.5);
      } else if (!strncmp(trimmed, "signal:", 7)) {
        cur.rssi = (int32_t)atof(trimmed + 7);
      } else if (!strncmp(trimmed, "capability:", 11)) {
        if (strstr(trimmed, "Privacy")) privacy = 1;
        const char *hex = strchr(trimmed, '(');
        if (hex) cur.cap = (uint16_t)strtoul(hex + 1, NULL, 0);
      } else if (!strncmp(trimmed, "SSID:", 5)) {
        const char *s = trimmed + 5;
        if (*s == ' ') s++;
        cur.ssid_len = (uint8_t)unescape_iw_ssid(s, cur.ssid, sizeof cur.ssid);
      } else if (!strncmp(trimmed, "RSN:", 4)) {
        rsn = 1;
        in_rsn = 1;
        in_wpa = 0;
        if (strstr(trimmed, "SAE")) sae = 1;
        if (strstr(trimmed, "PSK")) psk = 1;
        if (strstr(trimmed, "EAP")) eap = 1;
      } else if (!strncmp(trimmed, "WPA:", 4)) {
        wpa = 1;
        in_wpa = 1;
        in_rsn = 0;
      } else if (trimmed[0] == '\0') {
        in_rsn = in_wpa = 0;
      }
    }
    line = strtok_r(NULL, "\n", &save);
  }
  if (have && cur.ssid_len > 0 && cur.freq >= 2400 && cur.freq <= 7200 && count < max) {
    uint8_t sec = SEC_OPEN;
    if (sae) sec = SEC_WPA3_SAE;
    else if (eap) sec = SEC_EAP;
    else if (rsn || wpa) sec = SEC_WPA2_PSK;
    else if (privacy) sec = SEC_WEP;
    cur.sec = sec;
    out[count++] = cur;
  }
  free(copy);
  /* stable descending RSSI */
  for (int i = 1; i < count; i++) {
    struct ScanResult key = out[i];
    int j = i - 1;
    while (j >= 0 && out[j].rssi < key.rssi) {
      out[j + 1] = out[j];
      j--;
    }
    out[j + 1] = key;
  }
  return count;
}

struct WifiState {
  int powered;
  int associated;
  int32_t rssi;
  uint32_t freq;
  uint32_t speed;
  uint8_t ssid[32];
  int ssid_len;
  uint8_t bssid[6];
  uint8_t sec;
};

static void get_wifi_state(const struct Route *route, struct WifiState *st,
                           struct ScanResult *scans, int *scan_count) {
  memset(st, 0, sizeof *st);
  st->rssi = -52;
  st->freq = 5180;
  st->speed = 866;
  *scan_count = 0;
  const char *iface = "wlan0";
  if (!iface_exists(iface)) {
    return;
  }
  short flags = 0;
  if (read_iface_flags(iface, &flags) == 0 && (flags & IFF_UP)) st->powered = 1;

  char *dump = run_cmd("/system/bin/iw dev wlan0 scan dump 2>/dev/null");
  if (dump) {
    *scan_count = parse_scan_dump(dump, scans, MAX_SCAN_RESULTS);
    free(dump);
  }
  char *link = run_cmd("/system/bin/iw dev wlan0 link 2>/dev/null");
  int iw_ok = 0, linked = 0;
  uint8_t bssid[6] = {0};
  if (link) {
    if (strstr(link, "Connected to ")) {
      iw_ok = 1;
      linked = 1;
      st->powered = 1;
      const char *p = strstr(link, "Connected to ") + strlen("Connected to ");
      parse_mac(p, bssid);
      memcpy(st->bssid, bssid, 6);
      const char *ss = strstr(link, "SSID:");
      if (ss) {
        ss += 5;
        if (*ss == ' ') ss++;
        const char *end = strchr(ss, '\n');
        size_t len = end ? (size_t)(end - ss) : strlen(ss);
        while (len && (ss[len - 1] == '\r' || ss[len - 1] == '\n')) len--;
        char tmp[128];
        if (len >= sizeof tmp) len = sizeof tmp - 1;
        memcpy(tmp, ss, len);
        tmp[len] = 0;
        st->ssid_len = (int)unescape_iw_ssid(tmp, st->ssid, sizeof st->ssid);
      }
      const char *f = strstr(link, "freq:");
      if (f) st->freq = (uint32_t)(atof(f + 5) + 0.5);
      const char *sig = strstr(link, "signal:");
      if (sig) st->rssi = (int32_t)atof(sig + 7);
      const char *tx = strstr(link, "tx bitrate:");
      if (tx) {
        double mb = atof(tx + strlen("tx bitrate:"));
        if (mb > 0) st->speed = (uint32_t)(mb + 0.5);
      }
      st->associated = 1;
    } else if (strstr(link, "Not connected")) {
      iw_ok = 1;
      linked = 0;
      st->associated = 0;
    }
    free(link);
  }
  if (iw_ok && linked) {
    for (int i = 0; i < *scan_count; i++) {
      if (!memcmp(scans[i].bssid, bssid, 6)) {
        st->sec = scans[i].sec;
        break;
      }
    }
  } else if (!iw_ok && st->powered && route->present && !strcmp(route->iface, "wlan0")) {
    /* Without nl80211 access fall back to a synthetic connected identity. */
    static const char fallback_ssid[] = "Android Wi-Fi";
    static const uint8_t fallback_bssid[6] = {0x02, 0xd2, 0x7a, 0x00, 0x00, 0x02};
    st->associated = 1;
    st->ssid_len = (int)strlen(fallback_ssid);
    memcpy(st->ssid, fallback_ssid, (size_t)st->ssid_len);
    memcpy(st->bssid, fallback_bssid, 6);
  }
}

static int send_all_timeout(int fd, const void *buf, size_t len) {
  const uint8_t *p = buf;
  size_t off = 0;
  while (off < len && !hl_stop) {
    ssize_t n = send(fd, p + off, len - off, MSG_NOSIGNAL);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) return -1;
    off += (size_t)n;
  }
  return off == len ? 0 : -1;
}

static int send_wifi_report(int fd, const struct Route *route, const struct WifiState *st) {
  uint8_t rec[88];
  memset(rec, 0, sizeof rec);
  hl_wr32(rec, REPORT_MAGIC);
  hl_wr32(rec + 4, (uint32_t)st->powered);
  hl_wr32(rec + 8, (uint32_t)st->associated);
  hl_wr32(rec + 12, (uint32_t)st->rssi);
  hl_wr32(rec + 16, st->freq);
  hl_wr32(rec + 20, st->speed);
  if (st->associated && route->present && !strcmp(route->iface, "wlan0")) {
    memcpy(rec + 24, &route->addr, 4);
    memcpy(rec + 28, &route->mask, 4);
    memcpy(rec + 32, &route->gw, 4);
  }
  int slen = st->associated ? st->ssid_len : 0;
  if (slen > 32) slen = 32;
  hl_wr32(rec + 36, (uint32_t)slen);
  memcpy(rec + 40, st->ssid, (size_t)slen);
  if (st->associated) {
    memcpy(rec + 72, st->bssid, 6);
    rec[78] = st->sec;
  }
  hl_wr32(rec + 80, 0);
  hl_wr32(rec + 84, 0);
  if (send_all_timeout(fd, rec, sizeof rec) != 0) return -1;
  fprintf(stderr, "net: wifi report powered=%d assoc=%d ssid=%.*s rssi=%d sec=%u scans=%d\n",
          st->powered, st->associated, slen, (const char *)st->ssid, st->rssi, st->sec, 0);
  return 0;
}

static int send_wifi_scans(int fd, const struct ScanResult *scans, int count) {
  static uint32_t seq = 0;
  seq++;
  size_t len = 12 + (size_t)count * SCAN_ENTRY_BYTES;
  uint8_t *buf = calloc(1, len);
  if (!buf) return -1;
  hl_wr32(buf, SCAN_MAGIC);
  hl_wr32(buf + 4, seq);
  hl_wr32(buf + 8, (uint32_t)count);
  for (int i = 0; i < count; i++) {
    uint8_t *e = buf + 12 + (size_t)i * SCAN_ENTRY_BYTES;
    const struct ScanResult *s = &scans[i];
    hl_wr32(e, (uint32_t)s->rssi);
    hl_wr32(e + 4, s->freq);
    e[8] = (uint8_t)(s->cap & 0xff);
    e[9] = (uint8_t)(s->cap >> 8);
    e[10] = s->sec;
    e[11] = s->ssid_len;
    memcpy(e + 12, s->ssid, s->ssid_len);
    memcpy(e + 44, s->bssid, 6);
    e[50] = e[51] = 0;  /* ie_len = 0: kernel synthesizes minimal IEs */
  }
  int rc = send_all_timeout(fd, buf, len);
  free(buf);
  if (rc == 0) fprintf(stderr, "net: wifi scan batch seq=%u count=%d\n", seq, count);
  return rc;
}

static void trigger_scan(void) {
  /* Serve the cached BSS table instead of issuing an active nl80211 scan:
   * with HyperOS's framework stopped, an active iw scan drops the live
   * association and nothing reconnects it until return. get_wifi_state()
   * refreshes the cached table (`iw dev wlan0 scan dump`) after this returns. */
}

int hostlinks_net_bridge(const char *image_dir, const char *wifi_socket) {
  if (!image_dir || !image_dir[0]) {
    fprintf(stderr, "net: empty image dir\n");
    return 2;
  }
  char lock_path[600];
  snprintf(lock_path, sizeof lock_path, "%s/network-dns.lock", image_dir);
  int lock_fd = open(lock_path, O_CREAT | O_RDWR | O_CLOEXEC, 0600);
  if (lock_fd < 0) {
    fprintf(stderr, "net: cannot open %s: %s\n", lock_path, strerror(errno));
    return 1;
  }
  struct flock fl;
  memset(&fl, 0, sizeof fl);
  fl.l_type = F_WRLCK;
  fl.l_whence = SEEK_SET;
  if (fcntl(lock_fd, F_SETLK, &fl) != 0) {
    fprintf(stderr, "net: another network publisher holds %s\n", lock_path);
    close(lock_fd);
    return 1;
  }
  fprintf(stderr, "net: bridge starting (dir=%s wifi=%s)\n", image_dir,
          wifi_socket && wifi_socket[0] ? wifi_socket : "none");

  uint8_t *last_v4 = NULL, *last_dns = NULL;
  size_t last_v4_len = 0, last_dns_len = 0;
  char last_dns_iface[IFNAMSIZ] = "";
  int wifi_fd = -1;
  uint8_t cmdbuf[64];
  size_t cmdlen = 0;
  uint64_t last_route = 0, last_wifi = 0, last_connect = 0;
  struct Route route;
  memset(&route, 0, sizeof route);
  struct WifiState wifi;
  memset(&wifi, 0, sizeof wifi);
  static struct ScanResult scans[MAX_SCAN_RESULTS];
  int scan_count = 0;

  while (!hl_stop) {
    uint64_t now = now_ms();
    if (now - last_route >= 1000 || last_route == 0) {
      read_route(&route);
      uint8_t v4[16];
      memset(v4, 0, sizeof v4);
      size_t v4_len = 0;
      if (route.present) {
        memcpy(v4, &route.addr, 4);
        memcpy(v4 + 4, &route.mask, 4);
        memcpy(v4 + 8, &route.gw, 4);
        uint32_t flags = htonl(route.flags);
        memcpy(v4 + 12, &flags, 4);
        v4_len = 16;
      }
      write_if_changed(image_dir, "network-v4", v4, v4_len, &last_v4, &last_v4_len);
      char dns[512] = "";
      if (route.present) read_dns_for_iface(route.iface, dns, sizeof dns);
      if (!route.present) {
        write_if_changed(image_dir, "network-dns", (const uint8_t *)"", 0,
                         &last_dns, &last_dns_len);
        last_dns_iface[0] = 0;
      } else if (dns[0]) {
        write_if_changed(image_dir, "network-dns", (const uint8_t *)dns, strlen(dns),
                         &last_dns, &last_dns_len);
        snprintf(last_dns_iface, sizeof last_dns_iface, "%s", route.iface);
      } else if (!last_dns_len || strcmp(last_dns_iface, route.iface) != 0) {
        /* No resolvers yet (or the interface changed): publish empty so the guest
         * does not reuse another network's DNS. */
        write_if_changed(image_dir, "network-dns", (const uint8_t *)"", 0,
                         &last_dns, &last_dns_len);
        snprintf(last_dns_iface, sizeof last_dns_iface, "%s", route.iface);
      }
      /* If dumpsys temporarily fails after we already published this interface's
       * resolvers, retain the last non-empty network-dns snapshot (the host route is
       * unchanged and the dumpsys resolver service may be unavailable with HyperOS's
       * framework stopped). */
      last_route = now;
    }

    if (wifi_socket && wifi_socket[0]) {
      if (wifi_fd < 0 && now - last_connect >= 1000) {
        last_connect = now;
        wifi_fd = hl_connect_unix(wifi_socket, 300);
        if (wifi_fd >= 0) {
          struct timeval tv = {1, 0};
          setsockopt(wifi_fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
          cmdlen = 0;
          last_wifi = 0;
          fprintf(stderr, "net: wifi link connected to %s\n", wifi_socket);
        }
      }
      if (wifi_fd >= 0) {
        uint8_t cmd[16];
        for (;;) {
          ssize_t n = recv(wifi_fd, cmd, sizeof cmd, MSG_DONTWAIT);
          if (n <= 0) {
            if (n == 0 || (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
              close(wifi_fd);
              wifi_fd = -1;
              fprintf(stderr, "net: wifi link disconnected\n");
            }
            break;
          }
          for (ssize_t i = 0; i < n; i++) {
            if (cmdlen < sizeof cmdbuf) cmdbuf[cmdlen++] = cmd[i];
            if (cmdlen == 16) {
              if (hl_rd32(cmdbuf) == CMD_MAGIC) {
                uint32_t op = hl_rd32(cmdbuf + 8);
                if (op == 1) {
                  fprintf(stderr, "net: wifi scan requested\n");
                  trigger_scan();
                  last_wifi = 0;  /* refresh report + scans immediately */
                }
              }
              cmdlen = 0;
            }
          }
          if (n < (ssize_t)sizeof cmd) break;
        }
        if (wifi_fd >= 0 && (last_wifi == 0 || now - last_wifi >= 2000)) {
          int refresh_scans = (last_wifi == 0);
          get_wifi_state(&route, &wifi, scans, &scan_count);
          if (send_wifi_report(wifi_fd, &route, &wifi) != 0) {
            close(wifi_fd);
            wifi_fd = -1;
          } else {
            if (refresh_scans && send_wifi_scans(wifi_fd, scans, scan_count) != 0) {
              close(wifi_fd);
              wifi_fd = -1;
            } else {
              last_wifi = now;
            }
          }
        }
      }
    }

    int wait_ms = 200;
    if (wifi_fd >= 0) {
      struct pollfd p = {wifi_fd, POLLIN, 0};
      int rc = poll(&p, 1, wait_ms);
      if (rc > 0 && (p.revents & (POLLIN | POLLHUP | POLLERR))) {
        /* Loop reads command bytes. */
      }
    } else {
      struct pollfd p = {-1, 0, 0};
      poll(&p, 0, wait_ms);
    }
  }
  if (wifi_fd >= 0) close(wifi_fd);
  if (last_v4) free(last_v4);
  if (last_dns) free(last_dns);
  close(lock_fd);
  fprintf(stderr, "net: bridge stopped\n");
  return 0;
}
