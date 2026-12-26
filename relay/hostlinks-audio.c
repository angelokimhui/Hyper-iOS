/* SPDX-License-Identifier: MIT */
#include "hostlinks.h"

#include <aaudio/AAudio.h>
#include <errno.h>
#include <math.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

static _Atomic float g_volume = 1.0f;
static atomic_int g_audio_error = 0;

static void audio_error_cb(AAudioStream *stream, void *user, aaudio_result_t error) {
  (void)stream;
  (void)user;
  (void)error;
  atomic_store(&g_audio_error, 1);
}

static uint64_t now_ms(void) {
  struct timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return (uint64_t)ts.tv_sec * 1000u + (uint64_t)ts.tv_nsec / 1000000u;
}

static void *volume_thread(void *arg) {
  const char *path = (const char *)arg;
  while (!hl_stop) {
    int fd = hl_connect_unix_retry(path, 500);
    if (fd < 0) break;
    fprintf(stderr, "audio: volume link connected to %s\n", path);
    while (!hl_stop) {
      uint8_t rec[8];
      if (hl_read_full(fd, rec, sizeof rec) != (ssize_t)sizeof rec) break;
      if (hl_rd32(rec) != 0x4c564449u) continue;  // 'IDVL'
      uint32_t bits = hl_rd32(rec + 4);
      float v;
      memcpy(&v, &bits, sizeof v);
      if (isfinite(v)) {
        if (v < 0.0f) v = 0.0f;
        if (v > 1.0f) v = 1.0f;
        atomic_store(&g_volume, v);
      }
    }
    close(fd);
    if (!hl_stop) {
      struct pollfd p = {-1, 0, 0};
      poll(&p, 0, 250);
    }
  }
  return NULL;
}

static AAudioStream *open_stream(uint32_t rate, uint32_t channels, uint32_t bits) {
  AAudioStreamBuilder *builder = NULL;
  if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) return NULL;
  AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
  AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
  AAudioStreamBuilder_setSampleRate(builder, (int32_t)rate);
  AAudioStreamBuilder_setChannelCount(builder, (int32_t)channels);
  AAudioStreamBuilder_setFormat(builder, bits == 32 ? AAUDIO_FORMAT_PCM_FLOAT : AAUDIO_FORMAT_PCM_I16);
  AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
  AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);
  AAudioStreamBuilder_setErrorCallback(builder, audio_error_cb, NULL);
  int32_t target = (int32_t)(rate * 60u / 1000u);
  if (target > 0) AAudioStreamBuilder_setBufferCapacityInFrames(builder, target);
  AAudioStream *stream = NULL;
  aaudio_result_t res = AAudioStreamBuilder_openStream(builder, &stream);
  AAudioStreamBuilder_delete(builder);
  if (res != AAUDIO_OK || !stream) {
    fprintf(stderr, "audio: AAudio open failed (%s)\n", AAudio_convertResultToText(res));
    return NULL;
  }
  int32_t cushion = (int32_t)(rate * 25u / 1000u);
  if (cushion < 256) cushion = 256;
  aaudio_result_t set = AAudioStream_setBufferSizeInFrames(stream, cushion);
  if (set < 0) {
    fprintf(stderr, "audio: AAudio set buffer (%s)\n", AAudio_convertResultToText(set));
  }
  fprintf(stderr, "audio: AAudio stream %u Hz, %u ch, %s, buffer %d frames\n",
          rate, channels, bits == 32 ? "float" : "s16", (int)AAudioStream_getBufferSizeInFrames(stream));
  return stream;
}

static void apply_gain(uint8_t *data, size_t bytes, uint32_t bits) {
  float gain = atomic_load(&g_volume);
  if (gain > 0.999f && gain < 1.001f) return;
  if (bits == 32) {
    float *p = (float *)data;
    size_t n = bytes / 4;
    for (size_t i = 0; i < n; i++) p[i] *= gain;
  } else {
    int16_t *p = (int16_t *)data;
    size_t n = bytes / 2;
    for (size_t i = 0; i < n; i++) {
      float v = (float)p[i] * gain;
      if (v > 32767.0f) v = 32767.0f;
      if (v < -32768.0f) v = -32768.0f;
      p[i] = (int16_t)lrintf(v);
    }
  }
}

