# Xiaomi 15 (`dada`) device record

Captured on 2026-12-26 from a live Xiaomi 15 (`24129PN74G`, `dada_global`) running HyperOS `OS4.0.1.0.XOCMIXM` / Android 17 (SDK 37) on kernel `6.6.118-android15-8-g0908354dac1b-ab16143355-4k`, via `su -c 'sh scripts/probe-device.sh'`.

## Files

| File | Contents |
| --- | --- |
| `probe.txt` | Raw read-only probe output (184 lines, sanitised allowlist) |
| `facts.json` | Structured summary used by CI and the profile record |

## Sanitisation

The probe prints only:

- allowlisted `getprop` keys listed in `scripts/probe-device.sh`;
- named `/proc` and `/sys` files and directory listings;
- input device names/handlers/capability bitmasks (not `Uniq`/`Phys`/`Sysfs`);
- network interface names, Wi-Fi PCI ID, rfkill names, `/dev` node names;
- HAL service names from `service list` (filtered to `android.hardware.*`);
- partition **names** under `/dev/block/by-name` (contents never read);
- free/total storage from `df -Pk /data` and mount mode (ro/rw), fstype and mountpoint.

It does **not** print serial numbers, IMEI/MEID, MAC addresses, IP addresses, SIM data, accounts, logs or partition contents. Review any probe output before sharing it publicly.

## Key constraints

- Bootloader **locked**: `ro.boot.verifiedbootstate=green`, `ro.boot.flash.locked=1`, `ro.boot.vbmeta.device_state=locked`, slot `_b`.
- Root is **temporary KernelSU** (`uid=0`, `context=u:r:ksu:s0`, SELinux enforcing).
- `/vendor`, `/product`, `/odm` are read-only EROFS mounts; `/system` is not separately visible from the Termux namespace (dynamic partitions). `/data` is f2fs.
- `/dev/gunyah`, `/dev/vhost-vsock` and (despite `CONFIG_KVM=y`) no `/dev/kvm`; these are recorded facts only and are **not used** — the runtime is iKernel in userspace.
- `/dev/udmabuf` exists with 64 MiB limit / 1024 list; `/dev/dma_heap/system` exists (used for the GPU bridge).

## What is still unknown

- KMS scanout / first flip, brightness control from a guest, panel corners/insets.
- Actual touch axis ranges and orientation mapping.
- AIDL interface versions for Wi-Fi supplicant, radio, Bluetooth and camera on Android 17 / HyperOS 4.
- Mobile-data transport given `CONFIG_QRTR` is not set (only `/dev/qrtr-tun`, `/dev/smd*`, `/dev/smdcntl8` exist).
- Audio amplifier (CS35L43 per HakiOS) and ADSP behaviour under the iKernel runtime.
- Any iOS boot result: **none has been attempted by Hyper iOS yet**.
