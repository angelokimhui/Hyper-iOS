#!/bin/sh
# SPDX-License-Identifier: MIT
# Offline host tests for the Hyper iOS safety contract. No phone, root or network needed.

set -u

ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
CTL="$ROOT/scripts/hyperios-ctl.sh"
PROBE="$ROOT/scripts/probe-device.sh"
TMP=$(mktemp -d "${TMPDIR:-/tmp}/hyperios-test.XXXXXX")
trap 'rm -rf "$TMP"' EXIT HUP INT TERM

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); printf 'ok %d - %s\n' "$PASS" "$1"; }
not_ok() { FAIL=$((FAIL + 1)); printf 'not ok %d - %s\n' "$FAIL" "$1"; }
check_eq() {
  _desc=$1
  _want=$2
  _got=$3
  if [ "$_got" = "$_want" ]; then ok "$_desc"; else not_ok "$_desc (want=$_want got=$_got)"; fi
}
check_contains() {
  _desc=$1
  _needle=$2
  _hay=$3
  case "$_hay" in
    *"$_needle"*) ok "$_desc" ;;
    *) not_ok "$_desc (missing: $_needle)" ;;
  esac
}
sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}
make_runtime_pkg() {
  _dir=$1
  _ver=$2
  mkdir -p "$_dir/bin"
  cat > "$_dir/bin/ikernel" <<'EOF'
#!/bin/sh
echo "fake ikernel"
EOF
  chmod +x "$_dir/bin/ikernel"
  cat > "$_dir/runtime.manifest" <<EOF
runtime_format=1
name=ikernel
version=$_ver
source_repo=https://example.invalid/idroid
source_ref=test
source_commit=0000000000000000000000000000000000000000
arch=arm64
sha256=$(sha256_file "$_dir/bin/ikernel")
license=GPL-3.0-or-later
EOF
  printf 'fake license\n' > "$_dir/LICENSE.ikernel"
}

# Fixture getprop for a Xiaomi 15 (dada) on HyperOS 4.
cat > "$TMP/getprop" <<'EOF'
#!/bin/sh
case "$1" in
  ro.product.model) echo 24129PN74G ;;
  ro.product.device) echo dada ;;
  ro.soc.model) echo SM8750 ;;
  ro.board.platform) echo sun ;;
  ro.build.version.release) echo 17 ;;
  ro.mi.os.version.incremental) echo OS4.0.1.0.XOCMIXM ;;
  ro.boot.flash.locked) echo 1 ;;
  ro.boot.verifiedbootstate) echo green ;;
  ro.boot.vbmeta.device_state) echo locked ;;
  # Do not answer any other property.
  *) : ;;
esac
EOF
chmod +x "$TMP/getprop"
export HYPERIOS_GETPROP="$TMP/getprop"

# 1. Version and help.
out=$(sh "$CTL" version 2>&1)
check_contains "version prints" "hyper-ios-ctl version=" "$out"
out=$(sh "$CTL" help 2>&1)
check_contains "help explains stage-only policy" "never flashes" "$out"

# 2. Default stage safety and path guard.
STAGE="$TMP/stage"
export HYPERIOS_STAGE="$STAGE"
export HYPERIOS_ALLOW_CUSTOM_STAGE=1
out=$(sh "$CTL" assert-safe-path "$STAGE/bin/hyperios-launch" 2>&1); rc=$?
check_eq "stage path accepted" "0" "$rc"
for bad in /system/build.prop /vendor/etc/fstab.qcom /odm/etc/build.prop /dev/block/by-name/boot_b /boot /init_boot /proc/cmdline /sys/class/kgsl "$STAGE/../system" "$STAGE/../../vendor" "relative/path"; do
  sh "$CTL" assert-safe-path "$bad" >/dev/null 2>&1; rc=$?
  check_eq "path refused: $bad" "2" "$rc"
done

# 3. A custom stage is refused unless explicitly enabled.
out=$(HYPERIOS_STAGE="$STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=0 sh "$CTL" stage 2>&1); rc=$?
check_eq "custom stage refused without override" "2" "$rc"
check_contains "custom stage refusal explains override" "HYPERIOS_ALLOW_CUSTOM_STAGE=1" "$out"

# 4. Stage writes only the six stage directories, never follows a symlink.
out=$(sh "$CTL" stage 2>&1); rc=$?
check_eq "stage init succeeds" "0" "$rc"
dirs=$(cd "$STAGE" && for d in *; do [ -d "$d" ] && printf '%s\n' "$d"; done | sort | tr '\n' ' ')
check_eq "stage has only the expected dirs" "bin config image logs reports runtime " "$dirs"
ln -s /system "$TMP/stage-link"
out=$(HYPERIOS_STAGE="$TMP/stage-link" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" stage 2>&1); rc=$?
check_eq "symlinked stage refused" "2" "$rc"
check_contains "symlink refusal names symlink" "symlink" "$out"

# 5. Preflight is read-only and reports not-ready with no runtime/image.
before=$(cd "$STAGE" && find . -type f | sort | tr '\n' ' ')
out=$(sh "$CTL" check 2>&1); rc=$?
after=$(cd "$STAGE" && find . -type f | sort | tr '\n' ' ')
check_eq "check exits 3 when not ready" "3" "$rc"
check_contains "check recognizes Xiaomi 15" "check device=pass" "$out"
check_contains "check reports missing runtime" "check runtime=fail" "$out"
check_contains "check reports missing image" "check image=fail" "$out"
check_contains "check verdict" "verdict=not-ready" "$out"
check_eq "check writes no files" "$before" "$after"

# 6. An unsupported device is rejected even if root would pass.
cat > "$TMP/getprop-other" <<'EOF'
#!/bin/sh
case "$1" in
  ro.product.model) echo SM-S938B ;;
  ro.product.device) echo pa3q ;;
  ro.soc.model) echo SM8750 ;;
  ro.board.platform) echo sun ;;
  *) : ;;