static int write_stream(AAudioStream *stream, uint8_t *data, int32_t frames, int frame_bytes,
                        uint32_t bits) {
  apply_gain(data, (size_t)frames * (size_t)frame_bytes, bits);
  int32_t done = 0;
  int64_t timeout_ns = 100000000LL;  // 100 ms
  while (done < frames) {
    aaudio_result_t n = AAudioStream_write(stream, data + (size_t)done * frame_bytes,
                                           frames - done, timeout_ns);
    if (n < 0) {
      if (n == AAUDIO_ERROR_TIMEOUT || n == AAUDIO_ERROR_WOULD_BLOCK) continue;
      fprintf(stderr, "audio: AAudio write failed (%s)\n", AAudio_convertResultToText(n));
      return -1;
    }
    if (n == 0) continue;
    done += n;
  }
  return 0;
}

int hostlinks_audio_bridge(const char *audio_socket, const char *volume_socket) {
  if (!audio_socket || !audio_socket[0]) {
    fprintf(stderr, "audio: empty audio socket\n");
    return 2;
  }
  pthread_t vt;
  int have_vt = 0;
  if (volume_socket && volume_socket[0]) {
    if (pthread_create(&vt, NULL, volume_thread, (void *)volume_socket) == 0) have_vt = 1;
  }
  fprintf(stderr, "audio: bridge starting (socket=%s volume=%s)\n", audio_socket,
          volume_socket && volume_socket[0] ? volume_socket : "none");

  uint8_t *buf = malloc(131072);
  uint8_t *scaled = malloc(131072);
  if (!buf || !scaled) {
    free(buf);
    free(scaled);
    if (have_vt) pthread_join(vt, NULL);
    return 1;
  }

  while (!hl_stop) {
    int fd = hl_connect_unix_retry(audio_socket, 500);
    if (fd < 0) break;
    fprintf(stderr, "audio: connected to %s\n", audio_socket);
    uint8_t hdr[16];
    if (hl_read_full(fd, hdr, sizeof hdr) != (ssize_t)sizeof hdr) {
      close(fd);
      continue;
    }
    uint32_t magic = hl_rd32(hdr);
    uint32_t rate = hl_rd32(hdr + 4);
    uint32_t channels = hl_rd32(hdr + 8);
    uint32_t bits = hl_rd32(hdr + 12);
    if (magic != 0x55414449u || (bits != 16 && bits != 32) ||
        channels < 1 || channels > 2 || rate < 8000 || rate > 192000) {
      fprintf(stderr, "audio: unexpected format magic=%08x rate=%u ch=%u bits=%u\n",
              magic, rate, channels, bits);
      close(fd);
      struct pollfd p = {-1, 0, 0};
      poll(&p, 0, 500);
      continue;
    }
    int frame_bytes = (int)(channels * (bits / 8));
    AAudioStream *stream = open_stream(rate, channels, bits);
    if (!stream) {
      close(fd);
      struct pollfd p = {-1, 0, 0};
      poll(&p, 0, 500);
      continue;
    }
    atomic_store(&g_audio_error, 0);
    int active = 0;
    int carry_len = 0;
    uint64_t last_data = now_ms();
    aaudio_result_t st = AAudioStream_requestStart(stream);
    if (st == AAUDIO_OK) active = 1;
    else fprintf(stderr, "audio: start failed (%s)\n", AAudio_convertResultToText(st));

    while (!hl_stop && !atomic_load(&g_audio_error)) {
      int ready = hl_poll_in(fd, 100);
      if (ready < 0) break;
      if (ready == 0) {
        if (active && now_ms() - last_data >= 300) {
          AAudioStream_requestStop(stream);
          active = 0;
        }
        continue;
      }
      ssize_t n = recv(fd, buf + carry_len, 65536, 0);
      if (n < 0 && errno == EINTR) continue;
      if (n <= 0) break;
      last_data = now_ms();
      int total = carry_len + (int)n;
      int usable = total - (total % frame_bytes);
      int rem = total - usable;
      if (rem) memmove(buf, buf + usable, (size_t)rem);
      carry_len = rem;
      if (usable <= 0) continue;
      if (!active) {
        aaudio_result_t rs = AAudioStream_requestStart(stream);
        if (rs != AAUDIO_OK) {
          fprintf(stderr, "audio: restart failed (%s)\n", AAudio_convertResultToText(rs));
          break;
        }
        active = 1;
      }
            memcpy(scaled, buf, (size_t)usable);
      if (write_stream(stream, scaled, usable / frame_bytes, frame_bytes, bits) != 0) {
        atomic_store(&g_audio_error, 1);
        break;
      }
    }
    if (stream) {
      if (active) AAudioStream_requestStop(stream);
      AAudioStream_close(stream);
    }
    close(fd);
    if (!hl_stop) {
      struct pollfd p = {-1, 0, 0};
      poll(&p, 0, 250);
    }
  }
  free(buf);
  free(scaled);
  if (have_vt) pthread_join(vt, NULL);
  fprintf(stderr, "audio: bridge stopped\n");
  return 0;
}
