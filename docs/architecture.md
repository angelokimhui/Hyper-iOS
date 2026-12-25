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
| `bin/hyperios-launch` | Future executable entry point for the iKernel runtime | **No** — switch refuses until staged |
| `runtime/` | iKernel runtime binaries/libraries (iDroid `ikernel`, bridge helpers, `metal2vulkan`/Turnip libs as needed) | **No** |
| `config/` | Runtime config derived from `profiles/host-xiaomi-15-dada.toml` (e.g. `ikernel.conf`) | **No** |
| `image/manifest.json` + `image/…` | User-prepared iOS image set; Apple files come from Apple at the user's request and stay out of git | **No** |
| `logs/session.pid` | Written by the launcher while a session is active; read by `hyperios-ctl.sh return` | **No** |
| `reports/` | Optional probe/check logs copied by the user or app | app uses private storage |

### 3.1 `hyperios-ctl.sh check` (read-only)

Preflight passes only when all of these hold:

1. Identity matches `24129PN74*` **and** device `dada` **and** SoC `SM8750`.
2. `id -u` is `0` (temporary root is available now).
3. `$STAGE/bin/hyperios-launch` is executable and `$STAGE/runtime` exists.
4. `$STAGE/image/manifest.json` exists.

Warnings (do not block): custom stage path, memory below 7,000,000 kB, less than 32 GiB free on `/data`. Informational: bootloader lock state, `/dev/udmabuf`, recorded session. It never creates directories or files and prints `verdict=ready` or `verdict=not-ready`.

### 3.2 `hyperios-ctl.sh switch`

1. Re-run `check`; if not ready → exit `3`, nothing runs.
2. Require `HYPERIOS_ENABLE_SWITCH=1`; otherwise refuse (exit `4`).
3. Validate `$STAGE/bin/hyperios-launch` is inside the stage, then `exec "$STAGE/bin/hyperios-launch" --stage "$STAGE"` (which starts iKernel).

The runtime launcher is responsible for writing `$STAGE/logs/session.pid` and for **all** of the following:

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
| Licensing | iDroid is GPL-3.0. Any iKernel code or binaries eventually integrated must comply with its license and be reviewed; the current repo contains none. |

The runtime is an **integration point**, not implemented in this repo yet. See [runtime/README.md](../runtime/README.md).

## 5. Candidate runtime configuration (to validate when staging)

These keys are a bring-up target for the future `config/ikernel.conf`. They are **not** applied by anything yet and must be mapped to the actual iKernel runtime's supported options when it is staged.

```ini
# /data/local/tmp/hyperios/config/ikernel.conf (candidate)
host-device=xiaomi-15-dada
engine=ikernel
session-mode=hosted
hw-backend=treble
gpu=auto
panel-fallback=1200x2670@120
width=1200
height=2670
scale=3
hz=120
ram=auto
return-graceful-ms=4000
```

- `engine=ikernel` is fixed; unknown/unsupported keys must be rejected or ignored by the launcher, never silently mapped to another engine.
- `scale=3` yields 400×890 points, close to a modern iPhone Pro panel, but this is an unverified candidate.
- `gpu=auto` must prove `/dev/kgsl-3d0` + `/dev/udmabuf` with Turnip + `metal2vulkan`; 2D fallback is acceptable for first boot.
- No `clocks-top=...`, thermal or memory overrides are inherited from Samsung profiles. Keep HyperOS thermal control intact.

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

- `scripts/hyperios-ctl.sh` only writes inside the stage; `assert-safe-path` rejects `..`, symlinked stage roots and system/boot/device paths.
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
| Root disappears on reboot | stage may vanish or remain; nothing assumes persistence and no system state was modified |
| Another engine requested (XNU/Gunyah/KVM) | unsupported by design; iKernel is the only runtime engine |