esac
EOF
chmod +x "$TMP/getprop-other"
out=$(HYPERIOS_GETPROP="$TMP/getprop-other" sh "$CTL" check 2>&1); rc=$?
check_eq "other phone fails preflight" "3" "$rc"
check_contains "other phone names the failure" "check device=fail" "$out"

# 7. Switch is refused when not ready and never launches anything.
out=$(HYPERIOS_ENABLE_SWITCH=1 sh "$CTL" switch 2>&1); rc=$?
check_eq "switch refused while not ready" "3" "$rc"
check_contains "switch says nothing changed" "nothing was changed" "$out"
check_eq "no session pid was written" "absent" "$(if [ -e "$STAGE/logs/session.pid" ]; then echo present; else echo absent; fi)"

# 8. Return refuses a stale, malformed or unrelated pid.
printf '999999\n' > "$STAGE/logs/session.pid"
out=$(sh "$CTL" return 2>&1); rc=$?
check_eq "return refuses stale pid" "3" "$rc"
printf 'abc\n' > "$STAGE/logs/session.pid"
out=$(sh "$CTL" return 2>&1); rc=$?
check_eq "return refuses non-numeric pid" "2" "$rc"
printf '%s\n' "$$" > "$STAGE/logs/session.pid"
out=$(sh "$CTL" return 2>&1); rc=$?
check_eq "return refuses unrelated process" "2" "$rc"
rm -f "$STAGE/logs/session.pid"
out=$(sh "$CTL" return 2>&1); rc=$?
check_eq "return is idle without pid" "3" "$rc"

# 9. Unknown commands and probe arguments are refused.
sh "$CTL" flash-system >/dev/null 2>&1; rc=$?
check_eq "unknown ctl command refused" "2" "$rc"
sh "$PROBE" extra-arg >/dev/null 2>&1; rc=$?
check_eq "probe refuses arguments" "2" "$rc"

# 10. The probe is read-only, prints fixture identity and leaves files untouched.
out=$(sh "$PROBE" 2>&1); rc=$?
check_eq "probe exits 0" "0" "$rc"
check_contains "probe uses getprop fixture" "ro.product.model=24129PN74G" "$out"
check_contains "probe ends with marker" "probe=done" "$out"

# 11. Launcher help/version work without a stage.
out=$(sh "$ROOT/scripts/hyperios-launch" --version 2>&1); rc=$?
check_eq "launcher --version" "0" "$rc"
check_contains "launcher version text" "hyperios-launch version=" "$out"
out=$(sh "$ROOT/scripts/hyperios-launch" --help 2>&1); rc=$?
check_eq "launcher --help" "0" "$rc"

# 12. Runtime directory install into a separate stage, then runtime check passes and
#     the launcher prints the iKernel command only after the image root exists.
RT_SRC="$TMP/runtime-dir-src"
make_runtime_pkg "$RT_SRC" "test-dir-1"
RT_STAGE="$TMP/stage-runtime"
out=$(HYPERIOS_STAGE="$RT_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_SRC" 2>&1); rc=$?
check_eq "install-runtime dir succeeds" "0" "$rc"
check_contains "install-runtime dir reports installed" "runtime=installed" "$out"
check_contains "install-runtime dir reports version" "runtime_version=test-dir-1" "$out"
check_eq "launcher installed executable" "yes" "$(if [ -x "$RT_STAGE/bin/hyperios-launch" ]; then echo yes; else echo no; fi)"
check_eq "ikernel installed executable" "yes" "$(if [ -x "$RT_STAGE/runtime/bin/ikernel" ]; then echo yes; else echo no; fi)"
check_eq "ikernel config created" "yes" "$(if [ -f "$RT_STAGE/config/ikernel.conf" ]; then echo yes; else echo no; fi)"
out=$(HYPERIOS_STAGE="$RT_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" check 2>&1); rc=$?
check_contains "check sees installed runtime" "check runtime=pass" "$out"
check_contains "check still needs image root" "check image=fail" "$out"
out=$(HYPERIOS_STAGE="$RT_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$RT_STAGE/bin/hyperios-launch" --stage "$RT_STAGE" --print 2>&1); rc=$?
check_eq "launcher refuses without image root" "2" "$rc"
check_contains "launcher explains missing image root" "iOS image root missing" "$out"
mkdir -p "$RT_STAGE/image/root"
printf '{}\n' > "$RT_STAGE/image/manifest.json"
out=$(HYPERIOS_STAGE="$RT_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$RT_STAGE/bin/hyperios-launch" --stage "$RT_STAGE" --print 2>&1); rc=$?
check_eq "launcher --print succeeds with image root" "0" "$rc"
check_contains "launcher command has ikernel" "runtime/bin/ikernel" "$out"
check_contains "launcher command has root flag" "--root" "$out"
check_contains "launcher command has stage root" "$RT_STAGE/image/root" "$out"
check_contains "launcher command has display flag" "--phone-display" "$out"
check_contains "launcher command has display" "1170x2604@3" "$out"
check_contains "launcher command has launchd" "/sbin/launchd" "$out"
check_contains "launcher command has battery socket" "--battery-socket" "$out"
check_contains "launcher command has stage battery socket" "$RT_STAGE/logs/battery.sock" "$out"
printf 'takeover=1\n' >> "$RT_STAGE/config/ikernel.conf"
out=$(HYPERIOS_STAGE="$RT_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$RT_STAGE/bin/hyperios-launch" --stage "$RT_STAGE" --print 2>&1); rc=$?
check_eq "launcher --print accepts takeover key" "0" "$rc"
case "$out" in
  *takeover*) not_ok "takeover key is not passed to ikernel" ;;
  *) ok "takeover key is not passed to ikernel" ;;
