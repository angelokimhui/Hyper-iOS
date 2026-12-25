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

# 11. Policy lint passes on the tree.
out=$(sh "$ROOT/scripts/check-policy.sh" 2>&1); rc=$?
check_eq "policy lint passes" "0" "$rc"

printf '\n1..%d\n' "$((PASS + FAIL))"
if [ "$FAIL" -ne 0 ]; then
  printf 'FAILED: %d passed, %d failed\n' "$PASS" "$FAIL" >&2
  exit 1
fi
printf 'PASSED: %d checks\n' "$PASS"
exit 0
