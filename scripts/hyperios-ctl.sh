#!/bin/sh
# SPDX-License-Identifier: MIT
# shellcheck disable=SC2012,SC2046,SC2086
# Hyper iOS control script: read-only preflight, probe, stage directories and a
# guarded switch hook. It never flashes, remounts or writes a system partition.
#
# Exit codes: 0 ok, 2 usage/policy refusal, 3 not ready, 4 switch disabled.

set -u

VERSION="0.4.0"
DEFAULT_STAGE="/data/local/tmp/hyperios"
STAGE="${HYPERIOS_STAGE:-$DEFAULT_STAGE}"
GETPROP="${HYPERIOS_GETPROP:-getprop}"
SCRIPT_DIR=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
PATH="/system/bin:/system/xbin:/vendor/bin:/product/bin:/odm/bin:${PATH:-/usr/bin:/bin}"
export PATH
LC_ALL=C
export LC_ALL

say() { printf '%s\n' "$*"; }
refuse() { printf 'hyperios-ctl: refused: %s\n' "$*" >&2; exit 2; }
prop_val() { "$GETPROP" "$1" 2>/dev/null || true; }

pidof_test() {
  _pidof_cmd="${HYPERIOS_PIDOF:-pidof}"
  command -v "$_pidof_cmd" >/dev/null 2>&1 || return 1
  "$_pidof_cmd" "$1" >/dev/null 2>&1
}

takeover_supervisor_alive() {
  _supfile="$STAGE/logs/takeover.pid"
  [ -f "$_supfile" ] || return 1
  _sup=$(tr -d ' \t\r\n' < "$_supfile" 2>/dev/null || true)
  case "$_sup" in ''|*[!0-9]*) return 1 ;; esac
  kill -0 "$_sup" 2>/dev/null || return 1
  [ -r "/proc/$_sup/cmdline" ] || return 1
  tr '\0' ' ' < "/proc/$_sup/cmdline" 2>/dev/null | grep -q 'hyperios-takeover' || return 1
  return 0
}

session_pid_live() {
  _spfile="$STAGE/logs/session.pid"
  [ -f "$_spfile" ] || return 1
  _sp=$(tr -d ' \t\r\n' < "$_spfile" 2>/dev/null || true)
  case "$_sp" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "/proc/$_sp/cmdline" ] || return 1
  tr '\0' ' ' < "/proc/$_sp/cmdline" 2>/dev/null | grep -qE 'hyperios|ikernel' || return 1
  return 0
}

# True only when the HyperOS framework and display services are actually back.
hyperos_ui_running() {
  [ "$(prop_val init.svc.zygote)" = "running" ] || return 1
  [ "$(prop_val init.svc.surfaceflinger)" = "running" ] || return 1
  [ "$(prop_val init.svc.vendor.qti.hardware.display.composer)" = "running" ] || return 1
  pidof_test system_server || return 1
  return 0
}

# Self-heal leftover markers after an iOS crash/reboot or dead supervisor. Never
# removes anything while the takeover supervisor is alive or while HyperOS is not
# verifiably running. Sets CLEANED_STALE=1 when something was removed.
cleanup_stale_session() {
  CLEANED_STALE=0
  _ldir="$STAGE/logs"
  _present=0
  for _f in takeover.session takeover.pid return.request display_ok session.pid battery.sock gpu.sock wpa.paused; do
    [ -e "$_ldir/$_f" ] && _present=1
  done
  [ "$_present" = 1 ] || return 0
  if takeover_supervisor_alive; then return 1; fi
  if ! hyperos_ui_running; then return 1; fi
  for _f in takeover.session takeover.pid return.request display_ok; do
    if [ -e "$_ldir/$_f" ]; then
      rm -f "$_ldir/$_f" 2>/dev/null && CLEANED_STALE=1
    fi
  done
  if ! session_pid_live; then
    for _f in session.pid battery.sock gpu.sock wpa.paused; do
      if [ -e "$_ldir/$_f" ]; then
        rm -f "$_ldir/$_f" 2>/dev/null && CLEANED_STALE=1
      fi
    done
  fi
  for _f in takeover.session takeover.pid return.request display_ok; do
    [ -e "$_ldir/$_f" ] && return 1
  done
  if [ -e "$_ldir/session.pid" ] && ! session_pid_live; then return 1; fi
  return 0
}

