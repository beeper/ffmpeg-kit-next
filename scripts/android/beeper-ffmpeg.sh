#!/bin/bash
#
# Beeper additions to the FFmpeg build, sourced by scripts/android/ffmpeg.sh from the FFmpeg source
# directory after its own customizations and before ./configure.

# 1. The file protocol opens and checks files through hooks that FFmpegKitWorker sets, since its
#    isolated worker processes can't open the app's files themselves.
git apply ../../tools/protocols/beeper/libavformat_file_hooks.patch 1>>"${BASEDIR}"/build.log 2>&1 || return 1
cat ../../tools/protocols/beeper/libavutil_file_hooks_h.inc >> libavutil/file.h
cat ../../tools/protocols/beeper/libavutil_file_hooks_c.inc >> libavutil/file.c
echo -e "\nINFO: Enabled FFmpegKitWorker file protocol hooks\n" 1>>"${BASEDIR}"/build.log 2>&1

# 2. Keep the debug info that build-android.sh adds (-gline-tables-only). Apps strip the libraries
#    when packaging them, and crash backtraces are symbolized with the unstripped ones.
DEBUG_OPTIONS+=" --disable-stripping"

# 3. Only the components the Beeper app's own command lines and its on-device bridges use. Before
#    removing one, grep every FFmpeg call in the app and in the bridges it ships.
BEEPER_DECODERS=(
  h264 hevc vp8 vp9 libvpx_vp8 libvpx_vp9 libdav1d av1 mpeg4 h263 h263p flv mpeg1video mpeg2video
  wrapped_avframe
  msmpeg4v3 wmv1 wmv2 wmv3 vc1 theora mjpeg prores rawvideo
  png apng gif webp bmp
  aac aac_latm alac mp3float mp3 mp2float mp2 opus libopus vorbis flac speex amrnb amrwb
  ac3 eac3 wmav1 wmav2 gsm gsm_ms adpcm_ms adpcm_ima_wav adpcm_ima_qt
  pcm_alaw pcm_mulaw pcm_s8 pcm_u8 pcm_s16le pcm_s16be pcm_s24le pcm_s24be pcm_s32le pcm_s32be
  pcm_f32le pcm_f32be pcm_f64le pcm_f64be
  subrip ass ssa webvtt movtext text
)
BEEPER_ENCODERS=(
  aac libopus libmp3lame
  libopenh264 libvpx_vp9 libtheora
  libwebp_anim libwebp png apng gif mjpeg rawvideo
  movtext
)
BEEPER_DEMUXERS=(
  mov matroska ogg mp3 aac ac3 eac3 wav w64 flac amr caf aiff avi flv mpegts mpegps asf
  h264 hevc av1 ivf m4v mpegvideo
  gif apng image2 image2pipe image_png_pipe image_jpeg_pipe image_webp_pipe image_gif_pipe image_bmp_pipe
)
BEEPER_MUXERS=(mov mp4 ipod adts caf mp3 ogg webm gif webp image2 image2pipe apng rawvideo)
BEEPER_FILTERS=(
  null anull format aformat scale aresample
  trim atrim fps transpose hflip vflip rotate apad pan
  crop pad split palettegen paletteuse select drawbox overlay color showwavespic
)
BEEPER_PARSERS=(
  aac aac_latm ac3 amr av1 flac gif gsm h263 h264 hevc mjpeg mpeg4video mpegaudio mpegvideo opus
  png vc1 vorbis vp8 vp9 webp
)
BEEPER_BSFS=(
  aac_adtstoasc extract_extradata h264_mp4toannexb hevc_mp4toannexb vp9_superframe vp9_superframe_split
  av1_frame_split av1_frame_merge h264_metadata null
)
BEEPER_PROTOCOLS=(file pipe ffkitsaf ffkitmem ffkitstream)
BEEPER_INDEVS=(lavfi)

beeper_enable_components() {
  local KIND=$1
  shift
  for COMPONENT in "$@"; do
    CONFIGURE_POSTFIX+=" --enable-${KIND}=${COMPONENT}"
  done
}

CONFIGURE_POSTFIX+=" --disable-everything"
beeper_enable_components decoder "${BEEPER_DECODERS[@]}"
beeper_enable_components encoder "${BEEPER_ENCODERS[@]}"
beeper_enable_components demuxer "${BEEPER_DEMUXERS[@]}"
beeper_enable_components muxer "${BEEPER_MUXERS[@]}"
beeper_enable_components filter "${BEEPER_FILTERS[@]}"
beeper_enable_components parser "${BEEPER_PARSERS[@]}"
beeper_enable_components bsf "${BEEPER_BSFS[@]}"
beeper_enable_components protocol "${BEEPER_PROTOCOLS[@]}"
beeper_enable_components indev "${BEEPER_INDEVS[@]}"
echo -e "\nINFO: Restricted FFmpeg to the Beeper component allowlist\n" 1>>"${BASEDIR}"/build.log 2>&1
