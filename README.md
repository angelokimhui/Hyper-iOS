# Hyper iOS

A clean **OneOS-style iOS handoff for the Xiaomi 15 (`dada`)** powered by **iDroid's iKernel** — built around **temporary root and a locked bootloader**, with **no Samsung OneOS app, no Android GSI boot stack, no XNU/Gunyah engine path and no partition writes**.

[![ci](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/ci.yml)
[![release](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/release.yml/badge.svg)](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/release.yml)
[![license](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![target](https://img.shields.io/badge/target-Xiaomi%2015%20%C2%B7%20dada%20%C2%B7%20SM8750-FF7A3D)

> **Status: bring-up scaffold — iOS is not booting yet.**
> This repository currently does four real things: it **probes the Xiaomi 15 read-only**, ships a **measured device profile**, builds the **Hyper iOS companion app**, and gates the switch behind a **stage-only safety contract**. The iKernel runtime and iOS image are **not bundled**; staging the reviewed iDroid iKernel package and wiring the launcher is the next milestone. No performance, GPU, radio or boot claim is made for the Xiaomi 15 yet. See [What works today](#what-works-today).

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

Read [docs/architecture.md](docs/architecture.md), [docs/hardware-handoff.md](docs/hardware-handoff.md) and [docs/safety.md](docs/safety.md) for the technical contract.

---

## What works today

| Works now | Proof |
| --- | --- |
| Read-only device probe | [`scripts/probe-device.sh`](scripts/probe-device.sh); live output saved in [`device/xiaomi-15-dada/probe.txt`](device/xiaomi-15-dada/probe.txt) |
| Hand-written device baseline | [`profiles/host-xiaomi-15-dada.toml`](profiles/host-xiaomi-15-dada.toml), [`device/xiaomi-15-dada/facts.json`](device/xiaomi-15-dada/facts.json) |
| Stage-only preflight gate | [`scripts/hyperios-ctl.sh`](scripts/hyperios-ctl.sh) `check`, refuses switch until runtime + image + root + device pass |
| Safety tests and policy lint | [`tests/test-safety.sh`](tests/test-safety.sh) (41 offline checks) + [`scripts/check-policy.sh`](scripts/check-policy.sh) |
| Hyper iOS Android app | Java, zero external dependencies; built by GitHub Actions; signed with a public update-stable keystore |
| CI + release workflows | [`.github/workflows/ci.yml`](.github/workflows/ci.yml), [`.github/workflows/release.yml`](.github/workflows/release.yml) |

CI is path-filtered to save runner minutes: docs-only commits start no run, profile/device/test/workflow-only changes run the cheap checks, and the APK build job runs only when `app/**` or `scripts/**` changes (or on manual dispatch). Releases are built only from version tags `v*` or manual release dispatch.

### Not yet done (be honest)

- **iOS runtime staging:** `hyperios-launch`, the iKernel binaries, their libraries and config are not in this repo or its releases.
- **iOS image:** no Apple firmware is downloaded or built yet; no IPSW, cryptex, kernelcache or dSYM is in this repository.
- **First boot:** SpringBoard, Metal, Wi-Fi/BT/radio bridges and the return chord have **not** been validated on the Xiaomi 15.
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
2. **Stage** — `scripts/hyperios-ctl.sh stage` creates only six directories under `/data/local/tmp/hyperios`. A future runtime package lands in `bin/` and `runtime/`; the image set lands in `image/` with `manifest.json`. Apple files are fetched on-device by the user, never committed.
3. **Preflight** — `scripts/hyperios-ctl.sh check` verifies Xiaomi 15 identity, root, stage, launcher, image manifest, memory and free space. It prints `verdict=ready` only when everything is present; otherwise it exits `3` and changes nothing.
4. **Switch** — `scripts/hyperios-ctl.sh switch` re-runs the gate, requires `HYPERIOS_ENABLE_SWITCH=1`, then `exec`s `$STAGE/bin/hyperios-launch --stage "$STAGE"`, which will start iKernel. No launcher is shipped yet, so today this always refuses safely.
5. **Return** — the app/runtime must never grab side keys. `scripts/hyperios-ctl.sh return` sends `SIGTERM` only to a PID recorded in `$STAGE/logs/session.pid` whose `/proc/<pid>/cmdline` mentions `hyperios` or `ikernel`; the runtime is responsible for restoring HyperOS display/input.

The full stage layout and launcher contract are in [docs/architecture.md](docs/architecture.md). The subsystem-by-subsystem bridge plan is in [docs/hardware-handoff.md](docs/hardware-handoff.md).

---

## Repository layout

| Path | Contents |
| --- | --- |
| [`app/`](app) | Hyper iOS Android app (Java, no external libraries, public update-stable signing key) |
| [`scripts/`](scripts) | `probe-device.sh`, `hyperios-ctl.sh`, `check-policy.sh` |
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

**From CI:** download the latest APK artifact from [Actions](https://github.com/angelokimhui/Hyper-iOS/actions/workflows/ci.yml) or the release APK from [Releases](https://github.com/angelokimhui/Hyper-iOS/releases/latest).

```sh
# Build locally with Gradle 8.9+ and Android SDK 35
gradle -p app :app:assembleDebug
adb install -r app/app/build/outputs/apk/debug/app-debug.apk
# or, on-device with root:
pm install -r app/app/build/outputs/apk/debug/app-debug.apk
```

The app shows the measured device facts, the hardware bridge checklist, the locked-bootloader contract, a terminal, and two actions:

- **Run read-only probe** — copies the canonical scripts from APK assets to app-private storage, runs `probe` through `su` if available (falling back to unrooted `sh`), saves the text under `files/reports/probe-latest.txt`, and shows it in the terminal.
- **Check readiness / Switch to iOS** — runs `hyperios-ctl.sh check` through root and shows the gate output. Today the switch explains that the iKernel runtime is not staged; nothing is written or launched.

The app requests **no** permissions (no INTERNET, storage, reboot, install-packages or secure-settings access).

---

## Hardware bridges: what must be handed to iOS

| Subsystem | Xiaomi 15 node / service | Target bridge (OneiOS-compatible) | Today |
| --- | --- | --- | --- |
| Display | `card0-DSI-1`, `1200x2670x120cmd`, SDE/`msm_drm` | DRM/KMS scanout + display helper, 120 Hz, 3× candidate | Node found; KMS not tested |
| GPU | `/dev/kgsl-3d0`, `/dev/udmabuf`, Adreno 830 v2 | `virtio-gpu` → `drm2kgsl` → Turnip + `metal2vulkan` | Node found; no 3D run |
| Touch / keys | `Xiaomi_Touch_Input_0`, `gpio-keys`, power/resin | evdev; keys never grabbed | Node found |
| Haptics | `qcom-hv-haptics` event6, AIDL `IVibrator` | force-feedback / vibrator bridge | Bridge pending |
| Wi-Fi | `wlan0`, `cnss_pci`, AIDL `IWifi`/`ISupplicant` | supplicant/AWDL or guest Wi-Fi bridge, host `wlan0` | Bridge pending |
| Mobile data | `rmnet_data*`, AIDL radio slot1/2, `/dev/smd*`, `/dev/qrtr-tun` | QRTR/QMI modem bridge + guest telephony; watch `CONFIG_QRTR=n` | Bridge pending |
| Bluetooth | AIDL `IBluetoothHci`, `bt_power` | HCI AIDL transport, H4/quirks | Bridge pending |
| Audio | `sun-mtp-snd-card`, `/dev/snd`, AIDL audio | AAudio / TinyALSA speaker + mic route | Bridge pending |
| Camera | `ICameraProvider/vendor_qti/0`, `/dev/video*` | AIDL camera provider + NDK | Bridge pending |
| Sensors / GNSS / NFC | AIDL `ISensors`, `IGnss`, `INfc` | AIDL bridges; some may be deferred | Bridge pending |
| Power / thermal | `power_supply` battery, 88 thermal zones | sysfs power supply + thermal control; keep HyperOS return headroom | Probe only |

Details and open questions: [docs/hardware-handoff.md](docs/hardware-handoff.md).

---

## Safety contract (locked bootloader + temporary root)

- **No flashing and no partition writes.** `scripts/check-policy.sh` rejects `fastboot flash/erase/format/boot/set_active`, `mkfs`/`mke2fs`, `mount -o rw|remount`, `blockdev --setrw`, `setenforce 0`, `of=/dev/block`, redirects to `/dev/block`, `dd ... of=/dev/...`, and forbidden manifest permissions in app sources. Tests cover the path guard and refusal behavior.
- **Stage-only writes.** The only write commands in the tooling create directories under `/data/local/tmp/hyperios`; the app writes only its private `files/` and `reports/`.
- **No Apple files.** No IPSW, DMG, AEA, IMG, kernelcache, dylib or Mach-O is tracked; releases carry only our own code. CI fails if a firmware-like file is found in the tree or APK.
- **Temporary-root aware.** Root checks never assume persistence; the runtime and stage must tolerate root vanishing on reboot.
- **Way back is designed in.** Side keys are never grabbed; the return hook refuses stale/malformed/unrelated PIDs and only sends `SIGTERM` to a recorded session process.

The policy lint cannot prove that an arbitrary future launcher binary is safe. **Do not stage or run a runtime you have not reviewed and built or downloaded from a trusted source.** See [docs/safety.md](docs/safety.md).

---

## Upstream references

| Project | Pin referenced | How Hyper iOS uses it |
| --- | --- | --- |
| [akshaynexus/OneiOS](https://github.com/akshaynexus/OneiOS) | `e4d40073cb95b2e7641466afaeca9a758407db11` (2026-12-25) | Primary integration reference: stage-only switch beside Android, iKernel engine wiring, hardware bridges, Oryon/Adreno 830 notes. No code copied yet. MIT. |
| [akshaynexus/OneOS](https://github.com/akshaynexus/OneOS) (`oneios` branch) | `f3d30f2bef6003df2f63734d9ab93a54f2fa1140` | Reference for the OneOS-style iOS page layout (large title, cards, footer primary action, terminal/probe UX). Not bundled; Hyper iOS app is a lean original Java implementation. |
| [fahadalijaved/OneOS](https://github.com/fahadalijaved/OneOS) & [WeWaffles/OneLineage](https://github.com/WeWaffles/OneLineage) | — | Concept ancestry: container hot-switch model and companion-app foundation. |
| [tiann/iDroid](https://github.com/tiann/iDroid) | `v0.12.0` (`84de598348e94b9dc246fa59b4b42888b4da8d51`) | **Runtime engine source**: iKernel (native arm64 iOS processes + syscall shim) is the only target engine. GPL-3.0; rough reference now, no code copied yet. |
| [superboyyy/hakios-arm64e-dada](https://github.com/superboyyy/hakios-arm64e-dada) | `f1ae906fcc43ba8f763663257724ba938fb820ab` | Hardware facts and bring-up clues for Xiaomi 15 (bare-metal, needs unlocked bootloader; not usable on this locked phone). |
| [7Night-kqx/UniXNU-dada](https://github.com/7Night-kqx/UniXNU-dada) | `81981cdf679620bcd30457d1d518d3b93d753434` | Reading only: UEFI/UFS/board facts for `dada`; not usable under a locked bootloader. |
| [UniXNU](https://github.com/UniXNU/UniXNU), [Droid-VM](https://github.com/Droid-VM), [metal2vulkan](https://github.com/steelbrain/metal2vulkan), [Mesa/Turnip](https://gitlab.freedesktop.org/mesa/mesa) | — | Upstream GPU/runtime foundations used by OneiOS and iDroid; no code copied into this repo. |

Full credits and license notes: [CREDITS.md](CREDITS.md). Upstream pin notes: [docs/upstream.md](docs/upstream.md).

---

## Roadmap

1. **Stage a reviewed iKernel runtime** (`bin/hyperios-launch`, `runtime/`, config) from iDroid's iKernel integrated through the OneiOS stage/switch pattern, then exercise `check` on the phone.
2. **Bring up 2D display + touch** under iKernel with HyperOS still alive; verify first frame and the return hook on real hardware.
3. **Enable `/dev/kgsl-3d0` + `/dev/udmabuf`** through Turnip + `metal2vulkan` on Adreno 830 v2 and record first flip/frame counters.
4. **Bridge Wi-Fi and Bluetooth** (AIDL `IWifi`/`IBluetoothHci`), then **radio/mobile data** (AIDL radio + QRTR/QMI; resolve `CONFIG_QRTR=n`), audio, camera, sensors, haptics and power.
5. **Only then** discuss takeover and broader hardware; keep locked-bootloader users on the hosted, stage-only path.

---

## License

Hyper iOS's own code is licensed under the **MIT License** ([LICENSE](LICENSE)). Upstream projects remain under their own licenses; see [CREDITS.md](CREDITS.md). No Apple, Xiaomi or Qualcomm firmware or binaries are distributed here.

*Hyper iOS is an independent open-source project. It is not affiliated with, endorsed by, or sponsored by Apple Inc., Xiaomi, Qualcomm, Samsung or Google. iOS, iPhone, iPadOS, macOS, Apple and related marks are trademarks of Apple Inc.; Xiaomi, HyperOS and Xiaomi 15 are trademarks of Xiaomi; Android is a trademark of Google LLC.*
