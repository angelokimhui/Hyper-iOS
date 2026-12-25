#!/bin/sh
# SPDX-License-Identifier: MIT
# Hyper iOS read-only device probe for Xiaomi 15 (dada) and nearby OneiOS-style hosts.
#
# This script only reads: allowlisted Android properties, named /sys and /proc files,
# directory listings, `wm size/density` and `service list`. It prints to stdout and
# never writes a file, property, sysfs node, partition or package state.
# Run it as root for the full picture, or unrooted for the public subset.

set -u
# Directory listings under /sys and /dev are flat, allowlisted node names; `ls` is
# intentional here and safe for these kernel-generated names.
# shellcheck disable=SC2012

VERSION="0.1.0"
GETPROP="${HYPERIOS_GETPROP:-getprop}"
PATH="/system/bin:/system/xbin:/vendor/bin:/product/bin:/odm/bin:${PATH:-/usr/bin:/bin}"
export PATH
LC_ALL=C
export LC_ALL

if [ "$#" -gt 0 ]; then
  echo "usage: $0   (no arguments; read-only, prints to stdout)" >&2
  exit 2
fi

say() { printf '%s\n' "$*"; }
section() { printf '\n--- %s ---\n' "$*"; }
read_one() {
  [ -r "$1" ] || return 0
  head -n "${2:-1}" "$1" 2>/dev/null | tr '\n' ' ' | sed 's/ *$//'
}
kv() {
  _kv_val=$(read_one "$2" "${3:-1}")
  [ -n "$_kv_val" ] && say "$1=$_kv_val"
}
prop() {
  _p_val=$("$GETPROP" "$1" 2>/dev/null || true)
  [ -n "$_p_val" ] && say "$1=$_p_val"
}
has_node() {
  if [ -e "$1" ]; then say "node $1=present"; else say "node $1=missing"; fi
}

say "hyper-ios-probe version=$VERSION"
say "generated_utc=$(date -u '+%Y-%m-%dT%H:%M:%SZ' 2>/dev/null || echo unknown)"
say "uid=$(id -u 2>/dev/null || echo unknown)"

section identity
for k in ro.product.model ro.product.device ro.product.name ro.product.brand \
         ro.product.manufacturer ro.product.board ro.board.platform ro.soc.model \
         ro.soc.manufacturer ro.boot.hardware ro.boot.hardware.platform; do
  prop "$k"
done

section firmware
for k in ro.build.version.release ro.build.version.sdk ro.build.version.security_patch \
         ro.build.display.id ro.build.fingerprint ro.miui.ui.version.name ro.mi.os.version.name \
         ro.mi.os.version.incremental ro.miui.build.region; do
  prop "$k"
done

section boot
for k in ro.boot.verifiedbootstate ro.boot.flash.locked ro.boot.vbmeta.device_state \
         ro.boot.slot_suffix ro.boot.dynamic_partitions ro.boot.bootloader; do
  prop "$k"
done
_id=$(id 2>/dev/null || true)
_ctx=$(printf '%s\n' "$_id" | sed -n 's/.*context=\([^ ]*\).*/\1/p')
[ -n "$_ctx" ] && say "root_context=$_ctx"
kv selinux_enforce /sys/fs/selinux/enforce

section cpu
_ncpu=0
for _c in /sys/devices/system/cpu/cpu[0-9]*; do
  [ -d "$_c" ] || continue
  _ncpu=$((_ncpu + 1))
  _n=${_c##*/cpu}
  _cap=$(read_one "$_c/cpu_capacity")
  _min=$(read_one "$_c/cpufreq/cpuinfo_min_freq")
  _max=$(read_one "$_c/cpufreq/cpuinfo_max_freq")
  say "cpu[$_n] capacity=${_cap:-?} min_khz=${_min:-?} max_khz=${_max:-?}"
done
say "ncpu=$_ncpu"
if [ -r /proc/cpuinfo ]; then
  _feat=$(awk -F: '/^Features/ {gsub(/^[ \t]+/, "", $2); print $2; exit}' /proc/cpuinfo)
  say "isa_features=${_feat:-unknown}"
  printf 'cpu_ids='
  awk -F: '/^(CPU implementer|CPU architecture|CPU variant|CPU part)/ {
        k=$1; sub(/[ \t]+$/, "", k);
        v=$2; gsub(/^[ \t]+|[ \t]+$/, "", v);
        print k "=" v
      }' /proc/cpuinfo | sort -u | tr '\n' ' ' | sed 's/ *$//'
  printf '\n'
