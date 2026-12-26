# Hardware handoff plan — Xiaomi 15 (`dada`)

The goal is to let a hosted iOS guest use the Xiaomi 15's basic hardware — first display/touch/GPU, then **Wi-Fi, mobile data, Bluetooth** and the rest — while HyperOS keeps running underneath and can be restored in place.

Everything below is based on the measured probe in [`device/xiaomi-15-dada/probe.txt`](../device/xiaomi-15-dada/probe.txt) and [`facts.json`](../device/xiaomi-15-dada/facts.json). **A node or service being present is not proof a bridge works.** Status labels: `Node found` = probe confirmed the host device/service; `Bridge pending` = guest bridge not implemented/validated; `Never grabbed` = deliberate safety rule.

## Priority order

1. **Safe bring-up:** 2D display scanout + touch + return hook (no GPU, no radio).
2. **GPU acceleration:** `/dev/kgsl-3d0` + `/dev/udmabuf` → Turnip + `metal2vulkan`.
3. **Basic connectivity requested by the user:** **Wi-Fi**, **Bluetooth**, **mobile data** (dual SIM), then audio.
4. **Peripherals:** camera, sensors, GNSS, NFC, haptics, power/thermal polish.

## 1. Subsystem matrix

| Subsystem | Measured host facts | Target bridge | Open work / risks | Acceptance test |
| --- | --- | --- | --- | --- |
| **Display** | `card0-DSI-1` connected, connector 67, `1200x2670x120cmd`, modes 120/90/60/40/30/24 cmd, 520 dpi, backlight `panel0-backlight` max 8191; `msm_drm`/SDE | OneiOS display helper + DRM/KMS scanout (start 2D); 3× candidate = 400×890 pt | KMS arbitrary modes; first flip; tearing; brightness restore; notch/corner insets; 120 Hz pacing | Hosted guest produces a first frame, visible UI, clean return to HyperOS, brightness restored |
| **GPU** | `Adreno830v2`, `/dev/kgsl-3d0`, `/dev/dri/renderD128` (`msm_drm`), `/dev/udmabuf` 64 MiB/1024 runs, `/dev/dma_heap/system`, 160–1100 MHz, 14 OPPs | `virtio-gpu` → `drm2kgsl` → Turnip → `metal2vulkan`/NativeMetal; OneiOS s25 uses the same SM8750 Adreno 830 stack | KGSL allocation flags, 192 GiB-class GPU VA concerns from OneiOS s25, shader translation, thermal throttle defaults; `/dev/kgsl-3d0` alone proves nothing | 3D app renders, first KMS flip committed, frame counters, no GPU fault; compare 2D fallback |
| **Touch & keys** | `Xiaomi_Touch_Input_0` event7, `INPUT_PROP_DIRECT`, `EV=b`, `ABS=263800000000000`, `KEY=400000420…`; `gpio-keys` event0, `pmic_pwrkey` event1, `pmic_resin` event2; `uinput-xiaomi` event5 | Generic evdev capability discovery + touch coordinate mapping; side keys read-only for return chord | Axis ranges/orientation, edge swipes, palm rejection, multi-touch slots; never grab keys | Touch drags/edge swipes work in portrait/landscape; Vol Up+Down triggers return while HyperOS still receives keys |
| **Haptics** | `qcom-hv-haptics` event6, force-feedback; AIDL `IVibrator/default` + `/vibratorfeature` | evdev FF or AIDL vibrator bridge | Waveform mapping; intensity; no stuck vibration on return | Guest-triggered haptic pulse and clean stop on return |
| **Wi-Fi** | `wlan0`, `p2p0`, `wifi-aware0`; `/dev/wlan`; `/sys/class/ieee80211/phy0`; `cnss_pci` PCI `17CB:110E` (WCN785x-class); AIDL `IWifi/default`, `ISupplicant/default` | Prefer host Wi-Fi/supplicant bridge (OneiOS's AWDL/supplicant patterns) over a guest CNSS driver; expose network to guest via bridge | AIDL supplicant version (`ISupplicant` v3 in OneiOS notes), netns/connectivity model, DNS, hotspot/P2P; firmware ownership stays with HyperOS | Guest can browse via host `wlan0`, toggle Wi-Fi, survive disconnect/reconnect; HyperOS Wi-Fi still works after return |
| **Mobile data** | `rmnet_data0/1/2`, `rmnet_ipa0`, `r_rmnet_data0..3`; `/dev/smdcntl8`, `/dev/smd7/8/11`; `/dev/qrtr-tun`; AIDL radio `IRadioConfig`, `IRadioData`, `IRadioMessaging`, `IRadioModem`, `IRadioNetwork`, `IRadioSap`, `IRadioSim`, `IRadioVoice` for **slot1 and slot2**; **`CONFIG_QRTR` is not set** | OneiOS-style baseband bridge: AIDL radio on host side or QMI/QRTR transport to guest telephony; slot mapping for dual SIM | `CONFIG_QRTR=n` means the usual QRTR kernel transport is absent; `/dev/qrtr-tun` exists but no `/sys/bus/qrtr`; `/dev/smd*` route needs validation. Risk of modem state corruption → restrict to data-only first, never write NV partitions. HakiOS dada reports modem not started; OneiOS S24/S25 cellular still in progress; community "1xmxl" V97i reports data session still unconfirmed | Read SIM/operator, register, bring up data session, ping/browse; return leaves HyperOS radio working; no PIN submission |
| **Bluetooth** | AIDL `IBluetoothHci/default`, `IBluetoothAudioProviderFactory/default`, finder/lmp services; `/dev/rfkill`; rfkill names `bt_power`, `phy0`; `/sys/class/bluetooth` empty | Host HCI AIDL transport → guest Bluetooth stack (OneiOS H4/quirks work); BT audio provider for headsets | HCI AIDL vs HIDL on Android 17; controller quirks/LE features; `bt_power` rfkill sequencing; audio route | Adapter powers on, scan/pair, connect and transfer; audio route if attempted; toggle off/on and return cleanly |
| **Audio** | ALSA card 0 `sun-mtp-snd-card`, 66 `/dev/snd` nodes; AIDL `audio.core.IConfig`, `IModule` default/bluetooth/r_submix/usb; headset/button jack input events; HakiOS dada uses ADSP/AudioReach + **CS35L43** amplifiers | OneiOS AAudio/TinyALSA audio bridge, speaker + mic route; possibly CS35L43 init as in HakiOS | Amplifier init and ADSP state; audio crackle; mic route; headphone/USB switching | Speaker playback, volume keys, mic capture; no audio after return issues |
| **Camera** | AIDL `camera.provider.ICameraProvider/vendor_qti/0`; `/dev/video0,1,32,33`; `/dev/media0..2`, many subdevs | AIDL camera provider + NDK stream hooks (OneiOS `ICameraProvider` bridge) | Xiaomi camera HAL quirks, 4 cameras, buffer formats, privacy indicator | Rear/front still capture in guest; clean release of camera on return |
| **Sensors / GNSS / NFC** | AIDL `ISensors/default`, `IGnss/default`, `INfc/default`; `/sys/class/sensors` absent; `/dev/st21nfc`, `/dev/st54spi_gpio` | AIDL sensor bridge (accel/gyro/ALS/proximity), GNSS bridge, optional NFC | Sensor rates/units, rotation vector, ALS for auto-brightness, GNSS HAL readiness | Auto-rotate/brightness, location fix, optional NFC read |
| **Power & thermal** | `power_supply`: `battery`, `usb`, `wireless`, `ucsi-source-psy…`; 88 thermal zones (`cpu-*`, `gpuss-*`, `battery`, `charger_therm*`, etc.); typec `port0` | sysfs power-supply + AIDL `IHealth`; expose battery %, charging, thermal throttling; keep HyperOS headroom | Do not disable thermal control; do not lock all RAM; charging state consistency on return | Guest battery reporting matches host; charge/disconnect updates; return does not overheat or OOM HyperOS |
| **USB / Type-C** | `typec/port0` data_role `[host] device`, power_role `[source] sink`; AIDL `IUsb/default`, `IUsbGadget/default` | Optional ADB/USB gadget bridge; not needed for first boot | Role switching could break ADB; leave to HyperOS until late | ADB survives switch/return; no role wedging |

## 2. Connectivity in detail (the user's primary hardware requirement)

### Wi-Fi

- Host driver is `cnss_pci` (PCI `17CB:110E`) with `wlan0` and `/dev/wlan`; the Android framework owns firmware and regulatory state through AIDL `IWifi`/`ISupplicant`.
- A guest-side CNSS driver would fight HyperOS for firmware; the safe first design is a **host-mediated bridge**: host keeps the WCN785x firmware loaded and performs scans/associations/socket traffic, while the guest sees a network interface or virtual Wi-Fi device.
- OneiOS already carries both a supplicant path (`ISupplicant` v3 note from NoNameBuilder) and AWDL/AirDrop work; adapt those interfaces rather than writing a new kernel driver under temporary root.
- **Must verify:** AIDL `ISupplicant` version on HyperOS 4; whether a network namespace is needed for guest-only traffic; that HyperOS reconnects on return.

### Mobile data (dual SIM)

- All radio interfaces are **AIDL** (`android.hardware.radio.*`) for `slot1` and `slot2`; there is no HIDL `android.hardware.radio@1.x` radio service. A Samsung/HIDL-only bridge cannot work unchanged.
- The kernel has **`CONFIG_QRTR` not set**; `/dev/qrtr-tun` exists and `/dev/smd7/8/11`, `/dev/smdcntl8` are present. The OneiOS QRTR/QMUX path likely needs a tun-only or SMD transport adaptation on this firmware. This is the largest unknown for mobile data.
- Keep the first target **data-only** on one slot, never submit PINs, and never touch modemst/modem partitions (the probe records them only as names).
- `scripts/check-policy.sh` blocks block-device writes; the runtime must keep modem interactions at the IPC level.

### Bluetooth

- The framework service is AIDL `IBluetoothHci`; `/sys/class/bluetooth` is empty until the stack powers it, and `bt_power` is the rfkill name. Bridge HCI at the host service layer (or via `/dev/rfkill` sequencing), not by owning the controller in a guest kernel driver.
- Reuse OneiOS's H4/quirks knowledge (supported-commands masks, vendor events, LE handling) when the guest Bluetooth daemon starts talking to a Qualcomm controller.

## 3. Porting notes from Xiaomi 15 community work

- **[superboyyy/hakios-arm64e-dada](https://github.com/superboyyy/hakios-arm64e-dada)** boots iOS **bare metal** on the Xiaomi 15 using its own UEFI loader and a DSU partition. It reports CPU, home screen/touch, Adreno 830 Metal via `metal2vulkan` + Turnip, speaker path (ADSP/AudioReach/CS35L43), battery, and working Bluetooth; Wi-Fi, camera, HDR and modem are incomplete. It **requires an unlocked bootloader**, so it cannot be used directly here, and its kernel engine is not the iKernel path; only its hardware notes (bring-up order, amplifier/touch facts) are useful.
- **[7Night-kqx/UniXNU-dada](https://github.com/7Night-kqx/UniXNU-dada)** has board/DTS/UFS facts for `dada` (payload on `esp`, `linux` root on internal UFS); reading only, also UEFI/unlocked.
- **[1xmxl/xiaomi15-dada-ios26](https://github.com/1xmxl/xiaomi15-dada-ios26)** publishes Xiaomi 15 iOS 26 port notes including cellular/bridge experiments; they are bare-metal/unlocked and not directly applicable, but useful for knowing which modem paths are still unsolved.
- OneiOS's S25 record (`docs/s25.md` in OneiOS) confirms the SM8750 family shape for the bridges: Qualcomm Oryon (all P-class, slowest cores lent as E), Adreno 830 with 15 pwrlevels and `udmabuf` requirements. Only these hardware/bridge facts are carried over; OneiOS's XNU/Gunyah engine paths are not part of Hyper iOS.

## 4. Bridge acceptance checklist

For each subsystem, record on real hardware:

1. Host node/service and version the runtime opened.
2. Guest-visible device/service and the first successful operation.
3. Failure behavior when host service is busy or permission is denied.
4. Return-to-HyperOS result (display redraw, touch, Wi-Fi/BT/radio restored, no stuck haptics/audio).
5. Log excerpts with serial numbers, IMEI, MAC addresses and account data removed.

## 5. Display, GPU acceleration and "override Android" (iDroid iKernel plan)

### What "override Android" means on a locked bootloader

**A locked bootloader does NOT prevent UI takeover.** OneiOS runs its takeover on this same locked-bootloader/temp-root class of phone without flashing anything: it only **stops and restarts Android's userspace services for the session**. Its `session-mode=takeover` does:

- `setprop ctl.stop zygote` / `zygote_secondary`, then kills `system_server`/zygote once stopped; optionally stops `takeover-stops` services (`cameraserver`, `mediaextractor`, `media.tuner`, `perfmond`, `wificond`, …) to free RAM;
- stops `surfaceflinger` and the vendor composer (`vendor.qti.hardware.display.composer*`), then lets the session own DRM/KMS directly;
- takes the touchscreen exclusively via evdev while reading (never grabbing) side keys for the Volume Up+Down return;
- on return restarts composer → SurfaceFlinger → zygote/services (or relies on reboot) so HyperOS comes back in place, with no partition writes.

Your **HyperBoot** repository (the old HyperLineage link now redirects to `angelokimhui/HyperBoot`) proves the same pattern on this exact Xiaomi 15 + KernelSU setup: stop HyperOS zygote + SurfaceFlinger for the session, restart the vendor composer without HyperOS SurfaceFlinger, let the guest SurfaceFlinger own the screen, then restart HyperOS zygote/SurfaceFlinger on return. HyperBoot even keeps guest `/data` under `/data/local/tmp/hyperboot/guestdata` and uses a deadman reboot fallback. While the HyperOS framework is stopped there is **no HyperOS gesture interception** — that's why it works.

For Hyper iOS + iDroid iKernel there are two display routes:

1. **Hosted app surface (no service stops — interim):** keep HyperOS + SurfaceFlinger running, show iKernel frames in our full-screen SurfaceView. HyperOS gesture navigation/SystemUI still receive edge swipes and will fight the guest (what you noticed); this is only a bring-up step.
2. **Takeover (target):** stop HyperOS framework (`zygote`, `system_server`), optionally `takeover-stops`, stop `surfaceflinger` + composer, and run a **root-side host display/input relay** that connects to iKernel's panel link and presents frames directly through DRM/KMS while reading touchscreen evdev (`/dev/input/event7`) → `IDTC`/`IDKY`. iKernel stays userspace. Return stops iKernel/relay then restarts composer, SurfaceFlinger, zygote and services; a reboot always restores HyperOS. This is the OneiOS/HyperBoot equivalent and needs no unlocked bootloader or system/boot writes.

**Implemented in v0.5.0–0.5.1 and validated on-device:** `scripts/hyperios-takeover.sh` (selected with `takeover=1`, now the default in `config/ikernel.conf`) detaches into the root cgroup, starts iKernel, snapshots the current live panel calibration/HFC data, stops `zygote`/`system_server`, `surfaceflinger` and `vendor.qti.hardware.display.composer`, then runs the root relay `bin/hyperios-panel` (built from [`relay/hyperios-panel.c`](../relay/hyperios-panel.c), MIT). The relay takes DRM master, performs an atomic KMS modeset on connector 67 / CRTC 206 with a dual-SSPP split plane pair, attaches the demura skip-blending HFC planes and calibration properties, reads `IDFB` frames from iKernel's panel link, reads touch/volume/power evdev devices without grabbing them, and forwards `IDTM`+`IDTC`/`IDKY`. Return (`return.request` from the app, root `hyperios-ctl.sh return`, or Volume Up+Down held ~1.5 s) stops relay + iKernel tree (including ~250 forked guest processes) and restarts composer → SurfaceFlinger → zygote; if `system_server` + ActivityManager are not back within 90 s the supervisor reboots to restore HyperOS. On this phone `vendor.qti.hardware.display.composer` holds DRM master, so it must be stopped for the relay to become master. Four on-device test cycles confirmed display/touch/keys, aspect-matched geometry (`1170x2604@3` → 1200×2670), OLED demura/burn-in compensation via captured HFC planes, low-end brightness matching HyperOS, clean return (~2–8 s) and 0 leftover guest processes. Hosted (`takeover=0`) remains a legacy fallback.

### Layer 1 — software display + touch (first visible UI)

iDroid's iKernel does **not** write to DRM/KMS itself. It serves a hostlink panel socket (default `127.0.0.1:27042`, or `--panel-socket PATH`):

- On start iKernel sends `IDPW` (power/refresh), and frames as `IDFB` messages: `width`, `height`, then `width * height` RGBA pixels (see iDroid `kernel/hostlink.h` and `app/.../PanelLink.java`). With no GPU host it is the CoreAnimation software framebuffer path.
- The host client sends `IDTC` touch events, `IDKY` key events (volume/power/home), optional `IDCR` wheel and sensor messages back on the same connection.
- **Implemented in v0.4.0:** `PanelLinkClient.java` connects to `127.0.0.1:27042`, reads `IDFB` RGBA frames and `IDPW` power, sends `IDTM`+`IDTC` touch and `IDKY` volume keys; `SessionActivity` full-screen SurfaceView/buffer presents frames aspect-fitted from the guest display to the physical `1200x2670` panel and offers Return (button, Back, or Volume Up+Down hold) which runs `hyperios-ctl.sh return`. A Termux panel-link test captured the live iOS Home Screen at 1170×2532 from the running iKernel before the app view was wired. The default guest display is now `1170x2604@3` (390×868 pt), matching the Xiaomi 15 panel aspect (1200×2670) so the relay scales uniformly without stretching.
- This needs no GPU libraries and shows SpringBoard (software/CPU composition) on the Xiaomi 15; expect moderate FPS. In hosted mode there is still no foreground service/notification; takeover mode (v0.5.0) moves panel presentation and input into the detached root relay above.

### Layer 2 — GPU acceleration: Metal → Vulkan on Adreno 830

The GPU stack is the same family OneiOS uses on SM8750 and HakiOS uses on `dada` bare metal, adapted to the Android host:

```
iOS app → Metal → metal2vulkan (+ reims-vgpu protocol) → Vulkan → Mesa Turnip (freedreno)
        → /dev/kgsl-3d0 (KGSL) + /dev/udmabuf (64 MiB / 1024) + /dev/dma_heap/system
```

- iDroid ships this as a separate **GPU host** (`gpu-host`, `libvulkan_freedreno.so`, Turnip/Mesa, `metal2vulkan`/`reims-vgpu` libraries). iKernel is launched with `--gpu <unix socket>`; the GPU host answers Metal/IOGPU requests and submits rendered buffers back to iKernel, which still delivers final frames through the panel link above.
- The current Hyper iOS runtime package (`ikernel` + `fwprep`, from iDroid `beta`) is **CPU/2D only**: it does not include `gpu-host`, Turnip, `metal2vulkan` or `reims-vgpu`. Our launcher only passes `--gpu` when `config/ikernel.conf` sets `gpu=<socket>` and `runtime/bin/ikernel-gpuhost` exists (or the optional `gpu/bin/ikernel-gpuhost` payload is staged).
- The non-zero-copy 120 Hz path is opt-in while it is validated: create `$STAGE/logs/hio-fast-panel` to make `hyperios-panel` use guest-sized XRGB8888 (raw BGRA) triple-buffered dumb framebuffers, direct flat receive into mmap, SDE split-plane hardware scaling and nonblocking page-flip events. It sends the `IDPF` opt-in packet with the relay's framebuffer pitch in w[1]; a patched iDroid beta iKernel pads raw BGRA8 rows to that stride, sends `IDFR` frames received in one `read`, computes a fused NEON copy+cheap hash, and tunes the socket for large frames. Unpatched hosts or packed strides keep the `IDFB`/strided-`recvmsg` fallback. Without the flag the panel relay keeps the panel-sized CPU scaling path.
- **Build step:** extend the manual `ikernel-runtime` workflow to run iDroid's `scripts/gpu-sources.sh` + `scripts/build-gpu.sh` (Linux runner with NDK 29, Rust nightly pinned by iDroid, Mesa/Turnip cross-build) and package `bin/ikernel-gpuhost`, `lib/ikernel-gpu/**` (or the exact files iDroid's `runtime.manifest`/`install-runtime` allowlist expects) plus licenses. That is a larger, separate CI job.
- **Xiaomi 15 readiness:** `/dev/kgsl-3d0` (`Adreno830v2`, 160–1100 MHz), `/dev/udmabuf` (64 MiB, 1024 runs) and `/dev/dma_heap/system` are all present; `udmabuf` is the key requirement OneiOS's SM8750 path needed. Keep `gpu=auto`/2D fallback in config until the GPU host is staged and `--gpu` socket connects successfully.
- **Known risks from OneiOS SM8750 notes:** KGSL allocation flags/VA limits, Turnip shader translation, Adreno thermal pwrlevel resets, sync/fence handling, and keeping enough RAM for HyperOS to return.
- If the iDroid GPU host proves too limited, the fallback is to port OneiOS's `ikernel-gpuhost` + `metal2vulkan-rt` + Turnip package for the same SM8750/Adreno 830 target (OneiOS's S25 profile is the closest reference), while keeping OneOS-style stage/launcher contract.

### Layer 3 — takeover service-stop/restart and zero-copy present

- **Implemented in v0.5.0–0.5.1:** `scripts/hyperios-takeover.sh` stops `zygote`/`system_server`, `surfaceflinger` and the composer, starts `bin/hyperios-panel` (KMS atomic modeset, dumb framebuffers, aspect-preserving RGBA→XRGB8888 scaling, evdev input outside the guest, Volume Up+Down watcher) and restores composer → SurfaceFlinger → zygote on Return; the app process is allowed to die with zygote, so the supervisor runs detached (setsid + root cgroup) and iKernel/relay inherit that cgroup. `hyperios-ctl.sh return` writes `logs/return.request`; the relay writes the same on the volume chord. HyperBoot's `hb_switch.sh`/`hb_return.sh` were the Xiaomi 15 reference; OneiOS's `oneios_switch.sh`/`oneios_return.sh` were the reference for service-state handling, the volume watcher outside the guest, and the stop lock.
- **Why demura needed more than CRTC properties:** on SM8750 the SDE demura block validates `skip_planes[SB_PLANE_REAL]` in `__reg_dmav1_valid_hfc_en_cfg` and only sets the HFC correction enable bit when a `blend_op=skip_blending` plane carries the HFC correction buffer (real SSPP DMA3 plane 153 + SmartDMA virtual plane 178 on the test phone, 256×2670 ARGB8888). Re-applying `SDE_DEMURA_INIT_CFG_V3` alone therefore left demura off. Before stopping composer the supervisor now snapshots the live CRTC calibration props (`calib.bin`), the active HFC framebuffer and both skip-blending plane descriptors (`hfc.bin`), and logs SHA-256 provenance including the current `/mnt/vendor/persist/display/demura_config_*` hash plus `changed_since_last` (`demura.previous`). That snapshot is **pulled fresh every takeover** (nothing is hardcoded/cached across sessions, stale snapshots are removed at start), so future HyperOS updates, panel swaps or anti-aging recalibration are picked up automatically on the next takeover. The relay creates its own HFC framebuffer, attaches both skip-blending planes and the calibration props in the **same attach commit** (so `_sde_crtc_atomic_begin` fills `skip_blend_planes` before `sde_cp_crtc_apply_properties` runs), and falls back to a plain attach if rejected. Inside a takeover composer is stopped, so the snapshot is static for that session; anti-aging runs again once HyperOS is back.
- **Brightness:** `IDPW` carries CoreBrightness's 16.16 slider + 1; the relay maps it with a gamma-2.0 curve to `/sys/class/backlight/panel0-backlight/brightness` (floor 8/8191, initial 30%), matching HyperOS's ~1.8-gamma brightness curve and ~7/8191 dim minimum (the old linear mapping with a 5% floor was much brighter at the low end). Power-off sets backlight 0; on wake the relay reuses the last known slider if `IDPW` arrives with slider 0, falling back to 30%, so the lock screen is visible after sleep.
- **Lock screen / sleep:** iDroid's fwprep defaults an iPhone root to no lock screen by writing `SBDontLockEver=true` in `private/var/Managed Preferences/mobile/com.apple.springboard.plist`, which makes iOS stay on the Home Screen (no auto-lock and the side button does not lock). The Hyper iOS stage root removes that managed-preference override (original backed up in `$STAGE/logs/root-springboard-managed-before-lockscreen.bak`) so auto-lock, side-button sleep and wake-to-lock-screen work; delete the file again after an `image/root` reset, or run `runtime/bin/fwprep job -root "$STAGE/image/root" -lockscreen yes`.
- **Validated and still to improve:** the HFC demura commit, aspect-matched 1170×2604 output, gamma-2.0 brightness curve/minimum floor, touch/keys, chord return and full process cleanup have been verified on-device (final test: `calib=yes hfc=yes`, HFC fb 256×2670 with skip planes 153/178, no demura kernel errors). After a crash/reboot from iOS, stale `takeover.session`/`takeover.pid`/`session.pid` markers are self-healed by `check`/`switch`/`return`/takeover `status` only when the recorded supervisor is dead and HyperOS UI services (`zygote`, `surfaceflinger`, composer, `system_server`) are verified running; a live session is never touched. Remaining polish: non-blocking output-fence/RETIRE_FENCE frame pacing and zero-copy buffers, `IDPW` power-off/refresh handling, optional `takeover-stops` service trimming, and refreshing the demura snapshot during a session (currently pulled fresh at every takeover start; anti-aging runs while HyperOS is active). Earlier live KMS bring-up left the screen black until a manual reboot, so the supervisor keeps restore waits + automatic 90 s fallback reboot; logs are in `$STAGE/logs/{takeover,panel}.log`.
- The app-level SurfaceView path remains the default hosted bring-up mode (power, touch, screenshots) but is not gesture-free takeover.
- Never flash or modify system/boot/vendor/product/odm partitions in any mode.
