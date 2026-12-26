/* SPDX-License-Identifier: MIT */
/*
 * Hyper iOS host-side bridges for iDroid iKernel hostlink sockets.
 *
 * Subcommands:
 *   --audio-bridge AUDIO_SOCK [--volume-socket VOLUME_SOCK]
 *   --net-bridge IMAGE_DIR [--wifi-socket WIFI_SOCK]
 *   --cellular-snapshot DUMPSYS_TXT OUTPUT_BIN
 *   --camera-bridge CAMERA_SOCK
 *   --camera-capabilities JSON_FILE
 *
 * These run in the root takeover supervisor beside ikernel, so they only use
 * root-visible Linux interfaces and Android NDK services that outlive zygote.
 */
#include "hostlinks.h"

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

volatile sig_atomic_t hl_stop = 0;

static void on_signal(int sig) {
  (void)sig;
  hl_stop = 1;
}

void hl_setup_process(void) {
  signal(SIGPIPE, SIG_IGN);
  signal(SIGTERM, on_signal);
  signal(SIGINT, on_signal);
  signal(SIGHUP, on_signal);
#ifdef PR_SET_PDEATHSIG
  prctl(PR_SET_PDEATHSIG, SIGTERM, 0, 0, 0);
#endif
}

uint32_t hl_rd32(const uint8_t *p) {
  return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

uint64_t hl_rd64(const uint8_t *p) {
  return (uint64_t)hl_rd32(p) | ((uint64_t)hl_rd32(p + 4) << 32);
}

void hl_wr32(uint8_t *p, uint32_t v) {
  p[0] = (uint8_t)(v & 0xff);
  p[1] = (uint8_t)((v >> 8) & 0xff);
  p[2] = (uint8_t)((v >> 16) & 0xff);
  p[3] = (uint8_t)((v >> 24) & 0xff);
}

void hl_wr64(uint8_t *p, uint64_t v) {
  hl_wr32(p, (uint32_t)(v & 0xffffffffu));
  hl_wr32(p + 4, (uint32_t)(v >> 32));
}

int hl_connect_unix(const char *path, int timeout_ms) {
  if (!path || !path[0]) return -1;
  if (strlen(path) >= sizeof(((struct sockaddr_un *)0)->sun_path)) return -1;
  int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
  if (fd < 0) return -1;
  struct sockaddr_un sa;
  memset(&sa, 0, sizeof sa);
  sa.sun_family = AF_UNIX;
  strncpy(sa.sun_path, path, sizeof(sa.sun_path) - 1);
  int flags = fcntl(fd, F_GETFL, 0);
  if (flags >= 0) fcntl(fd, F_SETFL, flags | O_NONBLOCK);
  int rc = connect(fd, (struct sockaddr *)&sa, sizeof sa);
  if (rc != 0 && errno == EINPROGRESS) {
    struct pollfd p = {fd, POLLOUT, 0};
    do {
      rc = poll(&p, 1, timeout_ms);
    } while (rc < 0 && errno == EINTR);
    if (rc > 0) {
      int err = 0;
      socklen_t len = sizeof err;
      if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &err, &len) == 0 && err == 0) rc = 0;
      else rc = -1;
    }
  }
  if (rc != 0) {
    close(fd);
    return -1;
  }
  if (flags >= 0) fcntl(fd, F_SETFL, flags & ~O_NONBLOCK);
  struct ucred peer;
  socklen_t plen = sizeof peer;
  if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &peer, &plen) != 0 || peer.uid != getuid()) {
    close(fd);
    return -1;
  }
  return fd;
}

int hl_connect_unix_retry(const char *path, int timeout_ms) {
  while (!hl_stop) {
    int fd = hl_connect_unix(path, timeout_ms > 1000 ? 1000 : timeout_ms);
    if (fd >= 0) return fd;
    struct pollfd p = {-1, 0, 0};
    poll(&p, 0, 200);
  }
  return -1;
}

ssize_t hl_read_full(int fd, void *buf, size_t len) {
  uint8_t *p = buf;
  size_t got = 0;
  while (got < len && !hl_stop) {
    ssize_t n = recv(fd, p + got, len - got, 0);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) return -1;
    got += (size_t)n;
  }
  return got == len ? (ssize_t)got : -1;
}

int hl_write_all(int fd, const void *buf, size_t len) {
  const uint8_t *p = buf;
  size_t sent = 0;
  while (sent < len && !hl_stop) {
    ssize_t n = send(fd, p + sent, len - sent, MSG_NOSIGNAL);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) return -1;
    sent += (size_t)n;
  }
  return sent == len ? 0 : -1;
}

int hl_poll_in(int fd, int timeout_ms) {
  struct pollfd p = {fd, POLLIN, 0};
  int rc;
  do {
    rc = poll(&p, 1, timeout_ms);
  } while (rc < 0 && errno == EINTR && !hl_stop);
  if (rc > 0 && (p.revents & (POLLIN | POLLHUP | POLLERR))) return 1;
  return rc < 0 ? -1 : 0;
}

static void usage(const char *argv0) {
  fprintf(stderr,
          "usage: %s --audio-bridge SOCK [--volume-socket SOCK]\n"
          "       %s --net-bridge IMAGE_DIR [--wifi-socket SOCK]\n"
          "       %s --cellular-snapshot DUMPSYS_TXT OUTPUT_BIN\n"
          "       %s --camera-bridge SOCK\n"
          "       %s --camera-capabilities JSON_FILE\n",
          argv0, argv0, argv0, argv0, argv0);
}

int main(int argc, char **argv) {
  hl_setup_process();
  if (argc < 2) {
    usage(argv[0]);
    return 2;
  }
  if (!strcmp(argv[1], "--audio-bridge")) {
    if (argc < 3) {
      usage(argv[0]);
      return 2;
    }
    const char *volume = NULL;
    for (int i = 3; i + 1 < argc; i++) {
      if (!strcmp(argv[i], "--volume-socket")) volume = argv[++i];
    }
    return hostlinks_audio_bridge(argv[2], volume);
  }
  if (!strcmp(argv[1], "--net-bridge")) {
    if (argc < 3) {
      usage(argv[0]);
      return 2;
    }
    const char *wifi = NULL;
    for (int i = 3; i + 1 < argc; i++) {
      if (!strcmp(argv[i], "--wifi-socket")) wifi = argv[++i];
    }
    return hostlinks_net_bridge(argv[2], wifi);
  }
  if (!strcmp(argv[1], "--cellular-snapshot")) {
    if (argc != 4) {
      usage(argv[0]);
      return 2;
    }
    return hostlinks_cellular_snapshot(argv[2], argv[3]);
  }
  if (!strcmp(argv[1], "--camera-bridge")) {
    if (argc != 3) {
      usage(argv[0]);
      return 2;
    }
    return hostlinks_camera_bridge(argv[2]);
  }
  if (!strcmp(argv[1], "--camera-capabilities")) {
    if (argc != 3) {
      usage(argv[0]);
      return 2;
    }
    return hostlinks_camera_capabilities(argv[2]);
  }
  usage(argv[0]);
  return 2;
}
