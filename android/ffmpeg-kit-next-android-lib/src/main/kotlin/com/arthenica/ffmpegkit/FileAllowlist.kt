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

import java.util.regex.Pattern

/**
 * The files and SAF urls a worker may open for one execution: the absolute paths and SAF urls
 * among its arguments. FFmpeg inputs (the argument after `-i`) and all FFprobe arguments are
 * read-only, other paths are FFmpeg outputs. A path with a frame number pattern (`%05d`) also
 * allows the files of its image sequence.
 */
internal class FileAllowlist(arguments: Array<String>, ffprobe: Boolean) {

    private val readable = HashSet<String>()
    private val writable = HashSet<String>()
    private val readableSequences = ArrayList<Pattern>()
    private val writableSequences = ArrayList<Pattern>()
    private val safIds = HashSet<Int>()

    init {
        for (i in arguments.indices) {
            val argument = arguments[i]
            val saf = SAF_URL.matcher(argument)
            if (saf.matches()) {
                saf.group(1)?.toIntOrNull()?.let { safIds.add(it) }
                continue
            }
            val path = argument.removePrefix("file:")
            if (!path.startsWith("/")) {
                continue
            }
            val input = ffprobe || (i > 0 && arguments[i - 1] == "-i")
            (if (input) readable else writable).add(path)
            sequence(path)?.let { (if (input) readableSequences else writableSequences).add(it) }
        }
    }

    fun allows(path: String, write: Boolean): Boolean {
        if (path in writable || matches(writableSequences, path)) {
            return true
        }
        return !write && (path in readable || matches(readableSequences, path))
    }

    fun allowsSaf(safId: Int): Boolean = safId in safIds

    private companion object {
        val FRAME_NUMBER: Pattern = Pattern.compile("%(%|\\d*d)")
        val SAF_URL: Pattern = Pattern.compile("ffkitsaf:(\\d+)(\\..*)?")

        fun matches(sequences: List<Pattern>, path: String): Boolean =
            sequences.any { it.matcher(path).matches() }

        /**
         * Returns the pattern that the file names of an image sequence match, like FFmpeg's
         * av_get_frame_filename() expands them, or null if [path] has no frame number.
         */
        fun sequence(path: String): Pattern? {
            val matcher = FRAME_NUMBER.matcher(path)
            val regex = StringBuilder()
            var literalStart = 0
            var frameNumber = false
            while (matcher.find()) {
                regex.append(Pattern.quote(path.substring(literalStart, matcher.start())))
                if (matcher.group(1) == "%") {
                    regex.append(Pattern.quote("%"))
                } else {
                    regex.append("\\d+")
                    frameNumber = true
                }
                literalStart = matcher.end()
            }
            regex.append(Pattern.quote(path.substring(literalStart)))
            return if (frameNumber) Pattern.compile(regex.toString()) else null
        }
    }
}
