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

package com.arthenica.ffmpegkit;

/**
 * An execution in the calling process. The worker reports to it and opens files through it, and
 * its binder identifies the execution in cancel().
 */
interface IFFmpegKitExecution {

    void log(int level, String message);

    void statistics(int videoFrameNumber, float videoFps, float videoQuality, long size, double time,
            double bitrate, double speed);

    /**
     * Opens an SAF id of the execution's arguments, see FFmpegKitConfig.getSafParameter().
     */
    ParcelFileDescriptor safOpen(int safId);

    /**
     * Opens a file for FFmpeg's file protocol, with open() flags. Only paths from the execution's
     * arguments can be opened. Returns null on failure, with the errno in <code>errno[0]</code>.
     */
    ParcelFileDescriptor openFile(String path, int flags, out int[] errno);

    /**
     * Checks a file for FFmpeg's file protocol. Returns the accessible AVIO_FLAG_* bits of
     * <code>mask</code>, or a negative errno.
     */
    int checkFile(String path, int mask);

    /**
     * Whether the caller cancelled the execution, so that a cancel the worker missed still counts.
     */
    boolean isCancelled();
}
