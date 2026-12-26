# Architecture

Hyper iOS keeps the **base idea of OneiOS** — run an iOS guest beside the running Android kernel with hardware bridges and a way back — and removes everything specific to Samsung OneOS, Samsung firmware nodes, Project Treble GSI slots and dual-boot flashing. The single target is the Xiaomi 15 (`dada`, `SM8750`, platform `sun`) on a **locked bootloader with temporary root**.

## 1. Goals and non-goals

**Goals**

- Read-only discovery and a measured hardware baseline for `dada`.
- A stage-only companion app and shell workflow that can never flash or write a partition.
- A hosted, userspace iOS runtime built on **iDroid's iKernel** — the only engine — with OneOS-style app and stage/switch integration.
- A clear bridge plan for display, GPU, touch, Wi-Fi, mobile data, Bluetooth, audio, camera, sensors, haptics and power.
- A return path that does not depend on persistent root or modified boot images.

**Non-goals**

- Writing, flashing, remounting or repartitioning any block device or system image.
- Shipping Apple firmware, binaries, cryptexes or kernelcaches in git or releases.
- Samsung `OneOS` app integration, Samsung sysfs nodes, Odin, or Project Treble GSI boot.
- Unlocked-bootloader UEFI paths (HakiOS dada, UniXNU dada) — they are useful hardware references only, not part of this workflow.
- Alternative runtime engines: no hosted XNU (`xnuhost`), no native-XNU VM, no Gunyah/KVM path. iKernel is the only runtime target.
- Claiming a feature works because a device node exists.

## 2. Layers

```
┌─────────────────────────────────────────────────────────────────────────────┐
│ Hyper iOS app (Java, no external deps)                                      │
│  • measured device card   • hardware bridge checklist   • safety contract   │
│  • terminal + probe/check actions (runs bundled scripts via su when granted) │
└───────────────────────────────┬─────────────────────────────────────────────┘
                                │ app-private scripts + reports
┌───────────────────────────────▼─────────────────────────────────────────────┐
│ /data/local/tmp/hyperios  (the only stage; never a system path)             │
│  bin/hyperios-launch      runtime/      config/                             │
│  image/manifest.json      image/…       logs/session.pid   reports/         │
└───────────────────────────────┬─────────────────────────────────────────────┘
                                │ exec after preflight (HYPERIOS_ENABLE_SWITCH=1)
┌───────────────────────────────▼─────────────────────────────────────────────┐
│ iKernel runtime (NOT staged yet; OneOS-style integration point)             │
│  engine = ikernel (iDroid iKernel: arm64 iOS as Linux processes + shim)      │
│  no hypervisor · no kernel module · no XNU/Gunyah engine                    │
├─────────────────────────────────────────────────────────────────────────────┤
│ Host bridges (OneiOS-style): DRM/KMS + SDE · KGSL/Turnip/metal2vulkan ·     │
│ evdev touch/keys · AIDL Wi-Fi/BT/radio/camera/sensors · AAudio · power      │
├─────────────────────────────────────────────────────────────────────────────┤
│ HyperOS 4 / Android 17 · GKI 6.6.118 · locked bootloader · temp KernelSU    │
└─────────────────────────────────────────────────────────────────────────────┘
```

## 3. Stage layout and launch contract

`scripts/hyperios-ctl.sh stage` creates exactly these directories beneath `/data/local/tmp/hyperios` (mode 700):

| Path | Purpose | Present today? |
| --- | --- | --- |
| `bin/hyperios-launch` | Canonical launcher installed by `install-runtime.sh`; starts iKernel and records the session | **No** until a runtime is imported |
| `runtime/` | iDroid iKernel package: `bin/ikernel`, `runtime.manifest`, `bin/ikernel-gpuhost` + GPU shim/helper binaries, `lib/` (Reims/Turnip libraries), `share/` (guest helpers and `share/gpu/reims-graphics.bundle`), `LICENSE.ikernel`, `SOURCE.txt` | **No**; `ikernel`/`fwprep`/relays built on demand by `.github/workflows/ikernel.yml` with the prebuilt `runtime-gpu-main` GPU payload asset |
| `config/ikernel.conf` | Strict `KEY=VALUE` runtime config, generated once by `install-runtime.sh` | **No** until a runtime is imported |
| `image/manifest.json` + `image/root/` | User-prepared iOS root from an IPSW (iDroid-style `root/` with System/Data volumes); Apple files stay out of git | **No** |
| `logs/session.pid` + `logs/ikernel.log` | Written by the launcher while a session runs; `session.pid` is read by `return` | **No** |
| `reports/` | Optional probe/check logs; the app uses private storage | optional |

