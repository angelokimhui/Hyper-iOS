# Contributing

Thanks for helping port the OneiOS idea to the Xiaomi 15 (`dada`).

## Rules

1. **Locked-bootloader safety first.** Never add flashing, remounting, partition writing, `dd` to block devices, `mkfs`, boot-image modification, `setenforce 0`, GSI slot switching or Samsung/GSI boot artifacts. All writes stay inside `/data/local/tmp/hyperios` or app-private storage.
2. **No Apple binaries or firmware.** Do not commit IPSW, DMG, AEA, IMG, kernelcaches, cryptexes, dylibs, Mach-O files, prepared image sets or generated runtime payloads. Do not attach them to releases or CI artifacts. Apple files are fetched by the user on-device.
3. **No personal identifiers in logs or reports.** Probe output must stay sanitised: no serials, IMEI/MEID, MAC/IP addresses, SIM/account data or full system logs.
4. **Measure, don't assume.** A device node or HAL service is not proof a bridge works. Mark unverified values `[U]`, tested values with firmware/runtime/image versions and short evidence.
5. **Keep it lightweight.** Shell tooling is POSIX `sh`; the Android app is dependency-free Java. Do not add Samsung OneOS, SESL or GSI dependencies.
6. **Docs travel with code.** Update the matching doc in `docs/` and the profile/device record when hardware facts or behavior change.

## Local checks

```sh
sh -n scripts/*.sh tests/*.sh
shellcheck -s sh scripts/*.sh tests/*.sh   # if installed
sh tests/test-safety.sh
sh scripts/check-policy.sh
gradle -p app :app:assembleDebug            # Gradle 8.9+, JDK 17, Android SDK 35
```

On the phone (read-only), run:

```sh
su -c 'sh scripts/probe-device.sh' > /data/local/tmp/hyperios-probe.txt
su -c 'sh scripts/hyperios-ctl.sh check'
```

## Safety changes

Changes to `scripts/hyperios-ctl.sh`, `scripts/probe-device.sh`, the app's root execution path or `scripts/check-policy.sh` must add or update tests in `tests/test-safety.sh`. A PR that weakens path/safety checks will not be merged.

## Reporting a device test

Include: model/codename/SoC, firmware build, kernel, root manager (temporary root), runtime/image versions, exact commands, results per subsystem, and redacted log snippets. Open a PR updating `device/xiaomi-15-dada/` and `docs/`.
