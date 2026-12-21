#!/bin/bash
# Catches upstream changes that would silently undo Beeper's Android changes after a merge.
#
#   beeper/android/check.sh sources   before building: library pins and worker hooks
#   beeper/android/check.sh build     after building: the FFmpeg component allowlist
set -euo pipefail

cd "$(dirname "$0")/../.."
status=0

fail() {
  echo "::error::$1" >&2
  status=1
}

check_library_pins() {
  local lib pinned upstream
  while IFS='=' read -r lib pinned; do
    upstream=$(awk -v lib="${lib})" '$1 == lib { found = 1 } found && /SOURCE_ID=/ { gsub(/.*SOURCE_ID="|".*/, ""); print; exit }' scripts/source.sh)
    if [ -z "${upstream}" ]; then
      fail "No SOURCE_ID for ${lib} in scripts/source.sh; check the --lib-version-${lib} pin in build-android.sh."
    elif [ "$(printf '%s\n%s\n' "${upstream#v}" "${pinned#v}" | sort -V | tail -n 1)" = "${upstream#v}" ]; then
      fail "scripts/source.sh has ${lib} ${upstream}, the same as or newer than the ${pinned} pin; drop --lib-version-${lib} from build-android.sh."
    fi
  done < <(sed -n 's/^ *--lib-version-\([a-z0-9-]*\)=\([^ ]*\) *\\$/\1=\2/p' build-android.sh)
}

# Every native execution has to go through a run*Session function that hands it to the workers first.
check_worker_hooks() {
  local dir=android/ffmpeg-kit-next-android-lib/src/main/kotlin
  local calls
  calls=$(grep -rn -E 'native(FFmpegExecute|FFprobeExecute|FFprobeGetMediaInformation)\(' "${dir}" | grep -v 'external fun' || true)
  if [ "$(printf '%s\n' "${calls}" | grep -c .)" -ne 3 ]; then
    fail "Expected 3 native execute calls, one per run*Session, found:"$'\n'"${calls}"
  fi
  local call file line
  while IFS= read -r call; do
    [ -n "${call}" ] || continue
    file=${call%%:*}
    line=$(echo "${call}" | cut -d: -f2)
    if ! head -n "${line}" "${file}" | awk '/fun / { hooked = 0; inside = 1; next } inside && NF { hooked = /FFmpegKitWorkers\.run\(/; inside = 0 } END { exit !hooked }'; then
      fail "${file}:${line} calls a native execute in a function that doesn't start with the FFmpegKitWorkers.run() hook."
    fi
  done <<< "${calls}"
}

# A disabled component that the allowlist leaves out, and an enabled one it lists.
check_allowlist() {
  local config=src/ffmpeg/ffbuild/config.mak
  if [ ! -f "${config}" ]; then
    fail "${config} not found; run this after building."
    return
  fi
  grep -qx '!CONFIG_HLS_DEMUXER=yes' "${config}" || fail "The hls demuxer is enabled, so scripts/android/beeper-ffmpeg.sh's allowlist wasn't applied."
  grep -qx 'CONFIG_MOV_DEMUXER=yes' "${config}" || fail "The mov demuxer is disabled, so the allowlist is broken."
  grep -qx 'CONFIG_FFKITSAF_PROTOCOL=yes' "${config}" || fail "The ffkitsaf protocol is disabled."
}

case "${1:-}" in
sources)
  check_library_pins
  check_worker_hooks
  ;;
build)
  check_allowlist
  ;;
*)
  echo "Usage: $0 sources|build" >&2
  exit 2
  ;;
esac

exit ${status}
