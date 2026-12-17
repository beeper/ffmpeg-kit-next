#!/bin/bash
set -euo pipefail

# Publishes the Beeper iOS xcframeworks as a GitHub release of beeper/ffmpeg-kit-next. See BEEPER.md.
#
#   ./release-ios.sh <version>        builds with build-ios.sh, tags HEAD, pushes the tag, creates the
#                                     release with the zips and prints the checksums for Package.swift
#   ./release-ios.sh --ci <version>   tags HEAD, pushes the tag and starts the "beeper ios" workflow,
#                                     which builds and publishes the same release on a GitHub runner
#
# <version> is <major.minor>-<n>, e.g. 9.1-1, the scheme of beeper/ffmpeg-kit's Android releases: <major.minor> is
# the ffmpeg-kit version (FFmpegKitVersion in apple/src/FFmpegKitConfig.m without its patch number) and <n> counts
# releases of it. Upstream tags all start with "v" (v9.0.2, v8.1.1.windows), so these can't collide with them.

REPO=beeper/ffmpeg-kit-next
FRAMEWORKS=(ffmpegkit libavcodec libavdevice libavfilter libavformat libavutil libswresample libswscale)
OUTPUT=prebuilt/beeper-ios
CONFIG_FILE=apple/src/FFmpegKitConfig.m

usage() {
  echo "Usage: $0 [--ci] <version>, e.g. $0 9.1-1" >&2
  exit 1
}

CI_MODE=""
if [[ ${1:-} == "--ci" ]]; then
  CI_MODE=1
  shift
fi
[[ $# -eq 1 ]] || usage
TAG=$1
[[ ${TAG} =~ ^[0-9]+\.[0-9]+-[0-9]+$ ]] || usage
# The ffmpeg-kit version is the part before the "-", e.g. 9.1 for 9.1-1.
KIT_VERSION=${TAG%-*}

cd "$(dirname "$0")"

# The tag names the ffmpeg-kit version that getVersion() reports (e.g. 9.1.0 for 9.1-1), so a release can't claim
# another one. Unlike Android, the script doesn't rewrite FFmpegKitVersion, so upstream merges keep that line as is.
CONFIGURED_VERSION=$(sed -n 's/^NSString \*const FFmpegKitVersion = @"\([^"]*\)";$/\1/p' "${CONFIG_FILE}")
if [[ "${CONFIGURED_VERSION}" != "${KIT_VERSION}" && "${CONFIGURED_VERSION}" != "${KIT_VERSION}".* ]]; then
  echo "${TAG} doesn't match FFmpegKitVersion \"${CONFIGURED_VERSION}\" in ${CONFIG_FILE}." >&2
  exit 1
fi
if [[ -n "$(git status --porcelain --untracked-files=no)" ]]; then
  echo "The working tree has uncommitted changes." >&2
  exit 1
fi
if ! git symbolic-ref -q HEAD > /dev/null; then
  echo "HEAD is detached; check out the branch to release from." >&2
  exit 1
fi
if git rev-parse -q --verify "refs/tags/${TAG}" > /dev/null || [[ -n "$(git ls-remote --tags origin "refs/tags/${TAG}")" ]]; then
  echo "Tag ${TAG} already exists." >&2
  exit 1
fi
if ! git merge-base --is-ancestor HEAD "@{upstream}" 2> /dev/null; then
  echo "Push $(git rev-parse --abbrev-ref HEAD) first; the release must be built from a pushed commit." >&2
  exit 1
fi
command -v gh > /dev/null || { echo "Needs the GitHub CLI (gh)." >&2; exit 1; }

if [[ -n "${CI_MODE}" ]]; then
  git tag -a "${TAG}" -m "iOS ${TAG}"
  git push origin "refs/tags/${TAG}"
  gh workflow run beeper-ios.yml --repo "${REPO}" --ref "${TAG}" -f publish=true
  echo "Tagged ${TAG}; the beeper ios workflow builds and publishes it:"
  echo "  gh run list --repo ${REPO} --workflow beeper-ios.yml"
  exit 0
fi

./build-ios.sh

git tag -a "${TAG}" -m "iOS ${TAG}"
git push origin "refs/tags/${TAG}"

assets=()
for framework in "${FRAMEWORKS[@]}"; do
  assets+=("${OUTPUT}/${framework}.xcframework.zip")
done
{
  echo "Built by \`release-ios.sh\` from \`$(git rev-parse HEAD)\` with $(xcodebuild -version | head -1). Checksums for \`ios/Packages/AppRoot/Package.swift\` in beeper/beeper:"
  echo
  echo '```swift'
  echo "let ffmpegRelease = \"${TAG}\""
  cat "${OUTPUT}/checksums.txt"
  echo '```'
} > "${OUTPUT}/notes.md"

# The release stays a draft until every zip is uploaded. The app pins each zip by checksum, so a
# published release must never get new assets.
gh release create "${TAG}" --repo "${REPO}" --title "iOS ${TAG}" --notes-file "${OUTPUT}/notes.md" --draft --verify-tag
gh release upload "${TAG}" "${assets[@]}" "${OUTPUT}/checksums.txt" --repo "${REPO}"
gh release edit "${TAG}" --repo "${REPO}" --draft=false

echo
echo "Published https://github.com/${REPO}/releases/tag/${TAG}"
echo "swift package compute-checksum:"
for framework in "${FRAMEWORKS[@]}"; do
  echo "  ${framework}: $(swift package compute-checksum "${OUTPUT}/${framework}.xcframework.zip")"
done
echo
echo "let ffmpegRelease = \"${TAG}\""
cat "${OUTPUT}/checksums.txt"
