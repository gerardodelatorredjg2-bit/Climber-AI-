package com.climberai.learning

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoTrainingEngineTest {
    @Test
    fun detectsDownwardSceneTranslationAsUpwardClimb() {
        val width = 12
        val height = 10
        val previous = ByteArray(width * height) { index ->
            ((index * 37 + index / width * 19) % 251).toByte()
        }
        val current = ByteArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            val sourceY = y - 1
            current[y * width + x] = if (sourceY in 0 until height) {
                previous[sourceY * width + x]
            } else 0
        }

        val shift = VideoTrainingEngine.estimateTranslation(previous, current, width, height)
        assertEquals(0, shift.first)
        assertEquals(1, shift.second)
        assertEquals(1, VideoTrainingEngine.classifyMotion(shift.first, shift.second))
    }

    @Test
    fun separatesFallLateralAndStableMotion() {
        assertEquals(-1, VideoTrainingEngine.classifyMotion(0, -2))
        assertEquals(2, VideoTrainingEngine.classifyMotion(-2, 0))
        assertEquals(0, VideoTrainingEngine.classifyMotion(0, 0))
    }
}
