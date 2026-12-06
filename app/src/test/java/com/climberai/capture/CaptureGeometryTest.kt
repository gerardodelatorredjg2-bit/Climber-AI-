package com.climberai.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureGeometryTest {
    @Test fun portraitDisplayKeepsAspectRatio() {
        val size = CaptureGeometry.scaledSize(1080, 1920)
        assertEquals(CaptureGeometry.Size(540, 960), size)
        assertEquals("vertical", CaptureGeometry.orientationLabel(size.width, size.height))
    }

    @Test fun landscapeDisplayKeepsAspectRatio() {
        val size = CaptureGeometry.scaledSize(1920, 1080)
        assertEquals(CaptureGeometry.Size(960, 540), size)
        assertEquals("horizontal", CaptureGeometry.orientationLabel(size.width, size.height))
    }

    @Test fun smallDisplayIsNotDistortedOrUpscaled() {
        assertEquals(CaptureGeometry.Size(360, 640), CaptureGeometry.scaledSize(360, 640))
    }

    @Test fun analysisCadenceIsEvery250Milliseconds() {
        assertEquals(250L, FrameCadence.ANALYSIS_INTERVAL_MS)
    }
}
