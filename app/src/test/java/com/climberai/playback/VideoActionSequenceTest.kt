package com.climberai.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoActionSequenceTest {
    @Test fun routeContainsAComplete59SecondCursorPath() {
        assertEquals(238, VideoActionSequence.points.size)
        assertEquals(0L, VideoActionSequence.points.first().timeMs)
        assertEquals(250L, VideoActionSequence.points[1].timeMs)
        assertEquals(59_250L, VideoActionSequence.durationMs)
    }

    @Test fun everyPointerCoordinateIsNormalizedToTheVideoFrame() {
        VideoActionSequence.points.forEach { point ->
            assertTrue(point.x in 0f..1f)
            assertTrue(point.y in 0f..1f)
        }
    }

    @Test fun pointerTimelineIsStrictlyIncreasing() {
        VideoActionSequence.points.zipWithNext().forEach { (a, b) ->
            assertTrue(b.timeMs > a.timeMs)
        }
    }
}
