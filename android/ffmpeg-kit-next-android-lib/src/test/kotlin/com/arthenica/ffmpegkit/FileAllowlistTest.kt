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

import org.junit.Assert
import org.junit.Test

class FileAllowlistTest {

    @Test
    fun ffmpegInputsAreReadOnlyAndOutputsWritable() {
        val files = FileAllowlist(arrayOf(
            "-protocol_whitelist", "file,pipe", "-i", "/data/in.ogg", "-c:a", "aac", "-movflags", "+faststart", "file:/data/out.m4a"), false)

        Assert.assertTrue(files.allows("/data/in.ogg", false))
        Assert.assertFalse(files.allows("/data/in.ogg", true))
        Assert.assertTrue(files.allows("/data/out.m4a", false))
        Assert.assertTrue(files.allows("/data/out.m4a", true))
        Assert.assertFalse(files.allows("/data/other", false))
        Assert.assertFalse(files.allows("file,pipe", false))
        Assert.assertFalse(files.allows("/data/../data/in.ogg", false))
    }

    @Test
    fun ffprobeArgumentsAreReadOnly() {
        val files = FileAllowlist(arrayOf("-v", "error", "-show_format", "-of", "json", "/data/in.mp4"), true)

        Assert.assertTrue(files.allows("/data/in.mp4", false))
        Assert.assertFalse(files.allows("/data/in.mp4", true))
    }

    @Test
    fun imageSequenceInputAllowsMatchingFiles() {
        val files = FileAllowlist(arrayOf("-framerate", "30", "-i", "/data/frames/%05d.png", "/data/out.webp"), false)

        Assert.assertTrue(files.allows("/data/frames/00001.png", false))
        Assert.assertTrue(files.allows("/data/frames/123456.png", false))
        Assert.assertFalse(files.allows("/data/frames/00001.png", true))
        Assert.assertFalse(files.allows("/data/frames/x.png", false))
        Assert.assertFalse(files.allows("/data/frames/1/2.png", false))
        Assert.assertFalse(files.allows("/data/other/00001.png", false))
        Assert.assertFalse(files.allows("/data/frames/00001.jpg", false))
    }

    @Test
    fun imageSequenceOutputAllowsMatchingFilesForWriting() {
        val files = FileAllowlist(arrayOf("-i", "/data/in.mp4", "/data/out/frame_%05d.png"), false)

        Assert.assertTrue(files.allows("/data/out/frame_00001.png", true))
        Assert.assertTrue(files.allows("/data/out/frame_00001.png", false))
        Assert.assertFalse(files.allows("/data/out/frame_x.png", true))
        Assert.assertFalse(files.allows("/data/out/other_00001.png", true))
        Assert.assertFalse(files.allows("/data/in_00001.mp4", false))
    }

    @Test
    fun onlySafIdsOfTheArgumentsAreAllowed() {
        val files = FileAllowlist(arrayOf("-i", "ffkitsaf:12.gif", "-f", "webp", "ffkitsaf:13.webp"), false)

        Assert.assertTrue(files.allowsSaf(12))
        Assert.assertTrue(files.allowsSaf(13))
        Assert.assertFalse(files.allowsSaf(14))
        Assert.assertFalse(files.allows("ffkitsaf:12.gif", false))
    }

    @Test
    fun escapedPercentIsLiteral() {
        val files = FileAllowlist(arrayOf("-i", "/data/100%%-%d.png", "/data/out.webp"), false)

        Assert.assertTrue(files.allows("/data/100%-7.png", false))
        Assert.assertFalse(files.allows("/data/1007-7.png", false))
    }

    @Test
    fun patternCharactersInPathsAreLiteral() {
        val files = FileAllowlist(arrayOf("-i", "/data/a.b+(c)/%d.png", "/data/out.webp"), false)

        Assert.assertTrue(files.allows("/data/a.b+(c)/1.png", false))
        Assert.assertFalse(files.allows("/data/aXb+(c)/1.png", false))
    }
}
