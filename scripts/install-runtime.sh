#!/bin/sh
# SPDX-License-Identifier: MIT
# Install an iDroid iKernel runtime package into the Hyper iOS stage.
#
#   install-runtime.sh [--stage DIR] PACKAGE
#
# PACKAGE is either an unpacked directory or a gzip tar (.tar.gz / .tgz) built by
# .github/workflows/ikernel.yml. The package must contain runtime.manifest, bin/ikernel
# and may contain bin/ikernel-gpuhost + GPU host libraries/bundle, lib/, share/, LICENSE*
# and SOURCE*.
#
# Writes only inside the stage (/data/local/tmp/hyperios by default). No system, boot or
# block-device path is ever touched; archives with absolute paths, "..", symlinks or
# unexpected entries are refused before extraction.

set -u

VERSION="0.2.0"
DEFAULT_STAGE="/data/local/tmp/hyperios"
STAGE="${HYPERIOS_STAGE:-$DEFAULT_STAGE}"
SCRIPT_DIR=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
PATH="/system/bin:/system/xbin:/vendor/bin:${PATH:-/usr/bin:/bin}"
export PATH
LC_ALL=C
export LC_ALL

say() { printf '%s\n' "$*"; }
refuse() { printf 'install-runtime: refused: %s\n' "$*" >&2; exit 2; }
usage() {
  cat <<EOF
install-runtime ($VERSION) - install an iDroid iKernel package into the Hyper iOS stage

usage: install-runtime.sh [--stage DIR] PACKAGE

PACKAGE: unpacked runtime directory or .tar.gz/.tgz runtime package.
Writes only inside $DEFAULT_STAGE (or a test stage with HYPERIOS_ALLOW_CUSTOM_STAGE=1).
EOF
}

PACKAGE=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --stage)
      [ "$#" -ge 2 ] || refuse "--stage needs a value"
      STAGE=$2
      shift 2
      ;;
    --stage=*)
      STAGE=${1#--stage=}
      shift
      ;;
    --help|-h)
      usage
      exit 0
      ;;
    --version)
      say "install-runtime version=$VERSION"
      exit 0
      ;;
    -*)
      refuse "unknown option: $1"
      ;;
    *)
      [ -z "$PACKAGE" ] || refuse "only one package may be installed at a time"
      PACKAGE=$1
      shift
      ;;
  esac
done
[ -n "$PACKAGE" ] || { usage >&2; exit 2; }