read_kb() {
  [ -r "$1" ] || return 0
  awk -v k="$2:" '$1 == k {print $2; exit}' "$1" 2>/dev/null
}

# Canonical safety rules shared by every write path. Only the stage directory is
# writable by this tool; system, boot, vendor and block-device paths are refused.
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
    [ "${HYPERIOS_ALLOW_CUSTOM_STAGE:-0}" = "1" ] || refuse "custom stage requires HYPERIOS_ALLOW_CUSTOM_STAGE=1 (default: $DEFAULT_STAGE)"
  fi
  case "$STAGE" in
    /|/system|/system/*|/vendor|/vendor/*|/product|/product/*|/odm|/odm/*|/boot|/boot/*|/init_boot|/init_boot/*|/vendor_boot|/vendor_boot/*|/dev|/dev/*|/proc|/proc/*|/sys|/sys/*|/apex|/apex/*|/metadata|/metadata/*|/data/misc|/data/misc/*|/data/adb|/data/adb/*|/data/system|/data/system/*|/data/app|/data/app/*|/data/dalvik-cache|/data/dalvik-cache/*)
      refuse "stage may not point at a system, boot or device path: $STAGE" ;;
  esac
  if [ -L "$STAGE" ]; then
    refuse "stage must not be a symlink: $STAGE"
  fi
}

assert_safe_path() {
  _p=$1
  case "$_p" in
    "") refuse "empty path" ;;
    /*) ;;
    *) refuse "path must be absolute: $_p" ;;
  esac
  case "/$_p/" in
    *"/../"*|*"/./"*) refuse "path must not contain . or ..: $_p" ;;
  esac
  case "$_p" in
    "$STAGE"|"$STAGE"/*) ;;
    *) refuse "path is outside the Hyper iOS stage ($STAGE): $_p" ;;
  esac
}

check_device() {
  _model=$(prop_val ro.product.model)
  _device=$(prop_val ro.product.device)
  _soc=$(prop_val ro.soc.model)
  _platform=$(prop_val ro.board.platform)
  case "$_model:$_device:$_soc" in
    24129PN74*:dada:SM8750) return 0 ;;
    *) return 1 ;;
  esac
}

show_identity() {
  say "model=${_model:-unknown}"
  say "device=${_device:-unknown}"
  say "soc=${_soc:-unknown}"
  say "platform=${_platform:-unknown}"
  say "android=$(prop_val ro.build.version.release)"
  say "hyperos=$(prop_val ro.mi.os.version.incremental)"
  say "kernel=$(uname -sr 2>/dev/null || echo unknown)"
}

cmd_check() {
  validate_stage
  _uid=$(id -u 2>/dev/null || echo unknown)
  _fails=0
  _warns=0
  _model=
  _device=
  _soc=
  _platform=
  say "hyper-ios-ctl version=$VERSION command=check"
  if check_device; then _device_ok=1; else _device_ok=0; fi
  show_identity
  if [ "$_device_ok" = 1 ]; then
    say "check device=pass (Xiaomi 15 / dada / SM8750)"
  else
    say "check device=fail (expected 24129PN74* / dada / SM8750)"
    _fails=$((_fails + 1))
  fi

  if [ "$_uid" = "0" ]; then
    say "check root=pass (uid=0)"
  else
    say "check root=fail (uid=${_uid:-unknown}; temporary root is required)"
    _fails=$((_fails + 1))
  fi

  _locked=no
  if [ "$(prop_val ro.boot.flash.locked)" = "1" ] || [ "$(prop_val ro.boot.vbmeta.device_state)" = "locked" ]; then
    _locked=yes
  fi
  say "check bootloader=info (locked=$_locked; Hyper iOS never flashes or writes partitions)"

  case "$STAGE" in
    "$DEFAULT_STAGE") _stage_ok=1 ;;
    *) _stage_ok=0 ;;
  esac
  if [ "$_stage_ok" = 1 ]; then
    say "check stage=pass ($STAGE)"
  else
    say "check stage=warn (custom stage $STAGE; for development only)"
    _warns=$((_warns + 1))
  fi

  if [ -x "$STAGE/bin/hyperios-launch" ] && [ -x "$STAGE/runtime/bin/ikernel" ] && [ -f "$STAGE/runtime/runtime.manifest" ]; then
    _rt_ver=$(sed -n 's/^version=//p' "$STAGE/runtime/runtime.manifest" 2>/dev/null | head -n 1)
    say "check runtime=pass ($STAGE/runtime/bin/ikernel${_rt_ver:+ version $_rt_ver}; launcher $STAGE/bin/hyperios-launch)"
  else
    say "check runtime=fail (missing $STAGE/bin/hyperios-launch, $STAGE/runtime/bin/ikernel or runtime.manifest; import an iKernel package)"
    _fails=$((_fails + 1))
  fi

  if [ -f "$STAGE/image/manifest.json" ] && [ -d "$STAGE/image/root" ]; then
    say "check image=pass ($STAGE/image/root + manifest.json)"
  else
    say "check image=fail (missing $STAGE/image/manifest.json + $STAGE/image/root)"
    _fails=$((_fails + 1))
  fi

  _mem_kb=$(read_kb /proc/meminfo MemTotal)
  if [ -n "$_mem_kb" ] && [ "$_mem_kb" -ge 7000000 ] 2>/dev/null; then
    say "check memory=pass (${_mem_kb} kB)"
  else
    say "check memory=warn (MemTotal=${_mem_kb:-unknown} kB; 8 GB or more recommended)"
    _warns=$((_warns + 1))
  fi

  _avail_kb=$(df -Pk /data 2>/dev/null | awk 'NR == 2 {print $4}')
  _avail_gib=$(awk -v kb="${_avail_kb:-0}" 'BEGIN {printf "%.1f", kb / 1048576}')
  if [ -n "$_avail_kb" ] && [ "$_avail_kb" -ge 33554432 ] 2>/dev/null; then
    say "check free_space=pass (${_avail_gib} GiB free on /data)"
  else
    say "check free_space=warn (${_avail_gib} GiB free on /data; 32 GiB recommended)"
    _warns=$((_warns + 1))
  fi

  if [ -e /dev/udmabuf ]; then _udmabuf=present; else _udmabuf=missing; fi
  cleanup_stale_session || true
  if [ -e "$STAGE/logs/session.pid" ]; then _session=recorded; else _session=none; fi
  say "check accel=info (/dev/udmabuf=$_udmabuf; iKernel runs in userspace with no hypervisor device)"
  if [ "${CLEANED_STALE:-0}" = 1 ]; then
    say "check session=info ($_session; cleared stale session markers — HyperOS verified running)"
  else
    say "check session=info ($_session)"
  fi
  say "policy no_flash=yes no_partition_writes=yes stage_only=yes"

  if [ "$_fails" -eq 0 ]; then
    say "verdict=ready"
    return 0
  fi
  say "verdict=not-ready failures=$_fails warnings=$_warns"
  say "next=stage the iKernel runtime in $STAGE (see docs/architecture.md); nothing was changed"
  return 3
}

cmd_stage() {
  validate_stage
  if [ -L "$STAGE" ]; then
    refuse "stage must not be a symlink: $STAGE"
  fi
  mkdir -p "$STAGE/bin" "$STAGE/runtime" "$STAGE/config" "$STAGE/image" "$STAGE/logs" "$STAGE/reports" || exit 1
  chmod 700 "$STAGE" "$STAGE/bin" "$STAGE/runtime" "$STAGE/config" "$STAGE/image" "$STAGE/logs" "$STAGE/reports" 2>/dev/null || true
  for _d in bin runtime config image logs reports; do
    assert_safe_path "$STAGE/$_d" || exit 2
    say "ready $STAGE/$_d"
  done
  say "stage=initialized (writes limited to $STAGE; no system partitions touched)"
}

cmd_probe() {
  exec sh "$SCRIPT_DIR/probe-device.sh"
}

cmd_install_runtime() {
  [ "$#" -eq 1 ] || refuse "install-runtime needs exactly one package file or directory"
  exec sh "$SCRIPT_DIR/install-runtime.sh" "$1"
}

config_defaults() {
  cat <<EOF
# Hyper iOS iKernel config defaults (hyperios-ctl $VERSION).
phone_display=1170x2604@3
panel=1200x2670@520
refresh=120
dynamic_island=activities
touch_rotate=0
home_cores=1
root=image/root
guest_program=/sbin/launchd
battery_socket=$STAGE/logs/battery.sock
audio_socket=$STAGE/logs/audio.sock
wifi_socket=$STAGE/logs/wifi.sock
takeover=1
EOF
}

config_key_allowed() {
  case "$1" in
    phone_display|panel|refresh|dynamic_island|touch_rotate|home_cores|root|log|panel_port|panel_socket|audio_socket|gpu|bluetooth_socket|wifi_socket|battery_socket|torch_socket|guest_program|takeover) return 0 ;;
    *) return 1 ;;
  esac
}

cmd_config_get() {
  validate_stage
  if [ -f "$STAGE/config/ikernel.conf" ]; then
    say "# hyper-ios config source=file"
    cat "$STAGE/config/ikernel.conf"
  else
    say "# hyper-ios config source=defaults"
    config_defaults
  fi
}

cmd_init_image() {
  exec sh "$SCRIPT_DIR/init-image.sh" "$@"
}

cmd_config_set() {
  validate_stage
  [ "$#" -gt 0 ] || refuse "config-set needs at least one KEY=VALUE"
  [ -L "$STAGE/config" ] && refuse "config directory must not be a symlink: $STAGE/config"
  mkdir -p "$STAGE/config" || refuse "cannot create config directory: $STAGE/config"
  _cfg_tmp="$STAGE/config/.ikernel.conf.$$"
  : > "$_cfg_tmp" || refuse "cannot write temporary config: $_cfg_tmp"
  for _pair in "$@"; do
    case "$_pair" in
      *=*) ;;
      *) rm -f "$_cfg_tmp"; refuse "expected KEY=VALUE: $_pair" ;;
    esac
    _key=${_pair%%=*}
    _val=${_pair#*=}
    if ! config_key_allowed "$_key"; then
      rm -f "$_cfg_tmp"
      refuse "unknown config key: $_key"
    fi
    case "$_val" in
      *[[:space:]]*)
        rm -f "$_cfg_tmp"
        refuse "value for $_key must not contain whitespace"
        ;;
    esac
    case "$_key:$_val" in
      dynamic_island:activities|dynamic_island:always) ;;
      dynamic_island:*)
        rm -f "$_cfg_tmp"
        refuse "dynamic_island must be activities or always"
        ;;
    esac
    case "$_key:$_val" in
      home_cores:0|home_cores:1) ;;
      home_cores:*)
        rm -f "$_cfg_tmp"
        refuse "home_cores must be 0 or 1"
        ;;
    esac
    case "$_key:$_val" in
      takeover:0|takeover:1) ;;
      takeover:*)
        rm -f "$_cfg_tmp"
        refuse "takeover must be 0 or 1"
        ;;
    esac
    printf '%s=%s\n' "$_key" "$_val" >> "$_cfg_tmp"
  done
  chmod 600 "$_cfg_tmp" 2>/dev/null || true
  mv -f "$_cfg_tmp" "$STAGE/config/ikernel.conf" || { rm -f "$_cfg_tmp"; refuse "cannot install config"; }
  say "config=updated path=$STAGE/config/ikernel.conf keys=$#"
}

cmd_switch() {
  validate_stage
  if ! cmd_check; then
    say "switch=refused (preflight is not ready; nothing was changed)"
    return 3
  fi
  _armed="${HYPERIOS_ENABLE_SWITCH:-0}"
  if [ "${1:-}" = "--confirmed" ]; then
    _armed=1
  fi
  if [ "$_armed" != "1" ]; then
    say "switch=refused (set HYPERIOS_ENABLE_SWITCH=1, or pass --confirmed after the app confirmation)"
    return 4
  fi
  assert_safe_path "$STAGE/bin/hyperios-launch" || return 2
  [ -x "$STAGE/bin/hyperios-launch" ] || { say "switch=refused (launcher is not executable)"; return 3; }
  _takeover=$(sed -n 's/^takeover=//p' "$STAGE/config/ikernel.conf" 2>/dev/null | tail -n 1)
  case "${_takeover:-1}" in
    0)
      say "switch=starting iKernel runtime from $STAGE (hosted mode; no system writes)"
      exec "$STAGE/bin/hyperios-launch" --stage "$STAGE"
      ;;
    1)
      [ -f "$SCRIPT_DIR/hyperios-takeover.sh" ] || { say "switch=refused (hyperios-takeover.sh is missing beside hyperios-ctl.sh)"; return 3; }
      say "switch=mode takeover (HyperOS UI pauses temporarily; no partition writes)"
      HYPERIOS_STAGE="$STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE="${HYPERIOS_ALLOW_CUSTOM_STAGE:-0}" \
        sh "$SCRIPT_DIR/hyperios-takeover.sh" start
      return $?
      ;;
    *)
      say "switch=refused (invalid takeover value in $STAGE/config/ikernel.conf: $_takeover)"
      return 2
      ;;
  esac
}

cmd_return() {
  validate_stage
  if [ -f "$STAGE/logs/takeover.session" ] || [ -f "$STAGE/logs/takeover.pid" ]; then
    [ -f "$SCRIPT_DIR/hyperios-takeover.sh" ] || { say "return=refused (hyperios-takeover.sh is missing beside hyperios-ctl.sh)"; return 2; }
    HYPERIOS_STAGE="$STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE="${HYPERIOS_ALLOW_CUSTOM_STAGE:-0}" \
      sh "$SCRIPT_DIR/hyperios-takeover.sh" return
    return $?
  fi
  _pidfile="$STAGE/logs/session.pid"
  if [ ! -f "$_pidfile" ]; then
    say "return=idle (no session pid recorded at $_pidfile)"
    return 3
  fi
  assert_safe_path "$_pidfile" || return 2
  _pid=$(tr -d ' \t\r\n' < "$_pidfile" 2>/dev/null || true)
  case "$_pid" in
    ""|*[!0-9]*) refuse "session pid file is not a numeric pid";;
  esac
  if [ ! -r "/proc/$_pid/cmdline" ]; then
    if hyperos_ui_running && rm -f "$_pidfile" 2>/dev/null; then
      say "return=stale (pid $_pid is not running; cleared stale session pid — HyperOS verified running)"
    else
      say "return=stale (pid $_pid is not running)"
    fi
    return 3
  fi
  _cmd=$(tr '\0' ' ' < "/proc/$_pid/cmdline" 2>/dev/null || true)
  case "$_cmd" in
    *hyperios*|*ikernel*) ;;
    *) refuse "pid $_pid does not look like a Hyper iOS iKernel session process" ;;
  esac
  kill -TERM "$_pid" 2>/dev/null || { say "return=failed (could not signal pid $_pid)"; return 3; }
  # iKernel forks guest processes without exec; they keep this stage's iKernel path as
  # /proc/pid/exe and can outlive the parent. Stop them too so nothing is left running.
  _i=0
  while [ "$_i" -lt 20 ] && kill -0 "$_pid" 2>/dev/null; do
    sleep 0.1
    _i=$((_i + 1))
  done
  _target="$STAGE/runtime/bin/ikernel"
  _left=$(ls -l /proc/[0-9]*/exe 2>/dev/null |
    awk -v target="$_target" '$NF == target { split($(NF-2), a, "/"); print a[3] }')
  if [ -n "$_left" ]; then
    for _p in $_left; do kill -TERM "$_p" 2>/dev/null || true; done
    sleep 0.5
    for _p in $_left; do kill -KILL "$_p" 2>/dev/null || true; done
  fi
  say "return=terminated (SIGTERM sent to pid $_pid; any remaining guest helpers of this stage were stopped)"
  return 0
}