esac
# Basic GPU acceleration: GPU host is optional and uses the existing panel-link display path.
printf '#!/bin/sh\nexit 0\n' > "$RT_STAGE/runtime/bin/ikernel-gpuhost"
chmod +x "$RT_STAGE/runtime/bin/ikernel-gpuhost"
printf 'gpu=%s/logs/gpu.sock\n' "$RT_STAGE" >> "$RT_STAGE/config/ikernel.conf"
out=$(HYPERIOS_STAGE="$RT_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$RT_STAGE/bin/hyperios-launch" --stage "$RT_STAGE" --print 2>&1); rc=$?
check_eq "launcher --print with gpu host succeeds" "0" "$rc"
check_contains "launcher passes gpu socket" "'--gpu' '$RT_STAGE/logs/gpu.sock'" "$out"
check_contains "launcher excludes camera gpu service" "'--gpu-not' 'cameracaptured'" "$out"
check_contains "launcher disables precompiled pipelines for gpu" "'--system-env' 'CA_DISABLE_PRECOMPILED_PIPELINES=1'" "$out"
case "$out" in
  *--display*) not_ok "basic gpu launch does not use display link" ;;
  *) ok "basic gpu launch does not use display link" ;;
esac
rm -f "$RT_STAGE/runtime/bin/ikernel-gpuhost"
out=$(HYPERIOS_STAGE="$RT_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" check 2>&1); rc=$?
check_contains "check runtime passes after image prep" "check runtime=pass" "$out"
check_contains "check image passes after image prep" "check image=pass" "$out"

# 13. Runtime package validation: bad hash is refused and leaves no runtime installed.
RT_BAD="$TMP/runtime-bad"
make_runtime_pkg "$RT_BAD" "test-bad-1"
sed -i 's/^sha256=.*/sha256=0000000000000000000000000000000000000000000000000000000000000000/' "$RT_BAD/runtime.manifest"
BAD_STAGE="$TMP/stage-runtime-bad"
out=$(HYPERIOS_STAGE="$BAD_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_BAD" 2>&1); rc=$?
check_eq "bad hash runtime refused" "2" "$rc"
check_contains "bad hash names mismatch" "sha256 mismatch" "$out"
check_eq "bad hash leaves no ikernel" "absent" "$(if [ -e "$BAD_STAGE/runtime/bin/ikernel" ]; then echo present; else echo absent; fi)"

# 14. Valid gzip tar package installs; symlink and traversal archives are refused.
RT_OK="$TMP/runtime-ok"
make_runtime_pkg "$RT_OK" "test-tar-1"
( cd "$RT_OK" && tar -czf "$TMP/runtime-ok.tgz" runtime.manifest LICENSE.ikernel bin )
TAR_STAGE="$TMP/stage-runtime-tar"
out=$(HYPERIOS_STAGE="$TAR_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$TMP/runtime-ok.tgz" 2>&1); rc=$?
check_eq "install-runtime tar succeeds" "0" "$rc"
check_contains "tar runtime reports version" "runtime_version=test-tar-1" "$out"
check_eq "tar runtime file installed" "yes" "$(if [ -x "$TAR_STAGE/runtime/bin/ikernel" ]; then echo yes; else echo no; fi)"

mkdir -p "$TMP/symlink-src"
ln -s /etc/passwd "$TMP/symlink-src/runtime.manifest"
tar -czf "$TMP/runtime-symlink.tgz" -C "$TMP/symlink-src" runtime.manifest
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-symlink" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$TMP/runtime-symlink.tgz" 2>&1); rc=$?
check_eq "symlink archive refused" "2" "$rc"
check_contains "symlink archive names non-regular entry" "non-regular entries" "$out"

# Panel relay may ship in a runtime package; it is hash-checked and staged in bin.
RT_PANEL="$TMP/runtime-panel"
make_runtime_pkg "$RT_PANEL" "test-panel-1"
printf '#!/bin/sh\necho fake panel relay\n' > "$RT_PANEL/bin/hyperios-panel"
chmod +x "$RT_PANEL/bin/hyperios-panel"
panel_sha=$(sha256_file "$RT_PANEL/bin/hyperios-panel")
printf 'panel_sha256=%s\n' "$panel_sha" >> "$RT_PANEL/runtime.manifest"
PANEL_STAGE="$TMP/stage-runtime-panel"
out=$(HYPERIOS_STAGE="$PANEL_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_PANEL" 2>&1); rc=$?
check_eq "panel runtime install succeeds" "0" "$rc"
check_contains "panel runtime reports relay installed" "panel_relay=installed" "$out"
check_eq "panel relay staged executable in bin" "yes" "$(if [ -x "$PANEL_STAGE/bin/hyperios-panel" ]; then echo yes; else echo no; fi)"
RT_PANEL_BAD="$TMP/runtime-panel-bad"
make_runtime_pkg "$RT_PANEL_BAD" "test-panel-bad"
printf '#!/bin/sh\necho fake panel relay\n' > "$RT_PANEL_BAD/bin/hyperios-panel"
chmod +x "$RT_PANEL_BAD/bin/hyperios-panel"
printf 'panel_sha256=0000000000000000000000000000000000000000000000000000000000000000\n' >> "$RT_PANEL_BAD/runtime.manifest"
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-panel-bad" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_PANEL_BAD" 2>&1); rc=$?
check_eq "bad panel hash refused" "2" "$rc"
check_contains "bad panel hash names mismatch" "bin/hyperios-panel sha256 mismatch" "$out"

