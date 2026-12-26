#!/bin/sh
# SPDX-License-Identifier: MIT
# shellcheck disable=SC2012,SC2013,SC2046,SC2086
# Hyper iOS temporary HyperOS takeover supervisor for Xiaomi 15 (dada).
#
# Stops HyperOS's framework (zygote/system_server/SystemUI), SurfaceFlinger and the display
# composer for the duration of an iKernel session, then runs the root-side panel relay
# (hyperios-panel) which owns DRM/KMS + evdev and presents iKernel's frames directly.
# On Return (app request, root console request, or Volume Up + Volume Down held ~1.5 s) it
# stops iKernel and restarts composer -> SurfaceFlinger -> zygote so HyperOS comes back.
#
# This only stops/starts userspace services, writes inside the stage, and temporarily raises
# the CPU cpufreq minimum-frequency floors while the guest session runs (original values
# restored before HyperOS starts); GPU frequency stays on the stock governor. It never
# flashes, remounts or writes a system/boot/vendor/product/odm partition. A reboot always
# restores HyperOS. A restore that does not bring system_server/activity back within 90 s
# triggers a reboot fallback as a last resort.
#
# Usage:
#   hyperios-takeover.sh start     Start a detached takeover session (returns immediately)
#   hyperios-takeover.sh return    Ask the session to restore HyperOS (or recover a dead one)
#   hyperios-takeover.sh status    Print session state
#   hyperios-takeover.sh run       Internal: foreground supervisor (started detached)

set -u

VERSION="0.1.0"
DEFAULT_STAGE="/data/local/tmp/hyperios"
STAGE="${HYPERIOS_STAGE:-$DEFAULT_STAGE}"
SELF_DIR=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
SELF="$SELF_DIR/$(basename -- "$0")"
PATH="/system/bin:/system/xbin:/vendor/bin:${PATH:-/usr/bin:/bin}"
export PATH
LC_ALL=C
export LC_ALL

say() { printf '%s\n' "$*"; }
log() { printf '%s %s\n' "$(date +%H:%M:%S 2>/dev/null || echo '--:--:--')" "$*"; }
refuse() { printf 'hyperios-takeover: refused: %s\n' "$*" >&2; exit 2; }

validate_stage() {
  case "$STAGE" in
    "") refuse "empty stage path" ;;
    /*) ;;
    *) refuse "stage must be an absolute path" ;;
  esac
  while [ "${STAGE%/}" != "$STAGE" ] && [ "$STAGE" != "/" ]; do
    STAGE=${STAGE%/}
  done
  case "/$STAGE/" in
    *"/../"*|*"/./"*) refuse "stage path must not contain . or .." ;;
  esac
  if [ "$STAGE" != "$DEFAULT_STAGE" ]; then
    [ "${HYPERIOS_ALLOW_CUSTOM_STAGE:-0}" = "1" ] ||
      refuse "custom stage requires HYPERIOS_ALLOW_CUSTOM_STAGE=1 (default: $DEFAULT_STAGE)"
  fi
  case "$STAGE" in
    /|/system|/system/*|/vendor|/vendor/*|/product|/product/*|/odm|/odm/*|/boot|/boot/*|/init_boot|/init_boot/*|/vendor_boot|/vendor_boot/*|/dev|/dev/*|/proc|/proc/*|/sys|/sys/*|/apex|/apex/*|/metadata|/metadata/*|/data/misc|/data/misc/*|/data/adb|/data/adb/*|/data/system|/data/system/*|/data/app|/data/app/*|/data/dalvik-cache|/data/dalvik-cache/*)
      refuse "stage may not point at a system, boot or device path: $STAGE" ;;
  esac
  if [ -L "$STAGE" ]; then
    refuse "stage must not be a symlink: $STAGE"
  fi
}

sha256_of() {
  if [ ! -f "$1" ]; then
    printf 'missing\n'
    return 0
  fi
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" 2>/dev/null | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" 2>/dev/null | awk '{print $1}'
  else
    printf 'unavailable\n'
  fi
}

config_get() {
  _key=$1
  _def=$2
  _conf="$STAGE/config/ikernel.conf"
  if [ -r "$_conf" ]; then
    _val=$(sed -n "s/^$_key=//p" "$_conf" 2>/dev/null | head -n 1)
    if [ -n "$_val" ]; then
      printf '%s\n' "$_val"
      return 0
    fi
  fi
  printf '%s\n' "$_def"
}

# Recursively collect descendants of $1 into the global TREE string (space-separated PIDs).
collect_tree() {
  _p=$1
  case "$_p" in ''|*[!0-9]*) return 0 ;; esac
  case " ${TREE:-} " in *" $_p "*) return 0 ;; esac
  TREE="${TREE:-} $_p"
  for _c in $(cat "/proc/$_p/task/$_p/children" 2>/dev/null); do
    collect_tree "$_c"
  done
}

stop_process_tree() {
  [ -n "${TREE:-}" ] || return 0
  for _p in $TREE; do kill -TERM "$_p" 2>/dev/null || true; done
  sleep 0.5
  for _p in $TREE; do kill -KILL "$_p" 2>/dev/null || true; done
}

# PIDs whose executable is this stage's iKernel binary. iKernel forks all guest processes
# without exec (their comm changes to launchd/backboardd/SpringBoard, argv[0] and /proc/pid/exe
# stay the iKernel path), and they may be children of worker threads rather than the main
# pid's children list, so /proc/*/exe is the reliable way to find every one.
scan_ikernel_pids() {
  ls -l /proc/[0-9]*/exe 2>/dev/null |
    awk -v target="$STAGE/runtime/bin/ikernel" '$NF == target { split($(NF-2), a, "/"); print a[3] }'
}

stop_ikernel() {
  TREE=""
  if [ -n "${IK_LAUNCH_PID:-}" ]; then
    collect_tree "$IK_LAUNCH_PID"
  fi
  _ik=""
  if [ -r "$STAGE/logs/session.pid" ]; then
    _ik=$(tr -d ' \t\r\n' < "$STAGE/logs/session.pid" 2>/dev/null || true)
  fi
  case "$_ik" in
    ''|*[!0-9]*) ;;
    *)
      if [ -r "/proc/$_ik/cmdline" ] &&
         tr '\0' ' ' < "/proc/$_ik/cmdline" 2>/dev/null | grep -qE 'hyperios|ikernel'; then
        collect_tree "$_ik"
      fi
      ;;
  esac
  for _p in $(scan_ikernel_pids); do
    case " ${TREE:-} " in *" $_p "*) ;; *) collect_tree "$_p" ;; esac
  done
  if [ -n "${TREE:-}" ]; then
    log "stopping iKernel process tree:${TREE}"
    stop_process_tree
  fi
  # Catch anything that forked or respawned while the first sweep was stopping.
  _left=$(scan_ikernel_pids)
  if [ -n "$_left" ]; then
    log "stopping remaining iKernel processes:${_left}"
    for _p in $_left; do kill -KILL "$_p" 2>/dev/null || true; done
  fi
  if [ -n "${IK_LAUNCH_PID:-}" ]; then
    kill -KILL "$IK_LAUNCH_PID" 2>/dev/null || true
    wait "$IK_LAUNCH_PID" 2>/dev/null || true
    IK_LAUNCH_PID=""
  fi
  rm -f "$STAGE/logs/session.pid" "$STAGE/logs/calib.bin" "$STAGE/logs/hfc.bin" \
    "$STAGE/logs/battery.sock" "$STAGE/logs/gpu.sock" 2>/dev/null || true
}

