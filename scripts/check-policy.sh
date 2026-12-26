#!/bin/sh
# SPDX-License-Identifier: MIT
# Policy lint: Hyper iOS is a no-flash, stage-only project on locked-bootloader devices.
# Fails if tooling or app sources contain commands that write partitions or disable safety.

set -u

ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT" || exit 1

status=0

# Shell tooling (excluding this linter and docs/tests that only name paths).
FILES=""
for f in scripts/*.sh scripts/hyperios-launch; do
  [ "$f" = "scripts/check-policy.sh" ] && continue
  [ -f "$f" ] && FILES="$FILES $f"
done

# Forbidden write/flash primitives in executable shell tooling.
PATTERNS='(^|[^A-Za-z0-9_])(fastboot[[:space:]]+(flash|erase|format|boot|set_active)|mkfs(\.[a-z0-9]+)?[[:space:]]|mke2fs[[:space:]]|mount[[:space:]]+-o[[:space:]]+(rw|remount)|blockdev[[:space:]]+--setrw|setenforce[[:space:]]+0|of=/dev/block|>[[:space:]]*/dev/block|dd[[:space:]].*of=/dev/)'
if [ -n "$FILES" ]; then
  # shellcheck disable=SC2086
  if hits=$(grep -nE "$PATTERNS" $FILES 2>/dev/null); then
    printf 'policy: forbidden flash/partition write primitive found:\n%s\n' "$hits" >&2
    status=1
  fi
fi

# App sources must not contain raw partition or flashing commands.
JAVA_DIR="$ROOT/app/app/src/main/java"
if [ -d "$JAVA_DIR" ]; then
  if hits=$(grep -RInE "$PATTERNS" "$JAVA_DIR" 2>/dev/null); then
    printf 'policy: forbidden primitive in app sources:\n%s\n' "$hits" >&2
    status=1
  fi
  # The app must not request reboot, flashing or package-install permissions.
  if hits=$(grep -RInE 'android\.permission\.(REBOOT|INSTALL_PACKAGES|WRITE_SECURE_SETTINGS|MOUNT_UNMOUNT_FILESYSTEMS)|android:sharedUserId="android\.uid\.system"' "$ROOT/app/app/src/main/AndroidManifest.xml" 2>/dev/null); then
    printf 'policy: forbidden permission in manifest:\n%s\n' "$hits" >&2
    status=1
  fi
fi

# No Apple firmware or compiled binaries tracked in the repository.
if [ -d "$ROOT/.git" ]; then
  bad=$(git -C "$ROOT" ls-files 2>/dev/null | grep -Ei '\.(ipsw|dmg|aea|img|dylib|kc|macho|bin|apk|dex|so|zip|tar|zst|gz)$' || true)
  if [ -n "$bad" ]; then
    printf 'policy: firmware/binary files must not be tracked:\n%s\n' "$bad" >&2
    status=1
  fi
fi

if [ "$status" -eq 0 ]; then
  printf 'policy: ok (stage-only, no flash primitives, no firmware files)\n'
fi
exit "$status"
