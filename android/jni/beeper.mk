# Beeper additions to Android.mk, included right after build.mk so that they apply to every module.

# Keep the debug info of all libraries in the AAR. Apps strip them when packaging, and crash
# backtraces are symbolized with the unstripped libraries, matched by build ID.
NDK_APP_STRIP_MODE := none

# Native side of FFmpegKitWorker. It finds libavutil's hooks at runtime, so it doesn't link
# against FFmpeg.
include $(CLEAR_VARS)
LOCAL_PATH := $(MY_LOCAL_PATH)/../ffmpeg-kit-next-android-lib/src/main/cpp/beeper
LOCAL_MODULE := ffmpegkitworker
LOCAL_SRC_FILES := ffmpegkit_worker.c ffmpegkit_crash.c
LOCAL_CFLAGS := -Wall -Werror -Wno-unused-parameter -fPIC
ifneq ($(filter arm64-v8a x86_64,$(TARGET_ARCH_ABI)),)
    LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
endif
LOCAL_LDLIBS := -llog -ldl
include $(BUILD_SHARED_LIBRARY)