### 3.1 `hyperios-ctl.sh check` (read-only)

Preflight passes only when all of these hold:

1. Identity matches `24129PN74*` **and** device `dada` **and** SoC `SM8750`.
2. `id -u` is `0` (temporary root is available now).
3. `$STAGE/bin/hyperios-launch` is executable, `$STAGE/runtime/bin/ikernel` is executable, and `$STAGE/runtime/runtime.manifest` exists.
4. `$STAGE/image/manifest.json` exists **and** `$STAGE/image/root` is a directory.

Warnings (do not block): custom stage path, memory below 7,000,000 kB, less than 32 GiB free on `/data`. Informational: bootloader lock state, `/dev/udmabuf`, recorded session. It never creates directories or files and prints `verdict=ready` or `verdict=not-ready`.

### 3.2 `hyperios-ctl.sh switch` and `bin/hyperios-launch`

1. Re-run `check`; if not ready → exit `3`, nothing runs.
2. Require `HYPERIOS_ENABLE_SWITCH=1`; otherwise refuse (exit `4`).
3. Validate `$STAGE/bin/hyperios-launch` is inside the stage, then `exec "$STAGE/bin/hyperios-launch" --stage "$STAGE"`.

`hyperios-launch` (implemented in `scripts/hyperios-launch`, installed into the stage) then:

- Validates the stage against the same allowlist (rejects `..`, symlinked stage, system/boot/device paths).
- Requires `runtime/bin/ikernel`, `runtime/runtime.manifest`, `runtime.manifest`'s `name=ikernel`, and the guest root `image/root` (or a safe relative `root=` from `config/ikernel.conf`).
- Reads `config/ikernel.conf` as a strict allowlist of `KEY=VALUE` lines (no `eval`, no whitespace in values, unknown keys refused).
- Builds the iDroid command line with positional parameters and starts `runtime/bin/ikernel` as a child, logging stdout/stderr to `logs/ikernel.log`.
- Writes the child iKernel PID to `logs/session.pid`, traps `TERM/INT/HUP` to send `SIGTERM` to the child, and removes the PID file on exit. `switch` waits in the foreground until iKernel exits.
- Supports `--print` to print the validated command without running it (used by offline tests).

The runtime launcher is responsible for **all** of the following:

**MUST**

- Run iKernel in userspace; no partition, boot, vendor, modem or persist writes.
- Release the display/input on return so HyperOS can redraw and handle touches.
- Keep enough RAM for HyperOS to come back; never mlock all memory.
- Never grab the side key devices (`gpio-keys`, `pmic_pwrkey`, `pmic_resin` or their `_bark` variants).
- Exit cleanly on `SIGTERM` and remove or invalidate `logs/session.pid`.
- Tolerate root disappearing on reboot; no persistence assumptions.

**MUST NOT**

- Write `/dev/block/*`, `/system`, `/vendor`, `/product`, `/odm`, `/boot`, `/init_boot`, `/vendor_boot`, `/metadata`, `/data/misc`, `/data/adb`, `/apex`, `/proc` or `/sys`.
- Use fastboot, Odin, `dd` to block devices, `mkfs`, `mount -o rw/remount`, `blockdev --setrw` or `setenforce 0`.
- Bundle or download Apple code into the repository/release; image fetching happens on-device and is the user's action.
- Claim hardware support from node presence alone.

The policy linter and tests cover our scripts; they cannot inspect an arbitrary future launcher binary. Only stage a runtime you trust.

### 3.3 `hyperios-ctl.sh return`

Reads `$STAGE/logs/session.pid`, requires a numeric PID whose `/proc/<pid>/cmdline` contains `hyperios` or `ikernel`, and sends `SIGTERM`. Stale, malformed or unrelated PIDs are refused. The intended hardware recovery chord is **Volume Up + Volume Down** (the runtime must poll volume keys without exclusively grabbing them), matching OneiOS's way back.

## 4. Runtime engine: iKernel only

Hyper iOS is **OneOS-style handoff + iDroid iKernel**. There is no engine menu: no hosted XNU, no native-XNU VM, no Gunyah/KVM path, no unlocked UEFI path.