# Host bridges and guest helpers in a runtime package are hash-checked too.
RT_HOST="$TMP/runtime-host"
make_runtime_pkg "$RT_HOST" "test-host-1"
printf '#!/bin/sh\necho fake host bridge\n' > "$RT_HOST/bin/hyperios-hostlinks"
chmod +x "$RT_HOST/bin/hyperios-hostlinks"
host_sha=$(sha256_file "$RT_HOST/bin/hyperios-hostlinks")
printf 'hostlinks_sha256=%s\n' "$host_sha" >> "$RT_HOST/runtime.manifest"
HOST_STAGE="$TMP/stage-runtime-host"
out=$(HYPERIOS_STAGE="$HOST_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_HOST" 2>&1); rc=$?
check_eq "host bridge runtime install succeeds" "0" "$rc"
check_contains "host bridge runtime reports installed" "host_bridge=installed" "$out"
check_eq "host bridge staged executable in bin" "yes" "$(if [ -x "$HOST_STAGE/bin/hyperios-hostlinks" ]; then echo yes; else echo no; fi)"
RT_HOST_BAD="$TMP/runtime-host-bad"
make_runtime_pkg "$RT_HOST_BAD" "test-host-bad"
printf '#!/bin/sh\necho fake host bridge\n' > "$RT_HOST_BAD/bin/hyperios-hostlinks"
chmod +x "$RT_HOST_BAD/bin/hyperios-hostlinks"
printf 'hostlinks_sha256=0000000000000000000000000000000000000000000000000000000000000000\n' >> "$RT_HOST_BAD/runtime.manifest"
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-host-bad" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_HOST_BAD" 2>&1); rc=$?
check_eq "bad host bridge hash refused" "2" "$rc"
check_contains "bad host bridge hash names mismatch" "bin/hyperios-hostlinks sha256 mismatch" "$out"

RT_GUEST="$TMP/runtime-guest"
make_runtime_pkg "$RT_GUEST" "test-guest-1"
mkdir -p "$RT_GUEST/share/guest/daemons"
printf 'fake dns daemon\n' > "$RT_GUEST/share/guest/daemons/idroid-dns"
dns_sha=$(sha256_file "$RT_GUEST/share/guest/daemons/idroid-dns")
printf 'guest_dns_sha256=%s\n' "$dns_sha" >> "$RT_GUEST/runtime.manifest"
tar -czf "$TMP/runtime-guest.tgz" -C "$RT_GUEST" runtime.manifest LICENSE.ikernel bin share
GUEST_STAGE="$TMP/stage-runtime-guest"
out=$(HYPERIOS_STAGE="$GUEST_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$TMP/runtime-guest.tgz" 2>&1); rc=$?
check_eq "guest helper tar runtime install succeeds" "0" "$rc"
check_contains "guest helper tar reports packaged" "guest_helpers=packaged" "$out"
check_eq "guest dns staged under runtime/share" "yes" "$(if [ -f "$GUEST_STAGE/runtime/share/guest/daemons/idroid-dns" ]; then echo yes; else echo no; fi)"
RT_GUEST_BAD="$TMP/runtime-guest-bad"
make_runtime_pkg "$RT_GUEST_BAD" "test-guest-bad"
mkdir -p "$RT_GUEST_BAD/share/guest/daemons"
printf 'fake dns daemon\n' > "$RT_GUEST_BAD/share/guest/daemons/idroid-dns"
printf 'guest_dns_sha256=0000000000000000000000000000000000000000000000000000000000000000\n' >> "$RT_GUEST_BAD/runtime.manifest"
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-guest-bad" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_GUEST_BAD" 2>&1); rc=$?
check_eq "bad guest helper hash refused" "2" "$rc"
check_contains "bad guest helper hash names mismatch" "guest dns sha256 mismatch" "$out"

