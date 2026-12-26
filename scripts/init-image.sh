#!/bin/sh
# SPDX-License-Identifier: MIT
# Initialize (or reset) the iOS installation root in the Hyper iOS stage from the
# IPSW cached in the phone's normal Download folder.
#
#   init-image.sh [--stage DIR] [--ipsw PATH] [--fwprep PATH] [--reset] [--verify-only]
#
# Reads the pinned iPhone14,7 iOS 27.2.1 (24B156) IPSW from
# /storage/emulated/0/Download/ (or --ipsw), verifies exact size + SHA-256, then runs
# iDroid's fwprep `install -local-ipsw` into $STAGE/image/root using $STAGE/runtime/bin/ikernel.
#
# Writes only inside the stage. The IPSW in Downloads and the staged runtime are never modified.

set -u

VERSION="0.2.6"
DEFAULT_STAGE="/data/local/tmp/hyperios"
STAGE="${HYPERIOS_STAGE:-$DEFAULT_STAGE}"
PATH="/system/bin:/system/xbin:/vendor/bin:${PATH:-/usr/bin:/bin}"
export PATH
LC_ALL=C
export LC_ALL

DEVICE="iPhone14,7"
OS_VERSION="27.2.1"
BUILD="24B156"
FILE_NAME="iPhone14,7_27.2.1_24B156_Restore.ipsw"
EXPECTED_SIZE="${HYPERIOS_IPSW_EXPECTED_SIZE:-11435790353}"
EXPECTED_SHA="${HYPERIOS_IPSW_EXPECTED_SHA256:-ebff2c5b5f11cf3d77fae9e1e3d245548e46b741cfc39d121ba1f1e87f56f854}"
DEFAULT_IPSW="/storage/emulated/0/Download/$FILE_NAME"

IPSW=""
FWPREP=""
RESET=0
VERIFY_ONLY=0
STATUS_ONLY=0

say() { printf '%s\n' "$*"; }
refuse() { printf 'init-image: refused: %s\n' "$*" >&2; exit 2; }
usage() {
  cat <<EOF
init-image ($VERSION) - prepare the iOS installation root from the cached IPSW

usage: init-image.sh [--stage DIR] [--ipsw PATH] [--fwprep PATH] [--reset] [--verify-only]

  --stage DIR     Stage directory (default: $DEFAULT_STAGE)
  --ipsw PATH     Cached IPSW (default: $DEFAULT_IPSW)
  --fwprep PATH   fwprep binary (default: \$STAGE/runtime/bin/fwprep)
  --reset         Rebuild image/root even if an installation already exists
  --verify-only   Only verify the cached IPSW size + SHA-256 (no writes)
  --status-only   Quick read-only check that the IPSW exists with the expected size (no hash)
  --help          Show this help

The IPSW stays in Downloads and is reused on resets; only \$STAGE/image is written.
EOF
}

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
    --ipsw)
      [ "$#" -ge 2 ] || refuse "--ipsw needs a value"
      IPSW=$2
      shift 2
      ;;
    --ipsw=*)
      IPSW=${1#--ipsw=}
      shift
      ;;
    --fwprep)
      [ "$#" -ge 2 ] || refuse "--fwprep needs a value"
      FWPREP=$2
      shift 2
      ;;
    --fwprep=*)
      FWPREP=${1#--fwprep=}
      shift
      ;;
    --reset)
      RESET=1
      shift
      ;;
    --verify-only)
      VERIFY_ONLY=1
      shift
      ;;
    --status-only)
      STATUS_ONLY=1
      shift
      ;;
    --help|-h)
      usage
      exit 0
      ;;
    --version)
      say "init-image version=$VERSION"
      exit 0
      ;;
    *)
      refuse "unknown option: $1"
      ;;
  esac
done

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

if [ "$VERIFY_ONLY" != "1" ] && [ "$STATUS_ONLY" != "1" ] && [ "$(id -u 2>/dev/null || echo 1)" != "0" ] && [ "${HYPERIOS_ALLOW_NONROOT:-0}" != "1" ]; then
  refuse "init-image requires root (temporary root is enough; --verify-only/--status-only may run read-only)"
fi

# --- IPSW cache verification ----------------------------------------------
if [ -z "$IPSW" ]; then
  IPSW="${HYPERIOS_IPSW:-$DEFAULT_IPSW}"
fi
if [ "$STATUS_ONLY" = "1" ]; then
  if [ ! -f "$IPSW" ] || [ ! -r "$IPSW" ]; then
    say "ipsw_present=no"
    say "ipsw_path=$IPSW"
    exit 3
  fi
  _status_size=$(wc -c < "$IPSW" 2>/dev/null | tr -d ' \t\r\n')
  say "ipsw_present=yes"
  say "ipsw_path=$IPSW"
  say "ipsw_size=${_status_size:-unknown}"
  say "ipsw_expected_size=$EXPECTED_SIZE"
  if [ "$_status_size" = "$EXPECTED_SIZE" ]; then
    say "ipsw_size_match=yes"
    exit 0
  fi
  say "ipsw_size_match=no"
  exit 3
fi
[ -f "$IPSW" ] || refuse "IPSW not found: $IPSW (download it into Downloads first)"
[ -r "$IPSW" ] || refuse "IPSW not readable: $IPSW"
say "ipsw=$IPSW"
_size=$(wc -c < "$IPSW" 2>/dev/null | tr -d ' \t\r\n')
[ -n "$_size" ] || refuse "cannot read IPSW size: $IPSW"
if [ "$_size" != "$EXPECTED_SIZE" ]; then
  refuse "IPSW size mismatch: got $_size bytes, expected $EXPECTED_SIZE bytes"
