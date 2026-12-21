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

package com.arthenica.ffmpegkit

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.system.OsConstants
import androidx.annotation.Keep
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * <p>Runs the FFmpeg and FFprobe executions of [FFmpegKitWorkers] in an isolated process of its
 * own. The library manifest declares one subclass per worker process.
 *
 * <p>An execution runs through the regular session API of this process. Its logs and statistics
 * go to the calling process, and FFmpeg opens files and SAF urls through the calling process,
 * since an isolated process can't open the app's files itself.
 */
abstract class FFmpegKitWorker : Service() {

    class Process0 : FFmpegKitWorker()
    class Process1 : FFmpegKitWorker()
    class Process2 : FFmpegKitWorker()
    class Process3 : FFmpegKitWorker()
    class Process4 : FFmpegKitWorker()
    class Process5 : FFmpegKitWorker()
    class Process6 : FFmpegKitWorker()
    class Process7 : FFmpegKitWorker()

    private val binder = object : IFFmpegKitWorker.Stub() {

        override fun execute(
            type: Int, arguments: Array<String>, execution: IFFmpegKitExecution, logLevel: Int,
            crashReport: ParcelFileDescriptor, mediaInformation: Array<String?>
        ): Int {
            val session = when (type) {
                TYPE_FFPROBE -> FFprobeSession.create(arguments)
                TYPE_MEDIA_INFORMATION -> MediaInformationSession.create(arguments)
                else -> FFmpegSession.create(arguments)
            }
            if (!startExecution(execution, session.getSessionId())) {
                closeQuietly(crashReport)
                return ReturnCode.CANCEL
            }

            // The native side keeps a duplicate of the descriptor
            setNativeCrashReport(crashReport.fd)
            closeQuietly(crashReport)
            try {
                // The caller's cancel may have arrived before startExecution() registered the
                // execution. Cancels from now on reach the session.
                if (isCancelled(execution)) {
                    return ReturnCode.CANCEL
                }
                FFmpegKitConfig.setLogLevel(Level.from(logLevel))
                when (session) {
                    is MediaInformationSession -> FFmpegKitConfig.getMediaInformationExecute(
                        session, AbstractSession.DEFAULT_TIMEOUT_FOR_ASYNCHRONOUS_MESSAGES_IN_TRANSMIT
                    )
                    is FFprobeSession -> FFmpegKitConfig.ffprobeExecute(session)
                    is FFmpegSession -> FFmpegKitConfig.ffmpegExecute(session)
                }
                waitForMessagesInTransmit(session.getSessionId())

                if (session.getState() == SessionState.FAILED) {
                    throw IllegalStateException(session.getFailStackTrace())
                }
                if (session is MediaInformationSession) {
                    mediaInformation[0] = session.getMediaInformation()?.getAllProperties()?.toString()
                }
                return session.getReturnCode()?.value ?: ReturnCode.CANCEL
            } finally {
                setNativeCrashReport(-1)
                finishExecution()
            }
        }

        override fun cancel(execution: IFFmpegKitExecution) {
            synchronized(lock) {
                val current = running
                if (current != null && current.execution.asBinder() === execution.asBinder()) {
                    current.cancel()
                } else if (waitingExecutions.remove(execution.asBinder())) {
                    lock.notifyAll()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        serviceCreated = true
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        serviceCreated = false

        // The service is destroyed once no process is bound to it anymore. Exiting frees the
        // worker's memory right away instead of leaving a cached process behind. The exit waits
        // until onDestroy() was reported, and is skipped if the service was bound again meanwhile.
        Handler(Looper.getMainLooper()).post {
            if (!serviceCreated) {
                System.exit(0)
            }
        }
    }

    /**
     * The execution that runs in this worker, and the id of its session in this process.
     */
    private class RunningExecution(val execution: IFFmpegKitExecution, val sessionId: Long) {

        /* Guarded by lock */
        private var cancelRetries: ScheduledFuture<*>? = null
        private var cancelTimeout: ScheduledFuture<*>? = null

        /**
         * Cancels the session. A cancel that arrives just before FFmpeg registered the session
         * would be lost, so it is repeated until the execution ends. FFmpeg doesn't notice a
         * cancel while it waits in some blocking calls, such as reading a pipe, so the worker exits
         * if the execution doesn't end in time. The caller then completes it as cancelled.
         */
        fun cancel() {
            FFmpegKit.cancel(sessionId)
            if (cancelRetries == null) {
                cancelRetries = cancelScheduler.scheduleWithFixedDelay(
                    { FFmpegKit.cancel(sessionId) }, CANCEL_RETRY_MILLIS, CANCEL_RETRY_MILLIS, TimeUnit.MILLISECONDS
                )
                cancelTimeout = cancelScheduler.schedule({
                    synchronized(lock) {
                        if (running === this) {
                            android.util.Log.w(FFmpegKitConfig.TAG, "Cancelled execution didn't end in $CANCEL_TIMEOUT_MILLIS ms, exiting the worker.")
                            Process.killProcess(Process.myPid())
                        }
                    }
                }, CANCEL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            }
        }

        fun finish() {
            cancelRetries?.cancel(false)
            cancelTimeout?.cancel(false)
        }
    }

    companion object {

        internal const val TYPE_FFMPEG = 0
        internal const val TYPE_FFPROBE = 1
        internal const val TYPE_MEDIA_INFORMATION = 2

        private const val CANCEL_RETRY_MILLIS = 50L
        private const val CANCEL_TIMEOUT_MILLIS = 10_000L

        private val lock = Object()

        /* Accessed on the main thread only */
        private var serviceCreated = false

        /* Guarded by lock */
        private val waitingExecutions = ArrayList<IBinder>()

        @Volatile
        private var running: RunningExecution? = null

        private val safDescriptors = HashMap<Int, ParcelFileDescriptor>()

        private val cancelScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "ffmpeg-kit-worker-cancel").apply { isDaemon = true }
        }

        init {
            // Loads the native libraries and installs their protocol callbacks, which the worker
            // library replaces with ones that reach the calling process
            FFmpegKitConfig.getLogLevel()
            System.loadLibrary("ffmpegkitworker")

            FFmpegKitConfig.enableLogCallback { log ->
                val current = running
                if (current != null && (log.sessionId == current.sessionId || log.sessionId == 0L)) {
                    try {
                        current.execution.log(log.level.value, log.message)
                    } catch (e: RemoteException) {
                        cancelAbandonedExecution(current)
                    }
                }
            }
            FFmpegKitConfig.enableStatisticsCallback { statistics ->
                val current = running
                if (current != null && statistics.sessionId == current.sessionId) {
                    try {
                        current.execution.statistics(
                            statistics.videoFrameNumber, statistics.videoFps, statistics.videoQuality,
                            statistics.size, statistics.time, statistics.bitrate, statistics.speed
                        )
                    } catch (e: RemoteException) {
                        cancelAbandonedExecution(current)
                    }
                }
            }
        }

        /**
         * Waits until no other execution runs in this worker. Workers are shared by all processes
         * of the app, so an execution of another process may still be running here.
         *
         * @return false if the execution was cancelled while waiting
         */
        private fun startExecution(execution: IFFmpegKitExecution, sessionId: Long): Boolean {
            val token = execution.asBinder()
            synchronized(lock) {
                waitingExecutions.add(token)
                while (running != null && waitingExecutions.contains(token)) {
                    try {
                        lock.wait()
                    } catch (ignored: InterruptedException) {
                    }
                }
                if (!waitingExecutions.remove(token)) {
                    return false
                }
                running = RunningExecution(execution, sessionId)
                return true
            }
        }

        private fun finishExecution() {
            synchronized(lock) {
                running?.finish()
                running = null
                lock.notifyAll()
            }
        }

        private fun isCancelled(execution: IFFmpegKitExecution): Boolean = try {
            execution.isCancelled()
        } catch (e: RemoteException) {
            true
        }

        private fun cancelAbandonedExecution(execution: RunningExecution) {
            synchronized(lock) {
                if (running === execution) {
                    execution.cancel()
                }
            }
        }

        /**
         * Waits until the native callback thread has passed on all logs and statistics of this
         * execution, including those of library threads, which log with session id 0.
         */
        private fun waitForMessagesInTransmit(sessionId: Long) {
            val timeout = SystemClock.uptimeMillis() + AbstractSession.DEFAULT_TIMEOUT_FOR_ASYNCHRONOUS_MESSAGES_IN_TRANSMIT
            while ((FFmpegKitConfig.messagesInTransmit(sessionId) != 0 || FFmpegKitConfig.messagesInTransmit(0) != 0) &&
                SystemClock.uptimeMillis() < timeout
            ) {
                SystemClock.sleep(1)
            }
        }

        private fun closeQuietly(descriptor: ParcelFileDescriptor) {
            try {
                descriptor.close()
            } catch (ignored: IOException) {
            }
        }

        /**
         * Called by the worker library in place of FFmpeg's open() in the file protocol.
         *
         * @return the file descriptor, or a negative errno
         */
        @Keep
        @JvmStatic
        private fun openFile(path: ByteArray, flags: Int): Int {
            val current = running ?: return -OsConstants.EBADF
            return try {
                val errno = IntArray(1)
                val descriptor = current.execution.openFile(String(path, Charsets.UTF_8), flags, errno)
                    ?: return -(if (errno[0] != 0) errno[0] else OsConstants.EIO)
                descriptor.detachFd()
            } catch (e: RemoteException) {
                -OsConstants.EIO
            }
        }

        /**
         * Called by the worker library in place of the file protocol's url_check.
         *
         * @return the accessible AVIO_FLAG_* bits of the mask, or a negative errno
         */
        @Keep
        @JvmStatic
        private fun checkFile(path: ByteArray, mask: Int): Int {
            val current = running ?: return -OsConstants.EBADF
            return try {
                current.execution.checkFile(String(path, Charsets.UTF_8), mask)
            } catch (e: RemoteException) {
                -OsConstants.EIO
            }
        }

        /**
         * Called by the worker library to open an SAF url through the calling process.
         *
         * @return the file descriptor, or 0 on failure
         */
        @Keep
        @JvmStatic
        private fun safOpen(safId: Int): Int {
            val current = running ?: return 0
            try {
                val descriptor = current.execution.safOpen(safId) ?: return 0
                val fd = descriptor.fd
                synchronized(safDescriptors) {
                    safDescriptors[fd] = descriptor
                }
                return fd
            } catch (e: RemoteException) {
                android.util.Log.e(FFmpegKitConfig.TAG, "Failed to open SAF id $safId.", e)
                return 0
            }
        }

        /**
         * Called by the worker library to close a file descriptor that [safOpen] returned.
         *
         * @return 1 if it was closed, 0 on failure
         */
        @Keep
        @JvmStatic
        private fun safClose(fileDescriptor: Int): Int {
            val descriptor = synchronized(safDescriptors) { safDescriptors.remove(fileDescriptor) } ?: return 0
            return try {
                descriptor.close()
                1
            } catch (e: IOException) {
                0
            }
        }

        @JvmStatic
        private external fun setNativeCrashReport(fd: Int)
    }
}
