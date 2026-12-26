# Hyper iOS

A clean **OneOS-style iOS handoff for the Xiaomi 15 (`dada`)** powered by **iDroid's iKernel** — built around **temporary root and a locked bootloader**, with **no Samsung OneOS app, no Android GSI boot stack, no XNU/Gunyah engine path and no partition writes**.

[![ci](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/ci.yml)
[![release](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/release.yml/badge.svg)](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/release.yml)
[![license](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![target](https://img.shields.io/badge/target-Xiaomi%2015%20%C2%B7%20dada%20%C2%B7%20SM8750-FF7A3D)

> **Status: iKernel boots to the iOS Home Screen on the Xiaomi 15 in takeover mode (validated on-device).**
> On the test Xiaomi 15, the pinned IPSW was downloaded to **Download**, SHA-256 verified, the iDroid **iKernel + fwprep + hyperios-panel + hyperios-hostlinks + GPU host + guest helpers** runtime prerelease was staged, `fwprep` built `image/root` (~21 GB), and takeover stops/reuses HyperOS services for the session: atomic KMS scanout shows the iOS Home Screen at aspect-matched 1170×2604, touch and keys work, and the relay restores the live panel calibration/demura HFC data, gamma-matched backlight, clean return and full guest-process cleanup. The runtime package now stages the iDroid GPU host under `$STAGE/gpu` (Reims/Metal2Vulkan → system Vulkan or bundled Turnip, with the guest Metal bundle), and on-device takeover has rendered the Home Screen with GPU compositing through it; the root runtime also ships host bridges for sound, Wi-Fi/network, mobile-data status and camera, while Bluetooth/mic/haptics and full app porting remain. See [What works today](#what-works-today).

---

## Why this repo exists

[OneiOS](https://github.com/akshaynexus/OneiOS) showed a brilliant base idea: keep the Android kernel running, keep the iOS image in a directory, and hand the guest the host's hardware through bridges — with a way back to Android. But its phone tree, app and default profile grew around **Samsung Galaxy / OneOS / Project Treble GSI** paths.

Hyper iOS strips that down to **one phone**:

- **Target:** Xiaomi 15 (`24129PN74G`, `dada`, Snapdragon 8 Elite `SM8750`, platform `sun`), HyperOS 4 / Android 17, GKI 6.6.118.
- **Hardware limit:** **locked bootloader** (`verifiedbootstate=green`, `flash.locked=1`, slot `_b`) with **temporary KernelSU root**.
- **Write limit:** **never** flash, remount, format or write `/system`, `/vendor`, `/odm`, `/product`, boot images or any block device. Everything lives in `/data/local/tmp/hyperios` (or the app's private storage).
- **Boot model:** a **OneOS-style companion/stage flow** with **iDroid's iKernel** as the only runtime engine — native arm64 iOS processes as Linux processes with an `ikernel` syscall shim, beside HyperOS. No GSI, no dual-boot slot swapping, no custom kernel, no kernel modules, **no XNU/Gunyah/KVM engine**.
- **OneOS + iKernel:** the OneOS-style app/stage is the handoff shell; iDroid's iKernel is the runtime inside it. There is no alternative XNU or hypervisor mode to configure.
- **Hardware goal:** once staged, hand **display, touch, GPU, Wi-Fi, mobile data, Bluetooth, audio, camera, sensors, haptics and power** to the guest through OneiOS-compatible bridges.
- **Runtime source:** **iDroid** (`tiann/iDroid`) is the upstream reference for iKernel (GPL-3.0); Hyper iOS takes OneiOS's stage/switch integration pattern and OneOS's app feel, and does **not** import iDroid's app, other systems or any iDroid code yet. No code is copied until a reviewed iKernel package is staged.
- **IPSW cache:** downloading the Apple IPSW must save it in the phone's **normal shared Download folder** (`/storage/emulated/0/Download/`), not in app-private storage. Image preparation and reset must reuse that cached IPSW after verifying its size/SHA-256, so resets do not download it again. See [docs/image-preparation.md](docs/image-preparation.md).

Read [docs/architecture.md](docs/architecture.md), [docs/hardware-handoff.md](docs/hardware-handoff.md) and [docs/safety.md](docs/safety.md) for the technical contract.

---

## What works today

| Works now | Proof |
| --- | --- |
| Read-only device probe | [`scripts/probe-device.sh`](scripts/probe-device.sh); live output saved in [`device/xiaomi-15-dada/probe.txt`](device/xiaomi-15-dada/probe.txt) |
| Hand-written device baseline | [`profiles/host-xiaomi-15-dada.toml`](profiles/host-xiaomi-15-dada.toml), [`device/xiaomi-15-dada/facts.json`](device/xiaomi-15-dada/facts.json) |
| Stage-only preflight gate | [`scripts/hyperios-ctl.sh`](scripts/hyperios-ctl.sh) `check` requires root, Xiaomi 15 identity, `bin/hyperios-launch`, `runtime/bin/ikernel`, `runtime/runtime.manifest`, `image/manifest.json` and `image/root`; `switch` refuses until all pass |
| iKernel runtime import | [`scripts/install-runtime.sh`](scripts/install-runtime.sh) validates an iDroid iKernel `.tar.gz` (manifest + sha256 + safe archive entries) and installs it into the stage |
| iKernel launcher | [`scripts/hyperios-launch`](scripts/hyperios-launch) reads `config/ikernel.conf`, writes `logs/session.pid`, runs `runtime/bin/ikernel --root image/root … /sbin/launchd` and logs to `logs/ikernel.log` |
| Runtime package workflow | [`.github/workflows/ikernel.yml`](.github/workflows/ikernel.yml) (manual-only) builds iDroid's iKernel with NDK 29 and publishes a `runtime-ikernel-<ref>` prerelease |
| IPSW download workflow | App **Download IPSW** uses Android DownloadManager to save pinned `iPhone14,7` iOS 27.2.1 (`24B156`) IPSW (11.4 GB) into the shared **Download** folder, verifies size + SHA-256, and reuses it on resets; pin in [`profiles/ipsw-iphone14-7-27.2.1.toml`](profiles/ipsw-iphone14-7-27.2.1.toml) |
| iOS installation init | [`scripts/init-image.sh`](scripts/init-image.sh) verifies the cached IPSW (size + SHA-256), runs iDroid `fwprep install -local-ipsw` into `image/root`, writes `image/manifest.json`; **Initialize iOS** / **Reset** in the app; stage-only. **Completed on the test Xiaomi 15** (`image/root` ~21 GB; preflight `verdict=ready`), not booted yet |
| Safety tests and policy lint | [`tests/test-safety.sh`](tests/test-safety.sh) (203 offline checks) + [`scripts/check-policy.sh`](scripts/check-policy.sh) |
| Hyper iOS Android app | Java, zero external dependencies; built by GitHub Actions; signed with a public update-stable keystore |
| CI + release workflows | [`.github/workflows/ci.yml`](.github/workflows/ci.yml), [`.github/workflows/release.yml`](.github/workflows/release.yml) |

CI is path-filtered to save runner minutes: docs-only commits start no run, profile/device/test/workflow-only changes run the cheap checks, and the APK build job runs only when `app/**` or `scripts/**` changes (or on manual dispatch). When that APK job runs successfully on `main`, the workflow also publishes the release-signed APK to a rolling prerelease tag **`ci-latest`** as `Hyper-iOS-ci.apk` + `.sha256` (pull requests never publish). Versioned releases are built from tags `v*` or manual release dispatch.

### Not yet done (be honest)

- **Visible guest UI — validated in takeover mode (v0.5.1):** the IPSW download, `fwprep`-based `image/root`, in-app **Switch to iOS**, iKernel launch and the root-side **takeover** are working on the Xiaomi 15. iKernel boots the iOS 27.2.1 userland (launchd, backboardd, SpringBoard, ~240 processes) and its **iOS Home Screen is shown directly via atomic DRM/KMS**; touch, volume/power forwarding, Volume Up+Down return, full guest-process cleanup, aspect-matched `1170x2604@3` output (1200×2670), OLED **demura/colour calibration** and the gamma-matched low-brightness range have been exercised on-device. The runtime package also carries the iDroid **GPU host** and Metal bundle, staged under `$STAGE/gpu`; takeover renders guest frames through Reims/Metal2Vulkan on the device's Vulkan driver (bundled Turnip fallback) with the GPU frequency left on stock `msm-adreno-tz`, and the root bridges cover sound, Wi-Fi/network, mobile-data status and camera. **Not yet:** Bluetooth/microphone/haptics, user validation of all guest UI interactions, non-blocking frame pacing, and `IDPW` refresh/power-off handling.
- **Takeover (default):** `scripts/hyperios-takeover.sh` + `relay/hyperios-panel.c` implement the OneiOS/HyperBoot-style service-stop takeover: a detached root supervisor starts iKernel, stops `zygote`/`system_server` and HyperOS's `surfaceflinger` + display composer for the session, and runs `hyperios-panel` (atomic KMS modeset on connector 67 / CRTC 206 with dual-SSPP split planes, evdev touch/volume/power forwarding, read-only side keys). On Return it stops the relay + iKernel tree and restores composer → SurfaceFlinger → zygote (90 s fallback reboot if restore fails). **Dynamic panel calibration:** every takeover pulls fresh CRTC calibration blobs and the current skip-blending demura HFC framebuffer/planes from the live composer (nothing hardcoded; `changed_since_last` + SHA-256 provenance in `logs/demura.previous`/`demura.current`), so HyperOS updates or anti-aging recalibration are picked up automatically. Hosted mode (`takeover=0`, Settings → Session mode) remains available as a fallback using the in-app panel-link `SessionActivity`.
- **Hostlink bridges:** iDroid's iKernel talks to host processes over panel/audio/battery/Wi-Fi/camera sockets. Takeover's root supervisor (`bin/hyperios-panel` + `bin/hyperios-hostlinks`) covers display/touch/keys/backlight/panel calibration, battery (`IDBT`), sound (`iDroidAudio` HAL → AAudio, `IDVL` volume), Wi-Fi/network (`IDWF`/`IDWS`, `network-v4`/`network-dns`, `idroid-dns`), mobile-data status (`IDCL` → `idroid-cellular`) and camera (Camera2 NDK NV12 preview/stills/zoom/flash). The guest helpers are staged from the runtime package before each takeover. Bluetooth, microphone and haptics remain to be ported; hosted mode still lacks foreground relays.
- **First boot:** GPU compositing through the packaged host and the root audio/Wi-Fi/mobile-data/camera host bridges are smoke-tested on-device; Bluetooth, microphone and haptics are not ported yet, and full guest UI behavior (volume, Wi-Fi browsing, dual-SIM status, camera preview/stills/zoom/flash) still needs user validation.
- **Foreground session service:** hosted mode (`takeover=0`) only stays reliable while the app is in the foreground and still only serves the panel socket (no foreground service for audio/Wi-Fi/camera yet). Takeover runs outside the app via the root supervisor and does not depend on the app staying alive.
- **Other engines:** XNU, hosted XNU and Gunyah/VM paths are intentionally **out of scope**. The runtime target is iKernel only. Hardware nodes such as `/dev/gunyah` are recorded by the probe as facts but are not used.

---

## Measured Xiaomi 15 baseline

All values below were read live on 2026-12-26 through the read-only probe; the full output is in [`device/xiaomi-15-dada/probe.txt`](device/xiaomi-15-dada/probe.txt).

| Area | Measured on this phone |
| --- | --- |
| Identity | `24129PN74G`, `dada`, `dada_global`, Xiaomi / QTI, `SM8750`, `sun` |
| Firmware | Android 17 (SDK 37), HyperOS `OS4.0.1.0.XOCMIXM` (`V816`), build `CP2A.260605.016` |
| Boot | **Locked** bootloader (`green`, `flash.locked=1`, vbmeta `locked`), slot `_b`, dynamic partitions, temporary KernelSU root (`u:r:ksu:s0`) |
| Kernel | `6.6.118-android15-8-g0908354dac1b-ab16143355-4k`, GKI, 4 KiB pages, 39-bit VA, 48-bit PA |
| Kernel config | `PTR_AUTH`, `MTE`, `SECCOMP_FILTER`, `USERFAULTFD`, `BPF_JIT`, `UDMABUF`, `DMABUF_HEAPS`, `ANDROID_BINDERFS`, `UHID`, `UINPUT`, `GUNYAH`, `KVM` (config only), `ZRAM`/`ZSMALLOC` modules, `/proc/config.gz`, BTF |
| CPU | 8× Qualcomm Oryon (`0x51:0x001`): 6 performance `cpu0–5` @ 384 MHz–3.53 GHz, capacity 792; 2 prime `cpu6–7` @ 1.02–4.32 GHz, capacity 1024; `paca/pacg`, LSE, LRCPC, I8MM, BF16, BTI; **no SVE/SME on cores** |
| Memory | 11,388,360 kB MemTotal (~10.9 GiB) + 12 GiB zram swap |
| GPU | `Adreno830v2` (`Adreno 830 v2`), `/dev/kgsl-3d0`, 160 MHz–1.10 GHz, 14 OPPs, `/dev/dri/renderD128` (`msm_drm`), `/dev/udmabuf` (64 MiB / 1024 runs), `/dev/dma_heap/system` |
| Display | `card0-DSI-1` connected (connector 67): `1200×2670x120cmd`, modes 120/90/60/40/30/24 Hz, 520 dpi, backlight max 8191 |
| Touch & keys | `Xiaomi_Touch_Input_0` (event7, direct); `gpio-keys` (event0), `pmic_pwrkey` (event1), `pmic_resin` (event2) — **never grabbed** |
| Haptics | `qcom-hv-haptics` (event6, force feedback) |
| Wi-Fi | `wlan0`, `p2p0`, `/dev/wlan`, `phy0`, `cnss_pci`, PCI `17CB:110E`; AIDL `IWifi` + `ISupplicant` |
| Mobile data | `rmnet_data0/1/2`, `rmnet_ipa0`, `/dev/smdcntl8`, `/dev/smd7/8/11`, `/dev/qrtr-tun`; AIDL radio `slot1` + `slot2`; note `CONFIG_QRTR` is **not set** |
| Bluetooth | AIDL `IBluetoothHci` + `IBluetoothAudioProviderFactory`; rfkill `bt_power`; `/dev/rfkill`; sysfs bluetooth list empty |
| Audio | ALSA card 0 `sun-mtp-snd-card`, 66 `/dev/snd` nodes, AIDL audio modules; CS35L43 amplifiers reported by HakiOS dada (not re-verified) |
| Camera / sensors | AIDL `ICameraProvider/vendor_qti/0` (4 `/dev/video*`, 3 `/dev/media*`), `ISensors`, `IGnss`, `INfc`, `IVibrator`, 88 thermal zones |
| Runtime target | **iKernel only** (iDroid-based userspace engine, OneOS-style stage/switch); `/dev/gunyah` present and `/dev/kvm` absent are recorded facts, not used; `/dev/udmabuf` present for GPU |

---

## How the handoff is meant to work

```
 ┌──────────────────── HyperOS (host Android 17, GKI 6.6.118, locked bootloader) ───────────────────┐
 │  Hyper iOS app  ──►  /data/local/tmp/hyperios  (stage: bin, runtime, config, image, logs)       │
 │        │                       │                                                                 │
 │        ▼                       ▼                                                                 │
 │  read-only probe       hyperios-ctl.sh check  ──►  iKernel launcher (not staged yet)            │
 │  + display UI          device + root + stage + runtime + image gate                             │
 └──────────────────────────────────────────────────────────────────────────────────────────────────┘
                                                                 │
                                             iKernel (iDroid-based, OneOS-style stage/switch)
                                             Linux processes + syscall shim ──► DRM/KMS, KGSL, evdev,
                                             (no hypervisor, no kernel module)   AIDL HALs, AAudio
```

1. **Probe** — `scripts/probe-device.sh` reads only allowlisted props and named `/proc`/`/sys` files. No writes.
2. **Stage** — `scripts/hyperios-ctl.sh stage` creates only six directories under `/data/local/tmp/hyperios`. In the app, **Initialize stage** runs this after a confirmation dialog.
3. **Import iKernel** — download the `runtime-ikernel-<ref>` prerelease built by `.github/workflows/ikernel.yml`, then pick it in the app (**Import runtime**) or run `hyperios-ctl.sh install-runtime PKG`. It validates `runtime.manifest`, the iKernel/relay/guest/GPU hashes and archive entry types before installing `runtime/bin/ikernel`, `runtime/runtime.manifest`, `bin/hyperios-launch`, the GPU host payload under `$STAGE/gpu` (Reims/Metal2Vulkan host, libraries and guest Metal bundle) and a default `config/ikernel.conf` with `gpu=$STAGE/logs/gpu.sock` enabled when the payload is present (legacy configs get the `gpu=` line appended without touching other keys). Only the stage is written.
4. **Preflight** — `scripts/hyperios-ctl.sh check` verifies Xiaomi 15 identity, root, stage, launcher, iKernel binary + manifest, image manifest + `image/root`, memory and free space. It prints `verdict=ready` only when everything is present; otherwise it exits `3` and changes nothing.
5. **Switch** — `scripts/hyperios-ctl.sh switch` re-runs the gate and requires confirmation (`HYPERIOS_ENABLE_SWITCH=1` or `--confirmed`). With `takeover=0` (Hosted, legacy fallback) it `exec`s `$STAGE/bin/hyperios-launch --stage "$STAGE"`: the launcher reads `config/ikernel.conf`, starts `runtime/bin/ikernel --root image/root … /sbin/launchd` as a child, records its PID in `logs/session.pid` and logs to `logs/ikernel.log`; the app's `SessionActivity` presents the panel link while the app stays open. With `takeover=1` (default) it starts `scripts/hyperios-takeover.sh start`, which detaches into the root cgroup and runs iKernel + `bin/hyperios-panel` outside the app after stopping HyperOS's framework/composer/SurfaceFlinger for the session.
6. **Return** — side keys are never grabbed. Hosted: `scripts/hyperios-ctl.sh return` sends `SIGTERM` only to a PID recorded in `$STAGE/logs/session.pid` whose `/proc/<pid>/cmdline` mentions `hyperios` or `ikernel`. Takeover: `return` writes `logs/return.request`; the supervisor stops the relay + iKernel process tree and restarts composer → SurfaceFlinger → zygote, waiting for `system_server` + ActivityManager (rebooting as a last-resort restore if HyperOS does not return within 90 s). Holding Volume Up + Volume Down for ~1.5 s writes the same request via the relay.

The full stage layout and launcher contract are in [docs/architecture.md](docs/architecture.md). The subsystem-by-subsystem bridge plan is in [docs/hardware-handoff.md](docs/hardware-handoff.md).

---

## Repository layout

| Path | Contents |
| --- | --- |
| [`app/`](app) | Hyper iOS Android app (Java, no external libraries, public update-stable signing key) |
| [`scripts/`](scripts) | `probe-device.sh`, `hyperios-ctl.sh`, `install-runtime.sh`, `hyperios-launch`, `check-policy.sh` |
| [`tests/`](tests) | Offline safety contract tests (no phone/root/network needed) |
| [`profiles/`](profiles) | Measured host profile for `xiaomi-15-dada` |
| [`device/xiaomi-15-dada/`](device/xiaomi-15-dada) | Live probe output, structured facts and notes |
| [`runtime/`](runtime) | Runtime integration contract (no binaries yet) |
| [`docs/`](docs) | Architecture, hardware handoff, porting, safety and upstream notes |
| [`.github/workflows/`](.github/workflows) | CI (shell/policy/profile checks + debug/release APK) and tagged releases |

---

## Use it on the Xiaomi 15 (Termux + root)

Everything below is stage-only and read-only unless you explicitly run `stage`.

```sh
# 1. Read-only probe as root (prints to stdout; writes nothing)
su -c 'sh scripts/probe-device.sh' | tee /data/local/tmp/hyperios-probe.txt

# 2. Preflight (expected now: verdict=not-ready, runtime/image missing)
su -c 'sh scripts/hyperios-ctl.sh check'; echo "exit=$?"

# 3. Create only the stage directories under /data/local/tmp/hyperios
su -c 'sh scripts/hyperios-ctl.sh stage'

# 4. Run the safety contract tests on the phone too
sh tests/test-safety.sh
```

The probe can also run unrooted for the public subset; root is needed for `/proc/config.gz`, `/dev/*` and the complete hardware picture.

### Build and install the app

**From CI:** download the latest APK artifact from [Actions](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/ci.yml), the rolling `main` build from the prerelease [ci-latest](https://github.com/angelokimhui/Hyper-iOS/releases/tag/ci-latest), or a versioned APK from [Releases](https://github.com/angelokimhui/Hyper-iOS/releases/latest).

```sh
# Build locally with Gradle 8.9+ and Android SDK 35
gradle -p app :app:assembleDebug
adb install -r app/app/build/outputs/apk/debug/app-debug.apk
# or, on-device with root:
pm install -r app/app/build/outputs/apk/debug/app-debug.apk
```

The app uses a **Material 3 Expressive-style** interface split into four compact bottom-navigation tabs (**iOS**, **Device**, **Logs**, **Settings**) instead of one long scrolling page. Theme options are **System** (follows HyperOS light/dark), **Light** (white), and **Dark**, switchable in Settings.

- **iOS tab** — compact gradient hero, filled **Switch to iOS** + tonal **Check** pills, the **iOS firmware** card (Download IPSW / Cancel / Open Downloads / progress + SHA verification, plus **Initialize iOS** and **Reset** to build `image/root` from the cached IPSW with iDroid `fwprep`), and the **Runtime** card (**Get latest iKernel**, **Initialize stage**, and small **Import runtime file (.tar.gz)**).
- **Device tab** — measured Xiaomi 15 facts plus a condensed hardware-bridge checklist.
- **Logs tab** — output from check, probe, stage, runtime import, image init/reset and return with **Run probe** and **Return to HyperOS** buttons and a short locked-bootloader safety note. Actions write their results here and switch to this tab automatically; they do not pop up result dialogs.
- **Settings tab** — theme switcher (System / Light / Dark) and the iKernel integration switches (`config/ikernel.conf`): Session mode (Hosted / Takeover), phone_display, panel, refresh, touch_rotate, dynamic_island, home_cores, root, log, guest_program, panel_port, panel_socket, audio_socket, gpu, bluetooth_socket, wifi_socket, battery_socket, torch_socket. **Save config** runs the stage-only `config-set`; **Reload** runs `config-get`. **Takeover is the default (`takeover=1`)**; choose Hosted (`takeover=0`) for the legacy in-app view.

Actions:

- **Download IPSW** — confirms, checks free space, and enqueues the pinned `iPhone14,7` iOS 27.2.1 (`24B156`) restore IPSW (11,435,790,353 bytes) through Android's system `DownloadManager` into the shared **Download** folder as `iPhone14,7_27.2.1_24B156_Restore.ipsw`. Progress stays on screen; download continues in the background with a system notification. When present in Downloads, the app checks the exact size and SHA-256 (`ebff2c5b…f854`) and reuses the verified file on later launches/resets without re-downloading. Cancel removes the partial download.
- **Initialize iOS / Reset** — confirms, then runs `hyperios-ctl.sh init-image [--reset]`: verifies the cached IPSW in Downloads (size + SHA-256), runs iDroid `fwprep install -local-ipsw` into a staging root under `image/`, swaps it into `image/root` and writes `image/manifest.json`. Progress streams live into the Logs tab and `check` runs after. `--reset` rebuilds while keeping the IPSW and runtime; the old root is preserved if fwprep fails.
- **Get latest iKernel** — asks GitHub for `runtime-ikernel-main` (falling back to the newest timestamp of any `runtime-ikernel-*` prerelease) of `angelokimhui/Hyper-iOS`, downloads its `hyper-ios-ikernel-*.tar.gz` asset (iKernel + `fwprep` + `hyperios-panel` + `hyperios-hostlinks` + GPU host payload + guest helpers) into temporary app-private storage (64 MiB cap, size + `sha256:` digest check when provided), runs `hyperios-ctl.sh install-runtime <path>` (manifest + archive + iKernel/fwprep/relay/GPU/guest sha256 validation) and re-checks readiness. This is the preferred runtime path.
- **Initialize stage** — confirms, then runs `hyperios-ctl.sh stage` + `check`; creates only the six stage directories under `/data/local/tmp/hyperios`.
- **Import runtime file** — fallback: opens Android's document picker, copies the selected iKernel `.tar.gz` into app-private storage, and runs `hyperios-ctl.sh install-runtime <path>` after confirmation, then re-checks readiness. The package is validated (manifest, sha256, safe entries) and only the stage is written.
- **Return to HyperOS** — confirms, then runs `hyperios-ctl.sh return`: hosted mode sends `SIGTERM` to a verified recorded iKernel PID; takeover mode requests the root supervisor to restore HyperOS (or recovers the display if the supervisor is gone).
- **Run probe** — copies canonical scripts from APK assets to app-private storage, runs `probe` through `su` if available (falling back to unrooted `sh`), saves the text under `files/reports/probe-latest.txt`, and shows it in the terminal.
- **Check / Switch to iOS** — runs `hyperios-ctl.sh check` via root; results go to Logs (no popup). If the previous iOS takeover crashed or rebooted, `check` verifies that HyperOS's framework/display services are actually running again and automatically clears stale takeover/session markers before reporting `session=none`, so the app never stays stuck thinking it is still in iOS. When ready, **Switch to iOS** opens a confirmation dialog with a **Switch to iOS** button that launches iKernel directly from the app (`hyperios-ctl.sh switch --confirmed`), streaming output to Logs. With Hosted (`takeover=0`) the app also opens the full-screen **Session** view: it connects to iKernel's panel link (`127.0.0.1:27042`), displays `IDFB` RGBA frames, sends touches (`IDTC`) and volume keys (`IDKY`), and returns via its **Return** control, Back, or holding Volume Up + Volume Down; HyperOS gestures can still intercept edge swipes in hosted mode. With Takeover (`takeover=1`, default) the app does not connect to the panel link; the detached root supervisor stops HyperOS UI/framework and composer/SurfaceFlinger for the session and `bin/hyperios-panel` presents the guest directly via KMS + evdev with the live panel calibration/HFC demura data and gamma-matched backlight. Return from takeover by holding Volume Up + Volume Down (~1.5 s), running `return` from a root shell, or rebooting. The switch requires confirmation and never writes a system partition.

Permissions: the app declares **only `INTERNET`**, used for the user-initiated Apple IPSW download and the user-initiated fetch of the latest iKernel runtime release from this repo. It requests no storage, reboot, install-packages or secure-settings permissions. The IPSW is written by the system `DownloadManager` to shared Downloads; runtime packages come from the GitHub release or the system SAF picker; probe reports stay in app-private storage. Settings writes run `hyperios-ctl.sh config-set`, which only writes allowlisted keys to `/data/local/tmp/hyperios/config/ikernel.conf` inside the stage.

### Build and import the iDroid iKernel runtime

The runtime package is built from the Hyper iOS iDroid fork ([angelokimhui/iDroid](https://github.com/angelokimhui/iDroid), default `main`) on demand — it is **not** committed to this repo:

```sh
# On GitHub: Actions → ikernel-runtime → Run workflow (ref: main, publish: true)
# It builds with NDK 29 and publishes a prerelease:
#   https://github.com/angelokimhui/Hyper-iOS/releases/tag/runtime-ikernel-main
# Asset: hyper-ios-ikernel-main.tar.gz (GPL-3.0 iKernel + fwprep + MIT hyperios-panel + LICENSE + SOURCE + runtime.manifest)

# Or install from Termux after downloading the tarball:
su -c 'sh scripts/hyperios-ctl.sh install-runtime /path/to/hyper-ios-ikernel-main.tar.gz'
su -c 'sh scripts/hyperios-ctl.sh check'
```

`runtime-ikernel-*` is a **prerelease**, separate from the app release. iDroid is GPL-3.0-or-later: the package carries `LICENSE.ikernel` and `SOURCE.txt` pointing at the exact upstream commit; no Apple firmware is included.

---

## Hardware bridges: what must be handed to iOS

| Subsystem | Xiaomi 15 node / service | Target bridge (OneiOS-compatible) | Today |
| --- | --- | --- | --- |
| Display | `card0-DSI-1`, `1200x2670x120cmd`, SDE/`msm_drm` | DRM/KMS scanout + display helper, 120 Hz, 3× candidate | **Validated** in takeover (atomic KMS, demura/HFC, fast-panel 1170×2604) |
| GPU | `/dev/kgsl-3d0`, `/dev/udmabuf`, Adreno 830 v2 | Reims/Metal2Vulkan → system Vulkan or Turnip (`gpu-host`), frames via panel link | **Staged by runtime package and validated in takeover smoke** (GPU host + Metal bundle; stock `msm-adreno-tz`) |
| Touch / keys | `Xiaomi_Touch_Input_0`, `gpio-keys`, power/resin | evdev; keys never grabbed | Node found |
| Haptics | `qcom-hv-haptics` event6, AIDL `IVibrator` | force-feedback / vibrator bridge | Bridge pending |
| Wi-Fi | `wlan0`, `cnss_pci`, AIDL `IWifi`/`ISupplicant` | Root takeover bridge (`IDWF`/`IDWS` via `iw` + `network-v4`/`network-dns` + `idroid-dns`); `wpa_supplicant` paused to preserve association | **Ported and smoke-tested** in takeover (link/route/DNS kept up; guest en0 associated; cached AP scan table) |
| Mobile data | `rmnet_data*`, AIDL radio slot1/2, `/dev/smd*`, `/dev/qrtr-tun` | Host network route + telephony snapshot → `IDCL` → `idroid-cellular` | **Ported** (status/data path); modem/QRTR device not opened |
| Bluetooth | AIDL `IBluetoothHci`, `bt_power` | HCI AIDL transport, H4/quirks | Bridge pending |
| Audio | `sun-mtp-snd-card`, `/dev/snd`, AIDL audio | `iDroidAudio` HAL + root AAudio bridge (`IDAU`/`IDVL`) | **Ported** speaker/volume; mic pending |
| Camera | `ICameraProvider/vendor_qti/0`, `/dev/video*` | NDK Camera2 root bridge + guest `ISP.mediacapture` (preview/still/zoom/flash) | **Ported**; hardware AVC falls back to software |
| Sensors / GNSS / NFC | AIDL `ISensors`, `IGnss`, `INfc` | AIDL bridges; some may be deferred | Bridge pending |
| Power / thermal | `power_supply` battery, 88 thermal zones | sysfs power supply + thermal control; keep HyperOS return headroom | Probe only |

Details and open questions: [docs/hardware-handoff.md](docs/hardware-handoff.md).

---

## Safety contract (locked bootloader + temporary root)

- **No flashing and no partition writes.** `scripts/check-policy.sh` rejects `fastboot flash/erase/format/boot/set_active`, `mkfs`/`mke2fs`, `mount -o rw|remount`, `blockdev --setrw`, `setenforce 0`, `of=/dev/block`, redirects to `/dev/block`, `dd ... of=/dev/...`, and forbidden manifest permissions in app sources. Tests cover the path guard and refusal behavior.
- **Stage-only writes.** The only write commands in the tooling create directories under `/data/local/tmp/hyperios`; the app writes only its private `files/` and `reports/`.
- **No Apple files.** No IPSW, DMG, AEA, IMG, kernelcache, dylib or Mach-O is tracked; releases carry only our own code. CI fails if a firmware-like file is found in the tree or APK.
- **Temporary-root aware.** Root checks never assume persistence; the runtime and stage must tolerate root vanishing on reboot.
- **Way back is designed in.** Side keys are never grabbed; the return hook refuses stale/malformed/unrelated PIDs and only sends `SIGTERM` to a recorded session process. If an iOS crash/reboot leaves takeover markers behind, they self-heal once HyperOS's UI services are verified running (`check`, `switch`, `return`, or takeover `status` clears them; a live session is never touched).

The policy lint cannot prove that an arbitrary future launcher binary is safe. **Do not stage or run a runtime you have not reviewed and built or downloaded from a trusted source.** See [docs/safety.md](docs/safety.md).

---

## Upstream references

| Project | Pin referenced | How Hyper iOS uses it |
| --- | --- | --- |
| [akshaynexus/OneiOS](https://github.com/akshaynexus/OneiOS) | `e4d40073cb95b2e7641466afaeca9a758407db11` (2026-12-25) | Primary integration reference: stage-only switch beside Android, iKernel engine wiring, hardware bridges, Oryon/Adreno 830 notes. No code copied yet. MIT. |
| [akshaynexus/OneOS](https://github.com/akshaynexus/OneOS) (`oneios` branch) | `f3d30f2bef6003df2f63734d9ab93a54f2fa1140` | Reference for the OneOS-style iOS page layout (large title, cards, footer primary action, terminal/probe UX). Not bundled; Hyper iOS app is a lean original Java implementation. |
| [fahadalijaved/OneOS](https://github.com/fahadalijaved/OneOS) & [WeWaffles/OneLineage](https://github.com/WeWaffles/OneLineage) | — | Concept ancestry: container hot-switch model and companion-app foundation. |
| [angelokimhui/iDroid](https://github.com/angelokimhui/iDroid) (fork of [tiann/iDroid](https://github.com/tiann/iDroid)) | fork `main` (`d138bad`) | **Runtime engine source**: iKernel (native arm64 iOS processes + syscall shim) is the only target engine. Hyper iOS's panel-link changes live directly in the fork's `kernel/`; `.github/workflows/ikernel.yml` builds from it on demand (GPL-3.0-or-later runtime prerelease with license + source notice); no iDroid source is vendored in this repo. |
| [superboyyy/hakios-arm64e-dada](https://github.com/superboyyy/hakios-arm64e-dada) | `f1ae906fcc43ba8f763663257724ba938fb820ab` | Hardware facts and bring-up clues for Xiaomi 15 (bare-metal, needs unlocked bootloader; not usable on this locked phone). |
| [7Night-kqx/UniXNU-dada](https://github.com/7Night-kqx/UniXNU-dada) | `81981cdf679620bcd30457d1d518d3b93d753434` | Reading only: UEFI/UFS/board facts for `dada`; not usable under a locked bootloader. |
| [UniXNU](https://github.com/UniXNU/UniXNU), [Droid-VM](https://github.com/Droid-VM), [metal2vulkan](https://github.com/steelbrain/metal2vulkan), [Mesa/Turnip](https://gitlab.freedesktop.org/mesa/mesa) | — | Upstream GPU/runtime foundations used by OneiOS and iDroid; no code copied into this repo. |

Full credits and license notes: [CREDITS.md](CREDITS.md). Upstream pin notes: [docs/upstream.md](docs/upstream.md).

---

## Roadmap

1. **Takeover polish:** non-blocking output-fence/RETIRE_FENCE frame pacing, `IDPW` power-off/refresh handling, and optional `takeover-stops` service trimming; keep the validated restore/reboot path intact.
2. **Hostlink bridges:** battery (`IDBT`), audio, Wi-Fi/network (`IDWF`/`IDWS`), mobile-data status (`IDCL`) and camera are ported in the runtime; finish user validation and add Bluetooth, microphone, haptics, sensors and torch bridges while keeping HyperOS return intact.
3. **GPU stack:** packaged from the fork's iDroid GPU sources and validated on-device in takeover; keep the GPU payload pinned/staged on every runtime update and finish user validation of app rendering/eyecandy.
4. **Remaining hardware handoff:** Bluetooth (`AIDL IBluetoothHci`), microphone/haptics, sensors, and radio/modem data path (QRTR/QMI; resolve `CONFIG_QRTR=n`).

---

## License

Hyper iOS's own code is licensed under the **MIT License** ([LICENSE](LICENSE)). Upstream projects remain under their own licenses; see [CREDITS.md](CREDITS.md). No Apple, Xiaomi or Qualcomm firmware or binaries are distributed here.

*Hyper iOS is an independent open-source project. It is not affiliated with, endorsed by, or sponsored by Apple Inc., Xiaomi, Qualcomm, Samsung or Google. iOS, iPhone, iPadOS, macOS, Apple and related marks are trademarks of Apple Inc.; Xiaomi, HyperOS and Xiaomi 15 are trademarks of Xiaomi; Android is a trademark of Google LLC.*