# GPU host payload in a runtime package is hash-checked, staged under gpu/ and enabled in config.
RT_GPU="$TMP/runtime-gpu"
make_runtime_pkg "$RT_GPU" "test-gpu-1"
mkdir -p "$RT_GPU/lib" "$RT_GPU/share/gpu/reims-graphics.bundle"
printf '#!/bin/sh\necho fake gpu host\n' > "$RT_GPU/bin/ikernel-gpuhost"
printf 'fake compile helper\n' > "$RT_GPU/bin/libreims_vgpu_compile.so"
printf 'fake vgpu library\n' > "$RT_GPU/lib/libreims_vgpu.so"
printf 'fake metal bundle\n' > "$RT_GPU/share/gpu/reims-graphics.bundle/reims-graphics"
printf '<plist/>\n' > "$RT_GPU/share/gpu/reims-graphics.bundle/Info.plist"
chmod +x "$RT_GPU/bin/ikernel-gpuhost" "$RT_GPU/share/gpu/reims-graphics.bundle/reims-graphics"
{
  printf 'gpu_host_sha256=%s\n' "$(sha256_file "$RT_GPU/bin/ikernel-gpuhost")"
  printf 'gpu_compile_sha256=%s\n' "$(sha256_file "$RT_GPU/bin/libreims_vgpu_compile.so")"
  printf 'gpu_vgpu_sha256=%s\n' "$(sha256_file "$RT_GPU/lib/libreims_vgpu.so")"
  printf 'gpu_bundle_sha256=%s\n' "$(sha256_file "$RT_GPU/share/gpu/reims-graphics.bundle/reims-graphics")"
  printf 'gpu_bundle_plist_sha256=%s\n' "$(sha256_file "$RT_GPU/share/gpu/reims-graphics.bundle/Info.plist")"
} >> "$RT_GPU/runtime.manifest"
GPU_STAGE="$TMP/stage-runtime-gpu"
mkdir -p "$GPU_STAGE/config" "$GPU_STAGE/image/root"
printf 'phone_display=1170x2604@3' > "$GPU_STAGE/config/ikernel.conf"
printf '{}\n' > "$GPU_STAGE/image/manifest.json"
out=$(HYPERIOS_STAGE="$GPU_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_GPU" 2>&1); rc=$?
check_eq "GPU runtime install succeeds" "0" "$rc"
check_contains "GPU runtime reports host installed" "gpu_host=installed" "$out"
check_eq "GPU host staged executable in gpu/bin" "yes" "$(if [ -x "$GPU_STAGE/gpu/bin/ikernel-gpuhost" ]; then echo yes; else echo no; fi)"
check_eq "GPU compile helper staged in gpu/bin" "yes" "$(if [ -x "$GPU_STAGE/gpu/bin/libreims_vgpu_compile.so" ]; then echo yes; else echo no; fi)"
check_eq "GPU vgpu library staged in gpu/lib" "yes" "$(if [ -f "$GPU_STAGE/gpu/lib/libreims_vgpu.so" ]; then echo yes; else echo no; fi)"
check_eq "GPU guest bundle staged under gpu/guest" "yes" "$(if [ -f "$GPU_STAGE/gpu/guest/reims-graphics.bundle/reims-graphics" ]; then echo yes; else echo no; fi)"
check_contains "GPU runtime enables gpu socket in existing config" "gpu=$GPU_STAGE/logs/gpu.sock" "$(cat "$GPU_STAGE/config/ikernel.conf")"
check_contains "GPU runtime migration keeps existing config keys" "phone_display=1170x2604@3" "$(cat "$GPU_STAGE/config/ikernel.conf")"
out=$(HYPERIOS_STAGE="$GPU_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$GPU_STAGE/bin/hyperios-launch" --stage "$GPU_STAGE" --print 2>&1); rc=$?
check_eq "launcher --print with staged GPU package succeeds" "0" "$rc"
check_contains "launcher passes staged gpu socket" "'--gpu' '$GPU_STAGE/logs/gpu.sock'" "$out"
check_contains "launcher uses staged GPU env flags" "'--system-env' 'CA_DISABLE_PRECOMPILED_PIPELINES=1'" "$out"

RT_GPU_BAD="$TMP/runtime-gpu-bad"
cp -R "$RT_GPU" "$RT_GPU_BAD"
sed -i 's/^gpu_host_sha256=.*/gpu_host_sha256=0000000000000000000000000000000000000000000000000000000000000000/' "$RT_GPU_BAD/runtime.manifest"
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-gpu-bad" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_GPU_BAD" 2>&1); rc=$?
check_eq "bad GPU host hash refused" "2" "$rc"
check_contains "bad GPU host hash names mismatch" "bin/ikernel-gpuhost sha256 mismatch" "$out"

RT_GPU_BAD2="$TMP/runtime-gpu-incomplete"
cp -R "$RT_GPU" "$RT_GPU_BAD2"
rm -f "$RT_GPU_BAD2/lib/libreims_vgpu.so"
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-gpu-incomplete" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_GPU_BAD2" 2>&1); rc=$?
check_eq "incomplete GPU package refused" "2" "$rc"
check_contains "incomplete GPU package names missing file" "GPU host package is incomplete: missing lib/libreims_vgpu.so" "$out"

RT_GPU_BAD3="$TMP/runtime-gpu-nohash"
cp -R "$RT_GPU" "$RT_GPU_BAD3"
sed -i '/^gpu_vgpu_sha256=/d' "$RT_GPU_BAD3/runtime.manifest"
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-gpu-nohash" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$RT_GPU_BAD3" 2>&1); rc=$?
check_eq "GPU package missing manifest hash refused" "2" "$rc"
check_contains "GPU package missing hash names manifest field" "runtime manifest has no gpu_vgpu_sha256" "$out"

