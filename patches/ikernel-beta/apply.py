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

    # New client -> host opt-in packet: IDFB payloads are raw BGRA8 rows (no swizzle).
    replace_once(
        source,
        "constexpr uint32_t kNoPicturesMagic = 0x504e4449;  // 'IDNP'\n",
        "constexpr uint32_t kNoPicturesMagic = 0x504e4449;  // 'IDNP'\n"
        "constexpr uint32_t kRawBgraMagic = 0x46504449;  // 'IDPF': raw BGRA8 IDFB frames\n",
        "raw magic",
    )
    replace_once(
        source,
        "  bool host_shown = true;  // it takes the pictures the GPU's host shows itself too (under g_lock)\n",
        "  bool host_shown = true;  // it takes the pictures the GPU's host shows itself too (under g_lock)\n"
        "  bool raw_bgra = false;  // opted into raw BGRA8 IDFB rows via 'IDPF' (under g_lock)\n",
        "PanelClient raw flag",
    )
    replace_once(
        source,
        "    } else if (magic == kCursorOptInMagic) {\n",
        "    } else if (magic == kRawBgraMagic) {\n"
        "      pthread_mutex_lock(&g_lock);\n"
        "      client->raw_bgra = w[0] != 0;\n"
        "      pthread_cond_broadcast(&g_cond);\n"
        "      pthread_mutex_unlock(&g_lock);\n"
        "      fprintf(stderr, \"panel link: raw BGRA8 frames %s\\n\", w[0] ? \"enabled\" : \"disabled\");\n"
        "      continue;\n"
        "    } else if (magic == kCursorOptInMagic) {\n",
        "IDPF handler",
    )

    # Raw BGRA scan: row copy without swizzle plus cheap sampled hash.
    scan_raw = r'''
// Raw BGRA8 copy for a panel relay that consumes BGRA directly as XRGB8888.
uint64_t scan_raw(std::vector<uint8_t>* out, uint32_t* width, uint32_t* height) {
  auto lock = g_scanout_lock.load();
  auto unlock = g_scanout_unlock.load();
  Picture p;
  if (!lock || !unlock || !lock(&p)) return 0;
  if (p.rgba16f) {
    unlock();
    return 0;
  }
  const size_t row = static_cast<size_t>(p.width) * 4;
  const size_t bytes = row * p.height;
  out->resize(bytes);
  uint8_t* d = out->data();
  const uint8_t* s = p.pixels;
  constexpr uint64_t kPrime = 0x100000001b3ull;
  uint64_t h = 0xcbf29ce484222325ull;
  for (uint32_t y = 0; y < p.height; ++y, s += p.bytes_per_row, d += row) {
    memcpy(d, s, row);
    for (size_t x = 0; x + 8 <= row; x += 32) {
      uint64_t v = 0;
      memcpy(&v, d + x, sizeof v);
      h = (h ^ v) * kPrime;
    }
  }
  unlock();
  *width = p.width;
  *height = p.height;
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
        "    bool color_changed = false;\n"
        "    float color[9];\n",
        "    bool color_changed = false;\n"
        "    bool raw_bgra = false;\n"
        "    float color[9];\n",
        "raw_bgra local",
    )
    replace_once(
        source,
        "      gone = client.gone;\n"
        "      power_changed = !gone && (sent_power != g_power || sent_brightness != g_brightness);\n",
        "      gone = client.gone;\n"
        "      raw_bgra = client.raw_bgra;\n"
        "      power_changed = !gone && (sent_power != g_power || sent_brightness != g_brightness);\n",
        "raw_bgra read",
    )
    replace_once(
        source,
        "    uint64_t hash = scan(&out, &w, &h);\n",
        "    uint64_t hash = raw_bgra ? scan_raw(&out, &w, &h) : scan(&out, &w, &h);\n",
        "scan dispatch",
    )
    print("patched iDroid beta: kMaxFps=120, IDPF raw BGRA8 fast path, panel-link socket tuning")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
