# Runtime integration point

This repository does **not** ship an iOS runtime or any Apple binaries. This folder documents the contract a future staged runtime must satisfy.

## What gets staged

```
/data/local/tmp/hyperios/
├── bin/hyperios-launch        # executable entry point (not shipped yet)
├── runtime/                   # runtime binaries, libs and helpers
├── config/ikernel.conf        # candidate keys in docs/architecture.md §5
├── image/manifest.json        # user-prepared image set manifest (not in git)
├── image/…                    # Apple-derived files fetched by the user on-device
├── logs/session.pid           # written while a session runs
└── reports/                   # optional copied probe/check logs
```

`scripts/hyperios-ctl.sh check` requires `bin/hyperios-launch`, `runtime/` and `image/manifest.json` before it reports `verdict=ready`. `switch` additionally requires `HYPERIOS_ENABLE_SWITCH=1` and `exec`s:

```sh
"$STAGE/bin/hyperios-launch" --stage "$STAGE"
```

## Launcher contract

- **iKernel only:** userspace runtime beside HyperOS, built from iDroid's iKernel and integrated with OneOS-style stage/switch scripts. No XNU, hosted XNU, Gunyah/KVM or other engine; no kernel module, GSI, flashing or partition writes.
- **No Samsung or GSI baggage:** use the `xiaomi-15-dada` identity/profile and generic Qualcomm/Xiaomi nodes/HAL names from `profiles/host-xiaomi-15-dada.toml`; ignore Samsung sysfs paths, OneOS scripts and GSI sets.
- **Engine:** `engine=ikernel` is fixed. iDroid is the upstream runtime source (GPL-3.0); any integrated source/binaries must comply with its license and be reviewed. The current repo ships none.
- **Input/display discipline:** never grab `gpio-keys`, `pmic_pwrkey`, `pmic_resin` or their `_bark` devices; release DRM/KMS and evdev on exit; restore brightness and HyperOS redraw.
- **Power/memory:** keep HyperOS return headroom; never mlock all RAM; keep thermal control active.
- **Session pid:** write your PID to `$STAGE/logs/session.pid`; handle `SIGTERM` from `hyperios-ctl.sh return` by releasing devices and exiting.
- **Logs:** write under `$STAGE/logs/`; do not log identifiers unnecessarily; keep Apple-derived data in `$STAGE/image/` only and never commit it.
- **Config:** validate every key; unsupported OneiOS switches must be ignored or reported, not assumed.

## Suggested integration steps (future PR)

1. Vendor a reviewed runtime package (own code and compatible upstream licenses only) or add a fetch script that downloads a pinned runtime release on-device into `runtime/` and installs `bin/hyperios-launch`.
2. Add a `config/ikernel.conf` template from `profiles/host-xiaomi-15-dada.toml` and a host-profile matcher entry for `xiaomi-15-dada` in the runtime.
3. Add the runtime's own safety checks into `hyperios-launch` and a CI test that validates the staged layout, hashes and refusal paths (with fake runtime artifacts, no Apple files).
4. Only then consider display takeover; keep the default hosted.