mkdir -p "$TMP/traversal-src/sub"
printf 'escape\n' > "$TMP/traversal-src/escape.txt"
tar -czPf "$TMP/runtime-traversal.tgz" -C "$TMP/traversal-src/sub" ../escape.txt
out=$(HYPERIOS_STAGE="$TMP/stage-runtime-traversal" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" install-runtime "$TMP/runtime-traversal.tgz" 2>&1); rc=$?
check_eq "traversal archive refused" "2" "$rc"
check_contains "traversal archive explains escape" "escapes or is absolute" "$out"

# 15. Integration config: defaults, allowlisted stage-only write, and refusals.
CFG_STAGE="$TMP/stage-config"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-get 2>&1); rc=$?
check_eq "config-get defaults succeeds" "0" "$rc"
check_contains "config-get marks defaults" "source=defaults" "$out"
check_contains "config-get has display default" "phone_display=1170x2604@3" "$out"
check_contains "config-get has takeover default enabled" "takeover=1" "$out"
check_contains "config-get has battery socket default" "battery_socket=$CFG_STAGE/logs/battery.sock" "$out"
check_contains "config-get has audio socket default" "audio_socket=$CFG_STAGE/logs/audio.sock" "$out"
check_contains "config-get has wifi socket default" "wifi_socket=$CFG_STAGE/logs/wifi.sock" "$out"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-set phone_display=1200x2670@2 dynamic_island=always home_cores=0 takeover=0 gpu="$CFG_STAGE/logs/gpu.sock" 2>&1); rc=$?
check_eq "config-set succeeds" "0" "$rc"
check_contains "config-set reports update" "config=updated" "$out"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-get 2>&1); rc=$?
check_contains "config-get marks file" "source=file" "$out"
check_contains "config-set persisted display" "phone_display=1200x2670@2" "$out"
check_contains "config-set persisted dynamic_island" "dynamic_island=always" "$out"
check_contains "config-set persisted home_cores" "home_cores=0" "$out"
check_contains "config-set persisted takeover" "takeover=0" "$out"
check_eq "config-set writes only stage config" "yes" "$(if [ -f "$CFG_STAGE/config/ikernel.conf" ]; then echo yes; else echo no; fi)"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-set bad_key=1 2>&1); rc=$?
check_eq "config-set refuses unknown key" "2" "$rc"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-set 'phone_display=1200 2670' 2>&1); rc=$?
check_eq "config-set refuses whitespace value" "2" "$rc"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-set dynamic_island=maybe 2>&1); rc=$?
check_eq "config-set refuses bad enum" "2" "$rc"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-set takeover=maybe 2>&1); rc=$?
check_eq "config-set refuses bad takeover value" "2" "$rc"
check_contains "config-set explains takeover value" "takeover must be 0 or 1" "$out"
out=$(HYPERIOS_STAGE="$CFG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" config-set 2>&1); rc=$?
check_eq "config-set needs key=value" "2" "$rc"
check_eq "config-set refused writes did not corrupt file" "yes" "$(if grep -q '^phone_display=1200x2670@2$' "$CFG_STAGE/config/ikernel.conf"; then echo yes; else echo no; fi)"

# 16. Image installation: IPSW verify-only, fake fwprep init, already-initialized, reset, refusals.
FAKE_IPSW="$TMP/fake-iphone.ipsw"
printf 'PK\003\004fake-ipsw-content-for-hyper-ios-tests\n' > "$FAKE_IPSW"
FAKE_SIZE=$(wc -c < "$FAKE_IPSW" | tr -d ' ')
FAKE_SHA=$(sha256_file "$FAKE_IPSW")
FAKE_FWPREP="$TMP/fake-fwprep"
cat > "$FAKE_FWPREP" <<'EOF'
#!/bin/sh
# Stand-in for iDroid fwprep: records args and creates the two volume markers.
root=""
prev=""
for a in "$@"; do
  if [ "$prev" = "-root" ]; then root=$a; fi
  prev=$a
done
[ -n "$root" ] || exit 9
mkdir -p "$root/private/var"
: > "$root/.system-volume"
: > "$root/private/var/.data-volume"
exit 0
EOF
chmod +x "$FAKE_FWPREP"
IMG_STAGE="$TMP/stage-image"
mkdir -p "$IMG_STAGE/runtime/bin" "$IMG_STAGE/bin"
printf '#!/bin/sh\nexit 0\n' > "$IMG_STAGE/runtime/bin/ikernel"
chmod +x "$IMG_STAGE/runtime/bin/ikernel"
cp "$ROOT/scripts/hyperios-launch" "$IMG_STAGE/bin/hyperios-launch"
chmod +x "$IMG_STAGE/bin/hyperios-launch"
printf 'runtime_format=1\nname=ikernel\nversion=test-img\narch=arm64\nsha256=0000000000000000000000000000000000000000000000000000000000000000\n' > "$IMG_STAGE/runtime/runtime.manifest"
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --verify-only 2>&1); rc=$?
check_eq "init-image verify-only succeeds" "0" "$rc"
check_contains "init-image verify reports verified" "ipsw_verified=yes" "$out"
check_contains "init-image verify reports sha" "ipsw_sha256=$FAKE_SHA" "$out"
check_eq "verify-only writes no image root" "absent" "$(if [ -e "$IMG_STAGE/image/root" ]; then echo present; else echo absent; fi)"

# Quick status check (size only, no hashing / no writes).
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --status-only 2>&1); rc=$?
check_eq "init-image status-only finds cached IPSW" "0" "$rc"
check_contains "status-only reports present" "ipsw_present=yes" "$out"
check_contains "status-only reports size match" "ipsw_size_match=yes" "$out"
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$TMP/no-such.ipsw" --status-only 2>&1); rc=$?
check_eq "status-only reports missing IPSW" "3" "$rc"
check_contains "status-only missing marker" "ipsw_present=no" "$out"
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE=1 HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --status-only 2>&1); rc=$?
check_eq "status-only reports wrong size" "3" "$rc"
check_contains "status-only wrong-size marker" "ipsw_size_match=no" "$out"

