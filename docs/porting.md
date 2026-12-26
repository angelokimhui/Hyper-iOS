# Porting notes: Xiaomi 15 (`dada`) for Hyper iOS

This document records how the Xiaomi 15 baseline was measured, where the port currently stands, and how to continue toward a real hosted boot **without** Samsung/GSI baggage and **without** writing partitions.

## 1. Hard constraints

- The test phone's bootloader is **locked** (`ro.boot.verifiedbootstate=green`, `ro.boot.flash.locked=1`, `ro.boot.vbmeta.device_state=locked`), active slot `_b`, dynamic partitions.
- Root is **temporary KernelSU** (`uid=0`, context `u:r:ksu:s0`). It may disappear on reboot; nothing may depend on persistent root.
- Therefore: **no flashing, no remounting system partitions, no boot image changes, no kernel modules loaded by modifying boot, no GSI/slot switching, no modemst/persist writes.** All work lives in `/data/local/tmp/hyperios` and app-private storage.

## 2. Baseline collected on 2026-12-26

```sh
# Read-only; run as root for the complete picture.
su -c 'sh scripts/probe-device.sh' > device/xiaomi-15-dada/probe.txt

# Preflight and tests
su -c 'sh scripts/hyperios-ctl.sh check'   # expected: verdict=not-ready until runtime/image are staged
sh tests/test-safety.sh
sh scripts/check-policy.sh
```

| Field | Value | Source |
| --- | --- | --- |
| Model / device / product | `24129PN74G` / `dada` / `dada_global` | `getprop` |
| SoC / platform / board | `SM8750` / `sun` / `sun` | `getprop` |
| Android / HyperOS | 17 (SDK 37) / `OS4.0.1.0.XOCMIXM` (`V816`) | `getprop` |
| Kernel | `6.6.118-android15-8-g0908354dac1b-ab16143355-4k` | `uname` |
| CPU | 8× Oryon `0x51:0x001`: `cpu0–5` @ 384–3532.8 MHz cap 792; `cpu6–7` @ 1017.6–4320 MHz cap 1024; `paca/pacg`, LSE, LRCPC, I8MM, BF16, BTI; no SVE/SME | `/proc/cpuinfo`, `/sys/devices/system/cpu` |
| Memory | 11,388,360 kB MemTotal; 12 GiB zram; ~10.9 GiB exposed | `/proc/meminfo`, `/sys/block/zram0` |
| GPU | `Adreno830v2`, `/dev/kgsl-3d0`, 160–1100 MHz, `/dev/udmabuf` 64 MiB/1024, `/dev/dma_heap/system`, `msm_drm` | sysfs, `/dev` |
| Display | `card0-DSI-1`, connector 67, `1200x2670x120cmd`, 120/90/60/40/30/24 Hz modes, 520 dpi, backlight 8191 | `/sys/class/drm`, `wm` |
| Touch / haptics / keys | `Xiaomi_Touch_Input_0` event7 direct; `qcom-hv-haptics` event6 FF; `gpio-keys` event0, `pmic_pwrkey` event1, `pmic_resin` event2 | `/proc/bus/input/devices` |
| Connectivity | `wlan0`/`cnss_pci` (`17CB:110E`), `/dev/wlan`; AIDL `IWifi`, `ISupplicant`, `IBluetoothHci`, radio `slot1`+`slot2`; `/dev/qrtr-tun`, `/dev/smd7/8/11`, `/dev/smdcntl8`; **`CONFIG_QRTR` not set** | `/proc/config.gz`, `/sys/class/net`, `service list` |
| Accelerator nodes | `/dev/udmabuf` present (64 MiB/1024), `/dev/dma_heap/system`; iKernel runs in userspace, so `/dev/gunyah` presence and `/dev/kvm` absence are unused facts | `/dev` |
| Kernel features | 4 KiB pages, 39-bit VA, 48-bit PA, `PTR_AUTH`, `MTE`, `SECCOMP_FILTER`, `USERFAULTFD`, `IO_URING`, `BPF_JIT`, `KALLSYMS_ALL`, BTF, `/proc/config.gz`, `UDMABUF`, `DMABUF_HEAPS`, `BINDERFS`, `UHID`, `UINPUT` | `/proc/config.gz`, `/proc`, `/sys` |

The full raw output sits in [`device/xiaomi-15-dada/probe.txt`](../device/xiaomi-15-dada/probe.txt); the machine-readable summary is [`facts.json`](../device/xiaomi-15-dada/facts.json). The probe is allowlisted and does not print serials, IMEI, MAC addresses or account data.

## 3. Device profile

[`profiles/host-xiaomi-15-dada.toml`](../profiles/host-xiaomi-15-dada.toml) is a **record** for the port, not runtime config yet. It captures:

