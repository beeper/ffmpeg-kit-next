/*
 * Copyright (c) 2026 Beeper
 *
 * This file is part of FFmpegKitNext.
 *
 * FFmpegKitNext is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * FFmpegKitNext is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with FFmpegKitNext. If not, see <http://www.gnu.org/licenses/>.
 */

/*
 * Native side of FFmpegKitWorker, loaded only in worker processes after libffmpegkit. It routes
 * FFmpeg's file protocol and the ffkitsaf protocol through the calling process, since an isolated
 * process can't open the app's files, and installs the crash reporter.
 */

#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <string.h>
#include <android/log.h>

#include "ffmpegkit_crash.h"

#define LOG_TAG "ffmpeg-kit-next"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

#define WORKER_CLASS "com/arthenica/ffmpegkit/FFmpegKitWorker"

/* See tools/protocols/beeper/libavutil_file_hooks_h.inc */
typedef int (*file_open_function)(const char *, int);
typedef int (*file_check_function)(const char *, int);
typedef void (*set_file_open_function)(file_open_function);
typedef void (*set_file_check_function)(file_check_function);

/* See tools/protocols/libavutil_file_h.inc */
typedef int (*saf_open_function)(int);
typedef int (*saf_close_function)(int);
typedef void (*set_saf_open_function)(saf_open_function);
typedef void (*set_saf_close_function)(saf_close_function);

static JavaVM *globalVm;
static jclass workerClass;
static jmethodID openFileMethod;
static jmethodID checkFileMethod;
static jmethodID safOpenMethod;
static jmethodID safCloseMethod;

/**
 * Returns the JNIEnv of the calling thread, attaching it if needed. FFmpeg opens files on its
 * own threads.
 */
static JNIEnv *getEnv(int *attached) {
    JNIEnv *env = NULL;
    *attached = 0;
    jint getEnvRc = (*globalVm)->GetEnv(globalVm, (void **) &env, JNI_VERSION_1_6);
    if (getEnvRc == JNI_EDETACHED) {
        if ((*globalVm)->AttachCurrentThread(globalVm, &env, NULL) != 0) {
            LOGE("Failed to attach a thread to open a file.\n");
            return NULL;
        }
        *attached = 1;
    } else if (getEnvRc != JNI_OK) {
        LOGE("Failed to GetEnv with rc %d.\n", getEnvRc);
        return NULL;
    }
    return env;
}

static void releaseEnv(int attached) {
    if (attached) {
        (*globalVm)->DetachCurrentThread(globalVm);
    }
}

/**
 * Calls a static int method of FFmpegKitWorker that takes a path and an int.
 *
 * @return its result, or a negative errno
 */
static int callPathMethod(jmethodID method, const char *path, int arg) {
    int attached;
    JNIEnv *env = getEnv(&attached);
    if (env == NULL) {
        return -EIO;
    }

    int rc;
    int size = strlen(path);
    jbyteArray pathBytes = (*env)->NewByteArray(env, size);
    if (pathBytes == NULL) {
        (*env)->ExceptionClear(env);
        rc = -ENOMEM;
    } else {
        (*env)->SetByteArrayRegion(env, pathBytes, 0, size, (const jbyte *) path);
        rc = (*env)->CallStaticIntMethod(env, workerClass, method, pathBytes, arg);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            LOGE("Exception thrown while opening or checking %s.\n", path);
            rc = -EIO;
        }
        (*env)->DeleteLocalRef(env, pathBytes);
    }

    releaseEnv(attached);
    return rc;
}

/**
 * Calls a static int method of FFmpegKitWorker that takes an int.
 *
 * @return its result, or 0 on failure
 */
static int callIntMethod(jmethodID method, int arg) {
    int attached;
    JNIEnv *env = getEnv(&attached);
    if (env == NULL) {
        return 0;
    }

    int rc = (*env)->CallStaticIntMethod(env, workerClass, method, arg);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        rc = 0;
    }

    releaseEnv(attached);
    return rc;
}

/**
 * Used by the file protocol in place of open(), so that the calling process opens the file.
 */
static int worker_file_open(const char *path, int flags) {
    int rc = callPathMethod(openFileMethod, path, flags);
    if (rc < 0) {
        errno = -rc;
        return -1;
    }
    return rc;
}

