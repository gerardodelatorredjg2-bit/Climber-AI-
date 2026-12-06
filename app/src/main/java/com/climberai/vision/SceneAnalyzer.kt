package com.climberai.vision

import android.media.Image
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Low-cost Getting Over It scene heuristics. This is not a pretrained object detector:
 * it estimates skin-coloured player regions, radial tool edges and horizontal supports.
 * Every estimate carries confidence and automatic rewards are gated by tracking confidence.
 */
object SceneAnalyzer {
    data class Result(
        val playerDetected: Boolean,
        val playerX: Float,
        val playerY: Float,
        val playerConfidence: Float,
        val hammerDetected: Boolean,
        val hammerAngle: Float,
        val hammerX: Float,
        val hammerY: Float,
        val hammerConfidence: Float,
        val platformDetected: Boolean,
        val platformY: Float,
        val cliffRisk: Boolean,
        val fallDetected: Boolean,
        val orientation: String,
        val reward: Float,
        val description: String
    )

    private const val MAX_GRID_DIMENSION = 96
    private var previousX: Float? = null
    private var previousY: Float? = null
    private var lastRewardAt = 0L
    private var lastFallAt = 0L
    private var lastPlayerSeenAt = 0L
    private var missingFrames = 0
    private var stableSince = 0L

    @Synchronized
    fun reset() {
        previousX = null
        previousY = null
        lastRewardAt = 0L
        lastFallAt = 0L
        lastPlayerSeenAt = 0L
        missingFrames = 0
        stableSince = 0L
    }