fi
say "ipsw_size=$_size"
say "ipsw_sha256=verifying"
if command -v sha256sum >/dev/null 2>&1; then
  _sha=$(sha256sum "$IPSW" | awk '{print $1}')
elif command -v shasum >/dev/null 2>&1; then
  _sha=$(shasum -a 256 "$IPSW" | awk '{print $1}')
else
  refuse "no sha256sum or shasum available to verify the IPSW"
fi
_sha=$(printf '%s' "$_sha" | tr 'A-F' 'a-f')
_expected=$(printf '%s' "$EXPECTED_SHA" | tr 'A-F' 'a-f')
if [ "$_sha" != "$_expected" ]; then
  refuse "IPSW sha256 mismatch: got $_sha, expected $_expected"
fi
say "ipsw_sha256=$_sha"
say "ipsw_verified=yes"
if [ "$VERIFY_ONLY" = "1" ]; then
  exit 0
fi

# --- runtime / fwprep presence --------------------------------------------
if [ -z "$FWPREP" ]; then
  FWPREP="${HYPERIOS_FWPREP:-$STAGE/runtime/bin/fwprep}"
fi
IKERNEL="$STAGE/runtime/bin/ikernel"
[ -x "$IKERNEL" ] || refuse "iKernel missing or not executable: $IKERNEL (use Get latest iKernel first)"
[ -x "$FWPREP" ] || refuse "fwprep missing or not executable: $FWPREP (use Get latest iKernel with fwprep included)"

[ -L "$STAGE/image" ] && refuse "image directory must not be a symlink: $STAGE/image"
mkdir -p "$STAGE/image" "$STAGE/logs" || refuse "cannot create image/log directories under $STAGE"
for _d in root .root.new .root.old .firmware; do
  [ -L "$STAGE/image/$_d" ] && refuse "image/$_d must not be a symlink"
done

ROOT="$STAGE/image/root"
MANIFEST="$STAGE/image/manifest.json"
if [ -e "$ROOT" ] && [ "$RESET" != "1" ]; then
  if [ -f "$MANIFEST" ]; then
    say "image=already-initialized"
    say "root=$ROOT"
    say "hint=pass --reset to rebuild image/root (the IPSW in Downloads is reused)"
    exit 0
  fi
  refuse "image/root exists without image/manifest.json; pass --reset to rebuild"
fi

WORK="$STAGE/image/.root.new"
OLD="$STAGE/image/.root.old"
FWDIR="$STAGE/image/.firmware"
rm -rf "$WORK" "$OLD" "$FWDIR" 2>/dev/null || true
mkdir -p "$FWDIR" "$STAGE/logs" || refuse "cannot create staging directories under $STAGE/image"

say "fwprep=start"
say "note=this can take several minutes and writes only $STAGE/image"
TMPDIR="$STAGE/logs" HOME="$STAGE" "$FWPREP" install \
  -firmware "$FWDIR" -root "$WORK" -ikernel "$IKERNEL" -device "$DEVICE" -local-ipsw < "$IPSW"
_fw_rc=$?
if [ "$_fw_rc" -ne 0 ]; then
  rm -rf "$WORK" "$FWDIR" 2>/dev/null || true
  refuse "fwprep install failed (exit $_fw_rc)"
fi
if [ ! -e "$WORK/.system-volume" ]; then
  rm -rf "$WORK" "$FWDIR" 2>/dev/null || true
  refuse "fwprep finished but image/root is incomplete (missing .system-volume)"
fi

if [ -e "$ROOT" ]; then
  mv "$ROOT" "$OLD" || { rm -rf "$WORK" "$FWDIR"; refuse "cannot set aside old image/root"; }
fi
if ! mv "$WORK" "$ROOT"; then
  if [ -d "$OLD" ]; then
    mv "$OLD" "$ROOT" 2>/dev/null || true
  fi
  rm -rf "$WORK" "$FWDIR" 2>/dev/null || true
  refuse "cannot move new image/root into place"
fi
rm -rf "$OLD" "$FWDIR" 2>/dev/null || true

_rt_ver=""
_rt_commit=""
if [ -f "$STAGE/runtime/runtime.manifest" ]; then
  _rt_ver=$(sed -n 's/^version=//p' "$STAGE/runtime/runtime.manifest" 2>/dev/null | head -n 1)
  _rt_commit=$(sed -n 's/^source_commit=//p' "$STAGE/runtime/runtime.manifest" 2>/dev/null | head -n 1)
fi
_prepared=$(date -u '+%Y-%m-%dT%H:%M:%SZ' 2>/dev/null || echo unknown)
_esc_path=$(printf '%s' "$IPSW" | sed 's/\\/\\\\/g; s/"/\\"/g')

cat > "$MANIFEST.tmp" <<EOF
{
  "format": 1,
  "engine": "ikernel",
  "device": "$DEVICE",
  "version": "$OS_VERSION",
  "build": "$BUILD",
  "root": "root",
  "ipsw": {
    "file_name": "$FILE_NAME",
    "path": "$_esc_path",
    "size": $_size,
    "sha256": "$_sha"
  },
  "runtime_version": "$_rt_ver",
  "runtime_source_commit": "$_rt_commit",
  "prepared_at": "$_prepared",
  "prepared_by": "iDroid fwprep install -local-ipsw"
}
EOF
chmod 600 "$MANIFEST.tmp" 2>/dev/null || true
mv -f "$MANIFEST.tmp" "$MANIFEST" || refuse "cannot write image/manifest.json"
say "image=initialized"
say "root=$ROOT"
say "manifest=$MANIFEST"
say "ipsw_reused=$IPSW"
say "next=run hyperios-ctl.sh check"
exit 0