# --- stage safety ---------------------------------------------------------
case "$STAGE" in
  ""|/*) ;;
  *) refuse "stage must be an absolute path" ;;
esac
while [ "${STAGE%/}" != "$STAGE" ] && [ "$STAGE" != "/" ]; do
  STAGE=${STAGE%/}
done
case "/$STAGE/" in
  *"/../"*|*"/./"*) refuse "stage path must not contain . or .." ;;
esac
if [ "$STAGE" != "$DEFAULT_STAGE" ] && [ "${HYPERIOS_ALLOW_CUSTOM_STAGE:-0}" != "1" ]; then
  refuse "custom stage requires HYPERIOS_ALLOW_CUSTOM_STAGE=1 (default: $DEFAULT_STAGE)"
fi
case "$STAGE" in
  /|/system|/system/*|/vendor|/vendor/*|/product|/product/*|/odm|/odm/*|/boot|/boot/*|/init_boot|/init_boot/*|/vendor_boot|/vendor_boot/*|/dev|/dev/*|/proc|/proc/*|/sys|/sys/*|/apex|/apex/*|/metadata|/metadata/*|/data/misc|/data/misc/*|/data/adb|/data/adb/*|/data/system|/data/system/*|/data/app|/data/app/*|/data/dalvik-cache|/data/dalvik-cache/*)
    refuse "stage may not point at a system, boot or device path: $STAGE" ;;
esac
[ -L "$STAGE" ] && refuse "stage must not be a symlink: $STAGE"
[ -e "$STAGE" ] || mkdir -p "$STAGE" || refuse "cannot create stage: $STAGE"
for d in bin config gpu image logs reports runtime; do
  [ -L "$STAGE/$d" ] && refuse "stage subdirectory must not be a symlink: $STAGE/$d"
done
mkdir -p "$STAGE/bin" "$STAGE/config" "$STAGE/image" "$STAGE/logs" "$STAGE/reports" "$STAGE/runtime" ||
  refuse "cannot create stage subdirectories under $STAGE"

sha256_file() {
  _f=$1
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$_f" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$_f" | awk '{print $1}'
  else
    return 1
  fi
}

verify_optional_hash() {
  _oh_file=$1
  _oh_label=$2
  _oh_hex=$3
  [ -f "$_oh_file" ] || return 0
  [ ! -L "$_oh_file" ] || refuse "$_oh_label must not be a symlink"
  case "$_oh_hex" in
    *[!0-9a-f]*|"") refuse "runtime manifest ${_oh_label}_sha256 must be 64 lowercase hex characters" ;;
  esac
  [ "${#_oh_hex}" -eq 64 ] || refuse "runtime manifest ${_oh_label}_sha256 must be 64 lowercase hex characters"
  _oh_actual=$(sha256_file "$_oh_file") || refuse "no sha256sum/shasum available to verify $_oh_label"
  [ "$_oh_actual" = "$_oh_hex" ] || refuse "$_oh_label sha256 mismatch (manifest $_oh_hex, file $_oh_actual)"
}


TMP=""
# Invoked indirectly through trap.
# shellcheck disable=SC2329
cleanup() {
  if [ -n "$TMP" ] && [ -d "$TMP" ]; then
    rm -rf "$TMP" 2>/dev/null || true
  fi
  if [ -n "${OLD_RUNTIME:-}" ] && [ -d "${OLD_RUNTIME:-}" ] && [ ! -e "$STAGE/runtime" ]; then
    mv "$OLD_RUNTIME" "$STAGE/runtime" 2>/dev/null || true
  fi
}
trap cleanup EXIT HUP INT TERM

# --- validate archive / directory before copying anything -----------------
case "$PACKAGE" in
  *..*|*[[:space:]]*) refuse "package path contains unsafe characters" ;;
esac
if [ -d "$PACKAGE" ]; then
  [ -f "$PACKAGE/runtime.manifest" ] || refuse "directory package has no runtime.manifest: $PACKAGE"
  if find "$PACKAGE" -type l 2>/dev/null | grep -q .; then
    refuse "directory package contains symlinks"
  fi
  TMP="$STAGE/.runtime-stage.$$"
  mkdir -p "$TMP" || refuse "cannot create temporary directory under stage"
  for entry in runtime.manifest SOURCE.txt LICENSE LICENSE.ikernel; do
    if [ -f "$PACKAGE/$entry" ]; then
      cp "$PACKAGE/$entry" "$TMP/$entry" || refuse "cannot copy $entry from package"
    fi
  done
  for d in bin lib share; do
    if [ -d "$PACKAGE/$d" ]; then
      cp -R "$PACKAGE/$d" "$TMP/$d" || refuse "cannot copy $d from package"
    fi
  done
elif [ -f "$PACKAGE" ]; then
  command -v tar >/dev/null 2>&1 || refuse "tar is required to unpack a runtime package"
  # Reject links, devices and special files before extraction.
  types=$(tar -tvzf "$PACKAGE" 2>/dev/null | awk '{print substr($1, 1, 1)}' | sort -u | tr -d '\n') ||
    refuse "not a readable .tar.gz package: $PACKAGE"
  [ -n "$types" ] || refuse "empty or unreadable package: $PACKAGE"
  case "$types" in
    *[!-d]*) refuse "package contains non-regular entries (symlink/device/special): types=$types" ;;
  esac
  names=$(tar -tzf "$PACKAGE" 2>/dev/null) || refuse "cannot list package: $PACKAGE"
  [ -n "$names" ] || refuse "empty package: $PACKAGE"
  while IFS= read -r entry; do
    [ -n "$entry" ] || continue
    case "$entry" in
      /*|..|../*|*/..|*/../*) refuse "package entry escapes or is absolute: $entry" ;;
      *[!A-Za-z0-9._+/-]*) refuse "package entry has unsafe characters: $entry" ;;
    esac
    case "$entry" in
      runtime.manifest|SOURCE.txt|LICENSE|LICENSE.*|SOURCE.*|bin|bin/*|lib|lib/*|share|share/*) ;;
      *) refuse "package contains unexpected entry: $entry" ;;
    esac
  done <<EOF
$names
EOF
  TMP="$STAGE/.runtime-stage.$$"
  mkdir -p "$TMP" || refuse "cannot create temporary directory under stage"
  tar -xzf "$PACKAGE" -C "$TMP" || refuse "package extraction failed"
else
  refuse "package not found: $PACKAGE"
fi

# --- verify manifest and iKernel hash -------------------------------------
MANIFEST="$TMP/runtime.manifest"
[ -f "$MANIFEST" ] || refuse "package has no runtime.manifest"
manifest_get() {
  sed -n "s/^$1=//p" "$MANIFEST" 2>/dev/null | head -n 1
}
m_format=$(manifest_get runtime_format)
m_name=$(manifest_get name)
m_version=$(manifest_get version)
m_arch=$(manifest_get arch)
m_sha=$(manifest_get sha256)
m_fwsha=$(manifest_get fwprep_sha256)
m_panelsha=$(manifest_get panel_sha256)
m_hostsha=$(manifest_get hostlinks_sha256)
m_audiosha=$(manifest_get guest_audio_sha256)
m_audioplist=$(manifest_get guest_audio_plist_sha256)
m_dnssha=$(manifest_get guest_dns_sha256)
m_cellsha=$(manifest_get guest_cellular_sha256)
m_camsha=$(manifest_get guest_camera_sha256)
m_zoomsha=$(manifest_get guest_camera_zoom_sha256)
m_gpuhostsha=$(manifest_get gpu_host_sha256)
m_gpucompilesha=$(manifest_get gpu_compile_sha256)
m_gpuvgpusha=$(manifest_get gpu_vgpu_sha256)
m_gpushimsha=$(manifest_get gpu_shim_sha256)
m_gputurnipsha=$(manifest_get gpu_turnip_sha256)
m_gpubundlesha=$(manifest_get gpu_bundle_sha256)
m_gpubundleplist=$(manifest_get gpu_bundle_plist_sha256)
m_license=$(manifest_get license)
m_repo=$(manifest_get source_repo)
m_ref=$(manifest_get source_ref)
m_commit=$(manifest_get source_commit)
[ "$m_format" = "1" ] || refuse "unsupported runtime_format: ${m_format:-missing}"
[ "$m_name" = "ikernel" ] || refuse "runtime name must be ikernel (got: ${m_name:-missing})"
[ "$m_arch" = "arm64" ] || refuse "runtime arch must be arm64 (got: ${m_arch:-missing})"
[ -n "$m_version" ] || refuse "runtime manifest has no version"
case "$m_sha" in
  *[!0-9a-f]*|"") refuse "runtime manifest sha256 must be 64 lowercase hex characters" ;;
esac
[ "${#m_sha}" -eq 64 ] || refuse "runtime manifest sha256 must be 64 lowercase hex characters"
[ -f "$TMP/bin/ikernel" ] || refuse "package has no bin/ikernel"
[ ! -L "$TMP/bin/ikernel" ] || refuse "bin/ikernel must not be a symlink"
if [ -f "$TMP/bin/ikernel-gpuhost" ] && [ -L "$TMP/bin/ikernel-gpuhost" ]; then
  refuse "bin/ikernel-gpuhost must not be a symlink"
fi
if [ -f "$TMP/bin/ikernel-gpuhost" ]; then
  for _gf in bin/libreims_vgpu_compile.so lib/libreims_vgpu.so \
             share/gpu/reims-graphics.bundle/reims-graphics \
             share/gpu/reims-graphics.bundle/Info.plist; do
    [ -f "$TMP/$_gf" ] || refuse "GPU host package is incomplete: missing $_gf"
    [ ! -L "$TMP/$_gf" ] || refuse "$_gf must not be a symlink"
  done
fi
actual=$(sha256_file "$TMP/bin/ikernel") || refuse "no sha256sum/shasum available to verify the runtime"
[ "$actual" = "$m_sha" ] || refuse "bin/ikernel sha256 mismatch (manifest $m_sha, file $actual)"

if [ -f "$TMP/bin/fwprep" ]; then
  [ ! -L "$TMP/bin/fwprep" ] || refuse "bin/fwprep must not be a symlink"
  if [ -n "$m_fwsha" ]; then
    case "$m_fwsha" in
      *[!0-9a-f]*|"") refuse "runtime manifest fwprep_sha256 must be 64 lowercase hex characters" ;;
    esac
    [ "${#m_fwsha}" -eq 64 ] || refuse "runtime manifest fwprep_sha256 must be 64 lowercase hex characters"
    fw_actual=$(sha256_file "$TMP/bin/fwprep") || refuse "no sha256sum/shasum available to verify fwprep"
    [ "$fw_actual" = "$m_fwsha" ] || refuse "bin/fwprep sha256 mismatch (manifest $m_fwsha, file $fw_actual)"
  fi
fi

# Hyper iOS panel relay (MIT, built from relay/hyperios-panel.c) may ship in the runtime package.
if [ -f "$TMP/bin/hyperios-panel" ]; then
  [ ! -L "$TMP/bin/hyperios-panel" ] || refuse "bin/hyperios-panel must not be a symlink"
  if [ -n "$m_panelsha" ]; then
    case "$m_panelsha" in
      *[!0-9a-f]*|"") refuse "runtime manifest panel_sha256 must be 64 lowercase hex characters" ;;
    esac
    [ "${#m_panelsha}" -eq 64 ] || refuse "runtime manifest panel_sha256 must be 64 lowercase hex characters"
    panel_actual=$(sha256_file "$TMP/bin/hyperios-panel") || refuse "no sha256sum/shasum available to verify hyperios-panel"
    [ "$panel_actual" = "$m_panelsha" ] || refuse "bin/hyperios-panel sha256 mismatch (manifest $m_panelsha, file $panel_actual)"
  fi
fi
if [ -f "$TMP/bin/hyperios-hostlinks" ]; then
  [ ! -L "$TMP/bin/hyperios-hostlinks" ] || refuse "bin/hyperios-hostlinks must not be a symlink"
  [ -n "$m_hostsha" ] || refuse "runtime manifest has no hostlinks_sha256 for bin/hyperios-hostlinks"
  verify_optional_hash "$TMP/bin/hyperios-hostlinks" "bin/hyperios-hostlinks" "$m_hostsha"
fi
[ -n "$m_audiosha" ] && verify_optional_hash "$TMP/share/guest/audio/iDroidAudio.driver/iDroidAudio" "guest audio" "$m_audiosha"
[ -n "$m_audioplist" ] && verify_optional_hash "$TMP/share/guest/audio/iDroidAudio.driver/Info.plist" "guest audio plist" "$m_audioplist"
[ -n "$m_dnssha" ] && verify_optional_hash "$TMP/share/guest/daemons/idroid-dns" "guest dns" "$m_dnssha"
[ -n "$m_cellsha" ] && verify_optional_hash "$TMP/share/guest/daemons/idroid-cellular" "guest cellular" "$m_cellsha"
[ -n "$m_camsha" ] && verify_optional_hash "$TMP/share/guest/camera/ISP.mediacapture" "guest camera" "$m_camsha"
[ -n "$m_zoomsha" ] && verify_optional_hash "$TMP/share/guest/camera/idroid-camera-zoom.dylib" "guest camera zoom" "$m_zoomsha"
if [ -f "$TMP/bin/ikernel-gpuhost" ]; then
  [ -n "$m_gpuhostsha" ] || refuse "runtime manifest has no gpu_host_sha256 for bin/ikernel-gpuhost"
  [ -n "$m_gpucompilesha" ] || refuse "runtime manifest has no gpu_compile_sha256 for bin/libreims_vgpu_compile.so"
  [ -n "$m_gpuvgpusha" ] || refuse "runtime manifest has no gpu_vgpu_sha256 for lib/libreims_vgpu.so"
  [ -n "$m_gpubundlesha" ] || refuse "runtime manifest has no gpu_bundle_sha256 for share/gpu/reims-graphics.bundle/reims-graphics"
  [ -n "$m_gpubundleplist" ] || refuse "runtime manifest has no gpu_bundle_plist_sha256 for share/gpu/reims-graphics.bundle/Info.plist"
  verify_optional_hash "$TMP/bin/ikernel-gpuhost" "bin/ikernel-gpuhost" "$m_gpuhostsha"
  verify_optional_hash "$TMP/bin/libreims_vgpu_compile.so" "bin/libreims_vgpu_compile.so" "$m_gpucompilesha"
  verify_optional_hash "$TMP/lib/libreims_vgpu.so" "lib/libreims_vgpu.so" "$m_gpuvgpusha"
  verify_optional_hash "$TMP/share/gpu/reims-graphics.bundle/reims-graphics" "GPU guest bundle" "$m_gpubundlesha"
  verify_optional_hash "$TMP/share/gpu/reims-graphics.bundle/Info.plist" "GPU guest bundle plist" "$m_gpubundleplist"
fi
[ -n "$m_gpushimsha" ] && verify_optional_hash "$TMP/bin/libidroid_vulkan.so" "bin/libidroid_vulkan.so" "$m_gpushimsha"
[ -n "$m_gputurnipsha" ] && verify_optional_hash "$TMP/lib/libvulkan_freedreno.so" "lib/libvulkan_freedreno.so" "$m_gputurnipsha"


chmod 755 "$TMP/bin/ikernel"
if [ -f "$TMP/bin/ikernel-gpuhost" ]; then
  chmod 755 "$TMP/bin/ikernel-gpuhost"
fi
for _gf in bin/libreims_vgpu_compile.so bin/libidroid_vulkan.so \
           bin/libfile_redirect_hook.so bin/libgsl_alloc_hook.so \
           bin/libhook_impl.so bin/libmain_hook.so \
           lib/libreims_vgpu.so lib/libvulkan_freedreno.so \
           share/gpu/reims-graphics.bundle/reims-graphics; do
  if [ -f "$TMP/$_gf" ]; then
    chmod 755 "$TMP/$_gf"
  fi
done
if [ -f "$TMP/bin/fwprep" ]; then
  chmod 755 "$TMP/bin/fwprep"
fi
if [ -f "$TMP/bin/hyperios-panel" ]; then
  chmod 755 "$TMP/bin/hyperios-panel"
fi
if [ -f "$TMP/bin/hyperios-hostlinks" ]; then
  chmod 755 "$TMP/bin/hyperios-hostlinks"
fi

# --- install into stage (old runtime restored on failure) -----------------
OLD_RUNTIME=""
if [ -e "$STAGE/runtime" ]; then
  OLD_RUNTIME="$STAGE/.runtime-old.$$"
  mv "$STAGE/runtime" "$OLD_RUNTIME" || refuse "cannot set aside old runtime"
fi
mv "$TMP" "$STAGE/runtime" || refuse "cannot move runtime into stage"
TMP=""
if [ -n "$OLD_RUNTIME" ]; then
  rm -rf "$OLD_RUNTIME" 2>/dev/null || true
  OLD_RUNTIME=""
fi

# Install the stage launcher and default config.
cp "$SCRIPT_DIR/hyperios-launch" "$STAGE/bin/hyperios-launch.new" || refuse "cannot copy hyperios-launch"
chmod 700 "$STAGE/bin/hyperios-launch.new" || refuse "cannot chmod hyperios-launch"
mv -f "$STAGE/bin/hyperios-launch.new" "$STAGE/bin/hyperios-launch" || refuse "cannot install hyperios-launch"
if [ -f "$STAGE/runtime/bin/hyperios-panel" ]; then
  cp "$STAGE/runtime/bin/hyperios-panel" "$STAGE/bin/hyperios-panel.new" || refuse "cannot copy hyperios-panel"
  chmod 700 "$STAGE/bin/hyperios-panel.new" || refuse "cannot chmod hyperios-panel"
  mv -f "$STAGE/bin/hyperios-panel.new" "$STAGE/bin/hyperios-panel" || refuse "cannot install hyperios-panel"
fi
if [ -f "$STAGE/runtime/bin/hyperios-hostlinks" ]; then
  cp "$STAGE/runtime/bin/hyperios-hostlinks" "$STAGE/bin/hyperios-hostlinks.new" || refuse "cannot copy hyperios-hostlinks"
  chmod 700 "$STAGE/bin/hyperios-hostlinks.new" || refuse "cannot chmod hyperios-hostlinks"
  mv -f "$STAGE/bin/hyperios-hostlinks.new" "$STAGE/bin/hyperios-hostlinks" || refuse "cannot install hyperios-hostlinks"
fi

# Stage the optional GPU host payload (Reims/Metal2Vulkan host, its library and shader
# compile helper, Vulkan shim/Turnip fallback, and the guest Metal bundle) under
# $STAGE/gpu so a runtime update always carries GPU acceleration with it.
gpu_ready=0
if [ -f "$STAGE/runtime/bin/ikernel-gpuhost" ]; then
  GSTAGE="$STAGE/.gpu-stage.$$"
  rm -rf "$GSTAGE" 2>/dev/null || true
  mkdir -p "$GSTAGE/bin" "$GSTAGE/lib" "$GSTAGE/guest" || refuse "cannot create GPU staging directory"
  cp "$STAGE/runtime/bin/ikernel-gpuhost" "$GSTAGE/bin/ikernel-gpuhost" || refuse "cannot stage GPU host"
  cp "$STAGE/runtime/bin/libreims_vgpu_compile.so" "$GSTAGE/bin/libreims_vgpu_compile.so" || refuse "cannot stage GPU compile helper"
  cp "$STAGE/runtime/lib/libreims_vgpu.so" "$GSTAGE/lib/libreims_vgpu.so" || refuse "cannot stage GPU library"
  for _gf in libidroid_vulkan.so libfile_redirect_hook.so libgsl_alloc_hook.so \
             libhook_impl.so libmain_hook.so libvulkan_freedreno.so; do
    if [ -f "$STAGE/runtime/bin/$_gf" ]; then
      cp "$STAGE/runtime/bin/$_gf" "$GSTAGE/bin/$_gf" || refuse "cannot stage GPU helper $_gf"
    elif [ -f "$STAGE/runtime/lib/$_gf" ]; then
      cp "$STAGE/runtime/lib/$_gf" "$GSTAGE/lib/$_gf" || refuse "cannot stage GPU library $_gf"
    fi
  done
  cp -R "$STAGE/runtime/share/gpu/reims-graphics.bundle" "$GSTAGE/guest/reims-graphics.bundle" || refuse "cannot stage GPU guest bundle"
  if [ -f "$STAGE/runtime/share/gpu/NOTICES.txt" ]; then
    cp "$STAGE/runtime/share/gpu/NOTICES.txt" "$GSTAGE/NOTICES.txt" || refuse "cannot stage GPU notices"
  fi
  chmod 755 "$GSTAGE/bin/ikernel-gpuhost" "$GSTAGE/bin/libreims_vgpu_compile.so" \
    "$GSTAGE/guest/reims-graphics.bundle/reims-graphics" || refuse "cannot chmod GPU payload"
  for _gf in "$GSTAGE"/bin/*.so "$GSTAGE"/lib/*.so; do
    if [ -f "$_gf" ]; then
      chmod 755 "$_gf" 2>/dev/null || true
    fi
  done
  OLD_GPU=""
  if [ -e "$STAGE/gpu" ]; then
    OLD_GPU="$STAGE/.gpu-old.$$"
    rm -rf "$OLD_GPU" 2>/dev/null || true
    mv "$STAGE/gpu" "$OLD_GPU" || { rm -rf "$GSTAGE"; refuse "cannot set aside old GPU payload"; }
  fi
  if mv "$GSTAGE" "$STAGE/gpu"; then
    gpu_ready=1
    if [ -n "$OLD_GPU" ]; then
      rm -rf "$OLD_GPU" 2>/dev/null || true
    fi
  else
    if [ -n "$OLD_GPU" ] && [ -d "$OLD_GPU" ]; then
      mv "$OLD_GPU" "$STAGE/gpu" 2>/dev/null || true
    fi
    rm -rf "$GSTAGE" 2>/dev/null || true
    refuse "cannot install GPU payload into $STAGE/gpu"
  fi
elif [ -x "$STAGE/gpu/bin/ikernel-gpuhost" ]; then
  gpu_ready=1
fi

if [ ! -f "$STAGE/config/ikernel.conf" ]; then
  cat > "$STAGE/config/ikernel.conf" <<EOF
# Hyper iOS iKernel config (generated by install-runtime $VERSION; edit carefully).
# All paths are relative to the stage except socket paths, which are stage-local.
phone_display=1170x2604@3
panel=1200x2670@520
refresh=120
dynamic_island=activities
touch_rotate=0
home_cores=1
root=image/root
guest_program=/sbin/launchd
# takeover=1 (default) stops HyperOS UI/framework temporarily and presents iKernel
# directly via the root panel relay (KMS + evdev + demura HFC); 0 keeps the legacy
# hosted in-app view with HyperOS still running.
takeover=1
battery_socket=$STAGE/logs/battery.sock
audio_socket=$STAGE/logs/audio.sock
wifi_socket=$STAGE/logs/wifi.sock
# Optional hostlink bridges (uncomment when a relay is staged):
# panel_port=27042
# panel_socket=$STAGE/logs/panel.sock
EOF
  if [ "$gpu_ready" = 1 ]; then
    printf 'gpu=%s/logs/gpu.sock\n' "$STAGE" >> "$STAGE/config/ikernel.conf"
  else
    printf '# gpu=%s/logs/gpu.sock\n' "$STAGE" >> "$STAGE/config/ikernel.conf"
  fi
  chmod 600 "$STAGE/config/ikernel.conf"
elif [ "$gpu_ready" = 1 ] && ! grep -q '^gpu=' "$STAGE/config/ikernel.conf" 2>/dev/null; then
  # Upgrade an older config that predates GPU packaging without touching user keys.
  if [ -s "$STAGE/config/ikernel.conf" ] && [ -n "$(tail -c 1 "$STAGE/config/ikernel.conf" 2>/dev/null)" ]; then
    printf '\n' >> "$STAGE/config/ikernel.conf"
  fi
  printf 'gpu=%s/logs/gpu.sock\n' "$STAGE" >> "$STAGE/config/ikernel.conf" || refuse "cannot enable GPU in $STAGE/config/ikernel.conf"
fi

say "runtime=installed"
say "runtime_name=$m_name"
say "runtime_version=$m_version"
say "runtime_arch=$m_arch"
if [ -x "$STAGE/runtime/bin/fwprep" ]; then
  say "fwprep=installed"
else
  say "fwprep=missing"
fi
if [ -x "$STAGE/bin/hyperios-panel" ]; then
  say "panel_relay=installed"
else
  say "panel_relay=missing (hosted mode works; takeover=1 needs the updated runtime package)"
fi
if [ -x "$STAGE/bin/hyperios-hostlinks" ]; then
  say "host_bridge=installed"
else
  say "host_bridge=missing (audio/Wi-Fi/network/camera bridges need the updated runtime package)"
fi
if [ "$gpu_ready" = 1 ] && [ -x "$STAGE/gpu/bin/ikernel-gpuhost" ] &&
   [ -f "$STAGE/gpu/lib/libreims_vgpu.so" ] &&
   [ -f "$STAGE/gpu/guest/reims-graphics.bundle/reims-graphics" ]; then
  say "gpu_host=installed"
else
  say "gpu_host=missing (2D/CPU rendering; GPU host payload not in runtime package)"
fi
if [ -d "$STAGE/runtime/share/guest" ] && find "$STAGE/runtime/share/guest" -type f 2>/dev/null | grep -q .; then
  say "guest_helpers=packaged"
else
  say "guest_helpers=missing"
fi
say "runtime_source_repo=${m_repo:-unknown}"
say "runtime_source_ref=${m_ref:-unknown}"
say "runtime_source_commit=${m_commit:-unknown}"
say "runtime_license=${m_license:-unknown}"
say "runtime_sha256=$actual"
say "launcher=$STAGE/bin/hyperios-launch"
say "config=$STAGE/config/ikernel.conf"
say "next=prepare the iOS root at $STAGE/image/root with $STAGE/image/manifest.json, then run hyperios-ctl.sh check"
exit 0