/**
 * Used by the file protocol in place of its url_check, so that the calling process checks the file.
 */
static int worker_file_check(const char *path, int mask) {
    return callPathMethod(checkFileMethod, path, mask);
}

static int worker_saf_open(int safId) {
    return callIntMethod(safOpenMethod, safId);
}

static int worker_saf_close(int fd) {
    return callIntMethod(safCloseMethod, fd);
}

/**
 * Finds a function of the loaded libavutil, which this library doesn't link against so that it
 * works with every libavutil variant.
 */
static void *findAvutilFunction(const char *name) {
    static const char *const libraries[] = {"libavutil.so", "libavutil_neon.so"};
    for (size_t i = 0; i < sizeof(libraries) / sizeof(libraries[0]); i++) {
        void *handle = dlopen(libraries[i], RTLD_NOW | RTLD_NOLOAD);
        if (handle != NULL) {
            void *function = dlsym(handle, name);
            dlclose(handle);
            if (function != NULL) {
                return function;
            }
        }
    }
    return NULL;
}

/**
 * Sets where a native crash during the current execution is reported to.
 *
 * @param fd file descriptor that receives the report, or -1 to stop reporting
 */
static void setNativeCrashReport(JNIEnv *env, jclass clazz, jint fd) {
    ffmpegkit_crash_set_report_fd(fd);
}

static JNINativeMethod workerMethods[] = {
    {"setNativeCrashReport", "(I)V", (void *) setNativeCrashReport}
};

jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) {
        LOGE("OnLoad failed to GetEnv.\n");
        return JNI_ERR;
    }

    jclass localWorkerClass = (*env)->FindClass(env, WORKER_CLASS);
    if (localWorkerClass == NULL) {
        LOGE("OnLoad failed to FindClass %s.\n", WORKER_CLASS);
        return JNI_ERR;
    }
    if ((*env)->RegisterNatives(env, localWorkerClass, workerMethods, sizeof(workerMethods) / sizeof(workerMethods[0])) < 0) {
        LOGE("OnLoad failed to RegisterNatives for class %s.\n", WORKER_CLASS);
        return JNI_ERR;
    }

    openFileMethod = (*env)->GetStaticMethodID(env, localWorkerClass, "openFile", "([BI)I");
    checkFileMethod = (*env)->GetStaticMethodID(env, localWorkerClass, "checkFile", "([BI)I");
    safOpenMethod = (*env)->GetStaticMethodID(env, localWorkerClass, "safOpen", "(I)I");
    safCloseMethod = (*env)->GetStaticMethodID(env, localWorkerClass, "safClose", "(I)I");
    if (openFileMethod == NULL || checkFileMethod == NULL || safOpenMethod == NULL || safCloseMethod == NULL) {
        LOGE("OnLoad failed to GetStaticMethodID for the file callbacks of %s.\n", WORKER_CLASS);
        return JNI_ERR;
    }

    set_file_open_function setFileOpen = (set_file_open_function) findAvutilFunction("av_set_file_open");
    set_file_check_function setFileCheck = (set_file_check_function) findAvutilFunction("av_set_file_check");
    set_saf_open_function setSafOpen = (set_saf_open_function) findAvutilFunction("av_set_saf_open");
    set_saf_close_function setSafClose = (set_saf_close_function) findAvutilFunction("av_set_saf_close");
    if (setFileOpen == NULL || setFileCheck == NULL) {
        // Without them, FFmpeg can't open any file in an isolated process
        LOGE("OnLoad failed to find the file protocol hooks in libavutil.\n");
        return JNI_ERR;
    }

    workerClass = (jclass) (*env)->NewGlobalRef(env, localWorkerClass);
    globalVm = vm;

    setFileOpen(worker_file_open);
    setFileCheck(worker_file_check);
    if (setSafOpen != NULL && setSafClose != NULL) {
        setSafOpen(worker_saf_open);
        setSafClose(worker_saf_close);
    } else {
        LOGW("OnLoad didn't find the ffkitsaf protocol hooks in libavutil.\n");
    }

    if (ffmpegkit_crash_init() < 0) {
        LOGW("OnLoad failed to install the crash handlers.\n");
    }

    return JNI_VERSION_1_6;
}
