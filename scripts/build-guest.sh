#!/bin/sh
# SPDX-License-Identifier: MIT
# Build the guest-side iDroid helper binaries (arm64e iOS) from the iDroid fork.
# Runs on a macOS runner with Xcode's iPhoneOS SDK.
#
#   build-guest.sh FORK_DIR OUT_DIR
#
# Outputs:
#   OUT_DIR/audio/iDroidAudio.driver/{iDroidAudio,Info.plist}
#   OUT_DIR/daemons/{idroid-dns,idroid-cellular}
#   OUT_DIR/camera/{ISP.mediacapture,idroid-camera-zoom.dylib}
set -eu

[ "$#" -eq 2 ] || { echo "usage: $0 IDROID_FORK_DIR OUT_DIR" >&2; exit 2; }
FORK=$(CDPATH='' cd -- "$1" && pwd)
OUT=$2
mkdir -p "$OUT/audio/iDroidAudio.driver" "$OUT/daemons" "$OUT/camera"

SDK_VER=$(xcrun --sdk iphoneos --show-sdk-version)
MIN_VER=16.0
if [ "$(printf '%s\n' "$SDK_VER" | awk -F. '{print $1}')" -lt 16 ]; then
  MIN_VER=15.0
fi
echo "guest build: iPhoneOS SDK $SDK_VER, min $MIN_VER"

# --- speaker HAL plug-in (guest/audio) ------------------------------------
IOS_HEADERS=$(xcrun --sdk iphoneos --show-sdk-path)/System/Library/Frameworks/CoreAudio.framework/Headers
HAL_HEADERS=""
if [ ! -f "$IOS_HEADERS/AudioServerPlugIn.h" ]; then
  MAC_HEADERS=$(xcrun --sdk macosx --show-sdk-path)/System/Library/Frameworks/CoreAudio.framework/Headers
  HDR="$OUT/.hal-headers/CoreAudio"
  mkdir -p "$HDR"
  ln -sf "$MAC_HEADERS/AudioServerPlugIn.h" "$HDR/AudioServerPlugIn.h"
  ln -sf "$MAC_HEADERS/AudioHardwareBase.h" "$HDR/AudioHardwareBase.h"
  HAL_HEADERS="$OUT/.hal-headers"
fi
set -- -arch arm64e -miphoneos-version-min="$MIN_VER" \
  -O1 -Wall -Wno-unused-parameter -bundle \
  -framework CoreFoundation -framework CoreAudio -lobjc \
  "$FORK/guest/audio/idroid_audio.c" \
  -o "$OUT/audio/iDroidAudio.driver/iDroidAudio"
if [ -n "$HAL_HEADERS" ]; then
  set -- -idirafter "$HAL_HEADERS" "$@"
fi
xcrun -sdk iphoneos clang "$@"
codesign -f -s - "$OUT/audio/iDroidAudio.driver/iDroidAudio"
rm -rf "$OUT/audio/iDroidAudio.driver/iDroidAudio.dSYM"
cp "$FORK/guest/audio/Info.plist" "$OUT/audio/iDroidAudio.driver/Info.plist"

# --- DNS bridge daemon (guest/dns) ----------------------------------------
xcrun -sdk iphoneos clang -arch arm64e -miphoneos-version-min="$MIN_VER" \
  -O1 -Wall -fblocks -framework CoreFoundation -framework SystemConfiguration \
  "$FORK/guest/dns/idroid-dns.c" -o "$OUT/daemons/idroid-dns"
codesign -f -s - --entitlements "$FORK/guest/dns/idroid-dns.entitlements" "$OUT/daemons/idroid-dns"

# --- cellular status daemon (guest/cellular) ------------------------------
xcrun -sdk iphoneos clang -arch arm64e -miphoneos-version-min="$MIN_VER" \
  -O1 -Wall -fobjc-arc -framework Foundation \
  "$FORK/guest/cellular/idroid-cellular.m" -o "$OUT/daemons/idroid-cellular"
codesign -f -s - --entitlements "$FORK/guest/cellular/entitlements.plist" "$OUT/daemons/idroid-cellular"

# --- camera capture provider + zoom shim (guest/camera) -------------------
xcrun -sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -O2 \
  -dynamiclib -Wl,-not_for_dyld_shared_cache -fno-objc-arc -fno-objc-msgsend-selector-stubs \
  -framework Accelerate -framework CoreFoundation -framework CoreMedia -framework CoreVideo \
  -framework Foundation -framework VideoToolbox \
  -Wl,-U,_BWCMSampleBufferCreateCopyWithNewPixelBuffer \
  -Wl,-U,_CMBaseObjectGetDerivedStorage -Wl,-U,_CMDerivedObjectCreate \
  -Wl,-U,_FigCaptureDeviceGetClassID -Wl,-U,_FigCaptureStreamGetClassID \
  -Wl,-install_name,/System/Library/MediaCapture/ISP.mediacapture \
  "$FORK/guest/camera/provider.m" "$FORK/guest/camera/preview-layer.m" \
  "$FORK/guest/camera/encoder.m" -o "$OUT/camera/ISP.mediacapture"
codesign -f -s - "$OUT/camera/ISP.mediacapture"

xcrun -sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -O2 \
  -dynamiclib -fno-objc-msgsend-selector-stubs -framework Foundation \
  -install_name /usr/libexec/idroid-camera-zoom.dylib \
  "$FORK/guest/camera/CameraZoom.m" -o "$OUT/camera/idroid-camera-zoom.dylib"
codesign -f -s - "$OUT/camera/idroid-camera-zoom.dylib"

rm -rf "$OUT/.hal-headers"
file "$OUT/audio/iDroidAudio.driver/iDroidAudio" \
     "$OUT/daemons/idroid-dns" "$OUT/daemons/idroid-cellular" \
     "$OUT/camera/ISP.mediacapture" "$OUT/camera/idroid-camera-zoom.dylib"
