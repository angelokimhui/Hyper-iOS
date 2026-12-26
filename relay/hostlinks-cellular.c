/* SPDX-License-Identifier: MIT */
/*
 * Turn a pre-takeover `dumpsys telephony.registry` snapshot into the 132-byte
 * 'IDCL' record iKernel's battery link forwards to idroid-cellular.
 */
#include "hostlinks.h"

#include <ctype.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define SIM_SLOTS 2
#define CARRIER_BYTES 61

#pragma pack(push, 1)
struct SimOut {
  uint8_t status;  /* 0 none, 2 no service, 5 connected */
  uint8_t bars;    /* 0..4 */
  uint8_t type;    /* iOS STStatusBarDataCellularEntry network type */
  char carrier[CARRIER_BYTES];
};
struct CellularRecord {
  uint32_t magic;  /* 'IDCL' */
  struct SimOut sims[SIM_SLOTS];
};
#pragma pack(pop)
_Static_assert(sizeof(struct CellularRecord) == 132, "IDCL record size");

struct Slot {
  int seen;
  int voice_state;
  int data_state;
  int bars;
  int type;
  int has_display;
  int display_type;
  char carrier[128];
};

static void trim(char *s) {
  size_t n = strlen(s);
  while (n && (s[n - 1] == '\r' || s[n - 1] == '\n' || s[n - 1] == ' ' || s[n - 1] == '\t')) s[--n] = 0;
  size_t i = 0;
  while (s[i] == ' ' || s[i] == '\t') i++;
  if (i) memmove(s, s + i, strlen(s + i) + 1);
}

static int run_capture(const char *cmd, char *out, size_t cap) {
  out[0] = 0;
  FILE *f = popen(cmd, "r");
  if (!f) return -1;
  size_t got = 0;
  while (got + 1 < cap) {
    size_t n = fread(out + got, 1, cap - 1 - got, f);
    if (n == 0) break;
    got += n;
  }
  pclose(f);
  out[got] = 0;
  for (size_t i = 0; i < got; i++) {
    if (out[i] == '\n' || out[i] == '\r') out[i] = ' ';
  }
  trim(out);
  return got ? 0 : -1;
}

static void split_csv(const char *src, char out[][128], int max) {
  int idx = 0;
  const char *p = src;
  while (idx < max) {
    const char *comma = strchr(p, ',');
    size_t len = comma ? (size_t)(comma - p) : strlen(p);
    if (len >= 128) len = 127;
    memcpy(out[idx], p, len);
    out[idx][len] = 0;
    trim(out[idx]);
    idx++;
    if (!comma) break;
    p = comma + 1;
  }
  for (; idx < max; idx++) out[idx][0] = 0;
}

static int type_from_name(const char *name) {
  if (!name || !*name) return 0;
  if (strstr(name, "NR_NSA_MMWAVE") || strstr(name, "NR_NSA") || strstr(name, "NR_ADVANCED")) {
    return strstr(name, "NR_ADVANCED") ? 11 : 10;
  }
  if (strstr(name, "NR")) return 10;
  if (strstr(name, "LTE_CA")) return 9;
  if (strstr(name, "LTE_ADVANCED_PRO")) return 7;
  if (strstr(name, "LTE")) return 6;
  if (strstr(name, "IWLAN")) return 0;
  if (strstr(name, "HSPA") || strstr(name, "HSDPA") || strstr(name, "HSUPA") ||
      strstr(name, "UMTS") || strstr(name, "TD_SCDMA") || strstr(name, "EVDO") ||
      strstr(name, "EHRPD") || strstr(name, "IDEN")) return 4;
  if (strstr(name, "EDGE")) return 3;
  if (strstr(name, "GPRS") || strstr(name, "GSM")) return 2;
  if (strstr(name, "CDMA") || strstr(name, "1xRTT")) return 1;
  if (strstr(name, "UNKNOWN") || strstr(name, "Unknown")) return 0;
  return 0;
}

static int parse_tech_name(const char *line, const char *key) {
  const char *p = strstr(line, key);
  if (!p) return 0;
  p = strchr(p, '(');
  if (!p) return 0;
  char name[64];
  size_t i = 0;
  p++;
  while (*p && *p != ')' && i + 1 < sizeof name) name[i++] = *p++;
  name[i] = 0;
  return type_from_name(name);
}