# Optional runtime-only CPU performance floors while the guest session owns the display.
# GPU frequency stays under the stock msm-adreno-tz governor. Original CPU values are saved
# under $STAGE/logs and restored before HyperOS starts; maximums and thermal controls stay
# untouched.
BOOST_STATE="$STAGE/logs/boost.state"
CPU_POLICY0="/sys/devices/system/cpu/cpufreq/policy0"
CPU_POLICY6="/sys/devices/system/cpu/cpufreq/policy6"

boost_save_node() {
  _bn=$1
  [ -w "$_bn" ] || return 0
  grep -Fq "$_bn=" "$BOOST_STATE" 2>/dev/null && return 0
  printf '%s=%s\n' "$_bn" "$(cat "$_bn" 2>/dev/null || true)" >> "$BOOST_STATE"
}

boost_write() {
  _bw_node=$1
  _bw_val=$2
  _bw_label=$3
  if [ -w "$_bw_node" ] && printf '%s\n' "$_bw_val" > "$_bw_node" 2>/dev/null; then
    log "boost: $_bw_label=$_bw_val"
  else
    log "boost: $_bw_label write failed ($_bw_node)"
  fi
}

boost_apply() {
  [ -f "$BOOST_STATE" ] && boost_restore
  : > "$BOOST_STATE" 2>/dev/null || { log "boost: cannot create $BOOST_STATE"; return 0; }
  boost_save_node "$CPU_POLICY0/scaling_min_freq"
  boost_save_node "$CPU_POLICY6/scaling_min_freq"
  boost_write "$CPU_POLICY0/scaling_min_freq" 2400000 "cpu0_min_freq"
  boost_write "$CPU_POLICY6/scaling_min_freq" 3072000 "cpu6_min_freq"
}

boost_restore() {
  [ -f "$BOOST_STATE" ] || return 0
  while IFS='=' read -r _br_node _br_val; do
    [ -n "$_br_node" ] && [ -n "$_br_val" ] || continue
    [ -w "$_br_node" ] || continue
    printf '%s\n' "$_br_val" > "$_br_node" 2>/dev/null || true
  done < "$BOOST_STATE"
  rm -f "$BOOST_STATE" 2>/dev/null || true
  log "boost: restored original CPU frequency floors"
}

# Keep the live Wi-Fi association across framework shutdown. HyperOS's wpa_supplicant is an
# AIDL service that terminates when its client (system_server) dies, deauthing wlan0; pause it
# before stopping zygote so the kernel association, route and DNS stay up for the guest, then
# release it before HyperOS restarts its framework.
pause_wpa_supplicant() {
  _wf="$STAGE/logs/wpa.paused"
  rm -f "$_wf" 2>/dev/null || true
  _paused=""
  for _wp in $(pidof wpa_supplicant 2>/dev/null); do
    case "$_wp" in ''|*[!0-9]*) continue ;; esac
    if [ -r "/proc/$_wp/cmdline" ] &&
       tr '\0' ' ' < "/proc/$_wp/cmdline" 2>/dev/null | grep -q 'wpa_supplicant'; then
      if kill -STOP "$_wp" 2>/dev/null; then
        printf '%s\n' "$_wp" >> "$_wf" 2>/dev/null || true
        _paused="${_paused:+$_paused }$_wp"
      fi
    fi
  done
  if [ -n "$_paused" ]; then
    chmod 600 "$_wf" 2>/dev/null || true
    log "wifi: paused wpa_supplicant ($_paused) to preserve wlan0 association"
  else
    log "wifi: no wpa_supplicant to pause"
  fi
}

release_wpa_supplicant() {
  _wf="$STAGE/logs/wpa.paused"
  [ -f "$_wf" ] || return 0
  _released=0
  while IFS= read -r _wp; do
    case "$_wp" in ''|*[!0-9]*) continue ;; esac
    if [ -r "/proc/$_wp/cmdline" ] &&
       tr '\0' ' ' < "/proc/$_wp/cmdline" 2>/dev/null | grep -q 'wpa_supplicant'; then
      kill -CONT "$_wp" 2>/dev/null || true
      sleep 0.1
      kill -TERM "$_wp" 2>/dev/null || true
      sleep 0.2
      kill -KILL "$_wp" 2>/dev/null || true
      _released=1
    fi
  done < "$_wf"
  rm -f "$_wf" 2>/dev/null || true
  if [ "$_released" = 1 ]; then
    log "wifi: released paused wpa_supplicant"
  fi
  return 0
}

