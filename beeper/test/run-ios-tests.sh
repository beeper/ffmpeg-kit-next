#!/bin/bash
set -euo pipefail

# Compiles the tests in beeper/test against the arm64 simulator slices that build-ios.sh made and
# runs them in an iOS simulator. Usage: beeper/test/run-ios-tests.sh [<simulator udid>]
# Without a udid it boots (and afterwards shuts down) a new iPhone simulator on the newest iOS runtime.

cd "$(dirname "$0")/../.."
BASEDIR=$(pwd)
XCFRAMEWORKS="${BASEDIR}/prebuilt/bundle-apple-xcframework-ios-17.0"
FRAMEWORKS=(ffmpegkit libavcodec libavdevice libavfilter libavformat libavutil libswresample libswscale)
WORK=$(mktemp -d)
trap 'rm -rf "${WORK}"' EXIT

FLAGS=()
for framework in "${FRAMEWORKS[@]}"; do
  slice="${XCFRAMEWORKS}/${framework}.xcframework/ios-arm64-simulator"
  if [[ ! -d "${slice}" ]]; then
    echo "${slice} is missing; run ./build-ios.sh first." >&2
    exit 1
  fi
  FLAGS+=(-F "${slice}" -framework "${framework}" -Wl,-rpath,"${slice}")
done

UDID=${1:-}
CREATED=""
if [[ -z "${UDID}" ]]; then
  # The newest available iOS runtime and an iPhone that runtime supports.
  read -r RUNTIME DEVICE < <(xcrun simctl list runtimes -j | python3 -c '
import json, sys
runtimes = [r for r in json.load(sys.stdin)["runtimes"] if r["platform"] == "iOS" and r["isAvailable"]]
runtime = max(runtimes, key=lambda r: [int(p) for p in r["version"].split(".")])
iphones = [d["identifier"] for d in runtime["supportedDeviceTypes"] if d.get("productFamily") == "iPhone"]
print(runtime["identifier"], iphones[-1])
')
  UDID=$(xcrun simctl create ffmpeg-kit-tests "${DEVICE}" "${RUNTIME}")
  CREATED=1
  trap 'xcrun simctl shutdown "${UDID}" > /dev/null 2>&1; xcrun simctl delete "${UDID}" > /dev/null 2>&1; rm -rf "${WORK}"' EXIT
fi
xcrun simctl bootstatus "${UDID}" -b > /dev/null

FAILED=0
for test in beeper/test/*_test.m; do
  name=$(basename "${test}" .m)
  xcrun -sdk iphonesimulator clang -fobjc-arc -target arm64-apple-ios17.0-simulator "${FLAGS[@]}" -framework Foundation "${test}" -o "${WORK}/${name}"
  codesign -f -s - "${WORK}/${name}" 2> /dev/null
  echo "== ${name}"
  if ! xcrun simctl spawn "${UDID}" "${WORK}/${name}" "${WORK}/${name}-files"; then
    FAILED=1
  fi
done

exit ${FAILED}
