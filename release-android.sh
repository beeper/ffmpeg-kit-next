#!/bin/bash
set -euo pipefail

# Creates the android-<version> tag that the "beeper android" workflow builds and publishes as
# com.beeper:ffmpeg-kit-next:<version>, e.g. ./release-android.sh 9.1-1.

usage() {
  echo "Usage: $0 <version>, e.g. $0 9.1-1" >&2
  exit 1
}

[ $# -eq 1 ] || usage
VERSION=$1
[[ ${VERSION} =~ ^[0-9]+\.[0-9]+-[0-9]+$ ]] || usage
TAG="android-${VERSION}"

cd "$(dirname "$0")"

if [ -n "$(git status --porcelain)" ]; then
  echo "The working tree has uncommitted changes." >&2
  exit 1
fi
if git rev-parse -q --verify "refs/tags/${TAG}" > /dev/null; then
  echo "Tag ${TAG} already exists." >&2
  exit 1
fi

git tag -a "${TAG}" -m "Android ${VERSION}"

echo "Tagged ${TAG}. Publish it with:"
echo "  git push origin ${TAG}"
