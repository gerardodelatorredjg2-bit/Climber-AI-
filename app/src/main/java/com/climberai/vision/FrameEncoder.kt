package com.climberai.vision

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Lightweight spatial + temporal encoder.
 * Layout: 12x8 coarse luminance, then 16x12 luminance, frame delta,
 * horizontal gradient and vertical gradient. No screenshot is persisted.
 */
object FrameEncoder {
    private const val COARSE_W = 12
    private const val COARSE_H = 8
    private const val GRID_W = 16
    private const val GRID_H = 12
    private const val COARSE_COUNT = COARSE_W * COARSE_H
    private const val GRID_COUNT = GRID_W * GRID_H
    const val FEATURE_COUNT = COARSE_COUNT + GRID_COUNT * 4

    @Volatile private var previous: FloatArray? = null

    @Synchronized
    fun reset() {
        previous = null
    }

    @Synchronized
    fun encode(image: Image): FloatArray {
        val plane = image.planes.first()
        val buffer: ByteBuffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        fun luminance(x: Int, y: Int): Float {
            val sx = (x * image.width / GRID_W).coerceIn(0, image.width - 1)
            val sy = (y * image.height / GRID_H).coerceIn(0, image.height - 1)
            val offset = sy * rowStride + sx * pixelStride
            if (offset + 2 >= buffer.limit()) return 0.5f
            val r = buffer.get(offset).toInt() and 0xFF
            val g = buffer.get(offset + 1).toInt() and 0xFF
            val b = buffer.get(offset + 2).toInt() and 0xFF
            return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }

        val high = FloatArray(GRID_COUNT)
        for (y in 0 until GRID_H) {
            for (x in 0 until GRID_W) high[y * GRID_W + x] = luminance(x, y)
        }

        val output = FloatArray(FEATURE_COUNT)
        var out = 0

        // Keep the original 12x8 input first so older model weights can be migrated.
        for (y in 0 until COARSE_H) {
            for (x in 0 until COARSE_W) {
                val hx = ((x + 0.5f) * GRID_W / COARSE_W).toInt().coerceIn(0, GRID_W - 1)
                val hy = ((y + 0.5f) * GRID_H / COARSE_H).toInt().coerceIn(0, GRID_H - 1)
                output[out++] = high[hy * GRID_W + hx] * 2f - 1f
            }
        }

        val old = previous
        // Higher-resolution spatial brightness.
        for (v in high) output[out++] = v * 2f - 1f

        // Temporal change: helps distinguish a moving camera/character from a static scene.
        for (i in high.indices) {
            val delta = if (old == null) 0f else (high[i] - old[i]) * 2f
            output[out++] = delta.coerceIn(-1f, 1f)
        }

        // Image gradients preserve edge direction and rough platform boundaries.
        for (y in 0 until GRID_H) {
            for (x in 0 until GRID_W) {
                val left = high[y * GRID_W + (x - 1).coerceAtLeast(0)]
                val right = high[y * GRID_W + (x + 1).coerceAtMost(GRID_W - 1)]
                output[out++] = ((right - left) * 2f).coerceIn(-1f, 1f)
            }
        }
        for (y in 0 until GRID_H) {
            for (x in 0 until GRID_W) {
                val top = high[(y - 1).coerceAtLeast(0) * GRID_W + x]
                val bottom = high[(y + 1).coerceAtMost(GRID_H - 1) * GRID_W + x]
                output[out++] = ((bottom - top) * 2f).coerceIn(-1f, 1f)
            }
        }

        previous = high
        return output
    }
}