# Wrong size / wrong hash are refused.
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE=1 HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --verify-only 2>&1); rc=$?
check_eq "init-image refuses wrong size" "2" "$rc"
check_contains "init-image names size mismatch" "size mismatch" "$out"
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256=0000000000000000000000000000000000000000000000000000000000000000 \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --verify-only 2>&1); rc=$?
check_eq "init-image refuses wrong sha" "2" "$rc"
check_contains "init-image names sha mismatch" "sha256 mismatch" "$out"

# Missing fwprep is refused.
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" 2>&1); rc=$?
check_eq "init-image refuses missing fwprep" "2" "$rc"
check_contains "init-image names fwprep" "fwprep missing" "$out"

# Full init with fake fwprep creates image/root + manifest.
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --fwprep "$FAKE_FWPREP" 2>&1); rc=$?
check_eq "init-image with fake fwprep succeeds" "0" "$rc"
check_contains "init-image reports initialized" "image=initialized" "$out"
check_eq "init-image created volume marker" "yes" "$(if [ -f "$IMG_STAGE/image/root/.system-volume" ]; then echo yes; else echo no; fi)"
check_contains "init-image manifest has build" '"build": "24B156"' "$(cat "$IMG_STAGE/image/manifest.json" 2>/dev/null)"
check_contains "init-image manifest has sha" "$FAKE_SHA" "$(cat "$IMG_STAGE/image/manifest.json" 2>/dev/null)"
out=$(HYPERIOS_GETPROP="$TMP/getprop" HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" check 2>&1); rc=$?
check_contains "check image passes after init" "check image=pass" "$out"
check_contains "check runtime passes for image test stage" "check runtime=pass" "$out"

# Second init without --reset is a no-op; --reset rebuilds.
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --fwprep "$FAKE_FWPREP" 2>&1); rc=$?
check_eq "second init without reset is a no-op" "0" "$rc"
check_contains "second init reports already-initialized" "image=already-initialized" "$out"
printf 'sentinel\n' > "$IMG_STAGE/image/root/sentinel"
out=$(HYPERIOS_ALLOW_NONROOT=1 HYPERIOS_STAGE="$IMG_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 \
  HYPERIOS_IPSW_EXPECTED_SIZE="$FAKE_SIZE" HYPERIOS_IPSW_EXPECTED_SHA256="$FAKE_SHA" \
  sh "$ROOT/scripts/hyperios-ctl.sh" init-image --ipsw "$FAKE_IPSW" --fwprep "$FAKE_FWPREP" --reset 2>&1); rc=$?
check_eq "init-image --reset succeeds" "0" "$rc"
check_eq "init-image --reset rebuilt root" "absent" "$(if [ -e "$IMG_STAGE/image/root/sentinel" ]; then echo present; else echo absent; fi)"
check_eq "IPSW in downloads/cache untouched after reset" "yes" "$(if [ -f "$FAKE_IPSW" ]; then echo yes; else echo no; fi)"

# 17. Takeover supervisor script: help, inactive status, path/command refusals (no device access).
TKO="$ROOT/scripts/hyperios-takeover.sh"
out=$(sh "$TKO" --help 2>&1); rc=$?
check_eq "takeover help succeeds" "0" "$rc"
check_contains "takeover help names reboot recovery" "reboot always restores" "$out"
out=$(HYPERIOS_STAGE="$TMP/stage-takeover" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$TKO" status 2>&1); rc=$?
check_eq "takeover status inactive succeeds" "0" "$rc"
check_contains "takeover status reports inactive" "takeover=inactive" "$out"
out=$(HYPERIOS_STAGE=/system HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$TKO" status 2>&1); rc=$?
check_eq "takeover refuses system stage" "2" "$rc"
check_contains "takeover explains unsafe stage" "may not point at a system" "$out"
out=$(HYPERIOS_STAGE="$TMP/stage-takeover" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$TKO" bogus 2>&1); rc=$?
check_eq "takeover refuses unknown command" "2" "$rc"
out=$(sh "$TKO" version 2>&1); rc=$?
check_eq "takeover version succeeds" "0" "$rc"
check_contains "takeover version text" "hyperios-takeover version=" "$out"

# 18. Self-healing cleanup when a crash left takeover markers behind but HyperOS is running.
cat > "$TMP/getprop-hyperos" <<'EOF'
#!/bin/sh
case "$1" in
  ro.product.model) echo 24129PN74G ;;
  ro.product.device) echo dada ;;
  ro.soc.model) echo SM8750 ;;
  ro.board.platform) echo sun ;;
  init.svc.zygote) echo running ;;
  init.svc.surfaceflinger) echo running ;;
  init.svc.vendor.qti.hardware.display.composer) echo running ;;
  *) : ;;
esac
EOF
chmod +x "$TMP/getprop-hyperos"
cat > "$TMP/pidof" <<'EOF'
#!/bin/sh
case "$1" in
  system_server) echo 4242; exit 0 ;;
  *) exit 1 ;;
