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

import com.arthenica.ffmpegkit.IFFmpegKitExecution;

/**
 * A worker process that runs FFmpeg and FFprobe executions, see FFmpegKitWorker.
 */
interface IFFmpegKitWorker {

    /**
     * Runs one execution and returns its return code after all of its logs and statistics were
     * delivered to <code>execution</code>. <code>type</code> is one of FFmpegKitWorker.TYPE_*.
     * For TYPE_MEDIA_INFORMATION, <code>mediaInformation[0]</code> receives FFprobe's JSON output.
     * If the worker crashes during the execution, it writes a backtrace to
     * <code>crashReport</code>.
     */
    int execute(int type, in String[] arguments, IFFmpegKitExecution execution, int logLevel,
            in ParcelFileDescriptor crashReport, out String[] mediaInformation);

    oneway void cancel(IFFmpegKitExecution execution);
}