# Start composer -> SurfaceFlinger -> zygote and wait for ActivityManager. Used by both the
# live supervisor and dead-supervisor recovery.
start_hyperos_ui() {
  boost_restore
  release_wpa_supplicant
  log "starting HyperOS display/framework services"
  setprop ctl.start vendor.qti.hardware.display.composer 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 50 ]; do
    [ "$(getprop init.svc.vendor.qti.hardware.display.composer 2>/dev/null)" = running ] && break
    sleep 0.2
    _i=$((_i + 1))
  done
  sleep 1
  setprop ctl.start surfaceflinger 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 50 ]; do
    if [ "$(getprop init.svc.surfaceflinger 2>/dev/null)" = running ] && pidof surfaceflinger >/dev/null 2>&1; then
      break
    fi
    sleep 0.2
    _i=$((_i + 1))
  done
  sleep 1
  # A stopped/started zygote does not run zygote's init `onrestart` hooks. Without restarting
  # netd here, its DNS resolver keeps the previous system_server's one-shot state and the new
  # system_server dies in ConnectivityService ("Already called by AID_SYSTEM"), adding a
  # system_server_crash to DropBox; repeated takeovers then make RescueParty boot recovery's
  # prompt-and-wipe screen. Mirror zygote's onrestart services before starting zygote.
  log "restarting init services from zygote's onrestart (netd, wificond, media, ...)"
  for _svc in audioserver cameraserver media; do
    setprop ctl.restart "$_svc" 2>/dev/null || true
  done
  if [ "$(getprop init.svc.media.tuner 2>/dev/null)" = running ]; then
    setprop ctl.restart media.tuner 2>/dev/null || true
  fi
  setprop ctl.restart netd 2>/dev/null || true
  setprop ctl.restart wificond 2>/dev/null || true
  setprop ctl.restart vendor.ipacm 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 50 ]; do
    [ "$(getprop init.svc.netd 2>/dev/null)" = running ] && break
    sleep 0.2
    _i=$((_i + 1))
  done
  sleep 0.5
  # A stopped/started zygote runs system_server's CrashRecoveryModule again without a
  # kernel reboot, so PackageWatchdog.noteBoot() sees another "boot" inside the same
  # uptime window. Once a previous session left its observer mitigation count nonzero,
  # the next noteBoot() would trigger boot-loop mitigation and RecoverySystem's
  # prompt-and-wipe-data (RescueParty). Reset only the volatile crash-recovery window
  # and counters before starting zygote; the module then performs its own normal
  # observer-count reset (and writes its metadata) without any persistent change.
  setprop crashrecovery.boot_mitigation_start -3600001 2>/dev/null || true
  setprop crashrecovery.rescue_boot_count 0 2>/dev/null || true
  setprop crashrecovery.rescue_boot_start 0 2>/dev/null || true
  setprop crashrecovery.attempting_reboot false 2>/dev/null || true
  setprop crashrecovery.attempting_factory_reset false 2>/dev/null || true
  setprop ctl.start zygote 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 50 ]; do
    [ "$(getprop init.svc.zygote 2>/dev/null)" = running ] && break
    sleep 0.2
    _i=$((_i + 1))
  done
  echo hyperios-takeover > /sys/power/wake_unlock 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 90 ]; do
    sleep 1
    _i=$((_i + 1))
    if pidof system_server >/dev/null 2>&1 &&
       timeout 3 service check activity 2>/dev/null | grep -q 'found'; then
      log "HyperOS is back (system_server + activity ready after ${_i}s)"
      return 0
    fi
  done
  return 1
}

SESSION_FILE="$STAGE/logs/takeover.session"
PID_FILE="$STAGE/logs/takeover.pid"
RETURN_FILE="$STAGE/logs/return.request"
OK_FILE="$STAGE/logs/display_ok"
LOG_FILE="$STAGE/logs/takeover.log"
PANEL_LOG="$STAGE/logs/panel.log"

tprop() { "${HYPERIOS_GETPROP:-getprop}" "$1" 2>/dev/null || true; }
pidof_ok() {
  _pidof_cmd="${HYPERIOS_PIDOF:-pidof}"
  command -v "$_pidof_cmd" >/dev/null 2>&1 || return 1
  "$_pidof_cmd" "$1" >/dev/null 2>&1
}

takeover_supervisor_alive() {
  [ -f "$PID_FILE" ] || return 1
  _sup=$(tr -d ' \t\r\n' < "$PID_FILE" 2>/dev/null || true)
  case "$_sup" in ''|*[!0-9]*) return 1 ;; esac
  kill -0 "$_sup" 2>/dev/null || return 1
  [ -r "/proc/$_sup/cmdline" ] || return 1
  tr '\0' ' ' < "/proc/$_sup/cmdline" 2>/dev/null | grep -q 'hyperios-takeover' || return 1
  return 0
}

session_pid_live() {
  [ -f "$STAGE/logs/session.pid" ] || return 1
  _sp=$(tr -d ' \t\r\n' < "$STAGE/logs/session.pid" 2>/dev/null || true)
  case "$_sp" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "/proc/$_sp/cmdline" ] || return 1
  tr '\0' ' ' < "/proc/$_sp/cmdline" 2>/dev/null | grep -qE 'hyperios|ikernel' || return 1
  return 0
}

# True only when HyperOS's framework and display services are verifiably running.
hyperos_ui_running() {
  [ "$(tprop init.svc.zygote)" = "running" ] || return 1
  [ "$(tprop init.svc.surfaceflinger)" = "running" ] || return 1
  [ "$(tprop init.svc.vendor.qti.hardware.display.composer)" = "running" ] || return 1
  pidof_ok system_server || return 1
  return 0
}

# Clear leftover takeover/session markers only when the supervisor is gone and
# HyperOS is verifiably running (e.g. after a reboot from a crashed iOS session).
# Sets STALE_CLEARED=1 when a file was removed. Never touches a live session.
cleanup_stale_session() {
  STALE_CLEARED=0
  _present=0
  for _f in "$SESSION_FILE" "$PID_FILE" "$RETURN_FILE" "$OK_FILE" "$STAGE/logs/session.pid" "$STAGE/logs/wpa.paused"; do
    [ -e "$_f" ] && _present=1
  done
  [ "$_present" = 1 ] || return 0
  if takeover_supervisor_alive; then return 1; fi
  if ! hyperos_ui_running; then return 1; fi
  for _f in "$SESSION_FILE" "$PID_FILE" "$RETURN_FILE" "$OK_FILE"; do
    if [ -e "$_f" ]; then
      rm -f "$_f" 2>/dev/null && STALE_CLEARED=1
    fi
  done
  if ! session_pid_live; then
    for _f in "$STAGE/logs/session.pid" "$STAGE/logs/battery.sock" "$STAGE/logs/gpu.sock" "$STAGE/logs/wpa.paused"; do
      if [ -e "$_f" ]; then
        rm -f "$_f" 2>/dev/null && STALE_CLEARED=1
      fi
    done
  fi
  for _f in "$SESSION_FILE" "$PID_FILE"; do
    [ -e "$_f" ] && return 1
  done
  return 0
}

check_target() {
  _dev=$(getprop ro.product.device 2>/dev/null || true)
  [ "$_dev" = "dada" ] || refuse "this takeover targets Xiaomi 15 (dada); found '${_dev:-unknown}'"
  [ -e /dev/dri/card0 ] || refuse "missing /dev/dri/card0 (DRM/KMS not available on this kernel)"
}

