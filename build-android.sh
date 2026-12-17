#!/bin/bash
# Builds the Beeper Android AAR: the external libraries the Beeper app needs, the component
# allowlist from scripts/android/beeper-ffmpeg.sh and line tables for symbolizing crashes.
# Libraries that decode untrusted media, and openh264, are pinned to newer releases than
# scripts/source.sh; drop a pin once upstream catches up.
#
# --local also publishes the build to the local Maven repository (~/.m2) as
# com.beeper:ffmpeg-kit-next:${VERSION:-local}, for testing in the app. Unlike a raw AAR file
# dependency, this keeps the POM, so transitive dependencies come along.
#
# Other arguments go to android.sh.
set -e

# Must match the NDK of the Beeper Android app, which packages the first libc++_shared.so it
# finds among its AARs.
NDK_VERSION=28.1.13356709

LOCAL=""
ARGS=()
for arg in "$@"; do
  case "${arg}" in
  --local) LOCAL=1 ;;
  *) ARGS+=("${arg}") ;;
  esac
done

DETECTED_NDK_VERSION=$(sed -n 's/^Pkg\.Revision *= *//p' "${ANDROID_NDK_ROOT}/source.properties" 2>/dev/null || true)
if [ "${DETECTED_NDK_VERSION}" != "${NDK_VERSION}" ]; then
  echo "ANDROID_NDK_ROOT must point to NDK ${NDK_VERSION} (found: ${DETECTED_NDK_VERSION:-none})." >&2
  echo "Install it with: sdkmanager \"ndk;${NDK_VERSION}\"" >&2
  if [ -z "${LOCAL}" ]; then
    exit 1
  fi
  echo "Continuing because this is a --local build." >&2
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
  --lib-version-dav1d=1.5.5 \
  --lib-version-libvpx=v1.17.0 \
  --lib-version-openh264=v2.7.0 \
  --lib-version-opus=v1.6.1 \
  --extra-cflags=-gline-tables-only \
  --extra-ldflags=-Wl,--build-id=sha1 \
  "${ARGS[@]}"

if [ -n "${LOCAL}" ]; then
  cd android
  VERSION=${VERSION:-local} ./gradlew -q -I ../beeper/android/publish.gradle publishReleasePublicationToMavenLocal
  echo "Published com.beeper:ffmpeg-kit-next:${VERSION:-local} to ~/.m2"
fi
