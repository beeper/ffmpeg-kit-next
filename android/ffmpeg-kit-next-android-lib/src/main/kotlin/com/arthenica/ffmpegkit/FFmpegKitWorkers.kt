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

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.SparseArray
import com.arthenica.smartexception.java.Exceptions
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.IOException
import java.io.InterruptedIOException
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * <p>Runs the sessions of this process in a pool of [FFmpegKitWorker] processes instead of
 * in-process. Workers are isolated processes, so a compromised or crashing FFmpeg can't reach
 * the app's data or take down the app.
 *
 * <p>Call [init] once in the app's main process. Until then, and in other processes of the app,
 * sessions fail instead of running unsandboxed; only the workers themselves run FFmpeg
 * in-process. Each worker runs one execution at a time; the threads that run sessions wait for a
 * free worker in the order they asked for one. A worker is bound when it is first needed and
 * unbound after [IDLE_TIMEOUT_MILLIS] without use, which makes its process exit.
 *
 * <p>Process-wide settings other than the log level, such as environment variables set with
 * [FFmpegKitConfig.setEnvironmentVariable] and ignored signals, don't reach the workers.
 */
object FFmpegKitWorkers {

    /**
     * One entry per worker process declared in the library manifest. Their number is the maximum
     * pool size.
     */
    private val SERVICES = arrayOf<Class<*>>(
        FFmpegKitWorker.Process0::class.java, FFmpegKitWorker.Process1::class.java,
        FFmpegKitWorker.Process2::class.java, FFmpegKitWorker.Process3::class.java,
        FFmpegKitWorker.Process4::class.java, FFmpegKitWorker.Process5::class.java,
        FFmpegKitWorker.Process6::class.java, FFmpegKitWorker.Process7::class.java
    )

    private const val IDLE_TIMEOUT_MILLIS = 60_000L

    /** How long a dead worker's crash report may take to arrive */
    private const val CRASH_REPORT_TIMEOUT_MILLIS = 1000L

    /** Limits what a compromised worker can make this process buffer. A real report is far smaller. */
    private const val MAX_CRASH_REPORT_BYTES = 64 * 1024

    /** Cancels of sessions that never run would otherwise accumulate */
    private const val MAX_CANCELLED_SESSION_IDS = 1024

    private val lock = Object()

