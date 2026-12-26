# Changelog

## Unreleased

### Fixed

- **Stale takeover/session markers after an iOS crash or reboot:** if the phone restarts while in iOS (supervisor gone, markers left in `/data/local/tmp/hyperios/logs`), the app/scripts no longer stay blocked by a "stale takeover session marker" refusal. `hyperios-ctl.sh check` (run by the app's Check/Switch flow), `switch`, `return`, and `hyperios-takeover.sh status`/`start`/`return` now verify that HyperOS is actually running (`zygote`, `surfaceflinger`, `vendor.qti.hardware.display.composer` running and `system_server` present) and that the recorded takeover supervisor is dead, then remove stale `takeover.session`, `takeover.pid`, `return.request`, `display_ok`, dead `session.pid`, and stale `battery.sock`/`gpu.sock` markers automatically. A live takeover supervisor or live hosted iKernel session is never touched, and if HyperOS is not running `return` still performs full display/framework recovery first. `check` remains read-only except for this self-healing cleanup. Offline tests now cover these cases (168 checks).

## 0.5.1 — 2026-12-26

### Fixed (from the first on-device takeover test)

- **Aspect ratio / resolution:** the default guest display is now `1170x2604@3` (390×868 pt @3), matching the Xiaomi 15 panel aspect (1200×2670 ≈ 0.4494 vs 0.4493) instead of `1170x2532@3` (which looked stretched horizontally when scaled to fill the panel). `hyperios-panel` now aspect-fits any mismatched frame size (letterboxing in black) rather than stretching it. Updated defaults/hints in launcher, `hyperios-ctl`, runtime installer, app Settings, tests, docs and runtime README.
- **OLED demura / panel calibration:** the first takeover modeset re-activated the CRTC without the panel's factory calibration blocks, so burn-in/mura compensation and colour LUTs were not loaded; a second test showed that re-applying CRTC properties alone is still not enough because the SM8750 SDE demura block only arms its HFC (correction-table fetch) path when a **skip-blending HFC plane** is present in the same atomic commit. The supervisor now runs `hyperios-panel --save-calib logs/calib.bin --save-hfc logs/hfc.bin` while HyperOS display services are still alive (read-only): `calib.bin` snapshots the 10 calibration props (`SDE_DEMURA_INIT_CFG_V3`, `SDE_DEMURA_CFG0_PARAM2`, `SDE_DEMURA_BACKLIGHT_V1`, `SDE_DSPP_*` IGC/PCC/GC/gamut/HSIC/MEMCOL, `SDE_SPR_INIT_CFG_V2`, ~67 KB) and `hfc.bin` snapshots the composer's 256×2670 ARGB8888 demura HFC buffer plus its two skip-blending plane descriptors (real SSPP DMA3 plane 153 + SmartDMA virtual plane 178 on the test phone, ~2.7 MB). The relay creates its own HFC framebuffer, attaches both skip-blending planes and the calibration properties in the **same** attach commit (so SDE populates `skip_blend_planes` before applying demura and its HFC geometry validation succeeds), and falls back to a plain attach / live props if rejected.
- **Dynamic demura data:** the calibration/HFC snapshot is never hardcoded or reused across sessions. Every takeover clears old `calib.bin`/`hfc.bin`, pulls the current CRTC calibration blobs and active skip-blending HFC framebuffer/planes from the live composer, and logs SHA-256 provenance for the snapshot plus the current HyperOS `/mnt/vendor/persist/display/demura_config_*` file (name/size/SHA-256) and `changed_since_last=yes|no` against the previous takeover in `logs/demura.previous`. A HyperOS update, panel replacement or anti-aging recalibration that updates demura data is therefore picked up on the next takeover automatically. (Inside a takeover session composer is stopped, so the snapshot is static for that session; anti-aging/recalibration runs again once HyperOS is back.)
- **Brightness curve:** `IDPW` brightness is now mapped from the CoreBrightness 16.16 slider with a gamma-2.0 curve to `/sys/class/backlight/panel0-backlight/brightness` (minimum floor 8/8191, initial 30%) instead of a linear percentage with a 5% minimum — matching HyperOS's dim low end (Android's brightness setting uses a ~1.8 gamma curve and a ~7/8191 minimum) instead of keeping the screen too bright at the bottom of the slider.
- **Battery status in iOS (`IDBT`):** `hyperios-panel --battery-bridge <socket>` (started by the supervisor **before** iKernel so the first reading arrives before launchd's MobileGestalt battery check) reads `/sys/class/power_supply/{battery,usb,wireless,ac}` every second and writes the 40-byte `IDBT` record (percent, BatteryManager status, plugged bits, present, 0.1 °C temp, mV, mA signed into-battery, mAh charge, cycles) to iKernel's `--battery-socket` Unix socket, reconnecting as needed and sending only on change. `battery_socket=$STAGE/logs/battery.sock` is now the default in `hyperios-launch`, `hyperios-ctl`, `install-runtime` and the supervisor. Verified on-device: `ikernel: battery: 34%, on battery, status 3, 3799 mV, -387 mA, 1518 mAh, 417 cycles`.
- **Guest process cleanup:** iKernel forks ~250 guest processes without `exec`; its root `SIGTERM` left them orphaned after Return. Both `hyperios-takeover.sh return` and hosted `hyperios-ctl.sh return` now also find every process whose `/proc/<pid>/exe` is `$STAGE/runtime/bin/ikernel` and stop them (TERM then KILL). The on-device test leftovers were cleaned and the supervisor logs the stopped tree.
- **Harmless log warning:** missing `logs/session.pid` no longer prints a shell redirection error during takeover start/stop.
- **Backlight restore:** relay drives `/sys/class/backlight/panel0-backlight/brightness` from `IDPW` (with the gamma-2.0 mapping above), and uses `/sys/class/backlight/panel0-backlight` max 8191.
- **Validated on-device + default takeover:** four takeover test cycles on the test Xiaomi 15 confirmed the atomic KMS modeset, aspect-matched iOS Home Screen, touch/keys, deduplicated guest shutdown (**0** leftover `/proc/*/exe` iKernel processes), Volume Up+Down return and HyperOS restore in ~2–8 s. The final test (HFC planes `153`/`178` + `calib=yes hfc=yes` + gamma brightness) was confirmed visually: geometry, OLED demura/burn-in compensation and low-end brightness all match HyperOS. Since takeover is now validated, **`takeover=1` is the default** in `hyperios-ctl`/`hyperios-launch`/`install-runtime` defaults and the app's Session mode (fresh/absent config); `takeover=0` (Hosted) remains available as the in-app fallback. Runtime release `runtime-ikernel-v0.12.0` was rebuilt with the fixed relay (`panel_sha256=31ee2409…f480`).
- App version 0.5.1 (versionCode 16); see docs/hardware-handoff.md §5 for the validated takeover flow.

## 0.5.0 — 2026-12-26

### Added

- **Takeover supervisor (`scripts/hyperios-takeover.sh`):** selected by `takeover=1` in `config/ikernel.conf` (default remains hosted `takeover=0`). The `switch` path detaches a root supervisor with `setsid` into the root cgroup, starts iKernel, stops HyperOS's `zygote`/`system_server`, `surfaceflinger` and `vendor.qti.hardware.display.composer`, then starts the panel relay. Return (`return.request`, `hyperios-ctl.sh return`, or Volume Up+Down held ~1.5 s) stops the relay + iKernel process tree and restarts composer → SurfaceFlinger → zygote, waiting for `system_server` + ActivityManager; if HyperOS is not back within 90 s it syncs and reboots as a last-resort restore. `return` recovers the display services directly if the supervisor died.
- **Root panel relay (`relay/hyperios-panel.c`, MIT):** small NDK C program that takes DRM master on `/dev/dri/card0`, performs atomic KMS modesets/flips on connector 67 (`DSI-1`) / CRTC 206 using a physical dual-SSPP split plane pair (with single-plane and pair fallbacks, each TEST_ONLY-checked), scales iKernel `IDFB` RGBA frames (`1170x2532`) into `1200x2670` XRGB8888 dumb framebuffers, forwards read-only evdev touch as `IDTM`+`IDTC` and Volume/Power keys as `IDKY`, helps restore panel backlight via `/sys/class/backlight/panel0-backlight` (initial 60%, then `IDPW` brightness), and writes `logs/return.request` on the volume chord. Implements volume/power/touch discovery by capability; never grabs keys. `--check` is a non-mutating TEST_ONLY diagnostic.
- **Runtime packaging:** `.github/workflows/ikernel.yml` now builds `bin/hyperios-panel` with NDK 29, adds `panel_sha256` to `runtime.manifest`, and includes it in the runtime tarball; `scripts/install-runtime.sh` verifies its SHA-256 and installs it to `$STAGE/bin/hyperios-panel`. The existing runtime release must be rebuilt/refetched to get the relay.
- **App Settings:** new **Session mode** segment (Hosted / Takeover) writing `takeover=0|1`. In takeover mode `Switch to iOS` does not open `SessionActivity` or claim the panel link; the detached supervisor presents iKernel directly. Ready/Return dialogs and Logs safety note explain the temporary HyperOS pause and the Volume Up+Down/reboot return. App version 0.5.0 (versionCode 15).
- **Tests:** 140 offline checks, covering `takeover` config validation, launcher acceptance (incl. `--battery-socket`), runtime relay hash/install validation, and takeover script help/status/path refusals.

### Known limitations

- Takeover's atomic KMS modeset path and on-device restore have **not** been validated end-to-end yet; an earlier ad-hoc KMS probe on the test phone left the screen black and required a manual reboot. Takeover is therefore off by default until tested; the supervisor now has an automatic restore/reboot fallback.
- `hyperios-panel` uses blocking atomic flips and CPU scaling (no zero-copy/vsync pipelining yet); `IDPW` power-off and refresh changes are not otherwise acted on yet.

## 0.4.0 — 2026-12-26

### Added

- **Visible iKernel session (panel-link client):** `Switch to iOS` now opens a full-screen `SessionActivity` that connects to iKernel's panel link (`127.0.0.1:27042`), decodes `IDFB` RGBA frames (0.4.0 uses a double-buffered Bitmap + SurfaceView, scaled 1170×2532 → 1200×2670), sends touch input as `IDTM` + `IDTC` records, forwards volume keys as `IDKY` consumer-page usage, and keeps the screen awake from `IDPW`.
- **Return while in session:** on-screen **Return** button, Back, or holding **Volume Up + Volume Down** (~1.5 s) runs `hyperios-ctl.sh return`; the guest volume keys are still forwarded. `PanelLinkClient.java` is a clean-room implementation from iDroid's protocol description (no iDroid source copied).
- On-device verification before app wiring: a Termux panel-link client connected to the running iKernel session and captured the rendered iOS Home Screen at 1170×2532 (Weather, Calendar, FaceTime, Photos, Camera, Mail, Notes, Clock, Maps, Videos, News, App Store, Games, Health, Wallet, Settings, dock).
- Still hosted (HyperOS alive): gesture navigation can still intercept edge swipes until takeover stops the HyperOS framework; see docs/hardware-handoff.md §5.
- App version 0.4.0 (versionCode 14).

## 0.3.1 — 2026-12-26

### Fixed

- **iKernel exit 2 (usage) on Switch:** the default `phone_display=1200x2670@3` is not an accepted iDroid `--phone-display` mode (allowed point widths are 320/346/360/390/406/460/520 × scale 2 or 3; 1200/3 = 400 pt is rejected). Defaults in `hyperios-ctl`, `hyperios-launch`, `install-runtime`, the Settings hint and tests now use **`1170x2532@3`** (390×844 pt), keeping the physical panel `1200x2670@520`.
- **On-device debug result:** after setting the valid mode, `ikernel` starts successfully in the background on the Xiaomi 15 — launchd, diskarbitrationd, keybagd and ~108 guest processes start; it listens for the host panel link on `127.0.0.1:27042`. No host panel relay yet, so no visible UI. App version 0.3.1 (versionCode 13).

## 0.3.0 — 2026-12-26

### Added / Changed

- **In-app switch (no Termux required):** when preflight is ready, **Switch to iOS** opens a “Ready to switch” dialog with a **Switch to iOS** button that runs `hyperios-ctl.sh switch --confirmed` directly from the app, streams launcher output into Logs, and keeps **Return to HyperOS** active during the session (runs on a separate executor so it can SIGTERM the recorded iKernel PID). The Termux instruction was removed from the dialog. `hyperios-ctl.sh switch` accepts `--confirmed` as the app-confirmation equivalent of `HYPERIOS_ENABLE_SWITCH=1`; the CLI still requires arming.
- **Logs are scrollable:** the inner log box now disables parent intercept on touch, enables nested scrolling and a persistent scrollbar, so the outer page no longer steals vertical drags.
- Note: no hostlink display/audio relays or foreground session service yet — keep the app open during a session; a visible guest UI still needs the relays.
- App version 0.3.0 (versionCode 12).

## 0.2.9 — 2026-12-26

### Fixed

- **iOS firmware card divider removed:** the full-width line sitting flush under the Download IPSW/Open Downloads pill buttons looked like an offset underline; it is replaced by clean 18dp spacing above the Installation label.
- **Equal-width button rows:** every paired-button row now uses a 50/50 weight split (Switch to iOS / Check, Download IPSW / Open Downloads, Initialize iOS / Reset, Get latest iKernel / Initialize stage, Run probe / Return to HyperOS, Save config / Reload); previously 1.25:1 weights made the left button wider on three rows.
- **IPSW cache detection:** when MediaStore.Downloads does not expose the file created by the system DownloadManager/browser to this app, the app now falls back to a read-only root size check (`init-image --status-only`) of `/storage/emulated/0/Download/iPhone14,7_27.2.1_24B156_Restore.ipsw`, showing “Cached in Downloads · size matches” instead of falsely saying “Not in Downloads yet”. Initialize iOS still verifies full SHA-256.
- Tests extended to 117 checks (`--status-only` present/missing/wrong-size).
- App version 0.2.9 (versionCode 11).

## 0.2.8 — 2026-12-26

### Fixed

- **Blank Logs tab:** `buildTerminalPage()` reused the `terminalScroll` field for the inner log-output ScrollView, overwriting the outer Logs-tab ScrollView that `showTab()` toggles — selecting Logs hid the page instead of showing it. The inner view is now `terminalOutputScroll`; the outer Logs page renders again, and `setTerminal()` auto-scrolls the inner log. App version 0.2.8 (versionCode 10).

## 0.2.7 — 2026-12-26

### Changed

- **Terminal tab renamed to Logs:** bottom navigation and page title now say **Logs** ("Output log"). It is the single place for check, probe, stage, runtime import, image init/reset and return output.
- **No more result popups:** **Check** and **Switch to iOS** (when not ready), **Run probe**, **Initialize stage**, **Import runtime**, **Get latest iKernel**, **Initialize iOS / Reset** and **Return to HyperOS** now write their output to Logs and auto-switch there with a short toast. Dialogs remain only for confirmations, validation errors, and the "Ready to switch" note.
- **On-device milestone:** the cached IPSW was verified on the test Xiaomi 15, iDroid iKernel + fwprep v0.12.0 were staged, and `fwprep install -local-ipsw` built `image/root` (~21 GB) + `image/manifest.json`. `hyperios-ctl.sh check` reports `verdict=ready`; no boot/switch was attempted yet.
- App version 0.2.7 (versionCode 9).

## 0.2.6 — 2026-12-26

### Added

- **Initialize / Reset iOS installation:** new `scripts/init-image.sh` verifies the cached IPSW in Downloads (exact size + SHA-256), runs iDroid `fwprep install -local-ipsw` into `image/.root.new`, checks `.system-volume`, then atomically swaps it to `image/root` and writes `image/manifest.json` with IPSW/runtime provenance. `--reset` rebuilds while preserving the old root on failure; IPSW in Downloads and staged runtime are untouched. Stage-only writes (`hyperios-ctl.sh init-image`).
- **Runtime package now includes `fwprep`:** `.github/workflows/ikernel.yml` builds iDroid `tools/fwprep` (Go + NDK 29, arm64 Android) next to `ikernel`; `runtime.manifest` pins `fwprep_sha256`; `install-runtime.sh` verifies/chmods `bin/fwprep`; app **Get latest iKernel** stages both.
- **App iOS card:** new **Initialize iOS** and **Reset** buttons; init streams fwprep progress live into the Terminal tab, runs `check` afterwards and shows readiness. Version 0.2.6 (versionCode 8).
- Tests extended to 110 checks (IPSW verify-only size/sha refusals, missing fwprep refusal, fake fwprep init + manifest + check image=pass, no-op second init, reset rebuilds, IPSW untouched).

## 0.2.5 — 2026-12-26

### Fixed

- **Startup crash on v0.2.4 (Android 17):** `window.getInsetsController()` was called before the decor view existed, throwing `NullPointerException` in `configureWindow`. Window configuration now runs after `setContentView` and uses `decor.getWindowInsetsController()` with a null guard. App version 0.2.5 (versionCode 7).

## 0.2.4 — 2026-12-26

### Added

- **Get latest iKernel:** Runtime card now fetches the newest `runtime-ikernel-*` prerelease from `angelokimhui/Hyper-iOS` via GitHub API (latest `hyper-ios-ikernel-*.tar.gz` asset), downloads it to temporary app-private storage with size/optional sha256 digest checks, stages it through the existing `install-runtime` validation, and re-runs `check`. Local `.tar.gz` import remains as a small secondary action.
- **Theme switcher:** System (follows HyperOS), Light (white), and Dark themes with full Material 3 light/dark palettes; selection is saved in app prefs and survives restarts.
- **Settings tab:** fourth bottom-nav destination with theme switcher and iKernel integration switches (`config/ikernel.conf`): phone_display, panel, refresh, touch_rotate, dynamic_island, home_cores, root, log, guest_program, panel_port, panel_socket, audio_socket, gpu, bluetooth_socket, wifi_socket, battery_socket, torch_socket. Save/Reload via new stage-only `hyperios-ctl.sh config-get` / `config-set` commands (allowlisted keys, no whitespace in values, enum checks, writes only `$STAGE/config/ikernel.conf`).
- Tests extended to 88 checks (config defaults, config-set persistence, unknown key/whitespace/enum refusals, no corruption on refusal).
- App version 0.2.4 (versionCode 6).

## 0.2.3 — 2026-12-26

### Added

- **In-app IPSW download workflow:** iOS tab **Download IPSW** enqueues the pinned `iPhone14,7` iOS 27.2.1 (`24B156`) restore IPSW (11,435,790,353 bytes, SHA-256 `ebff2c5b…f854`) via Android's system `DownloadManager` into the shared **Download** folder. Shows progress/speed, continues in the background, supports Cancel, verifies size + SHA-256 by reading the Downloads entry, and reuses the verified file on later launches/resets without re-downloading. Pin recorded in `profiles/ipsw-iphone14-7-27.2.1.toml`; `IpswManager.java` implements the flow.
- App now declares only `INTERNET` (for the user-initiated IPSW download); still no storage permission (uses MediaStore Downloads).
- `docs/image-preparation.md` updated with the pinned IPSW, implemented download flow and remaining plan.

### Changed — Material 3 Expressive-style UI

- Replaced the long single scrolling page with three compact bottom-navigation tabs: **iOS**, **Device**, **Terminal**.
- Material 3 dark color roles (tonal surfaces, primary/secondary/tertiary containers), pill buttons with ripple, tonal cards, rounded navigation indicator, heavier expressive titles, compact hero with side-by-side artwork.
- Less clutter: hero + actions + IPSW + Runtime fit on the iOS tab; device facts and bridges condensed from 22 rows to 16; safety card reduced to a short note; terminal moved to its own tab.
- Version 0.2.3 (versionCode 5).

## 0.2.2 — 2026-12-26

### CI

- `.github/workflows/ci.yml` now adds a `publish-ci` job: when the APK job runs successfully on `main` (push or manual dispatch), the release-signed APK is published to rolling prerelease tag `ci-latest` as `Hyper-iOS-ci.apk` + `.sha256` (and release metadata in the notes). PRs never publish.

### Changed

- **App icon:** mirrored horizontally (bite on the left) and changed into an original two-leaf fruit mark instead of a single-leaf silhouette, keeping the Xiaomi-style orange squircle background. App version 0.2.2 (versionCode 4).

## 0.2.1 — 2026-12-26

### Changed

- **App icon:** now a Xiaomi-style orange squircle with a white Apple silhouette instead of the "mi" mark; splash icon background matches the orange field. App version 0.2.1 (versionCode 3).

## 0.2.0 — 2026-12-26

iKernel runtime staging and app actions.

### Added

- **`scripts/install-runtime.sh`**: validates and installs an iDroid iKernel runtime package (directory or `.tar.gz`) into `/data/local/tmp/hyperios`: archive type/entry allowlist, `runtime.manifest`, `name=ikernel`, `arch=arm64`, 64-hex sha256 verified against `bin/ikernel`; restores the previous runtime on failure; installs `bin/hyperios-launch` and a default `config/ikernel.conf`.
- **`scripts/hyperios-launch`**: stage-only iKernel launcher. Strict `KEY=VALUE` config allowlist (no `eval`), validates guest root under the stage, starts `runtime/bin/ikernel --root image/root … /sbin/launchd`, records `logs/session.pid`, logs to `logs/ikernel.log`, forwards TERM/INT/HUP to the child, supports `--print`.
- **`.github/workflows/ikernel.yml`** (manual dispatch only): builds upstream iDroid iKernel at a chosen ref (default `v0.12.0`) with NDK 29 for arm64 Android, strips it, packages `bin/ikernel` + GPL license + source notice + `runtime.manifest`, and publishes/updates a `runtime-ikernel-<ref>` prerelease + artifact. No Apple files; never triggered by push/PR.
- **App (v0.2.0, versionCode 2)**: new **Runtime & session** card with **Initialize stage**, **Import runtime** (system document picker → app-private copy → validated stage install → readiness check), and **Return to HyperOS** (confirmed `SIGTERM` to verified recorded iKernel PID). `ScriptStore` now bundles `install-runtime.sh` and `hyperios-launch`.
- **`hyperios-ctl.sh`**: new `install-runtime PKG` command; `check` now requires `runtime/bin/ikernel`, `runtime/runtime.manifest`, `bin/hyperios-launch`, `image/manifest.json` and `image/root`; version 0.2.0.
- **Tests**: 73 offline checks including runtime install (dir + tar.gz), bad hash refusal, symlink archive refusal, path traversal refusal, launcher `--print`, and stage-only behavior.
- **Docs**: architecture/runtime/safety updated for the implemented runtime package, launcher contract, `ikernel.conf` keys and remaining hostlink/image-root gaps.

### Still missing

- `image/root` preparation from an iOS IPSW (`fwprep`) is not integrated. Requirement recorded: the IPSW is downloaded once into the phone's normal shared Download folder (`/storage/emulated/0/Download/`) and reused for image preparation/reset after size + SHA-256 verification, so resets never re-download it; see `docs/image-preparation.md`.
- Hostlink panel/audio/battery/Wi-Fi/Bluetooth relays and an Android foreground session service are not implemented; the app's Switch remains a gate and no iKernel session has been run on the Xiaomi 15 yet.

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
