package com.climberai.vision

import android.media.Image
import java.nio.ByteBuffer

/**
 * Converts each live frame into a tiny 12x8 grayscale feature vector.
 * The source Image is closed by the caller. No bitmap or screenshot is saved.
 */
object FrameEncoder {
    const val GRID_W = 12
    const val GRID_H = 8
    const val FEATURE_COUNT = GRID_W * GRID_H

    fun encode(image: Image): FloatArray {
        val plane = image.planes.first()
        val buffer: ByteBuffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val features = FloatArray(FEATURE_COUNT)
        var index = 0

        for (gy in 0 until GRID_H) {
            val y = (((gy + 0.5f) / GRID_H) * image.height).toInt().coerceIn(0, image.height - 1)
            for (gx in 0 until GRID_W) {
                val x = (((gx + 0.5f) / GRID_W) * image.width).toInt().coerceIn(0, image.width - 1)
                val offset = y * rowStride + x * pixelStride
                if (offset + 2 < buffer.limit()) {
                    val red = buffer.get(offset).toInt() and 0xFF
                    val green = buffer.get(offset + 1).toInt() and 0xFF
                    val blue = buffer.get(offset + 2).toInt() and 0xFF
                    val gray = (0.299f * red + 0.587f * green + 0.114f * blue) / 255f
                    features[index] = gray * 2f - 1f
                }
                index++
            }
        }
        return features
    }
}
