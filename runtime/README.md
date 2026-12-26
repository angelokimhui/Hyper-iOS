# iKernel runtime integration

Hyper iOS targets **iDroid's iKernel only** (OneOS-style handoff, iDroid userspace engine). This folder documents the stage contract that [`scripts/install-runtime.sh`](../scripts/install-runtime.sh) and [`scripts/hyperios-launch`](../scripts/hyperios-launch) implement.

## Runtime package format

Built on demand by [`.github/workflows/ikernel.yml`](../.github/workflows/ikernel.yml) (manual dispatch) from the Hyper iOS iDroid fork [angelokimhui/iDroid](https://github.com/angelokimhui/iDroid), default ref `main`, tracking upstream [tiann/iDroid](https://github.com/tiann/iDroid):

```
hyper-ios-ikernel-<ref>.tar.gz
├── runtime.manifest      # runtime_format=1, name=ikernel, version, arch=arm64, sha256, license, source_*
├── SOURCE.txt            # upstream repo, ref, exact commit, build + GPL notice
├── LICENSE.ikernel       # upstream iDroid GPL-3.0-or-later license text
└── bin/
    ├── ikernel           # stripped arm64 Android binary built with NDK 29 (android-33)
    └── fwprep            # iDroid firmware preparation tool (arm64 Android, Go + cgo)
```

Optional entries accepted by the installer: `bin/ikernel-gpuhost`, `lib/**`, `share/**`, `LICENSE*`, `SOURCE*`. `runtime.manifest` also pins `fwprep_sha256`; the installer verifies and chmods `bin/fwprep` when present.

The Hyper iOS iDroid fork's `main` carries the iKernel panel-link changes directly in `kernel/` (no build-time source patching in the workflow): `kernel/hostlink.h` raises `kMaxFps` from 60 to 120, and an opt-in `IDPF` panel-link handshake carries the relay's dumb-buffer pitch so raw BGRA8 rows are padded to that stride (`IDFR` frames) and flat-received straight into the relay mmap. When the guest stride matches the relay pitch, the held front surface is sent directly by the double-buffered writer thread (no user-space scan copy); otherwise the fast scan fuses NEON copy with a cheap per-row hash. Panel-link sockets use larger buffers with `TCP_NODELAY`. The legacy hosted app path remains swizzled RGBA. Upstream iDroid changes are merged into the fork's `main` separately.

## Initialize the iOS installation root

`hyperios-ctl.sh init-image [--reset]` (script `scripts/init-image.sh`) verifies the IPSW cached in the shared Download folder (exact size 11,435,790,353 bytes + SHA-256), runs `runtime/bin/fwprep install -firmware <tmp> -root image/.root.new -ikernel runtime/bin/ikernel -device iPhone14,7 -local-ipsw < IPSW`, checks `.system-volume`, swaps the staged root into `image/root`, and writes `image/manifest.json` with IPSW + runtime provenance. The app's **Initialize iOS** / **Reset** buttons run the same command and stream fwprep progress into the Logs tab.

`install-runtime.sh` refuses absolute paths, `..`, symlinks/special files and unexpected entries **before** extraction. It verifies `runtime.manifest` (`runtime_format=1`, `name=ikernel`, `arch=arm64`, 64-hex `sha256`) against the actual `bin/ikernel` hash, then moves the runtime into the stage and installs `bin/hyperios-launch` plus a default `config/ikernel.conf`. Everything is written inside `/data/local/tmp/hyperios` only.

Install it:

- **App (preferred):** iOS tab → **Get latest iKernel**. The app asks GitHub for the newest `runtime-ikernel-*` prerelease of `angelokimhui/Hyper-iOS`, downloads the `hyper-ios-ikernel-*.tar.gz` asset, validates it via `hyperios-ctl.sh install-runtime`, and re-runs `check`. **Initialize stage** creates the stage directories if needed. Local **Import runtime file (.tar.gz)** remains as a fallback.
- **Termux:** `su -c 'sh scripts/hyperios-ctl.sh install-runtime /path/to/hyper-ios-ikernel-main.tar.gz'`.

Runtime settings (`config/ikernel.conf`) can be edited in the app's **Settings** tab (stage-only `hyperios-ctl.sh config-get` / `config-set`) or directly in `/data/local/tmp/hyperios/config/ikernel.conf`.

## Staged layout

```
/data/local/tmp/hyperios/
├── bin/hyperios-launch        # installed from scripts/hyperios-launch
├── runtime/
│   ├── bin/ikernel            # iDroid iKernel
│   ├── bin/ikernel-gpuhost    # optional GPU host helper
│   ├── runtime.manifest
│   ├── LICENSE.ikernel
│   └── SOURCE.txt
├── config/ikernel.conf        # strict KEY=VALUE config, generated once
├── image/
│   ├── manifest.json          # user-prepared image set manifest
│   └── root/                  # prepared iOS root (iDroid layout); NOT in git
├── logs/session.pid           # iKernel child PID while a session runs
├── logs/ikernel.log           # launcher + iKernel stdout/stderr
└── reports/
```

`hyperios-ctl.sh check` requires `bin/hyperios-launch`, `runtime/bin/ikernel`, `runtime/runtime.manifest`, `image/manifest.json` and `image/root`. `switch` additionally requires `HYPERIOS_ENABLE_SWITCH=1` and `exec`s `bin/hyperios-launch --stage "$STAGE"`.

## Launcher mappings (iDroid beta CLI)

`hyperios-launch` reads `config/ikernel.conf` and builds:

```
runtime/bin/ikernel --root $STAGE/image/root \
  --phone-display 1170x2604@3 --panel 1200x2670@520 --refresh 120 \
  --dynamic-island activities --touch-rotate 0 --home-cores \
  [--log <mask>] [--panel-port N] [--panel-socket PATH] [--audio-socket PATH] \
  [--gpu SOCKET] [--bluetooth-socket PATH] [--wifi-socket PATH] \
  [--battery-socket PATH] [--torch-socket PATH] \
  /sbin/launchd
```

The child iKernel PID is written to `logs/session.pid` and cleaned up on exit. `hyperios-ctl.sh return` sends only `SIGTERM` to a live PID whose cmdline contains `ikernel`/`hyperios`.

Useful commands:

```sh
su -c 'sh /data/local/tmp/hyperios/bin/hyperios-launch --stage /data/local/tmp/hyperios --print'
su -c 'HYPERIOS_ENABLE_SWITCH=1 sh scripts/hyperios-ctl.sh switch'
su -c 'sh scripts/hyperios-ctl.sh return'
```

## Still missing for a first visible boot

1. **Hostlink relays and session foreground service.** iDroid's `ikernel` renders through hostlink panel sockets, not directly to DRM/KMS; audio, battery, Wi-Fi and Bluetooth use their own hostlink sockets. On the Xiaomi 15 the app needs relays for panel/touch (eventually DRM/KMS + evdev or a Surface/layer) and the other services, plus an Android foreground service so the app process is not frozen while iKernel runs. The app can already launch iKernel from the ready dialog (`switch --confirmed`) and Return while the session runs, but keep the app open until the foreground service exists.
2. **First hardware validation.** No iKernel session has been run on the Xiaomi 15 yet; the workflow builds the upstream binaries, image initialization is covered by offline fake-fwprep tests, and the real fwprep run still needs to be validated.

## Legal

iDroid/iKernel is **GPL-3.0-or-later**. Runtime packages built by the workflow carry `LICENSE.ikernel` and `SOURCE.txt` with the exact fork commit; the corresponding source is at `https://github.com/angelokimhui/iDroid` (fork of `https://github.com/tiann/iDroid`). Hyper iOS's own scripts/app remain MIT.
