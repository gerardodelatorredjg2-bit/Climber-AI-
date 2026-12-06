package com.climberai.capture

import kotlin.math.roundToInt

/** Keeps the ImageReader buffer in the same aspect ratio as the physical display. */
object CaptureGeometry {
    data class Size(val width: Int, val height: Int)

    fun scaledSize(displayWidth: Int, displayHeight: Int, maxSide: Int = 960): Size {
        require(displayWidth > 0 && displayHeight > 0 && maxSide > 0) {
            "Display dimensions and maximum side must be positive."
        }
        val scale = (maxSide.toFloat() / maxOf(displayWidth, displayHeight)).coerceAtMost(1f)
        return Size(
            (displayWidth * scale).roundToInt().coerceAtLeast(1),
            (displayHeight * scale).roundToInt().coerceAtLeast(1)
        )
    }

    fun orientationLabel(width: Int, height: Int): String =
        if (width >= height) "horizontal" else "vertical"
}
