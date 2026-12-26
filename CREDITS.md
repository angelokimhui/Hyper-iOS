# Credits

Hyper iOS exists because of the open-source iOS-on-Android community. Hyper iOS's own code (app, scripts, tests, profile, docs) is MIT-licensed; the projects below keep their own licenses and no third-party code is vendored here.

## Primary references

- **[OneiOS](https://github.com/akshaynexus/OneiOS)** (MIT for its own code; kernel patches and third-party parts under their respective licenses, including APSL-2.0). Primary integration reference: keep the Android kernel alive, run iKernel beside Android from a staged directory, bridge hardware, and return in place. Hyper iOS is a Xiaomi-15-only clean-room take that removes Samsung/OneOS/GSI defaults and ignores XNU/Gunyah engines. Pin referenced: `e4d40073cb95b2e7641466afaeca9a758407db11`.
- **[OneOS](https://github.com/akshaynexus/OneOS) (`oneios` branch)** (GPL-3.0) — companion-app UX reference (iOS page, cards, footer action, probe/terminal flow). Not bundled.
- **[OneOS](https://github.com/fahadalijaved/OneOS) & [OneLineage](https://github.com/WeWaffles/OneLineage)** — container hot-switch model and companion-app foundation.
- **[iDroid](https://github.com/tiann/iDroid)** (GPL-3.0) — **runtime engine source**: its `ikernel` userspace engine is the only runtime Hyper iOS targets, wrapped in the OneOS-style handoff. Hyper iOS's iKernel changes live in the fork [angelokimhui/iDroid](https://github.com/angelokimhui/iDroid) (`main`, commit `d138bad`), built into runtime packages by the workflow; upstream changes merge into the fork. Pin `v0.12.0` = `84de598348e94b9dc246fa59b4b42888b4da8d51`.

## Xiaomi 15 (`dada`) hardware references

- **[superboyyy/hakios-arm64e-dada](https://github.com/superboyyy/hakios-arm64e-dada)** — bare-metal HakiOS port on Xiaomi 15; hardware facts (Oryon clocking, Adreno 830 Metal path, ADSP/AudioReach/CS35L43 speaker path, touch, battery, Bluetooth status). Requires unlocked bootloader; not used as executable code.
- **[7Night-kqx/UniXNU-dada](https://github.com/7Night-kqx/UniXNU-dada)** — UniXNU board/UFS/UEFI facts for `dada`; reading only.
- **[1xmxl/xiaomi15-dada-ios26](https://github.com/1xmxl/xiaomi15-dada-ios26)** — Xiaomi 15 iOS 26 community port notes; reading only.
- **[uefi-dada](https://github.com/7Night-kqx/uefi-dada)** and **[Mu-Silicium](https://github.com/Project-Silicium/Mu-Silicium)** — UEFI foundations referenced by HakiOS dada; reading only.

## Upstream foundations referenced by OneiOS/iDroid

- **[UniXNU](https://github.com/UniXNU/UniXNU)**, **[Droid-VM](https://github.com/Droid-VM)**, **[metal2vulkan](https://github.com/steelbrain/metal2vulkan)**, **[Mesa / Turnip](https://gitlab.freedesktop.org/mesa/mesa)**, **[Darling](https://github.com/darlinghq/darling)**, **MysticGSI**, and the device forks credited in OneiOS's `CREDITS.md`.

## This repository

- App and UI: original Java implementation for Hyper iOS (no external libraries, no Samsung One UI SESL resources).
- Scripts/tests/profile/docs: original work for Hyper iOS, informed by OneiOS's porting guide and measured on the contributor's Xiaomi 15.

## Trademarks

Apple, iOS, iPhone, iPad, iPadOS, macOS, Apple Watch, watchOS, Apple TV and tvOS are trademarks of Apple Inc. Xiaomi, HyperOS and Xiaomi 15 are trademarks of Xiaomi. Android is a trademark of Google LLC. Hyper iOS is independent and not affiliated with, endorsed by or sponsored by any of these companies.