fi

section memory
for _k in MemTotal MemAvailable MemFree SwapTotal SwapFree; do
  _v=$(awk -v k="$_k:" '$1 == k {print $2; exit}' /proc/meminfo 2>/dev/null)
  [ -n "$_v" ] && say "mem_${_k}_kb=$_v"
done

section kernel
say "kernel=$(uname -srm 2>/dev/null || echo unknown)"
say "kernel_version=$(uname -v 2>/dev/null || echo unknown)"
say "page_size=$(getconf PAGE_SIZE 2>/dev/null || echo unknown)"
for _p in /proc/kallsyms /sys/kernel/btf/vmlinux /proc/config.gz; do
  has_node "$_p"
done
if [ -r /proc/config.gz ] && command -v zcat >/dev/null 2>&1; then
  _cfg=$(zcat /proc/config.gz 2>/dev/null | grep -E '^CONFIG_(UDMABUF|DMABUF_HEAPS|ANDROID_BINDERFS|GUNYAH|KVM|ARM64_PTR_AUTH|ARM64_PTR_AUTH_KERNEL|ARM64_MTE|SECCOMP|SECCOMP_FILTER|USERFAULTFD|IO_URING|BPF_SYSCALL|BPF_JIT|FUSE_FS|OVERLAY_FS|F2FS_FS|EROFS_FS|EXT4_FS|ZRAM|ZSMALLOC|MEMCG|CGROUPS|RANDOMIZE_BASE|KALLSYMS_ALL|DEBUG_INFO|UHID|INPUT_EVDEV|USB_CONFIGFS|SECURITY_SELINUX)=|^# CONFIG_(UDMABUF|DMABUF_HEAPS|ANDROID_BINDERFS|GUNYAH|KVM|ARM64_PTR_AUTH|ARM64_PTR_AUTH_KERNEL|ARM64_MTE|SECCOMP|SECCOMP_FILTER|USERFAULTFD|IO_URING|BPF_SYSCALL|BPF_JIT|FUSE_FS|OVERLAY_FS|F2FS_FS|EROFS_FS|EXT4_FS|ZRAM|ZSMALLOC|MEMCG|CGROUPS|RANDOMIZE_BASE|KALLSYMS_ALL|DEBUG_INFO|UHID|INPUT_EVDEV|USB_CONFIGFS|SECURITY_SELINUX) is not set$' 2>/dev/null || true)
  if [ -n "$_cfg" ]; then
    printf '%s\n' "$_cfg" | while IFS= read -r _line; do
      case "$_line" in
        CONFIG_*=*)
          _name=${_line%%=*}
          say "config_${_name#CONFIG_}=${_line#*=}"
          ;;
        "# CONFIG_"*" is not set")
          _name=${_line#\# CONFIG_}
          _name=${_name% is not set}
          say "config_${_name}=n"
          ;;
      esac
    done
  fi
fi

section virtualization
for _d in /dev/gunyah /dev/kvm /dev/udmabuf /dev/dma_heap/system /dev/binderfs/binder \
          /dev/uhid /dev/uinput /dev/ashmem /dev/vhost-vsock; do
  has_node "$_d"
done

section gpu
for _d in /dev/kgsl-3d0 /dev/dri/renderD128 /dev/dri/card0; do
  has_node "$_d"
done
_k=/sys/class/kgsl/kgsl-3d0
kv gpu_model "$_k/gpu_model"
kv gpu_board "$_k/gpu_board"
kv gpu_id "$_k/gpu_id"
kv gpu_chipid "$_k/device/chipid"
kv gpuclk_hz "$_k/gpuclk"
kv gpu_maxclk_hz "$_k/max_gpuclk"
kv gpu_busy "$_k/gpu_busy_percentage"
kv gpu_governor "$_k/devfreq/governor"
kv gpu_freqs_hz "$_k/devfreq/available_frequencies"
kv udmabuf_size_limit_mb /sys/module/udmabuf/parameters/size_limit_mb
kv udmabuf_list_limit /sys/module/udmabuf/parameters/list_limit
if [ -r /sys/class/drm/renderD128/device/uevent ]; then
  _drv=$(sed -n 's/^DRIVER=//p' /sys/class/drm/renderD128/device/uevent 2>/dev/null | head -n 1)
  [ -n "$_drv" ] && say "dri_render_driver=$_drv"
fi

section display
_dsi_seen=0
for _c in /sys/class/drm/card*-DSI-*; do
  [ -d "$_c" ] || continue
  _dsi_seen=1
  _n=${_c##*/}
  say "connector=$_n status=$(read_one "$_c/status") enabled=$(read_one "$_c/enabled") connector_id=$(read_one "$_c/connector_id")"
  _modes=$(head -n 12 "$_c/modes" 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')
  [ -n "$_modes" ] && say "modes=$_modes"
done
[ "$_dsi_seen" = 0 ] && say "connector=no card*-DSI-* node found"
for _b in /sys/class/backlight/*; do
  [ -d "$_b" ] || continue
  say "backlight=${_b##*/} max=$(read_one "$_b/max_brightness") current=$(read_one "$_b/brightness")"
done
if command -v wm >/dev/null 2>&1; then
  say "wm_size=$(wm size 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
  say "wm_density=$(wm density 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
fi

section input
if [ -r /proc/bus/input/devices ]; then
  awk 'BEGIN { RS=""; FS="\n" }
    {
      name=""; handlers=""; prop=""; ev=""; abs=""; key=""; ff="";
      for (i = 1; i <= NF; i++) {
        line = $i;
        if (line ~ /^N: Name=/) { name = line; sub(/^N: Name=/, "", name); gsub(/"/, "", name) }
        else if (line ~ /^H: Handlers=/) { handlers = line; sub(/^H: Handlers=/, "", handlers) }
        else if (line ~ /^B: PROP=/) { prop = line; sub(/^B: PROP=/, "", prop) }
        else if (line ~ /^B: EV=/) { ev = line; sub(/^B: EV=/, "", ev) }
        else if (line ~ /^B: ABS=/) { abs = line; sub(/^B: ABS=/, "", abs) }
        else if (line ~ /^B: KEY=/) { key = line; sub(/^B: KEY=/, "", key) }
        else if (line ~ /^B: FF=/) { ff = line; sub(/^B: FF=/, "", ff) }
      }
      if (name != "") printf "input name=\"%s\" handlers=\"%s\" prop=%s ev=%s abs=%s key=%s ff=%s\n", name, handlers, prop, ev, abs, key, ff;
    }' /proc/bus/input/devices 2>/dev/null
fi

section connectivity
_ifaces=""
for _if in /sys/class/net/*; do
  [ -e "$_if" ] || continue
  _in=${_if##*/}
  case "$_in" in
    lo|sit0|ip6tnl0|ip6_vti0|ip_vti0|ip6gre0|gretap0|gre0|erspan0|ifb[0-9]*|dummy0|tunl0) continue ;;
  esac
  _ifaces="$_ifaces $_in"
done
_ifaces=${_ifaces# }
say "net_ifaces=${_ifaces:-none}"
say "wifi_phys=$(ls /sys/class/ieee80211 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
if [ -r /sys/class/ieee80211/phy0/device/uevent ]; then
  _wdrv=$(sed -n 's/^DRIVER=//p' /sys/class/ieee80211/phy0/device/uevent 2>/dev/null | head -n 1)
  _wpid=$(sed -n 's/^PCI_ID=//p' /sys/class/ieee80211/phy0/device/uevent 2>/dev/null | head -n 1)
  [ -n "$_wdrv" ] && say "wifi_driver=$_wdrv"
  [ -n "$_wpid" ] && say "wifi_pci_id=$_wpid"
fi
has_node /dev/wlan
say "bt_sysfs=$(ls /sys/class/bluetooth 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
say "rfkill_names=$(cat /sys/class/rfkill/*/name 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
has_node /dev/rfkill
say "qrtr_nodes=$(ls /dev/qrtr* 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
say "modem_smd=$(ls /dev/smd* 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
if [ -x /system/bin/service ]; then
  _hal=$(/system/bin/service list 2>/dev/null | grep -oE 'android\.hardware\.[A-Za-z0-9_.]+' | sort -u | tr '\n' ' ' | sed 's/ *$//')
  say "hal_services=${_hal:-none}"
fi

section audio_camera
if [ -r /proc/asound/cards ]; then
  _cards=$(tr '\n' ' ' < /proc/asound/cards 2>/dev/null | tr -s ' ' | cut -c1-240)
  say "asound_cards=${_cards:-none}"
fi
_snd=$(ls /dev/snd 2>/dev/null | wc -l | tr -d ' ')
say "snd_nodes=$_snd"
say "video_nodes=$(ls /dev/video* 2>/dev/null | wc -l | tr -d ' ')"
say "media_nodes=$(ls /dev/media* 2>/dev/null | wc -l | tr -d ' ')"

section power_thermal
for _p in /sys/class/power_supply/*; do
  [ -d "$_p" ] || continue
  _n=${_p##*/}
  say "power name=$_n type=$(read_one "$_p/type") capacity=$(read_one "$_p/capacity") status=$(read_one "$_p/status")"
  if [ "$_n" = battery ]; then
    say "battery temp_tenths_c=$(read_one "$_p/temp") voltage_uv=$(read_one "$_p/voltage_now") current_ua=$(read_one "$_p/current_now") health=$(read_one "$_p/health")"
  fi
done
say "thermal_zones=$(ls -d /sys/class/thermal/thermal_zone* 2>/dev/null | wc -l | tr -d ' ')"
say "thermal_types=$(cat /sys/class/thermal/thermal_zone*/type 2>/dev/null | sort -u | tr '\n' ',' | sed 's/,$//')"
for _t in /sys/class/typec/port*; do
  [ -d "$_t" ] || continue
  say "typec=${_t##*/} data_role=$(read_one "$_t/data_role") power_role=$(read_one "$_t/power_role")"
done

section storage
_df=$(df -Pk /data 2>/dev/null | awk 'NR == 2 {print $2 " " $3 " " $4}')
# Word splitting is wanted here: three numeric fields from df.
# shellcheck disable=SC2086
set -- $_df
say "data_total_kb=${1:-?}"
say "data_used_kb=${2:-?}"
say "data_avail_kb=${3:-?}"
if [ -d /dev/block/by-name ]; then
  say "block_by_name_count=$(ls /dev/block/by-name 2>/dev/null | wc -l | tr -d ' ')"
  say "block_by_name=$(ls /dev/block/by-name 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')"
fi

section mounts
awk '$2 == "/system" || $2 == "/vendor" || $2 == "/product" || $2 == "/odm" || $2 == "/data" || $2 == "/metadata" {
      split($4, opts, ","); print "mount " $2 " fstype=" $3 " mode=" opts[1]
    }' /proc/mounts 2>/dev/null

say ""
say "probe=done"
exit 0
