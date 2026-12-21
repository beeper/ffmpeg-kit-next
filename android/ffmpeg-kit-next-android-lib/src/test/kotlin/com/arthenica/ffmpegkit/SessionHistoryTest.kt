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

import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test

class SessionHistoryTest {

    private var previousSize = 0

    @Before
    fun setUp() {
        previousSize = FFmpegKitConfig.getSessionHistorySize()
        FFmpegKitConfig.setSessionHistorySize(2)
    }

    @After
    fun tearDown() {
        FFmpegKitConfig.setSessionHistorySize(previousSize)
    }

    @Test
    fun runningSessionsAreNotEvicted() {
        val running = FFmpegSession.create(arrayOf("-version"))
        running.startRunning()

        repeat(5) { FFmpegSession.create(arrayOf("-version")) }

        Assert.assertSame(running, FFmpegKitConfig.getSession(running.getSessionId()))
    }

    @Test
    fun sessionEvictedWhileWaitingIsAddedBackWhenItStarts() {
        val waiting = FFmpegSession.create(arrayOf("-version"))
        repeat(5) { FFmpegSession.create(arrayOf("-version")) }
        Assert.assertNull(FFmpegKitConfig.getSession(waiting.getSessionId()))

        waiting.startRunning()

        Assert.assertSame(waiting, FFmpegKitConfig.getSession(waiting.getSessionId()))
    }

    @Test
    fun recentlyEndedSessionsAreKept() {
        val ended = FFmpegSession.create(arrayOf("-version"))
        ended.startRunning()
        ended.complete(ReturnCode(ReturnCode.SUCCESS))

        repeat(5) { FFmpegSession.create(arrayOf("-version")) }

        Assert.assertSame(ended, FFmpegKitConfig.getSession(ended.getSessionId()))
    }
}
