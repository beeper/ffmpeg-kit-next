#!/bin/bash
#
# Beeper iOS only builds the FFmpeg components its own ffmpeg/ffprobe command lines and its
# on-device bridges (go.mau.fi/util/ffmpeg) use. scripts/apple/ffmpeg.sh sources this file and
# passes BEEPER_CONFIGURE_FLAGS to FFmpeg's configure; --disable-everything turns everything else
# off. Check every MediaTranscoder and ffmpeg.Convert* caller in beeper/beeper before removing
# anything here. See BEEPER.md.
#

BEEPER_DECODERS=(
  # video
  h264 hevc vp8 vp9 libvpx_vp8 libvpx_vp9 libdav1d av1 mpeg4 h263 h263p flv mpeg1video mpeg2video
  # lavfi input device (color source) hands frames to ffmpeg as wrapped_avframe
  wrapped_avframe
  msmpeg4v3 wmv1 wmv2 wmv3 vc1 theora mjpeg prores rawvideo
  # images
  png apng gif webp bmp
  # audio
  aac aac_latm aac_at alac alac_at mp3float mp3 mp2float mp2 opus libopus vorbis flac speex amrnb amrwb
  ac3 eac3 wmav1 wmav2 gsm gsm_ms adpcm_ms adpcm_ima_wav adpcm_ima_qt
  pcm_alaw pcm_mulaw pcm_s8 pcm_u8 pcm_s16le pcm_s16be pcm_s24le pcm_s24be pcm_s32le pcm_s32be
  pcm_f32le pcm_f32be pcm_f64le pcm_f64be
  # subtitles (auto-mapped to mov_text when the output is mp4)
  subrip ass ssa webvtt movtext text
)
BEEPER_ENCODERS=(
  aac aac_at libopus libmp3lame pcm_s16le
  h264_videotoolbox hevc_videotoolbox libvpx_vp9
  libwebp_anim libwebp png apng gif mjpeg rawvideo
  movtext
)
BEEPER_DEMUXERS=(
  mov matroska ogg mp3 aac ac3 eac3 wav w64 flac amr caf aiff avi flv mpegts mpegps asf
  h264 hevc av1 ivf m4v mpegvideo
  gif apng image2 image2pipe image_png_pipe image_jpeg_pipe image_webp_pipe image_gif_pipe image_bmp_pipe
)
BEEPER_MUXERS=(mov mp4 ipod adts mp3 ogg wav webm gif webp image2 apng rawvideo)
BEEPER_FILTERS=(
  null anull format aformat scale aresample
  trim atrim fps transpose hflip vflip rotate apad pan
  crop setsar split palettegen paletteuse loudnorm color
  # go.mau.fi/util/ffmpeg/waveform (Viber voice messages)
  showwavespic
)
BEEPER_HWACCELS=(
  h263_videotoolbox h264_videotoolbox hevc_videotoolbox mpeg1_videotoolbox mpeg2_videotoolbox
  mpeg4_videotoolbox prores_videotoolbox vp9_videotoolbox
)
BEEPER_PARSERS=(
  aac aac_latm ac3 amr av1 flac gif gsm h263 h264 hevc mjpeg mpeg4video mpegaudio mpegvideo opus
  png vc1 vorbis vp8 vp9 webp
)
BEEPER_BSFS=(
  aac_adtstoasc extract_extradata h264_mp4toannexb hevc_mp4toannexb vp9_superframe vp9_superframe_split
  av1_frame_split av1_frame_merge null
)
BEEPER_PROTOCOLS=(file pipe)
# ffmpeg.sh checks that the ffmpeg-kit protocols are registered unless they are turned off
if [[ ${NO_FFMPEG_KIT_PROTOCOLS} != "1" ]]; then
  BEEPER_PROTOCOLS+=(ffkitmem ffkitstream)
fi
BEEPER_INDEVS=(lavfi)

# --disable-i8mm and --disable-dotprod: kept from beeper/ffmpeg-kit, where Armv8.6 code crashed
# older devices. --enable-lto makes the libraries smaller.
BEEPER_CONFIGURE_FLAGS="--disable-everything --enable-lto --disable-i8mm --disable-dotprod"

beeper_add_components() {
  local KIND=$1
  shift
  local COMPONENT
  for COMPONENT in "$@"; do
    BEEPER_CONFIGURE_FLAGS+=" --enable-${KIND}=${COMPONENT}"
  done
}
beeper_add_components decoder "${BEEPER_DECODERS[@]}"
beeper_add_components encoder "${BEEPER_ENCODERS[@]}"
beeper_add_components demuxer "${BEEPER_DEMUXERS[@]}"
beeper_add_components muxer "${BEEPER_MUXERS[@]}"
beeper_add_components filter "${BEEPER_FILTERS[@]}"
beeper_add_components hwaccel "${BEEPER_HWACCELS[@]}"
beeper_add_components parser "${BEEPER_PARSERS[@]}"
beeper_add_components bsf "${BEEPER_BSFS[@]}"
beeper_add_components protocol "${BEEPER_PROTOCOLS[@]}"
beeper_add_components indev "${BEEPER_INDEVS[@]}"
