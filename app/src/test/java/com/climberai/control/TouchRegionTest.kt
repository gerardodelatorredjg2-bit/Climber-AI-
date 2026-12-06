package com.climberai.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchRegionTest {
    @Test fun clampsAnyLeftHalfCoordinateToRightBoundary() {
        assertEquals(TouchRegion.MIN_X, TouchRegion.clampNormalizedX(0f), 0f)
        assertEquals(TouchRegion.MIN_X, TouchRegion.clampNormalizedX(0.499f), 0f)
    }

    @Test fun keepsCoordinatesInsideUsableRightHalf() {
        assertEquals(0.50f, TouchRegion.clampNormalizedX(0.50f), 0f)
        assertEquals(0.72f, TouchRegion.clampNormalizedX(0.72f), 0f)
        assertEquals(TouchRegion.MAX_X, TouchRegion.clampNormalizedX(1f), 0f)
    }

    @Test fun invalidCoordinatesFallBackToSafeCenter() {
        val result = TouchRegion.clampNormalizedX(Float.NaN)
        assertTrue(result >= TouchRegion.MIN_X)
        assertTrue(result <= TouchRegion.MAX_X)
    }

    @Test fun screenPixelMappingCannotProduceLeftHalfTouch() {
        assertEquals(500f, TouchRegion.toScreenPixelX(0.1f, 1000), 0f)
        assertEquals(950f, TouchRegion.toScreenPixelX(1f, 1000), 0f)
    }
}