cmd_assert_path() {
  [ "$#" -eq 1 ] || refuse "assert-safe-path needs exactly one path"
  validate_stage
  assert_safe_path "$1" || exit 2
  say "safe=$1"
}

usage() {
  cat <<EOF
Hyper iOS control ($VERSION) - read-only preflight and guarded hosted-runtime hook

usage: $0 <command>

  check                  Read-only preflight for Xiaomi 15 + stage + runtime + image
  probe                  Run the read-only device probe (prints to stdout)
  stage                  Create only $STAGE/{bin,runtime,config,image,logs,reports}
  install-runtime PKG    Validate + install an iDroid iKernel package (.tar.gz or dir) into the stage
  init-image [--reset]   Verify the IPSW in Downloads and build image/root with iDroid fwprep
  config-get             Print config/ikernel.conf (stage only; defaults if missing)
  config-set KEY=VALUE   Validate + write config/ikernel.conf inside the stage (allowlisted keys)
  switch [--confirmed]   Run preflight, then exec the staged iKernel launcher
  switch [--confirmed]   Hosted mode runs iKernel; takeover=1 starts the root supervisor
  return                 Stop the session (takeover: restore HyperOS; hosted: SIGTERM pid)
  assert-safe-path PATH  Exit 0 only when PATH is inside the stage and safe
  version                Print the version
  help                   Show this text

Environment:
  HYPERIOS_STAGE                Override stage (requires HYPERIOS_ALLOW_CUSTOM_STAGE=1)
  HYPERIOS_ALLOW_CUSTOM_STAGE   Set to 1 to allow a non-default stage (tests only)
  HYPERIOS_ENABLE_SWITCH        Set to 1 to arm the iKernel launcher for switch
  HYPERIOS_GETPROP              Alternate getprop command (offline tests)

Safety: this tool never flashes, remounts, formats or writes /system, /vendor,
/odm, /product, boot, or any block device. The locked-bootloader contract is
enforced by policy and covered by tests/test-safety.sh.
EOF
}

_main() {
  _cmd=${1:-help}
  [ "$#" -gt 0 ] && shift
  case "$_cmd" in
    check) cmd_check ;;
    probe) cmd_probe ;;
    stage) cmd_stage ;;
    install-runtime) cmd_install_runtime "$@" ;;
    init-image) cmd_init_image "$@" ;;
    config-get) cmd_config_get ;;
    config-set) cmd_config_set "$@" ;;
    switch) cmd_switch "$@" ;;
    return) cmd_return ;;
    assert-safe-path) cmd_assert_path "$@" ;;
    version) say "hyper-ios-ctl version=$VERSION" ;;
    help|-h|--help) usage ;;
    *) refuse "unknown command: $_cmd (try: $0 help)" ;;
  esac
}

_main "$@"