| Item | Decision |
| --- | --- |
| Engine | **iKernel** (iDroid's userspace engine, as integrated by OneiOS's iKernel path) |
| Model | Each iOS process is a native arm64 Linux process inside the app/root domain; seccomp/`PTRACE`-style syscall shim answers BSD/Mach/IOKit calls; kernel state lives in shared memory |
| Graphics | Metal → `reims-vgpu` + `metal2vulkan` → Turnip/Vulkan on `/dev/kgsl-3d0`, with `/dev/udmabuf`; 2D fallback for first bring-up |
| Boot requirement | None beyond temporary root and a working userspace runtime; no hypervisor, no kernel module, no partition writes |
| Why not XNU/Gunyah | `/dev/gunyah` is present on the phone but unused; XNU/hosted-XNU and VM engines add size, complexity and locked-bootloader risk without helping the iKernel target. They are dropped from the design. |
| Runtime package | `.github/workflows/ikernel.yml` (manual dispatch) clones iDroid at the chosen ref (default `beta`), builds `ikernel` with NDK 29 (`arm64-v8a`, `android-33`), strips it, and packages `bin/ikernel`, `runtime.manifest`, `LICENSE.ikernel`, `SOURCE.txt` into `hyper-ios-ikernel-<ref>.tar.gz`. `install-runtime.sh` verifies `sha256` and archive safety before staging. |
| Licensing | iDroid is **GPL-3.0-or-later**. The repo contains no iDroid source; the runtime prerelease distributes the binary with its upstream LICENSE and a `SOURCE.txt` pointing at the exact upstream commit. |
| Hostlink bridges | iDroid's iKernel draws/plays/bridges through host processes over sockets (`--panel-port`/`--panel-socket`, `--audio-socket`, `--battery-socket`, `--wifi-socket`, `--bluetooth-socket`, `--gpu`). Takeover mode runs the root relays (`hyperios-panel` + `hyperios-hostlinks`) for KMS/evdev, battery, audio, Wi-Fi/network, mobile-data status and camera, staging the guest helpers from the runtime package before each session. Hosted mode and Bluetooth/microphone/haptics remain incomplete. |
| Image root | iDroid expects a prepared iOS root (System volume + Data volume + IOKit registry) at `image/root`, typically made with `fwprep` from an Apple IPSW. Preparing that root on-device is the next milestone; no Apple files are shipped. The IPSW is downloaded once into the phone's normal shared **Download** folder (`/storage/emulated/0/Download/`) and kept there so image preparation and reset reuse it after size/SHA-256 verification without re-downloading — see [image-preparation.md](image-preparation.md). |

The runtime packaging, import, launcher and root takeover relays are implemented in this repo; the hosted-mode relays and remaining hardware bridges are still in progress. See [runtime/README.md](../runtime/README.md).

## 5. Runtime configuration (`config/ikernel.conf`)

`install-runtime.sh` writes this stage-local config once (it is not overwritten on later runtime updates). The keys map directly to iDroid beta `ikernel` options; unknown keys or values with whitespace are refused by `hyperios-launch`.

```ini
# /data/local/tmp/hyperios/config/ikernel.conf
phone_display=1170x2604@3
panel=1200x2670@520
refresh=120
dynamic_island=activities
touch_rotate=0
home_cores=1
root=image/root
guest_program=/sbin/launchd
# Optional hostlink bridges (uncomment when a relay is staged):
# panel_port=27042
# panel_socket=/data/local/tmp/hyperios/logs/panel.sock
# audio_socket=/data/local/tmp/hyperios/logs/audio.sock
# gpu=/data/local/tmp/hyperios/logs/gpu.sock
# bluetooth_socket=/data/local/tmp/hyperios/logs/bt.sock
# wifi_socket=/data/local/tmp/hyperios/logs/wifi.sock
# battery_socket=/data/local/tmp/hyperios/logs/battery.sock
# torch_socket=/data/local/tmp/hyperios/logs/torch.sock
```

- `phone_display=1170x2604@3` requests 390×868 logical points at 3×. iDroid's iKernel accepts point widths 320/346/360/390/406/460/520 × scale 2 or 3 and, for each allowed width, even heights between the stock aspect and 21:9 (for 1170 wide that is 2532–2730 px, multiple of 6). `1200x2670@3` (400 pt width) is rejected with usage/exit 2. 1170×2604 has essentially the same aspect ratio as the 1200×2670 panel (0.44931 vs 0.44944), so the relay can fill the panel with uniform scaling instead of stretching; `panel=1200x2670@520` passes the physical panel size/PPI separately. The relay also aspect-fits (letterboxes) any mismatched frame size instead of stretching it.
- `root` must stay a relative path inside the stage; absolute paths and `..` are refused.
- `guest_program` defaults to `/sbin/launchd` (the iDroid boot entry); other guest programs can be set for tests.
- `home_cores=1` passes `--home-cores`; MTE/thermal/RAM handling stays under HyperOS control. No Samsung clock or thermal overrides are inherited.
- If `gpu` is set and `gpu/bin/ikernel-gpuhost` (or `runtime/bin/ikernel-gpuhost`) is executable, `--gpu <socket>` and the GPU host env flags are added; otherwise they are left out. `install-runtime` stages the package's GPU payload under `$STAGE/gpu` and adds `gpu=$STAGE/logs/gpu.sock` to `config/ikernel.conf` when it is not already set.
- Hostlink sockets are optional in this phase; iDroid waits for/uses relays when configured, and without them a session has no visible display or audio.

