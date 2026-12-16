#!/bin/bash
set -euo pipefail

# Builds the xcframeworks the Beeper iOS app pins (arm64 device and arm64 simulator, iOS 17.0+) and
# zips them into prebuilt/beeper-ios/<framework>.xcframework.zip with a checksums.txt for
# ios/Packages/AppRoot/Package.swift. Needs Xcode and the Homebrew tools listed below. See BEEPER.md.

FRAMEWORKS=(ffmpegkit libavcodec libavdevice libavfilter libavformat libavutil libswresample libswscale)
MIN_IOS=17.0
OUTPUT=prebuilt/beeper-ios

cd "$(dirname "$0")"

if [[ "$(uname -s)" != "Darwin" ]]; then
  echo "build-ios.sh needs macOS with Xcode." >&2
  exit 1
fi

# ios.sh uses GNU sed, bison, libtoolize and gettext's autopoint from Homebrew instead of the macOS ones.
BREW_PREFIX=$(brew --prefix)
for tool in autoconf automake libtool pkg-config nasm meson ninja gnu-sed bison gettext; do
  if [[ ! -d "${BREW_PREFIX}/opt/${tool}" ]]; then
    echo "Missing Homebrew package ${tool}. Install the build tools with:" >&2
    echo "  brew install autoconf automake libtool pkg-config nasm meson ninja gnu-sed bison gettext" >&2
    exit 1
  fi
done
export PATH="${BREW_PREFIX}/opt/gnu-sed/libexec/gnubin:${BREW_PREFIX}/opt/bison/bin:${BREW_PREFIX}/opt/libtool/libexec/gnubin:${BREW_PREFIX}/opt/gettext/bin:${BREW_PREFIX}/bin:${PATH}"
export BISON="${BREW_PREFIX}/opt/bison/bin/bison"
export LIBTOOLIZE="${BREW_PREFIX}/bin/glibtoolize"
export ACLOCAL_PATH="${BREW_PREFIX}/opt/gettext/share/aclocal:${BREW_PREFIX}/share/aclocal${ACLOCAL_PATH:+:${ACLOCAL_PATH}}"

# The app only builds for arm64 devices and the arm64 simulator (its Go SDK has no other slices).
./ios.sh -x -s --no-bitcode \
  --target="${MIN_IOS}" \
  --disable-arch-arm64e \
  --disable-arch-arm64-mac-catalyst \
  --disable-arch-x86-64 \
  --disable-arch-x86-64-mac-catalyst \
  --enable-lib-opus \
  --enable-lib-libvpx \
  --enable-lib-libwebp \
  --enable-lib-dav1d \
  --enable-lib-lame \
  --enable-lib-ios-audiotoolbox \
  --enable-lib-ios-videotoolbox \
  --enable-lib-ios-avfoundation \
  --enable-lib-ios-zlib \
  --enable-lib-ios-bzip2 \
  --enable-lib-ios-libiconv \
  "$@"

XCFRAMEWORKS="prebuilt/bundle-apple-xcframework-ios-${MIN_IOS}"
rm -rf "${OUTPUT}"
mkdir -p "${OUTPUT}"

for framework in "${FRAMEWORKS[@]}"; do
  if [[ ! -d "${XCFRAMEWORKS}/${framework}.xcframework" ]]; then
    echo "${XCFRAMEWORKS}/${framework}.xcframework is missing; see build.log." >&2
    exit 1
  fi
  # -X leaves out extended attributes, so the zip only depends on the files.
  (cd "${XCFRAMEWORKS}" && zip -q -r -X "${OLDPWD}/${OUTPUT}/${framework}.xcframework.zip" "${framework}.xcframework")
done

{
  echo 'let ffmpegFrameworks = ['
  for framework in "${FRAMEWORKS[@]}"; do
    echo "    \"${framework}\": \"$(shasum -a 256 "${OUTPUT}/${framework}.xcframework.zip" | cut -d ' ' -f 1)\","
  done
  echo ']'
} > "${OUTPUT}/checksums.txt"

FFMPEG_VERSION=$(strings "${XCFRAMEWORKS}/libavutil.xcframework/ios-arm64/libavutil.framework/libavutil" | grep -xE 'n[0-9]+\.[0-9]+(\.[0-9]+)?' | sort -u | head -1)
echo "Built FFmpeg ${FFMPEG_VERSION:-(unknown version)} xcframeworks in ${OUTPUT}:"
ls -l "${OUTPUT}"
cat "${OUTPUT}/checksums.txt"
