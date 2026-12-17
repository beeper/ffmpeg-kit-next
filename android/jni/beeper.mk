# Beeper: native side of FFmpegKitWorker, included at the end of Android.mk.
# It finds libavutil's hooks at runtime, so it doesn't link against FFmpeg.

include $(CLEAR_VARS)
LOCAL_PATH := $(MY_LOCAL_PATH)/../ffmpeg-kit-next-android-lib/src/main/cpp/beeper
LOCAL_ARM_MODE := $(MY_ARM_MODE)
LOCAL_MODULE := ffmpegkitworker
LOCAL_SRC_FILES := ffmpegkit_worker.c ffmpegkit_crash.c
LOCAL_CFLAGS := -Wall -Werror -Wno-unused-parameter -fPIC
LOCAL_LDFLAGS := $(MY_LDFLAGS)
LOCAL_LDLIBS := -llog -ldl
include $(BUILD_SHARED_LIBRARY)
