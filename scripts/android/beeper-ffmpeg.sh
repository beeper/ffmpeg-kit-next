#!/bin/bash
#
# Beeper additions to the FFmpeg sources, sourced by scripts/android/ffmpeg.sh from the FFmpeg
# source directory after its own customizations.
#
# The file protocol opens and checks files through hooks that FFmpegKitWorker sets, since its
# isolated worker processes can't open the app's files themselves.

git apply ../../tools/protocols/beeper/libavformat_file_hooks.patch 1>>"${BASEDIR}"/build.log 2>&1 || return 1
cat ../../tools/protocols/beeper/libavutil_file_hooks_h.inc >> libavutil/file.h
cat ../../tools/protocols/beeper/libavutil_file_hooks_c.inc >> libavutil/file.c
echo -e "\nINFO: Enabled FFmpegKitWorker file protocol hooks\n" 1>>"${BASEDIR}"/build.log 2>&1