esac
EOF
chmod +x "$TMP/pidof"
MARK_STAGE="$TMP/stage-markers"
HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" stage >/dev/null 2>&1
make_stale_markers() {
  mkdir -p "$MARK_STAGE/logs"
  printf '0\n' > "$MARK_STAGE/logs/takeover.session"
  printf '999999\n' > "$MARK_STAGE/logs/takeover.pid"
  : > "$MARK_STAGE/logs/return.request"
  printf 'ok\n' > "$MARK_STAGE/logs/display_ok"
  printf '999998\n' > "$MARK_STAGE/logs/session.pid"
  : > "$MARK_STAGE/logs/battery.sock"
  : > "$MARK_STAGE/logs/gpu.sock"
  : > "$MARK_STAGE/logs/wpa.paused"
}
marker_state() {
  if [ -e "$MARK_STAGE/logs/$1" ]; then printf present; else printf absent; fi
}
make_stale_markers
out=$(HYPERIOS_GETPROP="$TMP/getprop" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" check 2>&1); rc=$?
check_contains "stale markers kept when HyperOS not verified" "check session=info (recorded)" "$out"
check_eq "stale takeover marker preserved without HyperOS proof" "present" "$(marker_state takeover.session)"
HYPERIOS_GETPROP="$TMP/getprop-hyperos" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" check >"$TMP/check-clean.out" 2>&1
out=$(cat "$TMP/check-clean.out")
check_contains "check reports clearing stale markers" "check session=info (none; cleared stale session markers — HyperOS verified running)" "$out"
for f in takeover.session takeover.pid return.request display_ok session.pid battery.sock gpu.sock wpa.paused; do
  check_eq "check cleared stale $f" "absent" "$(marker_state "$f")"
done

make_stale_markers
out=$(HYPERIOS_GETPROP="$TMP/getprop-hyperos" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$TKO" status 2>&1); rc=$?
check_eq "takeover status self-heals stale markers" "0" "$rc"
check_contains "takeover status reports cleared stale markers" "takeover=inactive (cleared stale session markers" "$out"
check_eq "status cleared stale takeover pid" "absent" "$(marker_state takeover.pid)"

make_stale_markers
out=$(HYPERIOS_GETPROP="$TMP/getprop-hyperos" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$TKO" return 2>&1); rc=$?
check_eq "takeover return self-heals when HyperOS is already running" "0" "$rc"
check_contains "takeover return reports verified HyperOS" "takeover=returned (HyperOS verified running; cleared stale session markers)" "$out"
check_eq "return cleared stale session pid" "absent" "$(marker_state session.pid)"

make_stale_markers
out=$(HYPERIOS_GETPROP="$TMP/getprop-hyperos" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" return 2>&1); rc=$?
check_eq "ctl return self-heals stale takeover markers" "0" "$rc"
check_contains "ctl return reports cleared stale markers" "cleared stale session markers" "$out"
check_eq "ctl return cleared stale marker" "absent" "$(marker_state takeover.session)"

make_stale_markers
out=$(HYPERIOS_GETPROP="$TMP/getprop" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$TKO" status 2>&1); rc=$?
check_eq "takeover status still reports stale without HyperOS proof" "1" "$rc"
check_contains "takeover status stale message" "takeover=stale" "$out"
check_eq "unverified stale marker preserved" "present" "$(marker_state takeover.session)"

make_stale_markers
cat > "$TMP/hyperios-takeover.sh" <<'EOF'
#!/bin/sh
while :; do sleep 1; done
EOF
sh "$TMP/hyperios-takeover.sh" &
LIVE_SUP=$!
printf '%s\n' "$LIVE_SUP" > "$MARK_STAGE/logs/takeover.pid"
out=$(HYPERIOS_GETPROP="$TMP/getprop-hyperos" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$TKO" status 2>&1); rc=$?
check_eq "live supervisor is reported active" "0" "$rc"
check_contains "live supervisor is never cleared" "takeover=active pid=$LIVE_SUP" "$out"
check_eq "live supervisor marker preserved" "present" "$(marker_state takeover.session)"
kill "$LIVE_SUP" 2>/dev/null || true
wait "$LIVE_SUP" 2>/dev/null || true

make_stale_markers
cat > "$TMP/ikernel" <<'EOF'
#!/bin/sh
while :; do sleep 1; done
EOF
sh "$TMP/ikernel" &
LIVE_IK=$!
printf '%s\n' "$LIVE_IK" > "$MARK_STAGE/logs/session.pid"
out=$(HYPERIOS_GETPROP="$TMP/getprop-hyperos" HYPERIOS_PIDOF="$TMP/pidof" \
  HYPERIOS_STAGE="$MARK_STAGE" HYPERIOS_ALLOW_CUSTOM_STAGE=1 sh "$CTL" check 2>&1)
check_contains "live hosted session recorded" "check session=info (recorded" "$out"
check_contains "live hosted session clears only stale takeover markers" "cleared stale session markers" "$out"
check_eq "live hosted session pid preserved" "present" "$(marker_state session.pid)"
kill "$LIVE_IK" 2>/dev/null || true
wait "$LIVE_IK" 2>/dev/null || true

# 19. Policy lint passes on the tree.
out=$(sh "$ROOT/scripts/check-policy.sh" 2>&1); rc=$?
check_eq "policy lint passes" "0" "$rc"

printf '\n1..%d\n' "$((PASS + FAIL))"
if [ "$FAIL" -ne 0 ]; then
  printf 'FAILED: %d passed, %d failed\n' "$PASS" "$FAIL" >&2
  exit 1
fi
printf 'PASSED: %d checks\n' "$PASS"
exit 0