static int parse_int_after(const char *line, const char *key, int *out) {
  const char *p = strstr(line, key);
  if (!p) return 0;
  p += strlen(key);
  while (*p == ' ') p++;
  char *end = NULL;
  long v = strtol(p, &end, 10);
  if (end == p) return 0;
  *out = (int)v;
  return 1;
}

static int sim_present(const char *state) {
  if (!state || !*state) return 1;
  if (!strcmp(state, "ABSENT") || !strcmp(state, "NOT_AVAILABLE") ||
      !strcmp(state, "PERM_DISABLED") || !strcmp(state, "CARD_IO_ERROR") ||
      !strcmp(state, "CARD_RESTRICTED")) return 0;
  return 1;
}

int hostlinks_cellular_snapshot(const char *input, const char *output) {
  if (!input || !output) return 2;
  FILE *f = fopen(input, "rb");
  if (!f) {
    fprintf(stderr, "cellular: cannot open %s: %s\n", input, strerror(errno));
    return 1;
  }
  if (fseek(f, 0, SEEK_END) != 0) {
    fclose(f);
    return 1;
  }
  long size = ftell(f);
  if (size < 0 || size > 8 * 1024 * 1024) {
    fclose(f);
    fprintf(stderr, "cellular: snapshot size invalid\n");
    return 1;
  }
  rewind(f);
  char *text = malloc((size_t)size + 1);
  if (!text) {
    fclose(f);
    return 1;
  }
  size_t got = fread(text, 1, (size_t)size, f);
  fclose(f);
  text[got] = 0;

  struct Slot slots[SIM_SLOTS];
  memset(slots, 0, sizeof slots);
  slots[0].voice_state = slots[1].voice_state = -1;
  int phone = 0;
  char *save = NULL;
  for (char *line = strtok_r(text, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
    const char *pid = strstr(line, "Phone Id=");
    if (pid) {
      phone = atoi(pid + strlen("Phone Id="));
      if (phone < 0 || phone >= SIM_SLOTS) phone = 0;
      slots[phone].seen = 1;
      continue;
    }
    if (!slots[phone].seen) {
      if (strstr(line, "mServiceState={") || strstr(line, "mSignalStrength=")) {
        slots[phone].seen = 1;
      } else {
        continue;
      }
    }
    if (strstr(line, "mServiceState={")) {
      int v = 1, d = 1;
      if (parse_int_after(line, "mVoiceRegState=", &v)) slots[phone].voice_state = v;
      if (parse_int_after(line, "mDataRegState=", &d)) slots[phone].data_state = d;
      const char *op = strstr(line, "mOperatorAlphaLong=");
      if (op) {
        op += strlen("mOperatorAlphaLong=");
        const char *end = strstr(op, ", mOperatorAlphaShort");
        if (!end) end = strchr(op, '}');
        if (!end) end = line + strlen(line);
        size_t len = (size_t)(end - op);
        if (len >= sizeof slots[phone].carrier) len = sizeof slots[phone].carrier - 1;
        memcpy(slots[phone].carrier, op, len);
        slots[phone].carrier[len] = 0;
        trim(slots[phone].carrier);
      }
      int tech = parse_tech_name(line, "getRilDataRadioTechnology=");
      if (!tech) tech = parse_tech_name(line, "getRilVoiceRadioTechnology=");
      if (!slots[phone].has_display) slots[phone].type = tech;
    } else if (strstr(line, "mSignalStrength=")) {
      int best = 0;
      const char *p = line;
      while ((p = strstr(p, "level=")) != NULL) {
        p += strlen("level=");
        int v = atoi(p);
        if (v >= 0 && v <= 4 && v > best) best = v;
      }
      slots[phone].bars = best;
    } else if (strstr(line, "mTelephonyDisplayInfo=")) {
      const char *ov = strstr(line, "overrideNetwork=");
      const char *net = strstr(line, "network=");
      if (ov) {
        ov += strlen("overrideNetwork=");
        char name[64];
        size_t i = 0;
        while (*ov && *ov != ',' && *ov != '}' && !isspace((unsigned char)*ov) && i + 1 < sizeof name)
          name[i++] = *ov++;
        name[i] = 0;
        int t = (!strcmp(name, "NONE") || !*name) ? 0 : type_from_name(name);
        if (t) {
          slots[phone].type = t;
          slots[phone].has_display = 1;
        } else if (net) {
          net += strlen("network=");
          i = 0;
          while (*net && *net != ',' && *net != '}' && !isspace((unsigned char)*net) && i + 1 < sizeof name)
            name[i++] = *net++;
          name[i] = 0;
          slots[phone].type = type_from_name(name);
          slots[phone].has_display = 1;
        }
      } else if (net) {
        net += strlen("network=");
        char name[64];
        size_t i = 0;
        while (*net && *net != ',' && *net != '}' && !isspace((unsigned char)*net) && i + 1 < sizeof name)
          name[i++] = *net++;
        name[i] = 0;
        slots[phone].type = type_from_name(name);
        slots[phone].has_display = 1;
      }
    }
  }
  free(text);

  char states_buf[256] = "";
  char carriers_buf[512] = "";
  run_capture("getprop gsm.sim.state", states_buf, sizeof states_buf);
  run_capture("getprop gsm.sim.operator.alpha", carriers_buf, sizeof carriers_buf);
  char states[SIM_SLOTS][128], carriers[SIM_SLOTS][128];
  split_csv(states_buf, states, SIM_SLOTS);
  split_csv(carriers_buf, carriers, SIM_SLOTS);

  char route[512] = "";
  run_capture("ip -4 route get 8.8.8.8 2>/dev/null", route, sizeof route);
  int mobile_data = 0;
  const char *dev = strstr(route, "dev ");
  if (dev) {
    dev += 4;
    if (!strncmp(dev, "rmnet", 5) || !strncmp(dev, "ccmni", 5) || !strncmp(dev, "pdp", 3)) {
      mobile_data = 1;
    }
  }
  char data_buf[64] = "";
  run_capture("settings get global multi_sim_data_call 2>/dev/null", data_buf, sizeof data_buf);
  int data_value = atoi(data_buf);
  int data_slot = (data_value >= 1 && data_value <= SIM_SLOTS) ? data_value - 1 : 0;

  struct CellularRecord rec;
  memset(&rec, 0, sizeof rec);
  rec.magic = 0x4c434449u;  // 'IDCL'
  for (int i = 0; i < SIM_SLOTS; i++) {
    int present = sim_present(states[i]);
    int status = 0;
    if (slots[i].seen && present && slots[i].voice_state != 3) {
      int in_service = slots[i].voice_state == 0;
      status = (in_service || slots[i].type != 0) ? 5 : 2;
    }
    rec.sims[i].status = (uint8_t)status;
    rec.sims[i].bars = (uint8_t)(status ? slots[i].bars : 0);
    rec.sims[i].type = (uint8_t)((status && mobile_data && i == data_slot) ? slots[i].type : 0);
    const char *carrier = slots[i].carrier[0] ? slots[i].carrier : carriers[i];
    size_t n = strlen(carrier);
    if (n > CARRIER_BYTES - 1) {
      n = CARRIER_BYTES - 1;
      while (n > 0 && ((unsigned char)carrier[n] & 0xc0) == 0x80) n--;
    }
    memcpy(rec.sims[i].carrier, carrier, n);
    fprintf(stderr, "cellular: slot%d status=%u bars=%u type=%u carrier=%s\n",
            i, rec.sims[i].status, rec.sims[i].bars, rec.sims[i].type, carrier);
  }

  char tmp[600];
  snprintf(tmp, sizeof tmp, "%s.tmp.%ld", output, (long)getpid());
  FILE *out = fopen(tmp, "wb");
  if (!out) {
    fprintf(stderr, "cellular: cannot write %s: %s\n", tmp, strerror(errno));
    return 1;
  }
  size_t wr = fwrite(&rec, 1, sizeof rec, out);
  fclose(out);
  if (wr != sizeof rec || rename(tmp, output) != 0) {
    unlink(tmp);
    fprintf(stderr, "cellular: failed to publish %s\n", output);
    return 1;
  }
  return 0;
}