cmd_start() {
  validate_stage
  check_target
  [ "$(id -u 2>/dev/null || echo 1)" = 0 ] || refuse "takeover start requires root (temporary root is enough)"
  [ -x "$STAGE/bin/hyperios-launch" ] || refuse "missing launcher: $STAGE/bin/hyperios-launch (install the iKernel runtime first)"
  [ -x "$STAGE/bin/hyperios-panel" ] || refuse "missing panel relay: $STAGE/bin/hyperios-panel (update the iKernel runtime package)"
  [ -d "$STAGE/image/root" ] || refuse "missing iOS image root: $STAGE/image/root"
  [ -f "$STAGE/image/manifest.json" ] || refuse "missing iOS image manifest: $STAGE/image/manifest.json"
  _psock=$(config_get panel_socket '')
  [ -z "$_psock" ] || refuse "takeover relay uses the TCP panel port; unset panel_socket in $STAGE/config/ikernel.conf"
  mkdir -p "$STAGE/logs" || refuse "cannot create stage logs directory"
  [ -L "$STAGE/logs" ] && refuse "stage logs directory must not be a symlink"

  if [ -f "$SESSION_FILE" ] || [ -f "$PID_FILE" ]; then
    _old=$(tr -d ' \t\r\n' < "$PID_FILE" 2>/dev/null || true)
    if takeover_supervisor_alive; then
      refuse "a takeover session is already active (pid $_old); Return to HyperOS first"
    fi
    if cleanup_stale_session; then
      [ "$STALE_CLEARED" = 1 ] && say "takeover=stale-cleared (supervisor gone; HyperOS verified running)"
    else
      refuse "a stale takeover session marker exists; run hyperios-ctl.sh return first to restore HyperOS"
    fi
  fi
  _ik=""
  if [ -r "$STAGE/logs/session.pid" ]; then
    _ik=$(tr -d ' \t\r\n' < "$STAGE/logs/session.pid" 2>/dev/null || true)
  fi
  if [ -n "$_ik" ] && [ -r "/proc/$_ik/cmdline" ] &&
     tr '\0' ' ' < "/proc/$_ik/cmdline" 2>/dev/null | grep -qE 'hyperios|ikernel'; then
    refuse "an iKernel session is already running (pid $_ik); return to HyperOS first"
  fi
  # Short automated switch/return cycles close together can make RescueParty boot recovery's
  # prompt-and-wipe screen. Block only rapid back-to-back takeovers (3 minutes), not normal use.
  _cooldown_s=180
  _cool_file="$STAGE/logs/takeover.last"
  if [ "${HYPERIOS_ALLOW_RAPID_SWITCH:-0}" != "1" ] && [ -r "$_cool_file" ]; then
    _last=$(tr -d ' \t\r\n' < "$_cool_file" 2>/dev/null || true)
    case "$_last" in
      ''|*[!0-9]*) ;;
      *)
        _now=$(date +%s 2>/dev/null || echo 0)
        if [ "$_now" -gt 0 ] && [ "$_now" -ge "$_last" ] && [ $((_now - _last)) -lt "$_cooldown_s" ]; then
          refuse "takeover cooldown: last takeover was $((_now - _last))s ago; wait $((_cooldown_s - (_now - _last)))s (override with HYPERIOS_ALLOW_RAPID_SWITCH=1)"
        fi
        ;;
    esac
  fi
  rm -f "$RETURN_FILE" "$OK_FILE" "$STAGE/logs/display_ok" "$STAGE/logs/calib.bin" "$STAGE/logs/hfc.bin" 2>/dev/null || true
  date +%s > "$_cool_file" 2>/dev/null || true

  _setsid=$(command -v setsid 2>/dev/null || true)
  [ -n "$_setsid" ] || _setsid=/system/bin/setsid
  [ -x "$_setsid" ] || refuse "setsid is not available"

  if command -v setsid >/dev/null 2>&1; then
    HYPERIOS_STAGE="$STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE="${HYPERIOS_ALLOW_CUSTOM_STAGE:-0}" \
      setsid sh "$SELF" run </dev/null >>"$LOG_FILE" 2>&1 &
  else
    HYPERIOS_STAGE="$STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE="${HYPERIOS_ALLOW_CUSTOM_STAGE:-0}" \
      "$_setsid" sh "$SELF" run </dev/null >>"$LOG_FILE" 2>&1 &
  fi
  _i=0
  while [ "$_i" -lt 30 ] && [ ! -f "$SESSION_FILE" ]; do
    sleep 0.1
    _i=$((_i + 1))
  done
  if [ -f "$SESSION_FILE" ]; then
    say "takeover=started (HyperOS UI pauses after a short delay; hold Volume Up + Volume Down to return, or reboot)"
    say "takeover log: $LOG_FILE"
    return 0
  fi
  say "takeover=start-failed (see $LOG_FILE)"
  tail -n 5 "$LOG_FILE" 2>/dev/null || true
  return 1
}

stop_aux_pid() {
  _ap_pid=$1
  [ -n "$_ap_pid" ] || return 0
  kill -TERM "$_ap_pid" 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 20 ] && kill -0 "$_ap_pid" 2>/dev/null; do
    sleep 0.1
    _i=$((_i + 1))
  done
  kill -KILL "$_ap_pid" 2>/dev/null || true
  wait "$_ap_pid" 2>/dev/null || true
}

# Stage the runtime's guest-side helpers into image/root before iKernel starts:
# speaker HAL plug-in, DNS + cellular daemons, camera provider/zoom shim. Then
# let fwprep refresh its own launchd jobs and the D27 camera profile.
sync_guest_files() {
  _root="$STAGE/image/root"
  _guest="$STAGE/runtime/share/guest"
  [ -d "$_root" ] || return 0
  [ -d "$_guest" ] || { log "guest helpers not packaged in runtime; skipping"; return 0; }
  if [ -f "$_guest/audio/iDroidAudio.driver/iDroidAudio" ]; then
    _hal="$_root/Library/Audio/Plug-Ins/HAL/iDroidAudio.driver"
    mkdir -p "$_hal" 2>/dev/null || true
    cp -f "$_guest/audio/iDroidAudio.driver/iDroidAudio" "$_hal/iDroidAudio.new" 2>/dev/null &&
      chmod 755 "$_hal/iDroidAudio.new" &&
      mv -f "$_hal/iDroidAudio.new" "$_hal/iDroidAudio" &&
      log "guest audio HAL staged"
    if [ -f "$_guest/audio/iDroidAudio.driver/Info.plist" ]; then
      cp -f "$_guest/audio/iDroidAudio.driver/Info.plist" "$_hal/Info.plist.new" 2>/dev/null &&
        chmod 644 "$_hal/Info.plist.new" &&
        mv -f "$_hal/Info.plist.new" "$_hal/Info.plist"
    fi
  fi
  mkdir -p "$_root/usr/libexec" 2>/dev/null || true
  for _gd in idroid-dns idroid-cellular; do
    if [ -f "$_guest/daemons/$_gd" ]; then
      cp -f "$_guest/daemons/$_gd" "$_root/usr/libexec/$_gd.new" 2>/dev/null &&
        chmod 755 "$_root/usr/libexec/$_gd.new" &&
        mv -f "$_root/usr/libexec/$_gd.new" "$_root/usr/libexec/$_gd" &&
        log "guest daemon staged: $_gd"
    fi
  done
  if [ -f "$_guest/camera/idroid-camera-zoom.dylib" ]; then
    cp -f "$_guest/camera/idroid-camera-zoom.dylib" "$_root/usr/libexec/idroid-camera-zoom.dylib.new" 2>/dev/null &&
      chmod 755 "$_root/usr/libexec/idroid-camera-zoom.dylib.new" &&
      mv -f "$_root/usr/libexec/idroid-camera-zoom.dylib.new" "$_root/usr/libexec/idroid-camera-zoom.dylib" &&
      log "guest camera zoom shim staged"
  fi
  if [ -x "$STAGE/runtime/bin/fwprep" ]; then
    if "$STAGE/runtime/bin/fwprep" job -root "$_root" -lockscreen yes >> "$STAGE/logs/fwprep-job.log" 2>&1; then
      log "fwprep job refreshed guest daemon jobs"
    else
      log "warning: fwprep job failed (see logs/fwprep-job.log)"
    fi
    if [ -f "$_guest/camera/ISP.mediacapture" ] && [ -x "$STAGE/bin/hyperios-hostlinks" ]; then
      _caps="$STAGE/logs/camera-capabilities.json"
      if "$STAGE/bin/hyperios-hostlinks" --camera-capabilities "$_caps" >> "$STAGE/logs/camera.log" 2>&1; then
        if "$STAGE/runtime/bin/fwprep" camera "$_root" "$_guest/camera/ISP.mediacapture" "$_caps" >> "$STAGE/logs/camera.log" 2>&1; then
          log "camera provider profile staged"
        else
          log "warning: fwprep camera failed (see logs/camera.log)"
        fi
      else
        log "warning: camera capabilities enumeration failed (see logs/camera.log)"
      fi
    fi
  fi
  rm -f "$STAGE/logs/cellular.bin" 2>/dev/null || true
}

