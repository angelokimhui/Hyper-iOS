#!/usr/bin/env python3
"""Apply Hyper iOS's non-zero-copy panel-link patches to an iDroid beta checkout.

Usage: apply.py /path/to/idroid
"""
import pathlib
import sys


def replace_once(path: pathlib.Path, old: str, new: str, label: str) -> None:
    text = path.read_text()
    count = text.count(old)
    if count != 1:
        raise SystemExit(f"{path}: expected exactly one {label} match, found {count}")
    path.write_text(text.replace(old, new, 1))


def main() -> int:
    if len(sys.argv) != 2:
        raise SystemExit("usage: apply.py /path/to/idroid")
    root = pathlib.Path(sys.argv[1])
    header = root / "kernel/hostlink.h"
    source = root / "kernel/hostlink.cpp"

    # Allow the panel link to pace at 120 Hz when the panel relay opts in.
    replace_once(
        header,
        "inline constexpr int kMaxFps = 60;",
        "inline constexpr int kMaxFps = 120;",
        "kMaxFps",
    )

    # New client -> host opt-in packet: raw BGRA8 rows, optionally padded to the
    # framebuffer row stride sent in w[1] (packed rows when w[0] is cleared).
    replace_once(
        source,
        "constexpr uint32_t kNoPicturesMagic = 0x504e4449;  // 'IDNP'\n",
        "constexpr uint32_t kNoPicturesMagic = 0x504e4449;  // 'IDNP'\n"
        "constexpr uint32_t kRawBgraMagic = 0x46504449;  // 'IDPF': raw BGRA8 frames, w[1]=row stride\n"
        "constexpr uint32_t kRawFrameMagic = 0x52464449;  // 'IDFR': raw BGRA8 rows padded to the stride\n",
        "raw magic",
    )
    replace_once(
        source,
        "  bool host_shown = true;  // it takes the pictures the GPU's host shows itself too (under g_lock)\n",
        "  bool host_shown = true;  // it takes the pictures the GPU's host shows itself too (under g_lock)\n"
        "  bool raw_bgra = false;  // opted into raw BGRA8 frames via 'IDPF' (under g_lock)\n"
        "  uint32_t raw_stride = 0;  // row stride requested in 'IDPF' w[1], 0: packed (under g_lock)\n",
        "PanelClient raw flag",
    )
    replace_once(
        source,
        "    } else if (magic == kCursorOptInMagic) {\n",
        "    } else if (magic == kRawBgraMagic) {\n"
        "      const uint32_t stride = w[0] ? w[1] : 0;\n"
        "      pthread_mutex_lock(&g_lock);\n"
        "      client->raw_bgra = w[0] != 0;\n"
        "      client->raw_stride = stride;\n"
        "      pthread_cond_broadcast(&g_cond);\n"
        "      pthread_mutex_unlock(&g_lock);\n"
        "      logf(\"panel link: raw BGRA8 frames %s (stride %u)\", w[0] ? \"enabled\" : \"disabled\", stride);\n"
        "      continue;\n"
        "    } else if (magic == kCursorOptInMagic) {\n",
        "IDPF handler",
    )

    # Raw BGRA scan: fused NEON copy + cheap full-frame hash, with optional
    # padding to the relay's mmap pitch so the relay can flat-receive a frame.
    scan_raw = r'''
// Raw BGRA8 rows for the panel relay. Returns a full-frame hash and the stride
// actually used (0: packed width*4 rows). w[1] of 'IDPF' may request a padded
// row stride matching the relay's dumb-buffer pitch.
uint64_t scan_raw(std::vector<uint8_t>* out, uint32_t* width, uint32_t* height,
                  uint32_t want_stride, uint32_t* used_stride, uint32_t* lock_us, uint32_t* copy_us) {
  auto lock = g_scanout_lock.load();
  auto unlock = g_scanout_unlock.load();
  Picture p;
  const uint64_t lock_t0 = now_us();
  if (!lock || !unlock || !lock(&p)) return 0;
  const uint64_t lock_t1 = now_us();
  if (p.rgba16f) {
    unlock();
    return 0;
  }
  const size_t row = static_cast<size_t>(p.width) * 4;
  size_t stride = row;
  if (want_stride >= row && want_stride <= row + 4096 && want_stride <= (1u << 20)) stride = want_stride;
  size_t copy = row;
  if (stride > row && p.bytes_per_row >= stride) copy = stride;
  const size_t bytes = stride * p.height;
  out->resize(bytes);
  uint8_t* d = out->data();
  const uint8_t* s = p.pixels;
  constexpr uint64_t kPrime = 0x100000001b3ull;
  uint64_t h = 0xcbf29ce484222325ull ^ ((static_cast<uint64_t>(p.width) << 32) | p.height) ^
               (static_cast<uint64_t>(stride) << 17);
  for (uint32_t y = 0; y < p.height; ++y, s += p.bytes_per_row, d += stride) {
    size_t x = 0;
    uint64_t rh = 0;
#ifdef __aarch64__
    uint64x2_t acc = vdupq_n_u64(0);
    for (; x + 64 <= copy; x += 64) {
      uint8x16_t v0 = vld1q_u8(s + x);
      uint8x16_t v1 = vld1q_u8(s + x + 16);
      uint8x16_t v2 = vld1q_u8(s + x + 32);
      uint8x16_t v3 = vld1q_u8(s + x + 48);
      vst1q_u8(d + x, v0);
      vst1q_u8(d + x + 16, v1);
      vst1q_u8(d + x + 32, v2);
      vst1q_u8(d + x + 48, v3);
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v0));
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v1));
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v2));
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v3));
    }
    rh = vgetq_lane_u64(acc, 0) ^ vgetq_lane_u64(acc, 1);
#endif
    if (x < copy) {
      memcpy(d + x, s + x, copy - x);
      for (; x + 8 <= copy; x += 8) {
        uint64_t v = 0;
        memcpy(&v, d + x, sizeof v);
        rh = (rh ^ v) * kPrime;
      }
      for (; x < copy; ++x) rh = (rh ^ d[x]) * kPrime;
    }
    h = (h ^ rh ^ (static_cast<uint64_t>(y + 1) * 0x9e3779b97f4a7c15ull)) * kPrime;
  }
  const uint64_t copy_t1 = now_us();
  const uint32_t src_stride = static_cast<uint32_t>(p.bytes_per_row);
  const uint32_t pw = p.width, ph = p.height;
  unlock();
  *lock_us = static_cast<uint32_t>(lock_t1 - lock_t0);
  *copy_us = static_cast<uint32_t>(copy_t1 - lock_t1);
  static std::atomic<bool> logged{false};
  if (!logged.exchange(true)) {
    logf("panel link: raw frame %ux%u row=%zu src_stride=%u out_stride=%zu copy=%zu", pw, ph, row, src_stride,
         stride, copy);
  }
  *width = pw;
  *height = ph;
  *used_stride = static_cast<uint32_t>(stride != row ? stride : 0);
  return h ? h : 1;
}

'''
    replace_once(
        source,
        "// Warm backboardd's swapped-out pages when the panel reconnects after being away in the\n",
        scan_raw + "// Warm backboardd's swapped-out pages when the panel reconnects after being away in the\n",
        "scan_raw insertion",
    )

    # Larger socket buffers and TCP_NODELAY on the panel link connection.
    replace_once(
        source,
        "  const int fd = client.fd;\n"
        "  pthread_mutex_lock(&g_lock);\n",
        "  const int fd = client.fd;\n"
        "  {\n"
        "    int one = 1;\n"
        "    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);\n"
        "    int sndbuf = 8 * 1024 * 1024;\n"
        "    setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sndbuf, sizeof sndbuf);\n"
        "  }\n"
        "  pthread_mutex_lock(&g_lock);\n",
        "socket options",
    )

    replace_once(
        source,
        "  uint64_t sent_hash = 0;\n"
        "  ScanPacer pacer;\n",
        "  uint64_t sent_hash = 0;\n"
        "  uint64_t stat_frames = 0, stat_scan_us = 0, stat_send_us = 0, stat_start_us = 0;\n"
        "  uint64_t stat_lock_us = 0, stat_copy_us = 0;\n"
        "  ScanPacer pacer;\n",
        "sender stats locals",
    )
    replace_once(
        source,
        "    bool color_changed = false;\n"
        "    float color[9];\n",
        "    bool color_changed = false;\n"
        "    bool raw_bgra = false;\n"
        "    uint32_t raw_stride = 0;\n"
        "    float color[9];\n",
        "raw_bgra local",
    )
    replace_once(
        source,
        "      gone = client.gone;\n"
        "      power_changed = !gone && (sent_power != g_power || sent_brightness != g_brightness);\n",
        "      gone = client.gone;\n"
        "      raw_bgra = client.raw_bgra;\n"
        "      raw_stride = client.raw_stride;\n"
        "      power_changed = !gone && (sent_power != g_power || sent_brightness != g_brightness);\n",
        "raw_bgra read",
    )
    replace_once(
        source,
        "    pacer.note_scan(now_us(), scan_cap_fps);\n"
        "    uint32_t w = 0, h = 0;\n"
        "    uint64_t hash = scan(&out, &w, &h);\n"
        "    if (!hash || hash == sent_hash) continue;  // nothing to show, or the same picture again\n"
        "    sent_hash = hash;\n"
        "    hdr[0] = kFrameMagic;\n"
        "    hdr[1] = w;\n"
        "    hdr[2] = h;\n"
        "    hdr[3] = seen;\n"
        "    if (!write_all(fd, hdr, sizeof hdr) || !write_all(fd, out.data(), out.size())) break;\n",
        "    pacer.note_scan(now_us(), scan_cap_fps);\n"
        "    uint32_t w = 0, h = 0, out_stride = 0, lock_us = 0, copy_us = 0;\n"
        "    const uint64_t scan_t0 = now_us();\n"
        "    uint64_t hash = raw_bgra ? scan_raw(&out, &w, &h, raw_stride, &out_stride, &lock_us, &copy_us)\n"
        "                            : scan(&out, &w, &h);\n"
        "    const uint64_t scan_t1 = now_us();\n"
        "    if (!hash || hash == sent_hash) continue;  // nothing to show, or the same picture again\n"
        "    sent_hash = hash;\n"
        "    hdr[0] = (raw_bgra && out_stride) ? kRawFrameMagic : kFrameMagic;\n"
        "    hdr[1] = w;\n"
        "    hdr[2] = h;\n"
        "    hdr[3] = seen;\n"
        "    const uint64_t send_t0 = now_us();\n"
        "    if (!write_all(fd, hdr, sizeof hdr) || !write_all(fd, out.data(), out.size())) break;\n"
        "    const uint64_t send_t1 = now_us();\n"
        "    if (stat_start_us == 0) stat_start_us = send_t1;\n"
        "    stat_scan_us += scan_t1 - scan_t0;\n"
        "    stat_send_us += send_t1 - send_t0;\n"
        "    stat_lock_us += lock_us;\n"
        "    stat_copy_us += copy_us;\n"
        "    if (++stat_frames >= 120) {\n"
        "      const uint64_t elapsed = send_t1 > stat_start_us ? send_t1 - stat_start_us : 1;\n"
        "      logf(\"panel link: %llu frames %.1f fps scan=%.2fms lock=%.2fms copy=%.2fms send=%.2fms\",\n"
        "           (unsigned long long)stat_frames, 1000000.0 * (double)stat_frames / (double)elapsed,\n"
        "           (double)stat_scan_us / (1000.0 * (double)stat_frames),\n"
        "           (double)stat_lock_us / (1000.0 * (double)stat_frames),\n"
        "           (double)stat_copy_us / (1000.0 * (double)stat_frames),\n"
        "           (double)stat_send_us / (1000.0 * (double)stat_frames));\n"
        "      stat_frames = stat_scan_us = stat_send_us = stat_lock_us = stat_copy_us = 0;\n"
        "      stat_start_us = 0;\n"
        "    }\n",
        "padded raw send path + stats",
    )
    print("patched iDroid beta: kMaxFps=120, stride-padded raw BGRA8 panel link, fused scan, socket tuning")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
