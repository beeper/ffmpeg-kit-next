
/*
 * File protocol hooks for FFmpegKitWorker: an isolated worker process opens and checks files
 * through the calling process. Appended to libavutil/file.h by scripts/android/beeper-ffmpeg.sh.
 */
#ifndef AVUTIL_FILE_FFMPEG_KIT_WORKER_HOOKS_H
#define AVUTIL_FILE_FFMPEG_KIT_WORKER_HOOKS_H

/* Replaces open() in the file protocol: takes the path and open() flags, returns the fd, or -1 with errno set */
typedef int (*file_open_function)(const char *, int);

/* Replaces the file protocol's url_check: takes the path and an AVIO_FLAG_* mask, returns the accessible flags of the mask or an AVERROR code */
typedef int (*file_check_function)(const char *, int);

file_open_function av_get_file_open(void);

file_check_function av_get_file_check(void);

void av_set_file_open(file_open_function);

void av_set_file_check(file_check_function);

#endif /* AVUTIL_FILE_FFMPEG_KIT_WORKER_HOOKS_H */
