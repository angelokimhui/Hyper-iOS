# Changelog

## 0.1.0 — 2026-12-26

Initial bring-up scaffold for the Xiaomi 15 (`dada`, `SM8750`, `sun`) on a locked bootloader with temporary KernelSU root.

### Added

- **Hyper iOS Android app** (`com.angelokimhui.hyperios`, Java, no external dependencies):
  - OneOS-style dark page with hand-drawn HyperOS → iOS handoff artwork, cards, chips, terminal and footer primary action.
  - Measured device facts, hardware bridge checklist, locked-bootloader contract, probe and readiness actions.
  - Bundled canonical scripts copied to app-private storage; probe report saved under app-private `reports/`.
  - No Android permissions requested; update-stable public signing key for CI builds.
- **Read-only probe** (`scripts/probe-device.sh`): allowlisted props and named `/proc`/`/sys` nodes; no serials/IMEI/MACs; writes nothing.
- **Stage-only control script** (`scripts/hyperios-ctl.sh`): `check`, `probe`, `stage`, `switch`, `return`, `assert-safe-path`, `version`, `help`.
- **Safety/deterrence tooling**: `scripts/check-policy.sh` and `tests/test-safety.sh` (41 offline checks).
- **Xiaomi 15 baseline**: `profiles/host-xiaomi-15-dada.toml`, `device/xiaomi-15-dada/probe.txt`, `facts.json`, device notes.
- **Docs**: architecture (iKernel-only runtime), hardware handoff plan (Wi-Fi, mobile data, Bluetooth, audio, camera, sensors, power), porting notes, safety contract, upstream pins, credits.
- **CI and release workflows**: shell/policy/profile checks, debug + release APK build with artifact upload, tag/manual signed release with checksums.

### Decisions

- Runtime target is **iDroid's iKernel** only, wrapped in an OneOS-style stage/switch flow following OneiOS's iKernel integration pattern.
- **No Samsung OneOS/GSI boot stack, no partition writes, no Apple binaries, no XNU/Gunyah/KVM engine paths.**
- Status is explicitly a **scaffold**: iKernel runtime and iOS image are not staged; iOS is not booted yet.