    /* Runs idle timeouts and, from API level 29 on, the service connection callbacks */
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "ffmpeg-kit-workers").apply { isDaemon = true }
    }

    /* Guarded by lock */
    private var context: Context? = null
    private var workers: Array<Worker> = emptyArray()
    private val executions = ArrayList<Execution>()

    /* Executions waiting for a free worker, in the order they asked for one. Guarded by lock. */
    private val waiting = ArrayDeque<Execution>()

    /*
     * Ids of sessions cancelled before or while they run. Ids work for sessions that are still
     * queued in an executor, even once the session history evicted them. Guarded by lock.
     */
    private val cancelledSessionIds = object : LinkedHashSet<Long>() {
        override fun add(element: Long): Boolean {
            if (size >= MAX_CANCELLED_SESSION_IDS) {
                remove(first())
            }
            return super.add(element)
        }
    }

    /* Guards the executions' accesses to FFmpegKitConfig's SAF url registry */
    private val safLock = Any()

    /*
     * FFmpegKitConfig's native log and statistics callbacks and its SAF url registry, used through
     * reflection. The native library calls the callbacks by the same names, and consumer-rules.pro
     * keeps them. init() looks them up, so a rename fails init() instead of a running execution.
     * Set once in init().
     */
    private lateinit var logMethod: Method
    private lateinit var statisticsMethod: Method
    private lateinit var safIdMapField: Field

    private class Worker(val component: ComponentName) : ServiceConnection {
        var bound = false
        var binder: IFFmpegKitWorker? = null
        var execution: Execution? = null
        var users = 0
        var idleSince = 0L
        var idleTimeout: ScheduledFuture<*>? = null

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            synchronized(lock) {
                binder = IFFmpegKitWorker.Stub.asInterface(service)
                lock.notifyAll()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            synchronized(lock) {
                disconnect(this)
            }
        }

        override fun onBindingDied(name: ComponentName) {
            onServiceDisconnected(name)
        }
    }

    /**
     * Initializes the worker pool with one worker per two CPU cores, at most 8.
     */
    @JvmStatic
    fun init(context: Context) {
        init(context, (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, SERVICES.size))
    }

    /**
     * Initializes the worker pool. Later calls have no effect, and so do calls in a worker process.
     *
     * @throws NoSuchMethodException if FFmpegKitConfig's native callbacks changed, see beeper/ANDROID.md
     * @param maxWorkers how many executions run at the same time, between 1 and 8
     */
    @JvmStatic
    fun init(context: Context, maxWorkers: Int) {
        require(maxWorkers in 1..SERVICES.size) { "maxWorkers must be between 1 and ${SERVICES.size}, not $maxWorkers." }
        if (isIsolatedProcess()) {
            return
        }
        synchronized(lock) {
            if (this.context == null) {
                logMethod = nativeCallback("log", Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, ByteArray::class.java)
                statisticsMethod = nativeCallback(
                    "statistics", Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!,
                    Float::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!, Double::class.javaPrimitiveType!!,
                    Double::class.javaPrimitiveType!!, Double::class.javaPrimitiveType!!
                )
                safIdMapField = FFmpegKitConfig::class.java.getDeclaredField("safIdMap").apply { isAccessible = true }
                this.context = context.applicationContext
                workers = Array(maxWorkers) { Worker(ComponentName(context, SERVICES[it])) }
            }
        }
    }

    /**
     * Runs a session in a worker, called by [FFmpegKitConfig] in place of running it in-process.
     *
     * @return false in a worker process, where the session runs in-process
     */
    @JvmSynthetic
    internal fun run(session: AbstractSession): Boolean {
        val initialized = synchronized(lock) { context != null }
        if (!initialized && isIsolatedProcess()) {
            return false
        }

        session.startRunning()
        if (!initialized) {
            session.fail(IllegalStateException("FFmpegKitWorkers.init() was not called in this process."))
            return true
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && Looper.getMainLooper().isCurrentThread) {
            // Before API level 29, service connections are reported to the main thread, which would wait for them
            session.fail(IllegalStateException("FFmpegKit can't wait for a worker on the main thread before API level 29."))
            return true
        }

        val execution = Execution(session)
        val mediaInformation = arrayOfNulls<String>(1)
        try {
            val returnCode = execute(execution, mediaInformation)
            if (session is MediaInformationSession) {
                val json = mediaInformation[0]
                session.complete(ReturnCode(if (returnCode == ReturnCode.SUCCESS && json == null) 1 else returnCode))
                if (returnCode == ReturnCode.SUCCESS && json != null) {
                    session.setMediaInformation(MediaInformationJsonParser.fromWithError(json))
                }
            } else {
                session.complete(ReturnCode(returnCode))
            }
        } catch (e: Exception) {
            session.fail(e)
            android.util.Log.w(
                FFmpegKitConfig.TAG,
                String.format(
                    "Worker execute failed: %s.%s",
                    FFmpegKitConfig.argumentsToString(session.getArguments()),
                    Exceptions.getStackTraceString(e)
                )
            )
        }
        return true
    }

    /**
     * Cancels a session of this process, also before it started, or if [sessionId] is 0, all
     * running sessions and those waiting for a worker, like [FFmpegKit.cancel] cancels all running
     * sessions in-process. Called by [FFmpegKit.cancel].
     */
    @JvmSynthetic
    internal fun cancel(sessionId: Long) {
        synchronized(lock) {
            if (context == null) {
                return
            }
            if (sessionId != 0L) {
                cancelledSessionIds.add(sessionId)
            }
            for (execution in executions) {
                if (sessionId != 0L && execution.sessionId != sessionId) {
                    continue
                }
                cancelledSessionIds.add(execution.sessionId)
                try {
                    execution.dispatchedTo?.cancel(execution)
                } catch (ignored: android.os.RemoteException) {
                    // The worker died, which fails the execution anyway
                }
            }
            lock.notifyAll()
        }
    }

    private fun execute(execution: Execution, mediaInformation: Array<String?>): Int {
        val worker: Worker
        val binder: IFFmpegKitWorker
        synchronized(lock) {
            executions.add(execution)
            waiting.add(execution)
            try {
                var free: Worker? = null
                while (!execution.cancelRequested()) {
                    free = if (waiting.firstOrNull() === execution) findWorker(true) else null
                    if (free != null) {
                        break
                    }
                    waitForChange()
                }
                waiting.remove(execution)
                lock.notifyAll()
                if (free == null || execution.cancelRequested()) {
                    return ReturnCode.CANCEL
                }
                worker = free
                worker.execution = execution
                val connected = try {
                    connect(worker, execution)
                } catch (e: Exception) {
                    worker.execution = null
                    release(worker)
                    throw e
                }
                if (connected == null || execution.cancelRequested()) {
                    worker.execution = null
                    release(worker)
                    return ReturnCode.CANCEL
                }
                binder = connected
                execution.dispatchedTo = binder
            } finally {
                if (execution.dispatchedTo == null) {
                    executions.remove(execution)
                }
            }
        }

        try {
            val crashPipe = ParcelFileDescriptor.createPipe()
            crashPipe[0].use { crashReport ->
                // This process closes its copy of the write end before reading, so reading ends once the worker is gone
                try {
                    crashPipe[1].use { crashReportWriter ->
                        return binder.execute(
                            execution.type, execution.session.getArguments(), execution,
                            FFmpegKitConfig.getLogLevel().value, crashReportWriter, mediaInformation
                        )
                    }
                } catch (e: DeadObjectException) {
                    synchronized(lock) {
                        if (worker.binder === binder) {
                            disconnect(worker)
                        }
                    }
                    val report = readCrashReport(crashReport)
                    if (execution.cancelRequested() && report == null) {
                        // The worker exits when a cancelled execution doesn't stop in time
                        return ReturnCode.CANCEL
                    }
                    throw workerDied(worker, e, report)
                }
            }
        } finally {
            synchronized(lock) {
                executions.remove(execution)
                worker.execution = null
                release(worker)
            }
            execution.finishFifoCopies()
            execution.unregisterSafUrls()
            synchronized(lock) {
                cancelledSessionIds.remove(execution.sessionId)
            }
        }
    }

    /**
     * Returns the crash report a dead worker wrote, or null if it wrote none, such as when the
     * system killed it.
     */
    private fun readCrashReport(crashReport: ParcelFileDescriptor): String? {
        val report = ByteArrayOutputStream()
        val pollFds = arrayOf(StructPollfd().apply {
            fd = crashReport.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        })
        val buffer = ByteArray(4096)
        val deadline = SystemClock.uptimeMillis() + CRASH_REPORT_TIMEOUT_MILLIS
        try {
            while (report.size() < MAX_CRASH_REPORT_BYTES) {
                val remaining = deadline - SystemClock.uptimeMillis()
                if (remaining <= 0 || Os.poll(pollFds, remaining.toInt()) <= 0) {
                    break
                }
                val read = Os.read(crashReport.fileDescriptor, buffer, 0, minOf(buffer.size, MAX_CRASH_REPORT_BYTES - report.size()))
                if (read <= 0) {
                    break
                }
                report.write(buffer, 0, read)
            }
        } catch (e: ErrnoException) {
            android.util.Log.w(FFmpegKitConfig.TAG, "Failed to read a worker's crash report.", e)
        } catch (e: InterruptedIOException) {
            android.util.Log.w(FFmpegKitConfig.TAG, "Failed to read a worker's crash report.", e)
        }
        return if (report.size() > 0) String(report.toByteArray(), Charsets.UTF_8) else null
    }

    /**
     * Picks a worker, preferring one that is already connected.
     *
     * @param forExecution true to only return workers without an execution
     * @return the worker, or null if none is free
     */
    private fun findWorker(forExecution: Boolean): Worker? {
        var candidate: Worker? = null
        for (worker in workers) {
            if (forExecution && worker.execution != null) {
                continue
            }
            if (worker.binder != null) {
                return worker
            }
            if (candidate == null) {
                candidate = worker
            }
        }
        return candidate
    }

    /**
     * Binds the worker if needed and waits until it is connected. The caller must release it.
     *
     * @return the worker's binder, or null if [execution] was cancelled meanwhile
     */
    private fun connect(worker: Worker, execution: Execution): IFFmpegKitWorker? {
        val context = context!!
        worker.users++
        worker.idleTimeout?.cancel(false)
        worker.idleTimeout = null

        if (!worker.bound) {
            worker.binder = null
            val intent = Intent().setComponent(worker.component)
            worker.bound = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.bindService(intent, Context.BIND_AUTO_CREATE, scheduler, worker)
            } else {
                context.bindService(intent, worker, Context.BIND_AUTO_CREATE)
            }
            if (!worker.bound) {
                context.unbindService(worker)
                throw IllegalStateException("Failed to bind ${worker.component.flattenToShortString()}.")
            }
        }

        while (worker.bound && worker.binder == null && !execution.cancelRequested()) {
            waitForChange()
        }
        if (!worker.bound) {
            throw workerDied(worker, null, null)
        }
        return worker.binder
    }

    private fun release(worker: Worker) {
        worker.users--
        if (worker.users == 0 && worker.bound) {
            worker.idleSince = SystemClock.uptimeMillis()
            worker.idleTimeout = scheduler.schedule({
                synchronized(lock) {
                    if (worker.users == 0 && SystemClock.uptimeMillis() - worker.idleSince >= IDLE_TIMEOUT_MILLIS) {
                        disconnect(worker)
                    }
                }
            }, IDLE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        }
        lock.notifyAll()
    }

    /**
     * Unbinds a worker that died or is no longer needed. The next use binds it again, which
     * starts a new worker process.
     */
    private fun disconnect(worker: Worker) {
        if (worker.bound) {
            context!!.unbindService(worker)
            worker.bound = false
            worker.binder = null
            lock.notifyAll()
        }
    }

    private fun workerDied(worker: Worker, cause: Exception?, crashReport: String?): DeadObjectException {
        val processName = try {
            context!!.packageManager.getServiceInfo(worker.component, 0).processName
        } catch (e: PackageManager.NameNotFoundException) {
            worker.component.flattenToShortString()
        }
        var message = "FFmpegKit worker process $processName died."
        if (crashReport != null) {
            message += "\n" + crashReport
        }
        return DeadObjectException(message).apply { initCause(cause) }
    }

    private fun waitForChange() {
        try {
            lock.wait()
        } catch (ignored: InterruptedException) {
        }
    }

    private fun isIsolatedProcess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Process.isIsolated() else Process.myUid() % 100_000 in 99_000..99_999

    private fun nativeCallback(name: String, vararg parameterTypes: Class<*>): Method =
        FFmpegKitConfig::class.java.getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }

    /**
     * A session of this process that runs in a worker. The worker reports logs and statistics to
     * it and opens SAF urls and files through it.
     */
    private class Execution(val session: AbstractSession) : IFFmpegKitExecution.Stub() {
        val sessionId = session.getSessionId()
        val type = when {
            session.isMediaInformation() -> FFmpegKitWorker.TYPE_MEDIA_INFORMATION
            session.isFFprobe() -> FFmpegKitWorker.TYPE_FFPROBE
            else -> FFmpegKitWorker.TYPE_FFMPEG
        }
        val files = FileAllowlist(session.getArguments(), !session.isFFmpeg())
        private val fifoCopies = ArrayList<Thread>()

        @Volatile
        var finished = false

        /* Guarded by lock */
        var dispatchedTo: IFFmpegKitWorker? = null

        fun cancelRequested(): Boolean = synchronized(lock) { sessionId in cancelledSessionIds }

        /* SAF urls this execution opened, by id. Guarded by safLock. */
        private val safUrls = HashMap<Int, FFmpegKitConfig.SAFProtocolUrl>()

        override fun log(level: Int, message: String) {
            logMethod.invoke(null, sessionId, level, message.toByteArray(Charsets.UTF_8))
        }

        override fun statistics(
            videoFrameNumber: Int, videoFps: Float, videoQuality: Float, size: Long,
            time: Double, bitrate: Double, speed: Double
        ) {
            statisticsMethod.invoke(null, sessionId, videoFrameNumber, videoFps, videoQuality, size, time, bitrate, speed)
        }

        override fun safOpen(safId: Int): ParcelFileDescriptor? {
            if (finished || !files.allowsSaf(safId)) {
                android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: refused to open SAF id $safId.")
                return null
            }
            // Each open gets a descriptor of its own, like in-process, where FFmpeg may open a url
            // again while it's open, e.g. the mov muxer for +faststart. The url stays registered
            // until the execution ends, see unregisterSafUrls().
            val url = synchronized(safLock) {
                safUrls.getOrPut(safId) {
                    @Suppress("UNCHECKED_CAST")
                    (safIdMapField.get(null) as SparseArray<FFmpegKitConfig.SAFProtocolUrl>).get(safId) ?: run {
                        android.util.Log.e(FFmpegKitConfig.TAG, "Session $sessionId: SAF id $safId not found.")
                        return null
                    }
                }
            }
            // Content providers of this process would otherwise check the worker's isolated uid
            val identity = Binder.clearCallingIdentity()
            try {
                return url.contentResolver.openFileDescriptor(url.uri, url.openMode)
            } catch (e: Exception) {
                android.util.Log.e(FFmpegKitConfig.TAG, "Session $sessionId: failed to open SAF id $safId.", e)
                return null
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }

        /**
         * Unregisters the non-reusable SAF urls this execution opened, as FFmpegKitConfig does
         * in-process once FFmpeg closes them.
         */
        fun unregisterSafUrls() {
            synchronized(safLock) {
                if (safUrls.isEmpty()) {
                    return
                }
                @Suppress("UNCHECKED_CAST")
                val safIdMap = safIdMapField.get(null) as SparseArray<FFmpegKitConfig.SAFProtocolUrl>
                for ((safId, url) in safUrls) {
                    if (!url.reusable && safIdMap.get(safId) === url) {
                        safIdMap.delete(safId)
                    }
                }
                safUrls.clear()
            }
        }

        override fun openFile(path: String, flags: Int, errno: IntArray): ParcelFileDescriptor? {
            val write = (flags and OsConstants.O_ACCMODE) != OsConstants.O_RDONLY ||
                (flags and (OsConstants.O_CREAT or OsConstants.O_TRUNC)) != 0
            if (finished || !files.allows(path, write)) {
                android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: refused to open $path for ${if (write) "writing" else "reading"}.")
                errno[0] = OsConstants.EACCES
                return null
            }
            try {
                val descriptor = Os.open(path, flags or OsConstants.O_CLOEXEC, 438 /* 0666 */)
                try {
                    if (OsConstants.S_ISFIFO(Os.fstat(descriptor).st_mode)) {
                        return if (write) pipeToFifo(descriptor) else fifoToPipe(descriptor)
                    }
                    return ParcelFileDescriptor.dup(descriptor)
                } finally {
                    Os.close(descriptor)
                }
            } catch (e: ErrnoException) {
                errno[0] = e.errno
            } catch (e: IOException) {
                errno[0] = OsConstants.EIO
            }
            return null
        }

        override fun checkFile(path: String, mask: Int): Int {
            if (finished || !files.allows(path, false)) {
                android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: refused to check $path.")
                return -OsConstants.EACCES
            }
            try {
                Os.access(path, OsConstants.F_OK)
            } catch (e: ErrnoException) {
                return -e.errno
            }
            var accessible = 0
            if ((mask and AVIO_FLAG_READ) != 0 && isAccessible(path, OsConstants.R_OK)) {
                accessible = accessible or AVIO_FLAG_READ
            }
            if ((mask and AVIO_FLAG_WRITE) != 0 && files.allows(path, true) && isAccessible(path, OsConstants.W_OK)) {
                accessible = accessible or AVIO_FLAG_WRITE
            }
            return accessible
        }

        override fun isCancelled(): Boolean = cancelRequested()

        /**
         * Returns an anonymous pipe whose data a thread copies to the given named pipe. Isolated
         * processes may not use the app's named pipes, but they may use its anonymous pipes.
         *
         * <p>Once the execution has finished, the thread only copies what the worker wrote before:
         * it stops if the worker keeps its end open without writing, or keeps writing.
         */
        private fun pipeToFifo(fifo: FileDescriptor): ParcelFileDescriptor {
            val pipe = ParcelFileDescriptor.createPipe()
            val fifoDescriptor = ParcelFileDescriptor.dup(fifo)
            startFifoCopy(Thread {
                try {
                    pipe[0].use { input ->
                        ParcelFileDescriptor.AutoCloseOutputStream(fifoDescriptor).use { output ->
                            val pollFds = arrayOf(StructPollfd().apply {
                                fd = input.fileDescriptor
                                events = OsConstants.POLLIN.toShort()
                            })
                            val buffer = ByteArray(64 * 1024)
                            var idleSince = 0L
                            var copiedAfterFinish = 0L
                            while (true) {
                                if (Os.poll(pollFds, FIFO_POLL_MILLIS) == 0) {
                                    if (finished) {
                                        val now = SystemClock.uptimeMillis()
                                        if (idleSince == 0L) {
                                            idleSince = now
                                        } else if (now - idleSince >= FIFO_CLOSE_TIMEOUT_MILLIS) {
                                            android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: worker didn't close a named pipe output.")
                                            break
                                        }
                                    }
                                    continue
                                }
                                val read = Os.read(input.fileDescriptor, buffer, 0, buffer.size)
                                if (read <= 0) {
                                    break
                                }
                                idleSince = 0
                                if (finished) {
                                    copiedAfterFinish += read
                                    if (copiedAfterFinish > MAX_FIFO_BYTES_AFTER_FINISH) {
                                        android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: worker kept writing a named pipe output.")
                                        break
                                    }
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                } catch (e: IOException) {
                    android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: failed to copy to a named pipe.", e)
                } catch (e: ErrnoException) {
                    android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: failed to copy to a named pipe.", e)
                }
            })
            return pipe[1]
        }

        /**
         * Returns an anonymous pipe that a thread fills from the given named pipe, for the same
         * reason as [pipeToFifo]. The thread stops once the execution has finished, even if the
         * named pipe's writer is still open.
         */
        private fun fifoToPipe(fifo: FileDescriptor): ParcelFileDescriptor {
            val pipe = ParcelFileDescriptor.createPipe()
            val fifoDescriptor = ParcelFileDescriptor.dup(fifo)
            startFifoCopy(Thread {
                try {
                    fifoDescriptor.use { input ->
                        pipe[1].use { output ->
                            val pollFds = arrayOf(StructPollfd().apply {
                                fd = input.fileDescriptor
                                events = OsConstants.POLLIN.toShort()
                            })
                            val outputPollFds = arrayOf(StructPollfd().apply {
                                fd = output.fileDescriptor
                                events = OsConstants.POLLOUT.toShort()
                            })
                            val buffer = ByteArray(64 * 1024)
                            copy@ while (!finished) {
                                if (Os.poll(pollFds, FIFO_POLL_MILLIS) == 0) {
                                    continue
                                }
                                val read = Os.read(input.fileDescriptor, buffer, 0, buffer.size)
                                if (read <= 0) {
                                    break
                                }
                                // Writes of at most PIPE_BUF bytes don't block once the pipe is writable,
                                // so a worker that stops reading can't keep this thread from finishing
                                var written = 0
                                while (written < read) {
                                    if (finished) {
                                        break@copy
                                    }
                                    if (Os.poll(outputPollFds, FIFO_POLL_MILLIS) == 0) {
                                        continue
                                    }
                                    written += Os.write(output.fileDescriptor, buffer, written, minOf(read - written, PIPE_BUF))
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: failed to copy from a named pipe.", e)
                } catch (e: ErrnoException) {
                    android.util.Log.w(FFmpegKitConfig.TAG, "Session $sessionId: failed to copy from a named pipe.", e)
                }
            })
            return pipe[0]
        }

        private fun startFifoCopy(thread: Thread) {
            thread.name = "ffmpeg-kit-fifo"
            thread.isDaemon = true
            synchronized(fifoCopies) {
                fifoCopies.add(thread)
            }
            thread.start()
        }

        /**
         * Stops copying from named pipes and waits until the data the worker wrote to named pipes
         * is copied, so that their readers have all of it once the execution completes.
         */
        fun finishFifoCopies() {
            finished = true
            val threads = synchronized(fifoCopies) { ArrayList(fifoCopies) }
            for (thread in threads) {
                try {
                    thread.join()
                } catch (ignored: InterruptedException) {
                }
            }
        }

        private companion object {
            const val AVIO_FLAG_READ = 1
            const val AVIO_FLAG_WRITE = 2
            const val PIPE_BUF = 4096
            const val FIFO_POLL_MILLIS = 100

            /** How long a finished worker may keep a named pipe output open without writing to it */
            const val FIFO_CLOSE_TIMEOUT_MILLIS = 2000L

            /** More than an anonymous pipe holds, so a finished worker can't keep a copy running */
            const val MAX_FIFO_BYTES_AFTER_FINISH = 1024L * 1024

            fun isAccessible(path: String, mode: Int): Boolean = try {
                Os.access(path, mode)
            } catch (e: ErrnoException) {
                false
            }
        }
    }
}
