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

import org.junit.Test

class FFmpegKitWorkersTest {

    /**
     * FFmpegKitWorkers calls these through reflection, see beeper/ANDROID.md. Fails after an
     * upstream merge that renamed them or changed their parameters.
     */
    @Test
    fun nativeCallbacksExist() {
        val config = FFmpegKitConfig::class.java
        config.getDeclaredMethod("log", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType, ByteArray::class.java)
        config.getDeclaredMethod(
            "statistics", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType, Long::class.javaPrimitiveType, Double::class.javaPrimitiveType,
            Double::class.javaPrimitiveType, Double::class.javaPrimitiveType
        )
        config.getDeclaredMethod("safOpen", Int::class.javaPrimitiveType)
        config.getDeclaredMethod("safClose", Int::class.javaPrimitiveType)
    }
}