restore_hyperos() {
  log "restoring HyperOS..."
  boost_restore
  rm -f "$RETURN_FILE" 2>/dev/null || true
  if [ -n "${AUDIO_PID:-}" ]; then
    stop_aux_pid "$AUDIO_PID"
    AUDIO_PID=""
  fi
  if [ -n "${NET_PID:-}" ]; then
    stop_aux_pid "$NET_PID"
    NET_PID=""
  fi
  if [ -n "${CAMERA_PID:-}" ]; then
    stop_aux_pid "$CAMERA_PID"
    CAMERA_PID=""
  fi
  rm -f "$STAGE/image/camera.sock" "$STAGE/image/volume.sock" "$STAGE/image/network-v4" "$STAGE/image/network-dns" 2>/dev/null || true
  if [ -n "${BATTERY_PID:-}" ]; then
    kill -TERM "$BATTERY_PID" 2>/dev/null || true
    sleep 0.2
    kill -KILL "$BATTERY_PID" 2>/dev/null || true
    wait "$BATTERY_PID" 2>/dev/null || true
    BATTERY_PID=""
  fi
  if [ -n "${RELAY_PID:-}" ]; then
    kill -TERM "$RELAY_PID" 2>/dev/null || true
    sleep 0.3
    kill -KILL "$RELAY_PID" 2>/dev/null || true
    wait "$RELAY_PID" 2>/dev/null || true
    RELAY_PID=""
  fi
  stop_ikernel
  if [ -n "${GPU_PID:-}" ]; then
    kill -TERM "$GPU_PID" 2>/dev/null || true
    _i=0
    while [ "$_i" -lt 30 ] && kill -0 "$GPU_PID" 2>/dev/null; do
      sleep 0.1
      _i=$((_i + 1))
    done
    kill -KILL "$GPU_PID" 2>/dev/null || true
    wait "$GPU_PID" 2>/dev/null || true
    GPU_PID=""
  fi
  if [ "${UI_STOPPED:-0}" = 1 ]; then
    if start_hyperos_ui; then
      log "takeover session ended cleanly"
    else
      log "HyperOS did not return within 90s; rebooting to restore it"
      rm -f "$SESSION_FILE" "$PID_FILE" "$RETURN_FILE" "$OK_FILE" 2>/dev/null || true
      sync
      reboot
      sleep 30
      echo b > /proc/sysrq-trigger 2>/dev/null || true
    fi
  fi
  rm -f "$SESSION_FILE" "$PID_FILE" "$RETURN_FILE" "$OK_FILE" 2>/dev/null || true
  date +%s > "$STAGE/logs/takeover.last" 2>/dev/null || true
}