- Host match (`24129PN74*`, `dada`, `SM8750`, `sun`) and the locked/temporary-root constraints.
- CPU topology/capacities/frequencies so the OneiOS Oryon rule (all cores P-class; slowest lent as E vCPUs) can be applied without Samsung's 765 capacity or 4.47 GHz prime OPPs.
- GPU/display/input/kernel/peripheral facts and open unknowns marked `[U]`.
- Stage path `/data/local/tmp/hyperios` and the switch gate.

When a runtime lands, its host matcher must recognise `xiaomi-15-dada` with the same identity and must not inherit Samsung defaults. The candidate runtime config is in [architecture.md §5](architecture.md#5-candidate-runtime-configuration-to-validate-when-staging).

## 4. Path from scaffold to first hosted frame

### Step A — stage a reviewed runtime

1. Build or obtain iDroid's **iKernel** for SM8750 / Adreno 830 and integrate it through OneOS-style stage/switch scripts (OneiOS's iKernel wiring is the reference). Do not bring XNU, hosted XNU or Gunyah engines into this tree.
2. Place the launcher at `/data/local/tmp/hyperios/bin/hyperios-launch` (it must honor the contract in [architecture.md §3.2](architecture.md#32-hyperios-controlsh-switch)), runtime files under `runtime/`, and config under `config/ikernel.conf`.
3. Do **not** copy Samsung-only defaults, Samsung sysfs nodes, OneOS app assets, GSI sets or partition scripts. Keep only generic/Qualcomm/Xiaomi paths.
4. Run `hyperios-ctl.sh check`; `runtime` must pass while `image` still fails until Step B.

### Step B — prepare the iOS image on-device (user action)

1. Use an OneiOS-style image profile; `iPhone18,2` (iOS 27.x) is the reference target in OneiOS's `profiles/ios-27.*-iPhone18,2.toml`, while iDroid currently defaults to iOS 27.2.1 for iPhone 14. Choose a target matched to the guest runtime, not by guesswork.
2. Fetch from Apple's CDN on the phone; keep IPSWs, cryptexes, kernelcaches and the prepared `image/` set **out of git and out of releases**.
3. Write `image/manifest.json` with the image set metadata and place the prepared files under `image/`.
4. Re-run `check`; only then is `verdict=ready` expected.

### Step C — first hosted boot milestones

1. Start iKernel with `gpu=2d` (or its equivalent) → prove launch, first frame, visible UI and clean return with touch working. Record logs under `logs/` and redact before sharing.
2. Enable DRM/KMS 120 Hz mode and verify pacing; verify panel geometry/scale (3× candidate = 400×890 pt) and corner/notch insets.
3. Enable `/dev/kgsl-3d0` + `/dev/udmabuf` with Turnip + `metal2vulkan`; record first GPU flip and frame counters.
4. Add bridges in order: touch/keys → haptics → Wi-Fi → Bluetooth → mobile data (data-only, one slot) → audio → camera/sensors/power. See [hardware-handoff.md](hardware-handoff.md).
5. Use takeover (`takeover=1`, the default): it stops HyperOS userspace services and owns KMS/evdev + the demura HFC planes for the session, so it needs only temporary root (not an unlocked bootloader). Validate that Return restores HyperOS cleanly and keep the reboot fallback available; Hosted (`takeover=0`) remains a legacy bring-up fallback.

## 5. Open unknowns / risks

- **Runtime integration:** exact iDroid iKernel binaries/libraries and their Android NDK/glibc/root assumptions; how `hyperios-launch` should start iKernel under OneOS-style stage config without Samsung scripts. iDroid is GPL-3.0, so bundled binaries/source must follow that license when integrated.
- **Image choice:** iPhone 18,2 vs iPhone 17/16 Pro target for 1200×2670; scale 3 is a candidate, not tested.
- **Engine scope:** no XNU, hosted XNU or Gunyah/KVM engine path is planned; `/dev/gunyah` presence is only a probe fact.
- **QRTR:** kernel `CONFIG_QRTR` is not set; mobile data bridge path needs redesign (tun/SMD/QMI).
- **AIDL supplicant/radio/BT versions:** probe lists service names, not interface versions; bridge code must negotiate with Android 17 AIDL versions.
- **CS35L43 amplifiers / ADSP:** reported by HakiOS dada, not re-verified by this probe.
- **Thermal/memory:** leaving enough RAM for HyperOS to return on a 12 GB phone; zram is only 12 GiB and swap is active.
- **No real boot yet:** all statuses in the app/README are scaffold/measured-node statuses, not boot results.

## 6. Reporting a test

When a host/target test is run, update the device record with: exact firmware, runtime package version/hash, image profile, stage contents (names/sizes/hashes), `check` output, display/GPU/input/radio results, return result, and redacted logs. Never attach IPSWs or identifiers.
