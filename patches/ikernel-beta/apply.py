#!/usr/bin/env python3
"""Apply Hyper iOS's copy-based panel-link patches to an iDroid beta checkout.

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
    iokit = root / "kernel/iokit.cpp"

    # Allow the panel link to pace at 120 Hz when the panel relay opts in.
    replace_once(
        header,
        "inline constexpr int kMaxFps = 60;",
        "inline constexpr int kMaxFps = 120;",
        "kMaxFps",
    )

    # A held front surface now carries its IOSurface id so the frame writer can
    # release it after a direct socket send (on another thread).
    replace_once(
        header,
        "struct Picture {\n"
        "  const uint8_t* pixels;\n"
        "  uint32_t width, height;\n"
        "  uint64_t bytes_per_row;\n"
        "  bool rgba16f;\n"
        "};\n",
        "struct Picture {\n"
        "  const uint8_t* pixels;\n"
        "  uint32_t width, height;\n"
        "  uint64_t bytes_per_row;\n"
        "  bool rgba16f;\n"
        "  uint32_t surface_id = 0;  // held IOSurface for this read (0: none)\n"
        "};\n",
        "Picture surface id",
    )
    replace_once(
        header,
        "void set_scanout(bool (*lock)(Picture*), void (*unlock)());\n",
        "void set_scanout(bool (*lock)(Picture*), void (*unlock)(uint32_t));\n",
        "set_scanout signature",
    )

    # Split front-buffer lock time into surface-hold vs GPU surface_lock wait, and
    # release the held surface by id (writer thread may outlive the scanner read).
    replace_once(
        iokit,
        "thread_local uint32_t t_front_read = 0;\n"
        "\n"
        "// The link's read of the front buffer. It holds the surface, not the front buffer's lock:\n"
        "// making the pixels current may wait for the GPU, whose work on the surface may wait for a\n"
        "// swap to be shown, and showing one takes the lock. (So a swap may come meanwhile, and what\n"
        "// is read is then a later picture of that surface: one that was or will be on the screen.)\n"
        "bool front_lock(hostlink::Picture* out) {\n"
        "  uint32_t id;\n"
        "  {\n"
        "    std::lock_guard<std::mutex> hold(g_front.lock);\n"
        "    id = g_front.id;\n"
        "    iosurface::Props lay;\n"
        "    void* base = nullptr;\n"
        "    if (!id) {\n"
        "      if (g_front.retired) g_front.missed_scan = true;\n"
        "      return false;\n"
        "    }\n"
        "    if (!iosurface::hold(id, &lay, &base)) return false;\n"
        "    *out = g_front.picture;\n"
        "  }\n"
        "  t_front_read = id;\n"
        "  // (Where the GPU works on the surface in place, its pixels are made current first.)\n"
        "  iosurface::cpu_reads(id);\n"
        "  return true;\n"
        "}\n"
        "void front_unlock() {\n"
        "  if (t_front_read) iosurface::unhold(t_front_read);\n"
        "  t_front_read = 0;\n"
        "}\n",
        "extern \"C\" uint64_t g_hio_front_hold_us = 0;\n"
        "extern \"C\" uint64_t g_hio_front_cpu_us = 0;\n"
        "\n"
        "// The link's read of the front buffer. It holds the surface, not the front buffer's lock:\n"
        "// making the pixels current may wait for the GPU, whose work on the surface may wait for a\n"
        "// swap to be shown, and showing one takes the lock. (So a swap may come meanwhile, and what\n"
        "// is read is then a later picture of that surface: one that was or will be on the screen.)\n"
        "bool front_lock(hostlink::Picture* out) {\n"
        "  auto us_between = [](const timespec& a, const timespec& b) -> uint64_t {\n"
        "    const int64_t d = static_cast<int64_t>(b.tv_sec - a.tv_sec) * 1000000LL +\n"
        "                      static_cast<int64_t>(b.tv_nsec - a.tv_nsec) / 1000LL;\n"
        "    return d > 0 ? static_cast<uint64_t>(d) : 0;\n"
        "  };\n"
        "  timespec t0, t1, t2;\n"
        "  clock_gettime(CLOCK_MONOTONIC, &t0);\n"
        "  uint32_t id;\n"
        "  {\n"
        "    std::lock_guard<std::mutex> hold(g_front.lock);\n"
        "    id = g_front.id;\n"
        "    iosurface::Props lay;\n"
        "    void* base = nullptr;\n"
        "    if (!id) {\n"
        "      if (g_front.retired) g_front.missed_scan = true;\n"
        "      return false;\n"
        "    }\n"
        "    if (!iosurface::hold(id, &lay, &base)) return false;\n"
        "    *out = g_front.picture;\n"
        "    out->surface_id = id;\n"
        "  }\n"
        "  clock_gettime(CLOCK_MONOTONIC, &t1);\n"
        "  // (Where the GPU works on the surface in place, its pixels are made current first.)\n"
        "  iosurface::cpu_reads(id);\n"
        "  clock_gettime(CLOCK_MONOTONIC, &t2);\n"
        "  g_hio_front_hold_us += us_between(t0, t1);\n"
        "  g_hio_front_cpu_us += us_between(t1, t2);\n"
        "  return true;\n"
        "}\n"
        "void front_unlock(uint32_t id) {\n"
        "  if (id) iosurface::unhold(id);\n"
        "}\n",
        "front_lock timing",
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
        "namespace idroid::hostlink {\n",
        "extern \"C\" {\n"
        "extern uint64_t g_hio_front_hold_us;\n"
        "extern uint64_t g_hio_front_cpu_us;\n"
        "}\n"
        "namespace idroid::hostlink {\n",
        "front timing decl",
    )
    replace_once(
        source,
        "#include <cstring>\n"
        "#include <mutex>\n",
        "#include <condition_variable>\n"
        "#include <cstring>\n"
        "#include <mutex>\n",
        "condition_variable include",
    )
    replace_once(
        source,
        "std::atomic<void (*)()> g_scanout_unlock{nullptr};\n",
        "std::atomic<void (*)(uint32_t)> g_scanout_unlock{nullptr};\n",
        "scanout unlock type",
    )
    replace_once(
        source,
        "  unlock();\n"
        "  *width = p.width;\n"
        "  *height = p.height;\n",
        "  unlock(p.surface_id);\n"
        "  *width = p.width;\n"
        "  *height = p.height;\n",
        "scan unlock id",
    )
    replace_once(
        source,
        "void set_scanout(bool (*lock)(Picture*), void (*unlock)()) {\n",
        "void set_scanout(bool (*lock)(Picture*), void (*unlock)(uint32_t)) {\n",
        "set_scanout definition",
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

    # Raw BGRA scan: when the guest stride matches the relay pitch, leave the front
    # surface held and hand the writer a direct pointer (no user-space frame copy);
    # otherwise keep the fused NEON copy+hash fallback into the slot buffer.
    scan_raw = r'''
// Raw BGRA8 rows for the panel relay. If the guest row stride matches the relay's
// requested stride, returns a direct pointer to the held front surface (caller or
// writer must unlock *held_id); otherwise copies into `out` padded to want_stride.
uint64_t scan_raw(std::vector<uint8_t>* out, uint32_t want_stride,
                  uint32_t* width, uint32_t* height,
                  const uint8_t** direct, size_t* direct_bytes, uint32_t* held_id,
                  uint32_t* used_stride, uint32_t* lock_us, uint32_t* copy_us,
                  uint32_t* hold_us, uint32_t* gpu_us) {
  auto lock = g_scanout_lock.load();
  auto unlock = g_scanout_unlock.load();
  Picture p;
  const uint64_t lock_t0 = now_us();
  const uint64_t hold0 = g_hio_front_hold_us;
  const uint64_t gpu0 = g_hio_front_cpu_us;
  if (!lock || !unlock || !lock(&p)) return 0;
  const uint64_t lock_t1 = now_us();
  if (p.rgba16f) {
    unlock(p.surface_id);
    return 0;
  }
  const size_t row = static_cast<size_t>(p.width) * 4;
  size_t stride = row;
  if (want_stride >= row && want_stride <= row + 4096 && want_stride <= (1u << 20)) stride = want_stride;
  const bool can_direct = stride == p.bytes_per_row && p.bytes_per_row >= row &&
                          p.bytes_per_row <= (1u << 20);
  size_t copy = row;
  uint8_t* d = nullptr;
  if (!can_direct) {
    if (stride > row && p.bytes_per_row >= stride) copy = stride;
    out->resize(stride * p.height);
    d = out->data();
  }
  const uint8_t* s = p.pixels;
  constexpr uint64_t kPrime = 0x100000001b3ull;
  uint64_t h = 0xcbf29ce484222325ull ^ ((static_cast<uint64_t>(p.width) << 32) | p.height) ^
               (static_cast<uint64_t>(stride) << 17);
  for (uint32_t y = 0; y < p.height; ++y, s += p.bytes_per_row, d += can_direct ? 0 : stride) {
    const size_t limit = can_direct ? row : copy;
    size_t x = 0;
    uint64_t rh = 0;
#ifdef __aarch64__
    uint64x2_t acc = vdupq_n_u64(0);
    for (; x + 64 <= limit; x += 64) {
      uint8x16_t v0 = vld1q_u8(s + x);
      uint8x16_t v1 = vld1q_u8(s + x + 16);
      uint8x16_t v2 = vld1q_u8(s + x + 32);
      uint8x16_t v3 = vld1q_u8(s + x + 48);
      if (!can_direct) {
        vst1q_u8(d + x, v0);
        vst1q_u8(d + x + 16, v1);
        vst1q_u8(d + x + 32, v2);
        vst1q_u8(d + x + 48, v3);
      }
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v0));
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v1));
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v2));
      acc = veorq_u64(acc, vreinterpretq_u64_u8(v3));
    }
    rh = vgetq_lane_u64(acc, 0) ^ vgetq_lane_u64(acc, 1);
#endif
    if (x < limit) {
      if (!can_direct) memcpy(d + x, s + x, limit - x);
      for (; x + 8 <= limit; x += 8) {
        uint64_t v = 0;
        memcpy(&v, s + x, sizeof v);
        rh = (rh ^ v) * kPrime;
      }
      for (; x < limit; ++x) rh = (rh ^ s[x]) * kPrime;
    }
    h = (h ^ rh ^ (static_cast<uint64_t>(y + 1) * 0x9e3779b97f4a7c15ull)) * kPrime;
  }
  const uint64_t copy_t1 = now_us();
  const uint32_t src_stride = static_cast<uint32_t>(p.bytes_per_row);
  const uint32_t pw = p.width, ph = p.height;
  *lock_us = static_cast<uint32_t>(lock_t1 - lock_t0);
  *copy_us = static_cast<uint32_t>(copy_t1 - lock_t1);
  *hold_us = static_cast<uint32_t>(g_hio_front_hold_us - hold0);
  *gpu_us = static_cast<uint32_t>(g_hio_front_cpu_us - gpu0);
  if (can_direct) {
    *direct = p.pixels;
    *direct_bytes = stride * p.height;
    *held_id = p.surface_id;
  } else {
    unlock(p.surface_id);
    *direct = nullptr;
    *direct_bytes = 0;
    *held_id = 0;
  }
  *used_stride = static_cast<uint32_t>(stride != row ? stride : 0);
  static std::atomic<bool> logged{false};
  if (!logged.exchange(true)) {
    logf("panel link: raw frame %ux%u row=%zu src_stride=%u out_stride=%zu copy=%zu direct=%d", pw, ph, row,
         src_stride, stride, can_direct ? row : copy, can_direct ? 1 : 0);
  }
  *width = pw;
  *height = ph;
  return h ? h : 1;
}

'''
    replace_once(
        source,
        "// Warm backboardd's swapped-out pages when the panel reconnects after being away in the\n",
        scan_raw + "// Warm backboardd's swapped-out pages when the panel reconnects after being away in the\n",
        "scan_raw insertion",
    )

    frame_writer = r'''
// A panel client's frame writer: scanning and socket transmission overlap, so the
// GPU surface wait/copy for the next frame need not wait for the previous ~12 MB send.
// A slot can either own a copied buffer or point at a held front surface sent directly.
struct PanelFrameWriter {
  struct Slot {
    std::vector<uint8_t> data;
    uint32_t header[4] = {};
    bool busy = false;  // scanner filling or writer sending (under queue_mu)
    const uint8_t* direct = nullptr;
    size_t direct_bytes = 0;
    uint32_t hold_id = 0;
  };
  int fd = -1;
  Slot slots[2];
  int ready[2] = {};
  int ready_head = 0, ready_count = 0;
  std::mutex queue_mu;
  std::condition_variable queue_cv;
  std::mutex send_mu;  // serializes whole packets with control messages
  bool stop = false;
  bool failed = false;
  uint64_t stat_frames = 0, stat_send_us = 0, stat_start_us = 0;

  int acquire(int* fail) {
    std::unique_lock<std::mutex> hold(queue_mu);
    queue_cv.wait(hold, [this] { return failed || !slots[0].busy || !slots[1].busy; });
    if (failed) {
      *fail = 1;
      return -1;
    }
    int slot = !slots[0].busy ? 0 : 1;
    slots[slot].busy = true;
    slots[slot].direct = nullptr;
    slots[slot].direct_bytes = 0;
    slots[slot].hold_id = 0;
    *fail = 0;
    return slot;
  }
  void release(int slot) {
    {
      std::lock_guard<std::mutex> hold(queue_mu);
      slots[slot].busy = false;
    }
    queue_cv.notify_all();
  }
  void enqueue(int slot, const uint32_t header[4], const uint8_t* direct, size_t direct_bytes,
               uint32_t hold_id) {
    {
      std::lock_guard<std::mutex> hold(queue_mu);
      memcpy(slots[slot].header, header, sizeof slots[slot].header);
      slots[slot].direct = direct;
      slots[slot].direct_bytes = direct_bytes;
      slots[slot].hold_id = hold_id;
      ready[(ready_head + ready_count) % 2] = slot;
      ++ready_count;
    }
    queue_cv.notify_all();
  }
  void finish() {
    {
      std::lock_guard<std::mutex> hold(queue_mu);
      stop = true;
    }
    queue_cv.notify_all();
  }
  void release_pending_holds() {
    uint32_t ids[2] = {};
    int n = 0;
    {
      std::lock_guard<std::mutex> hold(queue_mu);
      for (int i = 0; i < 2; ++i) {
        if (slots[i].hold_id) ids[n++] = slots[i].hold_id;
        slots[i].hold_id = 0;
        slots[i].direct = nullptr;
        slots[i].direct_bytes = 0;
      }
    }
    auto unlock = g_scanout_unlock.load(std::memory_order_acquire);
    if (unlock) {
      for (int i = 0; i < n; ++i) unlock(ids[i]);
    }
  }
};

void* panel_frame_writer_main(void* arg) {
  pthread_setname_np(pthread_self(), "panel-frames");
  PanelFrameWriter* w = static_cast<PanelFrameWriter*>(arg);
  for (;;) {
    int slot = -1;
    uint32_t header[4] = {};
    const uint8_t* direct = nullptr;
    size_t direct_bytes = 0;
    uint32_t hold_id = 0;
    {
      std::unique_lock<std::mutex> hold(w->queue_mu);
      w->queue_cv.wait(hold, [w] { return w->stop || w->failed || w->ready_count > 0; });
      if (w->failed || w->ready_count == 0) {
        if (w->failed || w->stop) break;
        continue;
      }
      slot = w->ready[w->ready_head];
      w->ready_head = (w->ready_head + 1) % 2;
      --w->ready_count;
      memcpy(header, w->slots[slot].header, sizeof header);
      direct = w->slots[slot].direct;
      direct_bytes = w->slots[slot].direct_bytes;
      hold_id = w->slots[slot].hold_id;
    }
    const uint64_t t0 = now_us();
    bool ok;
    {
      std::lock_guard<std::mutex> send(w->send_mu);
      ok = write_all(w->fd, header, sizeof header);
      if (ok) {
        if (direct) {
          ok = write_all(w->fd, direct, direct_bytes);
        } else {
          ok = write_all(w->fd, w->slots[slot].data.data(), w->slots[slot].data.size());
        }
      }
    }
    if (hold_id) {
      auto unlock = g_scanout_unlock.load(std::memory_order_acquire);
      if (unlock) unlock(hold_id);
    }
    const uint64_t t1 = now_us();
    {
      std::lock_guard<std::mutex> hold(w->queue_mu);
      if (!ok) w->failed = true;
      w->slots[slot].busy = false;
      w->slots[slot].direct = nullptr;
      w->slots[slot].direct_bytes = 0;
      w->slots[slot].hold_id = 0;
    }
    w->queue_cv.notify_all();
    if (!ok) break;
    if (w->stat_start_us == 0) w->stat_start_us = t1;
    w->stat_send_us += t1 - t0;
    if (++w->stat_frames >= 120) {
      const uint64_t elapsed = t1 > w->stat_start_us ? t1 - w->stat_start_us : 1;
      logf("panel link writer: %llu frames %.1f fps send=%.2fms",
           (unsigned long long)w->stat_frames,
           1000000.0 * (double)w->stat_frames / (double)elapsed,
           (double)w->stat_send_us / (1000.0 * (double)w->stat_frames));
      w->stat_frames = w->stat_send_us = w->stat_start_us = 0;
    }
  }
  return nullptr;
}

'''
    replace_once(
        source,
        "// One client, on a thread of its own: it gets the picture as it is now, then every change of\n"
        "// it. Each client's input goes to the one sink.\n"
        "void* serve_client(void* arg) {\n",
        frame_writer +
        "// One client, on a thread of its own: it gets the picture as it is now, then every change of\n"
        "// it. Each client's input goes to the one sink.\n"
        "void* serve_client(void* arg) {\n",
        "frame writer struct",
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
        "  pthread_t reader;\n"
        "  const int err = create_host_thread(&reader, nullptr, touch_main, &client);\n",
        "  PanelFrameWriter frames;\n"
        "  frames.fd = fd;\n"
        "  pthread_t writer;\n"
        "  int werr = create_host_thread(&writer, nullptr, panel_frame_writer_main, &frames);\n"
        "  if (werr != 0) {\n"
        "    logf(\"ikernel: panel link: cannot start frame writer: errno %d\", werr);\n"
        "    close(fd);\n"
        "    return nullptr;\n"
        "  }\n"
        "  pthread_t reader;\n"
        "  const int err = create_host_thread(&reader, nullptr, touch_main, &client);\n",
        "writer thread start",
    )
    replace_once(
        source,
        "    logf(\"ikernel: panel link: cannot start input reader: errno %d\", err);\n"
        "    close(fd);\n"
        "    return nullptr;\n"
        "  }\n"
        "  std::vector<uint8_t> out;\n"
        "  uint64_t sent_hash = 0;\n"
        "  ScanPacer pacer;\n",
        "    logf(\"ikernel: panel link: cannot start input reader: errno %d\", err);\n"
        "    frames.finish();\n"
        "    pthread_join(writer, nullptr);\n"
        "    close(fd);\n"
        "    return nullptr;\n"
        "  }\n"
        "  uint64_t sent_hash = 0;\n"
        "  uint64_t stat_frames = 0, stat_scan_us = 0, stat_start_us = 0;\n"
        "  uint64_t stat_lock_us = 0, stat_copy_us = 0, stat_hold_us = 0, stat_gpu_us = 0;\n"
        "  ScanPacer pacer;\n",
        "writer cleanup + scanner stats",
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
        "    if (hdr[0] && hdr[0] != kCursorImageMagic) {\n"
        "      if (!write_all(fd, hdr, sizeof hdr)) break;\n"
        "      if (hdr[0] == kColorMatrixMagic && !write_all(fd, color, sizeof color)) break;\n"
        "      continue;\n"
        "    }\n"
        "    if (cursor_img) {\n"
        "      if (!write_all(fd, hdr, sizeof hdr) ||\n"
        "          (!cursor_copy.empty() && !write_all(fd, cursor_copy.data(), cursor_copy.size())))\n"
        "        break;\n"
        "      continue;\n"
        "    }\n",
        "    if (hdr[0] && hdr[0] != kCursorImageMagic) {\n"
        "      std::lock_guard<std::mutex> send(frames.send_mu);\n"
        "      if (!write_all(fd, hdr, sizeof hdr)) break;\n"
        "      if (hdr[0] == kColorMatrixMagic && !write_all(fd, color, sizeof color)) break;\n"
        "      continue;\n"
        "    }\n"
        "    if (cursor_img) {\n"
        "      std::lock_guard<std::mutex> send(frames.send_mu);\n"
        "      if (!write_all(fd, hdr, sizeof hdr) ||\n"
        "          (!cursor_copy.empty() && !write_all(fd, cursor_copy.data(), cursor_copy.size())))\n"
        "        break;\n"
        "      continue;\n"
        "    }\n",
        "control send serialization",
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
        "    int slot_fail = 0;\n"
        "    int slot = frames.acquire(&slot_fail);\n"
        "    if (slot_fail) break;\n"
        "    pacer.note_scan(now_us(), scan_cap_fps);\n"
        "    uint32_t w = 0, h = 0, out_stride = 0, lock_us = 0, copy_us = 0, hold_us = 0, gpu_us = 0;\n"
        "    const uint8_t* direct = nullptr;\n"
        "    size_t direct_bytes = 0;\n"
        "    uint32_t held_id = 0;\n"
        "    const uint64_t scan_t0 = now_us();\n"
        "    uint64_t hash = 0;\n"
        "    if (raw_bgra) {\n"
        "      hash = scan_raw(&frames.slots[slot].data, raw_stride, &w, &h, &direct, &direct_bytes, &held_id,\n"
        "                      &out_stride, &lock_us, &copy_us, &hold_us, &gpu_us);\n"
        "    } else {\n"
        "      hash = scan(&frames.slots[slot].data, &w, &h);\n"
        "    }\n"
        "    const uint64_t scan_t1 = now_us();\n"
        "    if (!hash || hash == sent_hash) {\n"
        "      if (held_id) {\n"
        "        auto unlock = g_scanout_unlock.load(std::memory_order_acquire);\n"
        "        if (unlock) unlock(held_id);\n"
        "      }\n"
        "      frames.release(slot);\n"
        "      continue;  // nothing to show, or the same picture again\n"
        "    }\n"
        "    sent_hash = hash;\n"
        "    hdr[0] = (raw_bgra && out_stride) ? kRawFrameMagic : kFrameMagic;\n"
        "    hdr[1] = w;\n"
        "    hdr[2] = h;\n"
        "    hdr[3] = seen;\n"
        "    frames.enqueue(slot, hdr, direct, direct_bytes, held_id);\n"
        "    if (stat_start_us == 0) stat_start_us = scan_t1;\n"
        "    stat_scan_us += scan_t1 - scan_t0;\n"
        "    stat_lock_us += lock_us;\n"
        "    stat_copy_us += copy_us;\n"
        "    stat_hold_us += hold_us;\n"
        "    stat_gpu_us += gpu_us;\n"
        "    if (++stat_frames >= 120) {\n"
        "      const uint64_t elapsed = scan_t1 > stat_start_us ? scan_t1 - stat_start_us : 1;\n"
        "      logf(\"panel link: %llu frames %.1f fps scan=%.2fms lock=%.2fms hold=%.2fms gpu=%.2fms copy=%.2fms\",\n"
        "           (unsigned long long)stat_frames, 1000000.0 * (double)stat_frames / (double)elapsed,\n"
        "           (double)stat_scan_us / (1000.0 * (double)stat_frames),\n"
        "           (double)stat_lock_us / (1000.0 * (double)stat_frames),\n"
        "           (double)stat_hold_us / (1000.0 * (double)stat_frames),\n"
        "           (double)stat_gpu_us / (1000.0 * (double)stat_frames),\n"
        "           (double)stat_copy_us / (1000.0 * (double)stat_frames));\n"
        "      stat_frames = stat_scan_us = stat_lock_us = stat_copy_us = stat_hold_us = stat_gpu_us = 0;\n"
        "      stat_start_us = 0;\n"
        "    }\n",
        "async frame send path + lock stats",
    )
    replace_once(
        source,
        "  shutdown(fd, SHUT_RDWR);\n"
        "  pthread_join(reader, nullptr);\n",
        "  frames.finish();\n"
        "  shutdown(fd, SHUT_RDWR);\n"
        "  pthread_join(writer, nullptr);\n"
        "  frames.release_pending_holds();\n"
        "  pthread_join(reader, nullptr);\n",
        "writer join",
    )
    print("patched iDroid beta: kMaxFps=120, direct held-surface raw send + copy fallback")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