    @Synchronized
    fun analyze(image: Image, now: Long): Result {
        // Preserve the input aspect ratio. A fixed 96x54 grid distorted portrait gameplay
        // and displaced the estimated hammer tip by hundreds of screen pixels.
        val landscape = image.width >= image.height
        val gridW = if (landscape) MAX_GRID_DIMENSION else
            (MAX_GRID_DIMENSION.toFloat() * image.width / image.height).roundToInt().coerceAtLeast(32)
        val gridH = if (landscape)
            (MAX_GRID_DIMENSION.toFloat() * image.height / image.width).roundToInt().coerceAtLeast(32)
        else MAX_GRID_DIMENSION
        val plane = image.planes.first()
        val buffer = plane.buffer.duplicate()
        val gray = FloatArray(gridW * gridH)
        val red = FloatArray(gridW * gridH)
        val green = FloatArray(gridW * gridH)
        val blue = FloatArray(gridW * gridH)

        for (y in 0 until gridH) {
            val sy = (((y + 0.5f) * image.height) / gridH).toInt().coerceIn(0, image.height - 1)
            for (x in 0 until gridW) {
                val sx = (((x + 0.5f) * image.width) / gridW).toInt().coerceIn(0, image.width - 1)
                val offset = sy * plane.rowStride + sx * plane.pixelStride
                val i = y * gridW + x
                if (offset + 2 >= buffer.limit()) continue
                red[i] = (buffer.get(offset).toInt() and 255) / 255f
                green[i] = (buffer.get(offset + 1).toInt() and 255) / 255f
                blue[i] = (buffer.get(offset + 2).toInt() and 255) / 255f
                gray[i] = 0.299f * red[i] + 0.587f * green[i] + 0.114f * blue[i]
            }
        }

        val warm = BooleanArray(gridW * gridH)
        for (y in 7 until gridH - 3) for (x in 3 until gridW - 3) {
            val i = y * gridW + x
            warm[i] = red[i] > 0.30f && green[i] > 0.14f &&
                red[i] > green[i] * 1.08f && green[i] > blue[i] * 1.10f &&
                red[i] < 0.97f && green[i] < 0.88f
        }

        var bestArea = 0
        var bestX = 0f
        var bestY = 0f
        val visited = BooleanArray(gridW * gridH)
        val queue = IntArray(gridW * gridH)
        for (start in warm.indices) {
            if (!warm[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var sumX = 0f
            var sumY = 0f
            while (head < tail) {
                val p = queue[head++]
                val x = p % gridW
                val y = p / gridW
                sumX += x
                sumY += y
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 3 until gridW - 3 || ny !in 7 until gridH - 3) continue
                    val ni = ny * gridW + nx
                    if (warm[ni] && !visited[ni]) {
                        visited[ni] = true
                        queue[tail++] = ni
                    }
                }
            }
            if (tail > bestArea) {
                bestArea = tail
                bestX = sumX / tail / (gridW - 1)
                bestY = sumY / tail / (gridH - 1)
            }
        }

        val playerDetected = bestArea >= 4
        val playerConfidence = if (playerDetected) (bestArea / 22f).coerceIn(0.20f, 0.92f) else 0f
        val px = bestX
        val py = bestY

        var hammerDetected = false
        var hammerAngle = 0f
        var hammerConfidence = 0f
        var hammerX = px
        var hammerY = py
        if (playerDetected) {
            var bestScore = 0f
            var bestAngle = 0f
            for (a in 0 until 72) {
                val angle = a * (Math.PI.toFloat() / 36f)
                val dx = cos(angle)
                val dy = sin(angle)
                val nx = -dy
                val ny = dx
                var score = 0f
                var samples = 0
                for (step in 3..22) {
                    val x = (px * (gridW - 1) + dx * step).roundToInt()
                    val y = (py * (gridH - 1) + dy * step).roundToInt()
                    if (x !in 2 until gridW - 2 || y !in 2 until gridH - 2) continue
                    val x1 = (x + nx).roundToInt().coerceIn(0, gridW - 1)
                    val y1 = (y + ny).roundToInt().coerceIn(0, gridH - 1)
                    val x2 = (x - nx).roundToInt().coerceIn(0, gridW - 1)
                    val y2 = (y - ny).roundToInt().coerceIn(0, gridH - 1)
                    score += abs(gray[y1 * gridW + x1] - gray[y2 * gridW + x2])
                    samples++
                }
                val normalized = if (samples > 0) score / samples else 0f
                if (normalized > bestScore) {
                    bestScore = normalized
                    bestAngle = angle
                }
            }
            hammerConfidence = (bestScore * 3.5f).coerceIn(0f, 0.95f)
            hammerDetected = hammerConfidence >= 0.14f
            hammerAngle = bestAngle * 180f / Math.PI.toFloat()
            if (hammerDetected) {
                hammerX = (px + cos(bestAngle) * 17f / (gridW - 1)).coerceIn(0f, 1f)
                hammerY = (py + sin(bestAngle) * 17f / (gridH - 1)).coerceIn(0f, 1f)
            }
        }

        var platformDetected = false
        var platformY = 0f
        if (playerDetected) {
            val playerPixelX = (px * (gridW - 1)).roundToInt()
            val fromY = (py * (gridH - 1) + 2).roundToInt().coerceAtLeast(2)
            val toY = (py * (gridH - 1) + 22).roundToInt().coerceAtMost(gridH - 2)
            var bestRun = 0
            var bestRow = -1
            for (y in fromY..toY) {
                var run = 0
                var longest = 0
                var overlapsPlayer = false
                var runStart = 0
                for (x in 2 until gridW - 2) {
                    val edge = abs(gray[(y + 1) * gridW + x] - gray[(y - 1) * gridW + x])
                    if (edge > 0.13f) {
                        if (run == 0) runStart = x
                        run++
                        if (playerPixelX in (runStart - 8)..(x + 8)) overlapsPlayer = true
                        if (run > longest) longest = run
                    } else {
                        if (longest < run) longest = run
                        run = 0
                    }
                }
                if (longest >= 12 && overlapsPlayer && longest > bestRun) {
                    bestRun = longest
                    bestRow = y
                }
            }
            if (bestRow >= 0) {
                platformDetected = true
                platformY = bestRow.toFloat() / (gridH - 1)
            }
        }

        val oldX = previousX
        val oldY = previousY
        val dx = if (playerDetected && oldX != null) px - oldX else 0f
        val dy = if (playerDetected && oldY != null) py - oldY else 0f
        if (playerDetected) {
            missingFrames = 0
            lastPlayerSeenAt = now
        } else {
            missingFrames++
        }
        val suddenDrop = playerDetected && oldY != null && dy > 0.075f &&
            playerConfidence >= 0.28f
        val disappeared = !playerDetected && missingFrames >= 4 && oldY != null &&
            oldY > 0.42f && lastPlayerSeenAt > 0L && now - lastPlayerSeenAt > 2500L
        val fallDetected = (suddenDrop || disappeared) && now - lastFallAt > 2500L

        var reward = 0f
        if (fallDetected) {
            reward = -0.9f
            lastFallAt = now
            lastRewardAt = now
            stableSince = 0L
        } else if (playerDetected && oldY != null && dy < -0.025f &&
            now - lastRewardAt > 1800L) {
            reward = 0.30f
            lastRewardAt = now
            stableSince = 0L
        } else if (playerDetected && platformDetected) {
            if (stableSince == 0L) stableSince = now
            if (now - stableSince > 3500L && now - lastRewardAt > 3500L) {
                reward = 0.06f
                lastRewardAt = now
            }
        } else {
            stableSince = 0L
        }

        val orientation = if (hammerDetected && abs(dx) > 0.018f) {
            val hammerDx = cos(hammerAngle * Math.PI.toFloat() / 180f)
            if (hammerDx * dx >= 0f) "martillo delante (estimado)" else "martillo detrás (estimado)"
        } else if (hammerDetected) {
            "orientación lateral sin confirmar"
        } else {
            "sin orientación fiable"
        }

        val cliffRisk = playerDetected && !platformDetected && py > 0.48f
        if (playerDetected) {
            previousX = px
            previousY = py
        } else if (fallDetected) {
            previousX = null
            previousY = null
            missingFrames = 0
        }

        val description = when {
            fallDetected -> "Caída probable · penalización automática"
            playerDetected && hammerDetected && platformDetected -> "Personaje, martillo y apoyo estimados"
            playerDetected && hammerDetected -> "Personaje y martillo estimados"
            playerDetected -> "Personaje estimado; buscando martillo y apoyo"
            else -> "Buscando personaje (sin detección fiable)"
        }

        return Result(
            playerDetected, px, py, playerConfidence,
            hammerDetected, hammerAngle, hammerX, hammerY, hammerConfidence,
            platformDetected, platformY, cliffRisk, fallDetected,
            orientation, reward, description
        )
    }
}
