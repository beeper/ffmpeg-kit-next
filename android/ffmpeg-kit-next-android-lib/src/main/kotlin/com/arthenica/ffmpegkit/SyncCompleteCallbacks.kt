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

import com.arthenica.smartexception.java.Exceptions

/**
 * Notifies the global complete callbacks of synchronous executions too, so that a global
 * callback sees every session, like the asynchronous tasks notify it. Upstream only notifies
 * them for asynchronous executions.
 */
internal object SyncCompleteCallbacks {

    fun notify(session: Session) {
        val callback: (() -> Unit)? = when (session) {
            is MediaInformationSession -> FFmpegKitConfig.getMediaInformationSessionCompleteCallback()?.let { { it.apply(session) } }
            is FFprobeSession -> FFmpegKitConfig.getFFprobeSessionCompleteCallback()?.let { { it.apply(session) } }
            is FFmpegSession -> FFmpegKitConfig.getFFmpegSessionCompleteCallback()?.let { { it.apply(session) } }
            else -> null
        }
        if (callback != null && LibraryState.beginCallback(true)) {
            try {
                callback()
            } catch (e: Exception) {
                android.util.Log.e(
                    FFmpegKitConfig.TAG,
                    String.format("Exception thrown inside global complete callback.%s", Exceptions.getStackTraceString(e))
                )
            } finally {
                LibraryState.endCallback()
            }
        }
    }
}