cmd_run() {
  validate_stage
  check_target
  [ "$(id -u 2>/dev/null || echo 1)" = 0 ] || { log "run requires root"; return 1; }
  # Leave the app/zygote cgroup so stopping zygote does not kill this supervisor or its children.
  if [ -w /sys/fs/cgroup/cgroup.procs ]; then
    echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null || log "warning: could not move supervisor to root cgroup"
  fi
  mkdir -p "$STAGE/logs" || { log "cannot create stage logs directory"; return 1; }
  [ -L "$STAGE/logs" ] && { log "stage logs directory must not be a symlink"; return 1; }
  RELAY_PID=""
  IK_LAUNCH_PID=""
  BATTERY_PID=""
  AUDIO_PID=""
  NET_PID=""
  CAMERA_PID=""
  GPU_PID=""
  UI_STOPPED=0
  RESTORING=0
  log "takeover supervisor $VERSION starting (pid $$, stage $STAGE)"
  rm -f "$RETURN_FILE" "$OK_FILE" "$STAGE/logs/session.pid" "$SESSION_FILE" "$PID_FILE" 2>/dev/null || true
  echo $$ > "$PID_FILE"
  : > "$SESSION_FILE"
  echo hyperios-takeover > /sys/power/wake_lock 2>/dev/null || true

  on_exit() {
    _st=$?
    log "supervisor exiting (status $_st)"
    if [ "$RESTORING" = 0 ]; then
      RESTORING=1
      trap '' INT TERM HUP
      restore_hyperos
    fi
  }
  on_signal() {
    log "signal received; requesting restore"
    : > "$RETURN_FILE" 2>/dev/null || true
  }
  trap on_exit 0
  trap on_signal INT TERM HUP
  boost_apply
  mkdir -p "$STAGE/logs" "$STAGE/image" 2>/dev/null || true
  sync_guest_files

  # Battery bridge first so the first IDBT report reaches iKernel before launchd's first
  # MobileGestalt battery check (iKernel waits up to 2 s for the first reading).
  _bsock=$(config_get battery_socket "$STAGE/logs/battery.sock")
  if [ -n "$_bsock" ]; then
    case "$_bsock" in
      "$STAGE"/*) rm -f "$_bsock" 2>/dev/null || true ;;
    esac
    "$STAGE/bin/hyperios-panel" --battery-bridge "$_bsock" >> "$STAGE/logs/battery.log" 2>&1 &
    BATTERY_PID=$!
    log "battery bridge started (socket $_bsock pid $BATTERY_PID)"
  fi

  # Host-side audio, network/Wi-Fi and camera bridges. They connect to iKernel's
  # hostlink sockets (or listen on camera.sock beside the guest root).
  if [ -x "$STAGE/bin/hyperios-hostlinks" ]; then
    _asock=$(config_get audio_socket "$STAGE/logs/audio.sock")
    if [ -n "$_asock" ]; then
      : > "$STAGE/logs/audiobridge.log" 2>/dev/null || true
      "$STAGE/bin/hyperios-hostlinks" --audio-bridge "$_asock" \
        --volume-socket "$STAGE/image/volume.sock" >> "$STAGE/logs/audiobridge.log" 2>&1 &
      AUDIO_PID=$!
      log "audio bridge started (socket $_asock pid $AUDIO_PID)"
    fi
    _wsock=$(config_get wifi_socket "$STAGE/logs/wifi.sock")
    : > "$STAGE/logs/netbridge.log" 2>/dev/null || true
    if [ -n "$_wsock" ]; then
      "$STAGE/bin/hyperios-hostlinks" --net-bridge "$STAGE/image" \
        --wifi-socket "$_wsock" >> "$STAGE/logs/netbridge.log" 2>&1 &
    else
      "$STAGE/bin/hyperios-hostlinks" --net-bridge "$STAGE/image" >> "$STAGE/logs/netbridge.log" 2>&1 &
    fi
    NET_PID=$!
    log "network bridge started (wifi=${_wsock:-off} pid $NET_PID)"
    if [ -f "$STAGE/runtime/share/guest/camera/ISP.mediacapture" ]; then
      rm -f "$STAGE/image/camera.sock" 2>/dev/null || true
      : > "$STAGE/logs/camera.log" 2>/dev/null || true
      "$STAGE/bin/hyperios-hostlinks" --camera-bridge "$STAGE/image/camera.sock" \
        >> "$STAGE/logs/camera.log" 2>&1 &
      CAMERA_PID=$!
      log "camera bridge started (socket $STAGE/image/camera.sock pid $CAMERA_PID)"
    fi
  else
    log "warning: hyperios-hostlinks not installed; audio/WiFi/network/camera bridges disabled"
  fi

  # Basic GPU acceleration: start upstream iDroid's GPU host before iKernel (which connects at
  # launch). No --display: guest 3D is rendered on the GPU via Reims/Metal2Vulkan, and finished
  # frames still go through iKernel's existing v0.5.1 panel link to hyperios-panel (CPU copy).
  # Try the device's own Vulkan driver first, then bundled Turnip. Any failure falls back to CPU.
  _gpu=$(config_get gpu "")
  if [ -n "$_gpu" ]; then
    _ghost=""
    if [ -x "$STAGE/gpu/bin/ikernel-gpuhost" ]; then
      _ghost="$STAGE/gpu/bin/ikernel-gpuhost"
    elif [ -x "$STAGE/runtime/bin/ikernel-gpuhost" ]; then
      _ghost="$STAGE/runtime/bin/ikernel-gpuhost"
    fi
    if [ -n "$_ghost" ]; then
      if [ -d "$STAGE/gpu/guest/reims-graphics.bundle" ] && [ -d "$STAGE/image/root/System/Library/Extensions" ]; then
        mkdir -p "$STAGE/image/root/System/Library/Extensions/reims-graphics.bundle" 2>/dev/null || true
        cp -R "$STAGE/gpu/guest/reims-graphics.bundle/." \
          "$STAGE/image/root/System/Library/Extensions/reims-graphics.bundle/" 2>/dev/null ||
          log "warning: could not stage GPU guest bundle into image/root"
      fi
      case "$_gpu" in
        "$STAGE"/*) rm -f "$_gpu" 2>/dev/null || true ;;
      esac
      mkdir -p "$STAGE/logs/gpu-home/tmp" 2>/dev/null || true
      : > "$STAGE/logs/gpuhost.log" 2>/dev/null || true
      _gmode=$(config_get phone_display "1170x2604@3")
      _gmode=${_gmode%@*}
      log "starting GPU host (system Vulkan, mode $_gmode, socket $_gpu, panel-link display)"
      ( cd "$STAGE/logs/gpu-home" &&
        exec env HOME="$STAGE/logs/gpu-home" TMPDIR="$STAGE/logs/gpu-home/tmp" \
          "$_ghost" --mode "$_gmode" "$_gpu" ) >> "$STAGE/logs/gpuhost.log" 2>&1 &
      GPU_PID=$!
      _i=0
      _gpu_up=0
      while [ "$_i" -lt 150 ]; do
        if grep -q "gpu-host: listening on" "$STAGE/logs/gpuhost.log" 2>/dev/null; then
          _gpu_up=1
          break
        fi
        if ! kill -0 "$GPU_PID" 2>/dev/null; then
          break
        fi
        sleep 0.1
        _i=$((_i + 1))
      done
      if [ "$_gpu_up" != 1 ] &&
         [ -f "$STAGE/gpu/lib/libvulkan_freedreno.so" ] && [ -f "$STAGE/gpu/bin/libidroid_vulkan.so" ] &&
         [ -f "$STAGE/gpu/bin/libfile_redirect_hook.so" ] && [ -f "$STAGE/gpu/bin/libhook_impl.so" ]; then
        log "GPU host system-driver attempt failed; retrying with bundled Turnip"
        kill -TERM "$GPU_PID" 2>/dev/null || true
        sleep 0.3
        kill -KILL "$GPU_PID" 2>/dev/null || true
        wait "$GPU_PID" 2>/dev/null || true
        GPU_PID=""
        case "$_gpu" in
          "$STAGE"/*) rm -f "$_gpu" 2>/dev/null || true ;;
        esac
        log "starting GPU host (Turnip, mode $_gmode, socket $_gpu, panel-link display)"
        ( cd "$STAGE/logs/gpu-home" &&
          exec env HOME="$STAGE/logs/gpu-home" TMPDIR="$STAGE/logs/gpu-home/tmp" \
            IDROID_VULKAN_DRIVER_NAME=libvulkan_freedreno.so \
            "$_ghost" --mode "$_gmode" --driver "$STAGE/gpu/lib" "$_gpu" ) >> "$STAGE/logs/gpuhost.log" 2>&1 &
        GPU_PID=$!
        _i=0
        _gpu_up=0
        while [ "$_i" -lt 150 ]; do
          if grep -q "gpu-host: listening on" "$STAGE/logs/gpuhost.log" 2>/dev/null; then
            _gpu_up=1
            break
          fi
          if ! kill -0 "$GPU_PID" 2>/dev/null; then
            break
          fi
          sleep 0.1
          _i=$((_i + 1))
        done
      fi
      if [ "$_gpu_up" = 1 ]; then
        log "GPU host listening (pid $GPU_PID)"
        if renice -n -5 -p "$GPU_PID" 2>/dev/null; then
          log "boost: GPU host nice=-5"
        fi
        if taskset -p c0 "$GPU_PID" 2>/dev/null; then
          log "boost: GPU host affinity=c0 (prime cores 6-7)"
        fi
      else
        log "warning: GPU host did not start; continuing with software rendering"
        if [ -n "$GPU_PID" ]; then
          kill -TERM "$GPU_PID" 2>/dev/null || true
          sleep 0.2
          kill -KILL "$GPU_PID" 2>/dev/null || true
          wait "$GPU_PID" 2>/dev/null || true
          GPU_PID=""
        fi
      fi
    else
      log "warning: gpu socket configured but no GPU host binary in $STAGE/gpu/bin or runtime/bin"
    fi
  fi

  # Start iKernel first; it boots inside this detached root-cgroup session and survives zygote stop.
  log "starting iKernel runtime"
  "$STAGE/bin/hyperios-launch" --stage "$STAGE" >> "$STAGE/logs/ikernel.log" 2>&1 &
  IK_LAUNCH_PID=$!
  sleep 3

  # Dynamically pull the CURRENT panel calibration + demura HFC data from the live composer.
  # Nothing is baked into the runtime or reused from an older session: every takeover captures
  # fresh CRTC calibration blobs and the active skip-blending HFC framebuffer/planes, so any
  # HyperOS update, anti-aging recalibration or panel-config change is picked up automatically.
  rm -f "$STAGE/logs/calib.bin" "$STAGE/logs/hfc.bin" "$STAGE/logs/demura.current" 2>/dev/null || true
  log "capturing current panel calibration + demura HFC snapshot from live composer"
  if "$STAGE/bin/hyperios-panel" --save-calib "$STAGE/logs/calib.bin" --save-hfc "$STAGE/logs/hfc.bin" >> "$PANEL_LOG" 2>&1 &&
     [ -s "$STAGE/logs/calib.bin" ] && [ -s "$STAGE/logs/hfc.bin" ]; then
    _calib_sha=$(sha256_of "$STAGE/logs/calib.bin")
    _hfc_sha=$(sha256_of "$STAGE/logs/hfc.bin")
    _cfg_file=$(ls -t /mnt/vendor/persist/display/demura_config_* 2>/dev/null | head -n 1 || true)
    _cfg_name=none
    _cfg_size=0
    _cfg_sha=missing
    if [ -n "$_cfg_file" ] && [ -r "$_cfg_file" ]; then
      _cfg_name=$(basename "$_cfg_file")
      _cfg_size=$(wc -c < "$_cfg_file" 2>/dev/null | tr -d ' \t\r\n')
      _cfg_sha=$(sha256_of "$_cfg_file")
    fi
    {
      printf 'calib_sha256=%s\n' "$_calib_sha"
      printf 'hfc_sha256=%s\n' "$_hfc_sha"
      printf 'config_name=%s\n' "$_cfg_name"
      printf 'config_size=%s\n' "${_cfg_size:-0}"
      printf 'config_sha256=%s\n' "$_cfg_sha"
    } > "$STAGE/logs/demura.current"
    _changed=fresh
    if [ -f "$STAGE/logs/demura.previous" ]; then
      _changed=no
      for _k in calib_sha256 hfc_sha256 config_name config_size config_sha256; do
        _old=$(sed -n "s/^$_k=//p" "$STAGE/logs/demura.previous" 2>/dev/null | head -n 1)
        _new=$(sed -n "s/^$_k=//p" "$STAGE/logs/demura.current" 2>/dev/null | head -n 1)
        if [ "$_old" != "$_new" ]; then
          _changed=yes
        fi
      done
    fi
    cp -f "$STAGE/logs/demura.current" "$STAGE/logs/demura.previous" 2>/dev/null || true
    log "demura/calibration snapshot pulled from live composer (changed_since_last=$_changed config=$_cfg_name calib=$_calib_sha hfc=$_hfc_sha)"
  else
    rm -f "$STAGE/logs/calib.bin" "$STAGE/logs/hfc.bin" "$STAGE/logs/demura.current" 2>/dev/null || true
    log "warning: live calibration/HFC capture failed; relay will fall back without demura"
  fi

  # Stop framework and display owners. composer holds DRM master on this phone, so it must stop
  # for the relay to take over card0. Wait briefly for everything to release the device.
  # Capture the still-running Android telephony registry before the framework goes,
  # then convert it to the IDCL record the battery link forwards to idroid-cellular.
  if [ -x "$STAGE/bin/hyperios-hostlinks" ]; then
    : > "$STAGE/logs/telephony.registry.txt" 2>/dev/null || true
    if dumpsys telephony.registry > "$STAGE/logs/telephony.registry.txt" 2>/dev/null &&
       [ -s "$STAGE/logs/telephony.registry.txt" ] &&
       "$STAGE/bin/hyperios-hostlinks" --cellular-snapshot \
         "$STAGE/logs/telephony.registry.txt" "$STAGE/logs/cellular.bin" \
         >> "$STAGE/logs/cellular.log" 2>&1; then
      log "cellular snapshot captured"
    else
      log "warning: cellular snapshot unavailable (continuing without SIM status)"
    fi
  fi

  log "stopping HyperOS framework (zygote) and display (SurfaceFlinger, composer)"
  UI_STOPPED=1
  pause_wpa_supplicant
  setprop ctl.stop zygote 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 50 ] && [ "$(getprop init.svc.zygote 2>/dev/null)" = running ]; do
    sleep 0.1
    _i=$((_i + 1))
  done
  _i=0
  while [ "$_i" -lt 50 ] && pidof system_server >/dev/null 2>&1; do
    sleep 0.1
    _i=$((_i + 1))
  done
  if pidof system_server >/dev/null 2>&1; then
    for _p in $(pidof system_server 2>/dev/null); do kill -KILL "$_p" 2>/dev/null || true; done
    sleep 0.5
  fi
  log "zygote=$(getprop init.svc.zygote 2>/dev/null) system_server=$(pidof system_server 2>/dev/null || echo none)"

  setprop ctl.stop surfaceflinger 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 50 ] && [ "$(getprop init.svc.surfaceflinger 2>/dev/null)" = running ]; do
    sleep 0.1
    _i=$((_i + 1))
  done
  for _p in $(pidof surfaceflinger 2>/dev/null); do kill -KILL "$_p" 2>/dev/null || true; done
  setprop ctl.stop vendor.qti.hardware.display.composer 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 50 ] && [ "$(getprop init.svc.vendor.qti.hardware.display.composer 2>/dev/null)" = running ]; do
    sleep 0.1
    _i=$((_i + 1))
  done
  sleep 0.5
  log "surfaceflinger=$(getprop init.svc.surfaceflinger 2>/dev/null) composer=$(getprop init.svc.vendor.qti.hardware.display.composer 2>/dev/null)"

  _port=$(config_get panel_port 27042)
  case "$_port" in ''|*[!0-9]*) _port=27042 ;; esac
  log "starting panel relay (port $_port)"
  if [ -s "$STAGE/logs/calib.bin" ] && [ -s "$STAGE/logs/hfc.bin" ]; then
    "$STAGE/bin/hyperios-panel" --stage "$STAGE" --port "$_port" --connect-timeout 180 \
      --calib "$STAGE/logs/calib.bin" --hfc "$STAGE/logs/hfc.bin" >> "$PANEL_LOG" 2>&1 &
  elif [ -s "$STAGE/logs/calib.bin" ]; then
    "$STAGE/bin/hyperios-panel" --stage "$STAGE" --port "$_port" --connect-timeout 180 \
      --calib "$STAGE/logs/calib.bin" >> "$PANEL_LOG" 2>&1 &
  else
    "$STAGE/bin/hyperios-panel" --stage "$STAGE" --port "$_port" --connect-timeout 180 >> "$PANEL_LOG" 2>&1 &
  fi
  RELAY_PID=$!
  if renice -n -3 -p "$RELAY_PID" 2>/dev/null; then
    log "boost: panel relay nice=-3"
  fi

  _deadline=$(( $(date +%s 2>/dev/null || echo 0) + 480 ))
  _saw_ok=0
  while :; do
    if [ -f "$RETURN_FILE" ]; then
      log "return requested"
      break
    fi
    if ! kill -0 "$RELAY_PID" 2>/dev/null; then
      wait "$RELAY_PID" 2>/dev/null
      log "panel relay exited with status $?"
      RELAY_PID=""
      break
    fi
    if ! kill -0 "$IK_LAUNCH_PID" 2>/dev/null; then
      log "iKernel launcher exited"
      break
    fi
    if [ -f "$OK_FILE" ] && [ "$_saw_ok" = 0 ]; then
      _saw_ok=1
      log "panel relay presented the first guest frame"
    fi
    if [ "$_saw_ok" = 0 ] && [ "$(date +%s 2>/dev/null || echo 0)" -ge "$_deadline" ]; then
      log "deadman: no guest frame after 8 minutes; restoring HyperOS"
      break
    fi
    sleep 0.3
  done
}

recover_hyperos_ui() {
  validate_stage
  if [ "$(id -u 2>/dev/null || echo 1)" != 0 ]; then
    say "takeover=recover-failed (root required)"
    return 2
  fi
  say "takeover=recovering (previous supervisor is gone)"
  echo hyperios-takeover > /sys/power/wake_unlock 2>/dev/null || true
  rm -f "$RETURN_FILE" "$OK_FILE" "$SESSION_FILE" "$PID_FILE" 2>/dev/null || true
  if start_hyperos_ui; then
    if ! session_pid_live; then
      rm -f "$STAGE/logs/session.pid" "$STAGE/logs/battery.sock" "$STAGE/logs/gpu.sock" 2>/dev/null || true
    fi
    say "takeover=returned (HyperOS restored)"
    return 0
  fi
  say "takeover=recover-failed (HyperOS did not return; rebooting)"
  rm -f "$SESSION_FILE" "$PID_FILE" "$RETURN_FILE" "$OK_FILE" 2>/dev/null || true
  sync
  reboot
  return 0
}

cmd_return() {
  validate_stage
  if [ ! -f "$SESSION_FILE" ] && [ ! -f "$PID_FILE" ]; then
    say "takeover=idle"
    return 3
  fi
  _sup=$(tr -d ' \t\r\n' < "$PID_FILE" 2>/dev/null || true)
  if takeover_supervisor_alive; then
    : > "$RETURN_FILE" 2>/dev/null || true
    say "takeover=return-requested (pid $_sup; HyperOS is coming back)"
    _i=0
    while [ "$_i" -lt 25 ] && [ -f "$SESSION_FILE" ]; do
      sleep 0.3
      _i=$((_i + 1))
    done
    if [ ! -f "$SESSION_FILE" ]; then
      say "takeover=returned (HyperOS restored)"
    fi
    return 0
  fi
  if cleanup_stale_session; then
    say "takeover=returned (HyperOS verified running; cleared stale session markers)"
    return 0
  fi
  recover_hyperos_ui
}

cmd_status() {
  validate_stage
  _sup=$(tr -d ' \t\r\n' < "$PID_FILE" 2>/dev/null || true)
  if [ -f "$SESSION_FILE" ] && takeover_supervisor_alive; then
    say "takeover=active pid=$_sup first_frame=$([ -f "$OK_FILE" ] && echo yes || echo no)"
  elif [ -f "$SESSION_FILE" ] || [ -f "$PID_FILE" ]; then
    if cleanup_stale_session; then
      say "takeover=inactive (cleared stale session markers — HyperOS verified running)"
      [ -f "$PANEL_LOG" ] && tail -n 5 "$PANEL_LOG" 2>/dev/null
      return 0
    fi
    say "takeover=stale (supervisor not running; run hyperios-takeover.sh return)"
    return 1
  else
    say "takeover=inactive"
  fi
  [ -f "$PANEL_LOG" ] && tail -n 5 "$PANEL_LOG" 2>/dev/null
  return 0
}

_main() {
  _cmd=${1:-status}
  case "$_cmd" in
    start) cmd_start ;;
    return) cmd_return ;;
    run) cmd_run ;;
    status) cmd_status ;;
    version) say "hyperios-takeover version=$VERSION" ;;
    help|-h|--help)
      cat <<EOF
Hyper iOS takeover supervisor ($VERSION)

usage: $0 start | return | status

Environment: HYPERIOS_STAGE (default $DEFAULT_STAGE), HYPERIOS_ALLOW_CUSTOM_STAGE=1 for tests.
This tool only stops/starts userspace init services and writes inside the stage; it never
modifies system, boot, vendor, product or odm partitions. A reboot always restores HyperOS.
EOF
      ;;
    *) refuse "unknown command: $_cmd" ;;
  esac
}

_main "$@"
