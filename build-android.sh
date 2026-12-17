#!/bin/sh
# Builds the Beeper Android AAR: the external libraries the Beeper app needs, the component
# allowlist from scripts/android/beeper-ffmpeg.sh and line tables for symbolizing crashes.
# Extra arguments go to android.sh.
set -e

# Must match the NDK of the Beeper Android app, which packages the first libc++_shared.so it
# finds among its AARs.
NDK_VERSION=28.1.13356709

DETECTED_NDK_VERSION=$(sed -n 's/^Pkg\.Revision *= *//p' "${ANDROID_NDK_ROOT}/source.properties" 2>/dev/null || true)
if [ "${DETECTED_NDK_VERSION}" != "${NDK_VERSION}" ]; then
  echo "ANDROID_NDK_ROOT must point to NDK ${NDK_VERSION} (found: ${DETECTED_NDK_VERSION:-none})." >&2
  echo "Install it with: sdkmanager \"ndk;${NDK_VERSION}\"" >&2
  exit 1
fi

./android.sh \
  --enable-lib-android-media-codec \
  --enable-lib-android-zlib \
  --enable-lib-dav1d \
  --enable-lib-lame \
  --enable-lib-libtheora \
  --enable-lib-libvpx \
  --enable-lib-libwebp \
  --enable-lib-openh264 \
  --enable-lib-opus \
  --extra-cflags=-gline-tables-only \
  --extra-ldflags=-Wl,--build-id=sha1 \
  "$@"
