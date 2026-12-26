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
| Runtime installer | `scripts/install-runtime.sh` | Stage-only target; rejects absolute/`..`/symlink/special/unexpected archive entries before extraction; requires `runtime.manifest` (`name=ikernel`, `arch=arm64`, 64-hex sha256) and verifies the actual `bin/ikernel` hash; restores the old runtime on failure; installs `bin/hyperios-launch` + default config |
| Launcher | `scripts/hyperios-launch` | Stage-only; strict `KEY=VALUE` config allowlist (no `eval`, whitespace/unknown keys refused); relative guest root inside stage; refuses existing live session; writes `logs/session.pid` + `logs/ikernel.log`; forwards TERM/INT/HUP to the child and removes the PID file |
| Image initializer | `scripts/init-image.sh` | Stage-only; verifies cached IPSW exact size + SHA-256 before use; requires `runtime/bin/ikernel` + `runtime/bin/fwprep`; runs fwprep into `image/.root.new`, checks `.system-volume`, swaps atomically into `image/root`, writes `image/manifest.json`; preserves old root if fwprep fails; `--reset` rebuilds; never modifies the IPSW in Downloads or the staged runtime; `--verify-only` is read-only |
| Offline tests | `tests/test-safety.sh` | 117 checks: version/help, path refusals, custom-stage override, symlink refusal, stage-only directory creation, read-only preflight, unsupported device, switch refusal, stale/unrelated PID refusal, probe argument refusal, probe fixture output, launcher `--print`, runtime dir/tar import, bad hash refusal, symlink/traversal archive refusal, config defaults/allowlist/refusals, IPSW verify/fake fwprep init/already-initialized/reset refusals, policy lint |
| CI | `.github/workflows/ci.yml`, `release.yml` | Runs the tests in CI and before releases; checks APK assets for all four scripts and rejects firmware-like files inside the APK; path-filtered to avoid unnecessary builds |
| Runtime package build | `.github/workflows/ikernel.yml` | Manual-only; builds upstream iDroid `ikernel` with NDK 29, packages binary + GPL license + source notice + manifest; no Apple files; never triggered by push/PR |
| App permissions | `app/app/src/main/AndroidManifest.xml` | Requests only `INTERNET` (user-initiated IPSW download from Apple's CDN); no storage, reboot, install or settings access |
| App storage | `ScriptStore` | Copies APK-bundled scripts to app `files/scripts`; stores probe text in `files/reports`; copies a user-picked runtime package into `files/import` temporarily and deletes it after install |
| Read-only probe | `scripts/probe-device.sh` | No arguments, no writes; allowlisted props, named paths; excludes serial/uniq/MAC/IMEI; prints to stdout |
| Return hook | `scripts/hyperios-ctl.sh return` | Only `SIGTERM`; PID must be numeric, live, and have `hyperios`/`ikernel` in cmdline; stage-only pidfile |

## 3. What the app does when you tap

- **Initialize stage:** after a confirmation dialog, runs `hyperios-ctl.sh stage` then `check`. Stage creates only `/data/local/tmp/hyperios/{bin,runtime,config,image,logs,reports}`; check is read-only.
- **Initialize iOS / Reset:** after confirmation, runs `hyperios-ctl.sh init-image [--reset]` through root, streaming fwprep progress into the Logs tab. The script verifies the IPSW cached in Downloads (size + SHA-256), runs iDroid `fwprep install -local-ipsw` into a staging directory under `$STAGE/image`, swaps it into `image/root` only when complete, and writes `image/manifest.json`. Only files under `$STAGE/image` (plus the stage log dir for fwprep temp files) are written; the IPSW in Downloads and staged runtime are untouched. Keep the app open while it runs.
- **Get latest iKernel:** after confirmation, fetches `https://api.github.com/repos/angelokimhui/Hyper-iOS/releases`, picks the newest `runtime-ikernel-*` prerelease asset `hyper-ios-ikernel-*.tar.gz`, downloads it into app-private `files/import/runtime-package.tgz` (64 MiB cap, size + optional `sha256:` digest check), then runs `hyperios-ctl.sh install-runtime <path>` through root, deletes the temporary copy and re-runs `check`. Same stage-only validation as below.
- **Import runtime file:** opens Android's system document picker; after you pick a `.tar.gz` and confirm, the app copies it into app-private `files/import/runtime-package.tgz` (256 MiB cap), runs `hyperios-ctl.sh install-runtime <path>` through root, deletes the temporary copy and re-runs `check`. Only the stage is written after archive/manifest/sha256 validation.
- **Settings (theme + integration config):** theme choice is stored only in app-private SharedPreferences. **Save config** validates allowlisted keys/values in the app and runs `hyperios-ctl.sh config-set`, which only writes `/data/local/tmp/hyperios/config/ikernel.conf` inside the stage. **Reload** runs `hyperios-ctl.sh config-get` (read-only; prints defaults if the config file is absent).
- **Return to HyperOS:** after confirmation, runs `hyperios-ctl.sh return`; it only sends `SIGTERM` to a verified live iKernel PID.
- **Download IPSW:** after confirmation, hands the pinned iPhone14,7 iOS 27.2.1 URL to Android's system `DownloadManager`, which writes `iPhone14,7_27.2.1_24B156_Restore.ipsw` into the shared **Download** folder (`/storage/emulated/0/Download/`). The app never stores the IPSW in app-private storage, never deletes an existing user file silently, and verifies the exact size + SHA-256 by reading the Downloads entry before marking it ready. Cancel removes the in-progress DownloadManager download. The app declares only `INTERNET` for this flow.
- **Run read-only probe:** installs the bundled scripts into app-private `files/scripts`, runs `sh hyperios-ctl.sh probe` through `su -c` if root is granted, otherwise via `sh`; the probe only reads. On success the text is saved to `files/reports/probe-latest.txt` and shown in the terminal.
- **Check readiness / Switch to iOS:** runs `sh hyperios-ctl.sh check` through root (read-only) and writes output to Logs. When ready, a **Ready to switch** dialog offers **Switch to iOS**, which runs `sh hyperios-ctl.sh switch --confirmed` through root (equivalent to the app's explicit confirmation of `HYPERIOS_ENABLE_SWITCH=1`), streaming launcher output to Logs. **Return to HyperOS** stays enabled while the session runs and sends `SIGTERM` to the verified recorded iKernel PID on a separate executor. Keep the app open; no foreground service yet. No system partition is written.
- The app has **no** automatic startup action, no custom background service, and no device-wide settings changes. Nothing runs on launch beyond reading public device facts, checking Downloads for the pinned IPSW, and reading the last saved probe report. IPSW downloading only starts after the user confirms; it uses Android's system DownloadManager.

## 4. On-device footprint (initial bring-up, 2026-12-26)

During the first bring-up, the maintainer's test Xiaomi 15 was touched only in these user-space places:

| Location | What it is | How to remove |
| --- | --- | --- |
| Installed app package `com.angelokimhui.hyperios` | Normal `/data/app` package install of the debug APK; not a system app | `pm uninstall com.angelokimhui.hyperios` (or Android Settings → Apps) |
| `/data/user/0/com.angelokimhui.hyperios/files/` | App-private copies of the bundled scripts, plus `reports/probe-latest.txt` (and a transient `import/runtime-package.tgz` only during a user-initiated import) | Removed with the app uninstall |
| `/data/local/tmp/hyperios/{bin,runtime,config,image,logs,reports}` | Stage: `bin/hyperios-launch`; `runtime/` iDroid `ikernel` + `fwprep` (v0.12.0, GPL, from the runtime prerelease); `config/ikernel.conf`; `image/root` (~21 GB prepared from the IPSW by fwprep) + `image/manifest.json` + `image/disks` | `rm -rf /data/local/tmp/hyperios` |
| `/storage/emulated/0/Download/iPhone14,7_27.2.1_24B156_Restore.ipsw` | The user-downloaded Apple IPSW (11,435,790,353 bytes, SHA-256 verified); kept in Downloads and reused on resets | Delete manually in Downloads if desired |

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
