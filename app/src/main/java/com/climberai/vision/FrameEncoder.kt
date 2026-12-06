package com.climberai.vision

import android.media.Image
import java.nio.ByteBuffer

/**
 * Lightweight spatial + temporal encoder.
 * Channels: coarse luminance; high-res luminance, frame delta, X/Y edges,
 * and two chroma channels. This provides visual cues, not semantic object labels.
 */
object FrameEncoder {
    private const val COARSE_W = 12
    private const val COARSE_H = 8
    private const val GRID_W = 16
    private const val GRID_H = 12
    private const val COARSE_COUNT = COARSE_W * COARSE_H
    private const val GRID_COUNT = GRID_W * GRID_H
    const val FEATURE_COUNT = COARSE_COUNT + GRID_COUNT * 6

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

        val red = FloatArray(GRID_COUNT)
        val green = FloatArray(GRID_COUNT)
        val blue = FloatArray(GRID_COUNT)
        val gray = FloatArray(GRID_COUNT)

        for (y in 0 until GRID_H) {
            for (x in 0 until GRID_W) {
                val sx = (((x + 0.5f) * image.width) / GRID_W).toInt().coerceIn(0, image.width - 1)
                val sy = (((y + 0.5f) * image.height) / GRID_H).toInt().coerceIn(0, image.height - 1)
                val offset = sy * rowStride + sx * pixelStride
                val index = y * GRID_W + x
                if (offset + 2 >= buffer.limit()) {
                    red[index] = 0.5f
                    green[index] = 0.5f
                    blue[index] = 0.5f
                    gray[index] = 0.5f
                } else {
                    red[index] = (buffer.get(offset).toInt() and 0xFF) / 255f
                    green[index] = (buffer.get(offset + 1).toInt() and 0xFF) / 255f
                    blue[index] = (buffer.get(offset + 2).toInt() and 0xFF) / 255f
                    gray[index] = 0.299f * red[index] + 0.587f * green[index] + 0.114f * blue[index]
                }
            }
        }

        val output = FloatArray(FEATURE_COUNT)
        var out = 0
        for (y in 0 until COARSE_H) {
            for (x in 0 until COARSE_W) {
                val hx = ((x + 0.5f) * GRID_W / COARSE_W).toInt().coerceIn(0, GRID_W - 1)
                val hy = ((y + 0.5f) * GRID_H / COARSE_H).toInt().coerceIn(0, GRID_H - 1)
                output[out++] = gray[hy * GRID_W + hx] * 2f - 1f
            }
        }

        for (v in gray) output[out++] = v * 2f - 1f

        val old = previous
        for (i in gray.indices) {
            val delta = if (old == null) 0f else (gray[i] - old[i]) * 2f
            output[out++] = delta.coerceIn(-1f, 1f)
        }

        for (y in 0 until GRID_H) {
            for (x in 0 until GRID_W) {
                val left = gray[y * GRID_W + (x - 1).coerceAtLeast(0)]
                val right = gray[y * GRID_W + (x + 1).coerceAtMost(GRID_W - 1)]
                output[out++] = ((right - left) * 2f).coerceIn(-1f, 1f)
            }
        }
        for (y in 0 until GRID_H) {
            for (x in 0 until GRID_W) {
                val top = gray[(y - 1).coerceAtLeast(0) * GRID_W + x]
                val bottom = gray[(y + 1).coerceAtMost(GRID_H - 1) * GRID_W + x]
                output[out++] = ((bottom - top) * 2f).coerceIn(-1f, 1f)
            }
        }

        for (i in 0 until GRID_COUNT) output[out++] = (red[i] - green[i]).coerceIn(-1f, 1f)
        for (i in 0 until GRID_COUNT) output[out++] = (blue[i] - green[i]).coerceIn(-1f, 1f)

        previous = gray
        return output
    }
}
