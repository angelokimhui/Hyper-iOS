# Safety contract

Hyper iOS is built for a **locked-bootloader Xiaomi 15 with temporary KernelSU root**. A mistake can brick the phone, corrupt the modem or lose data. This document states exactly what the repository does, what it forbids, and what it cannot guarantee.

## 1. Non-negotiables

1. **Never flash or write a partition.** No fastboot, Odin, `dd` to `/dev/block/*`, `mkfs`, `mount -o rw|remount`, `blockdev --setrw`, `setenforce 0`, boot/init_boot/vendor_boot writes, super/metadata/userdata writes, or modemst/persist writes. The bootloader is locked; failed experiments can be unrecoverable.
2. **Stage-only writes.** Tooling writes only inside `/data/local/tmp/hyperios`; the app writes only its private storage (`files/`, `reports/`).
3. **No Apple code in git or releases.** IPSW, DMG, AEA, kernelcaches, cryptexes, dylibs, Mach-O files and prepared image sets are absent. Apple software is fetched by the user on-device from Apple's servers.
4. **No persistence assumptions.** Temporary root can vanish on reboot. Nothing requires root after reboot to leave the phone working.
5. **Side keys are never grabbed.** `gpio-keys`, `pmic_pwrkey`, `pmic_resin` and their `_bark` devices stay with HyperOS; the return chord reads volume keys without exclusive grabs.
6. **Temporary-root safety.** Do not load unreviewed kernel modules, do not disable SELinux, do not starve HyperOS of memory on return.

## 2. How the rules are enforced in this tree

| Control | Where | What it does |
| --- | --- | --- |
| Path guard | `scripts/hyperios-ctl.sh` `validate_stage`, `assert_safe_path` | Stage must be `/data/local/tmp/hyperios` unless a dev override is set; rejects `..`, `.`, symlinked stage, system/vendor/product/odm/boot/dev/proc/sys/apex/metadata/data-misc/adb paths |
| Policy lint | `scripts/check-policy.sh` | Fails on forbidden flash/partition primitives in scripts and app sources; forbids `REBOOT`, `INSTALL_PACKAGES`, `WRITE_SECURE_SETTINGS`, `MOUNT_UNMOUNT_FILESYSTEMS` and `sharedUserId=android.uid.system`; rejects tracked firmware/binary files |
| Offline tests | `tests/test-safety.sh` | 41 checks: version/help, path refusals, custom-stage override, symlink refusal, stage-only directory creation, read-only preflight, unsupported device, switch refusal, stale/unrelated PID refusal, probe argument refusal, probe fixture output, policy lint |
| CI | `.github/workflows/ci.yml`, `release.yml` | Runs the tests in CI and before releases; checks APK assets for scripts and rejects firmware-like files inside the APK |
| App permissions | `app/app/src/main/AndroidManifest.xml` | Requests no permissions; no INTERNET, storage, reboot, install or settings access |
| App storage | `ScriptStore` | Copies APK-bundled scripts to app `files/scripts`; stores probe text only in `files/reports` |
| Read-only probe | `scripts/probe-device.sh` | No arguments, no writes; allowlisted props, named paths; excludes serial/uniq/MAC/IMEI; prints to stdout |
| Return hook | `scripts/hyperios-ctl.sh return` | Only `SIGTERM`; PID must be numeric, live, and have `hyperios`/`ikernel` in cmdline; stage-only pidfile |

## 3. What the app does when you tap

- **Run read-only probe:** installs the bundled scripts into app-private `files/scripts` (overwriting the previous copy), runs `sh hyperios-ctl.sh probe` through `su -c` if root is granted, otherwise via `sh`; the probe itself only reads. On success the text is saved to `files/reports/probe-latest.txt` and shown in the terminal. It does not create `/data/local/tmp/hyperios`.
- **Check readiness / Switch to iOS:** runs `sh hyperios-ctl.sh check` through root if available. Check is read-only. It reports missing runtime/image and displays a dialog explaining that staging is required. No launcher is bundled, so no process is started and nothing is written.
- The app does **not** run `stage`, `switch`, or `return` from the UI in this release. Those remain explicit shell commands.

## 4. On-device footprint (initial bring-up, 2026-12-26)

During the first bring-up, the maintainer's test Xiaomi 15 was touched only in these user-space places:

| Location | What it is | How to remove |
| --- | --- | --- |
| Installed app package `com.angelokimhui.hyperios` | Normal `/data/app` package install of the debug APK; not a system app | `pm uninstall com.angelokimhui.hyperios` (or Android Settings → Apps) |
| `/data/user/0/com.angelokimhui.hyperios/files/` | App-private copies of `hyperios-ctl.sh` and `probe-device.sh`, plus `reports/probe-latest.txt` | Removed with the app uninstall |
| `/data/local/tmp/hyperios/{bin,runtime,config,image,logs,reports}` | Empty stage directories created by `hyperios-ctl.sh stage` | `rm -rf /data/local/tmp/hyperios` |

No file was written to `/system`, `/vendor`, `/product`, `/odm`, `/boot`, `/init_boot`, `/vendor_boot`, `/metadata`, `/data/adb`, or `/dev/block/*`; no partition was mounted rw, flashed or repartitioned; the bootloader remains locked. The repository's probe is read-only, and future on-device steps should be run only by the owner after reviewing them. Installing or launching the app, staging directories, or testing a future runtime is always optional and never automatic.

## 5. What is NOT guaranteed

- The policy lint and tests prove properties of **this repository's** scripts and app. They cannot inspect, sandbox or stop an arbitrary future `bin/hyperios-launch` binary. Only stage a runtime you built or obtained from a trusted source and reviewed.
- `assert_safe_path` checks lexical paths and symlinked stage roots; it does not audit a runtime's internal file writes. On a locked-bootloader device, a root runtime could still write a block device if malicious or buggy.
- `/data/local/tmp/hyperios` may be replaced or removed across reboots. Do not store the only copy of anything there.
- The probe intentionally avoids serials/IMEI/MACs, but device-specific filesystem/hardware facts (model, firmware, kernel, node names) are still shared when you paste a report. Review before posting publicly.

## 6. If something goes wrong

- If a future hosted session hangs: hold **Volume Up + Volume Down** (as planned by the runtime) or run `su -c 'sh scripts/hyperios-ctl.sh return'`; if the session does not exit, force-stop the app / kill the runtime process by its recorded PID. Do not reboot into fastboot or attempt partition repair on a locked bootloader.
- If root disappears after reboot: nothing in the system was modified by this repository's scripts; re-run the probe after root is available again.
- If you suspect a safety bug in the scripts or app, open an issue with a redacted description; do not attach firmware, tokens, identifiers or full logs.