## 6. Hardware bridge model (planned)

- **Display:** DRM/KMS `card0-DSI-1` (1200×2670@120 cmd) with SDE planes; first prove hosted 2D present, then 120 Hz pacing.
- **GPU:** `/dev/kgsl-3d0` + `/dev/udmabuf` (64 MiB / 1024) + `/dev/dma_heap/system` → `drm2kgsl` → Turnip → `metal2vulkan` (Adreno 830 v2).
- **Input:** evdev `Xiaomi_Touch_Input_0` for touch; volume/power keys remain ungrabbed and only read for the return chord.
- **Wi-Fi:** `wlan0`/`cnss_pci`; AIDL `IWifi` + `ISupplicant` on the host, or guest Wi-Fi via the host supplicant (OneiOS uses both patterns depending on device).
- **Mobile data:** AIDL radio `IRadio*` per slot + `/dev/smd7/8/11`, `/dev/smdcntl8`, `/dev/qrtr-tun`; note kernel `CONFIG_QRTR` is not set on this firmware, so the QRTR transport needs a different path (e.g. QMI over SMD or tun) — unresolved.
- **Bluetooth:** AIDL `IBluetoothHci` + `bt_power` rfkill; host-side HCI bridge with quality-of-life quirks as in OneiOS's H4 work.
- **Audio:** AAudio/TinyALSA through `sun-mtp-snd-card`; route speaker/mic; CS35L43 amplifier init per HakiOS notes.
- **Camera:** AIDL `ICameraProvider` at `vendor_qti/0` with NDK stream hooks.
- **Sensors / GNSS / NFC:** AIDL services (`ISensors`, `IGnss`, `INfc`), partly deferrable.
- **Power/thermal:** sysfs `power_supply` + AIDL `IHealth`; never disable thermal throttling or starve HyperOS on return.

Detailed per-subsystem plans and acceptance checks live in [hardware-handoff.md](hardware-handoff.md).

## 7. Safety model

- `scripts/hyperios-ctl.sh` only writes inside the stage; `assert-safe-path` rejects `..`, symlinked stage roots and system/boot/device paths. `check` is read-only except self-healing cleanup of stale takeover/session markers when the recorded supervisor is gone and HyperOS's UI services are verified running; live supervisors and hosted sessions are preserved.
- `scripts/probe-device.sh` only reads allowlisted props and named paths; it has no write operations or arguments.
- `scripts/check-policy.sh` scans scripts and app sources for forbidden flash/partition primitives and forbidden manifest permissions, and refuses tracked firmware/binaries.
- `tests/test-safety.sh` exercises refusals offline. `probe` is sanitised: no serials, IMEI, MAC, account or log content.
- The app requests no permissions and writes only app-private storage.
- The contract and its limits are documented in [safety.md](safety.md).

## 8. Failure and recovery behavior

| Situation | Expected behavior |
| --- | --- |
| Device is not a Xiaomi 15 | `check` → `check device=fail`, exit 3; no switch |
| No root / root denied | `check` → `check root=fail`; app probe falls back to unrooted read-only subset |
| Runtime not staged | `check` → runtime/image fail, `verdict=not-ready`; switch exits 3 |
| Runtime staged while switch disabled | switch exits 4 and tells the user to arm it explicitly |
| Launcher hangs or crashes | user can run `hyperios-ctl.sh return`; stale pid yields exit 3, unrelated pid is refused |
| iOS crashes/reboots leaving takeover markers | once HyperOS's `zygote`, `surfaceflinger`, composer and `system_server` are verified running and the recorded supervisor is dead, `check`/`switch`/takeover `status`/`return` automatically remove stale takeover/session markers (`takeover=stale-cleared`/`returned`); if HyperOS is not running, `return` recovers it first; live sessions are never touched |
| Root disappears on reboot | stage may vanish or remain; nothing assumes persistence and no system state was modified |
| Another engine requested (XNU/Gunyah/KVM) | unsupported by design; iKernel is the only runtime engine |
