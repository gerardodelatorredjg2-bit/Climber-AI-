package com.climberai.vision

import android.media.Image
import com.climberai.control.TerrainSupport
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Low-cost scene parser for the Android build.
 *
 * Colour masks are only the first pass. When they fail, a grayscale/geometry fallback
 * tracks compact shapes, estimates the hammer from radial edge continuity, and accepts
 * textured solid edges as terrain. The fallback is deliberately confidence-limited:
 * it is colour-independent, but it is still a heuristic rather than a neural detector.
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
        val description: String,
        val supports: List<TerrainSupport>,
        val relativeHeight: Float,
        val verticalDelta: Float,
        val potDetected: Boolean
    )

    private data class Component(
        val area: Int,
        val minX: Int,
        val maxX: Int,
        val minY: Int,
        val maxY: Int,
        val centerX: Float,
        val centerY: Float
    )

    private const val MAX_GRID_WIDTH = 128
    private var previousX: Float? = null
    private var previousY: Float? = null
    private var previousRelativeHeight: Float? = null
    private var previousHammerX: Float? = null
    private var previousHammerY: Float? = null
    private var lastRewardAt = 0L
    private var lastFallAt = 0L
    private var lastPlayerSeenAt = 0L
    private var missingFrames = 0

    @Synchronized
    fun reset() {
        previousX = null
        previousY = null
        previousRelativeHeight = null
        previousHammerX = null
        previousHammerY = null
        lastRewardAt = 0L
        lastFallAt = 0L
        lastPlayerSeenAt = 0L
        missingFrames = 0
    }

    @Synchronized
    fun analyze(image: Image, now: Long): Result {
        val gridW = MAX_GRID_WIDTH
        val gridH = (MAX_GRID_WIDTH.toFloat() * image.height / image.width)
            .roundToInt().coerceAtLeast(36)
        val plane = image.planes.first()
        val buffer = plane.buffer.duplicate()
        val red = FloatArray(gridW * gridH)
        val green = FloatArray(gridW * gridH)
        val blue = FloatArray(gridW * gridH)
        val gray = FloatArray(gridW * gridH)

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

        // The game's opening narration/title sits above the actual play area. Excluding
        // it prevents bright letters from being mistaken for a body or contact surface.
        val playTop = (gridH * 0.22f).roundToInt().coerceAtLeast(5)
        val skinMask = BooleanArray(gridW * gridH)
        val potMask = BooleanArray(gridW * gridH)
        val yellowMask = BooleanArray(gridW * gridH)
        for (y in playTop until gridH - 2) for (x in 2 until gridW - 2) {
            val i = y * gridW + x
            val r = red[i]
            val g = green[i]
            val b = blue[i]
            skinMask[i] = r > 0.30f && g > 0.16f && r > g * 1.04f &&
                g > b * 1.08f && r < 0.98f && g < 0.90f
            potMask[i] = r > 0.22f && r > g * 1.18f && g > b * 1.06f &&
                b < 0.52f && g < 0.78f
            yellowMask[i] = r > 0.58f && g > 0.42f && b < 0.40f &&
                r > g * 0.88f && g > b * 1.25f
        }

        val skinComponents = components(skinMask, gridW, gridH, playTop)
            .filter { it.area in 5..260 && it.centerY > gridH * 0.30f }
            .filter { (it.maxX - it.minX + 1) in 2..30 && (it.maxY - it.minY + 1) in 2..30 }
            // Components cut off by the screen edge are usually cliffs or foreground scenery.
            .filter { it.minX > 3 && it.maxX < gridW - 4 && it.minY > playTop + 1 && it.maxY < gridH - 3 }
        val potComponents = components(potMask, gridW, gridH, playTop)
            .filter { it.area in 6..240 && it.centerY > gridH * 0.34f }
            .filter {
                val w = it.maxX - it.minX + 1
                val h = it.maxY - it.minY + 1
                w in 3..22 && h in 3..24 && w.toFloat() / h.toFloat() in 0.38f..2.15f
            }
            // Do not mistake large orange rocks touching the right/left border for the cauldron.
            .filter { it.minX > 3 && it.maxX < gridW - 4 && it.minY > playTop + 1 && it.maxY < gridH - 3 }

        val priorX = previousX
        val priorY = previousY
        val skin = skinComponents.maxByOrNull { component ->
            val x = component.centerX / (gridW - 1)
            val y = component.centerY / (gridH - 1)
            val trackingPenalty = if (priorX != null && priorY != null) {
                hypot((x - priorX) * 1.45f, y - priorY) * 95f
            } else 0f
            component.area * (1.0f - abs(component.centerY / gridH - 0.58f)).coerceAtLeast(0.2f) -
                trackingPenalty
        }
        val colourPot = potComponents.maxByOrNull { component ->
            val x = component.centerX / (gridW - 1)
            val y = (component.minY + (component.maxY - component.minY) * 0.30f) / (gridH - 1)
            val trackingPenalty = if (priorX != null && priorY != null) {
                hypot((x - priorX) * 1.45f, y - priorY) * 115f
            } else 0f
            component.area - trackingPenalty
        }
        // A different skin or cauldron tint should not erase the player. Otsu luminance
        // segmentation supplies a shape-only candidate when the colour masks find none.
        val shapeBody = if (colourPot == null && skin == null) {
            findShapePlayer(gray, gridW, gridH, playTop, priorX, priorY)
        } else null

        // Prefer the cauldron's top/centre as the hammer pivot. If the pot is black or
        // hidden, fall back to the tracked torso and estimate the hand joint just below it.
        val pivotX: Float
        val pivotY: Float
        val playerConfidence: Float
        val playerDetected: Boolean
        if (colourPot != null) {
            pivotX = colourPot.centerX / (gridW - 1)
            pivotY = (colourPot.minY + (colourPot.maxY - colourPot.minY) * 0.30f) / (gridH - 1)
            playerConfidence = (0.38f + colourPot.area / 170f).coerceIn(0.35f, 0.88f)
            playerDetected = true
        } else if (skin != null) {
            pivotX = skin.centerX / (gridW - 1)
            pivotY = (skin.centerY + gridH * 0.045f) / (gridH - 1)
            playerConfidence = (skin.area / 28f).coerceIn(0.22f, 0.86f)
            playerDetected = true
        } else if (shapeBody != null) {
            pivotX = shapeBody.centerX / (gridW - 1)
            pivotY = shapeBody.centerY / (gridH - 1)
            playerConfidence = (0.34f + shapeBody.area / 260f).coerceIn(0.34f, 0.62f)
            playerDetected = true
        } else {
            pivotX = 0.5f
            pivotY = 0.65f
            playerConfidence = 0f
            playerDetected = false
        }

        val yellowComponents = components(yellowMask, gridW, gridH, playTop)
            .filter { it.area in 2..70 }
            .filter {
                val w = it.maxX - it.minX + 1
                val h = it.maxY - it.minY + 1
                w in 1..12 && h in 1..12 && w.toFloat() / h.toFloat() in 0.35f..2.8f
            }
        val yellowTip = if (playerDetected) {
            yellowComponents
                .mapNotNull { component ->
                    val x = component.centerX / (gridW - 1)
                    val y = component.centerY / (gridH - 1)
                    val distance = hypot((x - pivotX) * 1.45f, y - pivotY)
                    if (distance !in 0.055f..0.38f) null
                    else {
                        val sizePenalty = abs(component.area - 10) / 45f
                        val lastX = previousHammerX
                        val lastY = previousHammerY
                        val trackingPenalty = if (lastX != null && lastY != null) {
                            val drift = hypot((x - lastX) * 1.45f, y - lastY)
                            if (drift > 0.22f) 0.20f + drift else drift * 0.45f
                        } else 0f
                        component to (distance + sizePenalty + trackingPenalty)
                    }
                }
                .minByOrNull { it.second }?.first
        } else null

        var hammerDetected = yellowTip != null
        var hammerX = yellowTip?.centerX?.div(gridW - 1) ?: pivotX
        var hammerY = yellowTip?.centerY?.div(gridH - 1) ?: pivotY
        var hammerConfidence = if (yellowTip != null) {
            (0.48f + yellowTip.area / 55f).coerceIn(0.42f, 0.88f)
        } else 0f
        if (yellowTip != null) {
            previousHammerX = hammerX
            previousHammerY = hammerY
        }
        if (!hammerDetected && playerDetected) {
            val radial = findDarkHandle(gray, red, green, blue, gridW, gridH, pivotX, pivotY)
            if (radial != null) {
                hammerDetected = true
                hammerX = radial.first
                hammerY = radial.second
                hammerConfidence = 0.32f
                previousHammerX = hammerX
                previousHammerY = hammerY
            }
        }

        val blockedTerrainMask = BooleanArray(gridW * gridH) { i ->
            potMask[i] || skinMask[i] || yellowMask[i]
        }
        val supports = if (playerDetected) {
            detectSupports(
                red, green, blue, gray, gridW, gridH, playTop,
                pivotX, pivotY, blockedTerrainMask
            )
        } else emptyList()

        // Measure the gap to a real surface below the cauldron, not any nearby edge
        // above or inside the character. If none is visible, mark a conservative estimate.
        val groundY = supports
            .filter {
                it.x in (pivotX - 0.16f)..(pivotX + 0.16f) &&
                    it.y > pivotY + 0.015f && it.y < pivotY + 0.32f
            }
            .minByOrNull { (it.y - pivotY) + abs(it.x - pivotX) * 0.35f }
            ?.y ?: (pivotY + 0.18f).coerceAtMost(0.92f)
        val relativeHeight = groundY - pivotY

        val oldX = previousX
        val oldY = previousY
        val verticalDelta = if (playerDetected && oldY != null) pivotY - oldY else 0f
        if (playerDetected) {
            missingFrames = 0
            lastPlayerSeenAt = now
        } else {
            missingFrames++
        }

        val suddenDrop = playerDetected && oldY != null && verticalDelta > 0.075f && playerConfidence >= 0.30f
        val disappeared = !playerDetected && missingFrames >= 4 && oldY != null &&
            oldY > 0.42f && lastPlayerSeenAt > 0L && now - lastPlayerSeenAt > 2500L
        val fallDetected = (suddenDrop || disappeared) && now - lastFallAt > 2500L

        val heightDelta = if (previousRelativeHeight != null) relativeHeight - previousRelativeHeight!! else 0f
        val reward = MotionRewardPolicy.reward(
            fallDetected = fallDetected,
            playerDetected = playerDetected,
            hasPreviousPlayerPosition = oldY != null,
            playerConfidence = playerConfidence,
            verticalDelta = verticalDelta,
            millisSinceLastReward = now - lastRewardAt
        )
        if (reward != 0f) {
            if (fallDetected) lastFallAt = now
            lastRewardAt = now
        }

        val angle = if (hammerDetected) {
            Math.toDegrees(atan2((hammerY - pivotY).toDouble(), ((hammerX - pivotX) * 1.45f).toDouble())).toFloat()
        } else 0f
        val orientation = when {
            !hammerDetected -> "punta del martillo no confirmada"
            hammerX >= pivotX -> "martillo a la derecha"
            else -> "martillo a la izquierda"
        }

        val cliffRisk = playerDetected && supports.none { it.y > pivotY && abs(it.x - pivotX) < 0.16f }
        if (playerDetected) {
            previousX = pivotX
            previousY = pivotY
            previousRelativeHeight = relativeHeight
        } else if (fallDetected) {
            previousX = null
            previousY = null
            previousRelativeHeight = null
            missingFrames = 0
        }

        val cauldronOrBodyDetected = colourPot != null || shapeBody != null\n        val description = when {
            !playerDetected -> "No se detecta el caldero/personaje · IA en espera"
            supports.isEmpty() -> "Personaje detectado · buscando suelo, roca o rama alcanzable"
            fallDetected -> "Caída probable · preparando recuperación"
            hammerDetected -> "Caldero, martillo y ${supports.size} posibles apoyos detectados"
            else -> "Caldero detectado · punta del martillo sin confirmar · apoyos detectados"
        }

        return Result(
            playerDetected, pivotX, pivotY, playerConfidence,
            hammerDetected, angle, hammerX, hammerY, hammerConfidence,
            supports.isNotEmpty(), groundY, cliffRisk, fallDetected,
            orientation, reward, description, supports, relativeHeight, heightDelta, cauldronOrBodyDetected
        )
    }

    /**
     * Colour-agnostic player fallback. Otsu separates foreground/background luminance;
     * compact candidates near the previous player position (or usual centre area) win.
     */
    private fun findShapePlayer(
        gray: FloatArray,
        width: Int,
        height: Int,
        minY: Int,
        priorX: Float?,
        priorY: Float?
    ): Component? {
        val histogram = IntArray(32)
        var total = 0
        var sum = 0.0
        for (y in minY until height - 2) for (x in 2 until width - 2) {
            val bin = (gray[y * width + x] * 31f).toInt().coerceIn(0, 31)
            histogram[bin]++
            total++
            sum += bin
        }
        if (total == 0) return null
        var backgroundCount = 0
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var threshold = 15
        for (candidate in 1 until 31) {
            backgroundCount += histogram[candidate - 1]
            backgroundSum += (candidate - 1) * histogram[candidate - 1]
            val foregroundCount = total - backgroundCount
            if (backgroundCount == 0 || foregroundCount == 0) continue
            val meanBackground = backgroundSum / backgroundCount
            val meanForeground = (sum - backgroundSum) / foregroundCount
            val variance = backgroundCount.toDouble() * foregroundCount *
                (meanBackground - meanForeground) * (meanBackground - meanForeground)
            if (variance > bestVariance) {
                bestVariance = variance
                threshold = candidate
            }
        }

        var best: Component? = null
        var bestScore = Float.NEGATIVE_INFINITY
        for (lightSide in 0..1) {
            val mask = BooleanArray(width * height)
            for (y in minY until height - 2) for (x in 2 until width - 2) {
                val value = gray[y * width + x]
                mask[y * width + x] = if (lightSide == 0) {
                    value * 31f < threshold
                } else {
                    value * 31f >= threshold
                }
            }
            val candidates = components(mask, width, height, minY)
            for (candidate in candidates) {
                if (candidate.area !in 6..220) continue
                val boxWidth = candidate.maxX - candidate.minX + 1
                val boxHeight = candidate.maxY - candidate.minY + 1
                if (boxWidth !in 3..22 || boxHeight !in 3..24) continue
                val ratio = boxWidth.toFloat() / boxHeight
                if (ratio !in 0.38f..2.15f) continue
                val x = candidate.centerX / (width - 1)
                val y = candidate.centerY / (height - 1)
                if (y < height * 0.34f / (height - 1) || y > 0.91f) continue
                if (candidate.minX <= 3 || candidate.maxX >= width - 4) continue
                val expectedX = priorX ?: 0.5f
                val expectedY = priorY ?: 0.64f
                val distance = hypot((x - expectedX) * 1.45f, y - expectedY)
                val compactness = 1f - abs(ratio - 0.95f).coerceAtMost(1.4f) * 0.18f
                val score = candidate.area * compactness - distance * if (priorX == null) 32f else 72f
                if (score > bestScore) {
                    bestScore = score
                    best = candidate
                }
            }
        }
        return best?.takeIf { bestScore > 2.0f }
    }

    private fun components(mask: BooleanArray, width: Int, height: Int, minY: Int): List<Component> {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        val out = ArrayList<Component>()
        for (start in mask.indices) {
            val sy = start / width
            if (!mask[start] || visited[start] || sy < minY || sy >= height - 2) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var sumX = 0f
            var sumY = 0f
            var minX = width
            var maxX = -1
            var minCy = height
            var maxCy = -1
            while (head < tail) {
                val p = queue[head++]
                val x = p % width
                val y = p / width
                sumX += x
                sumY += y
                minX = minOf(minX, x)
                maxX = maxOf(maxX, x)
                minCy = minOf(minCy, y)
                maxCy = maxOf(maxCy, y)
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 1 until width - 1 || ny !in minY until height - 2) continue
                    val ni = ny * width + nx
                    if (mask[ni] && !visited[ni]) {
                        visited[ni] = true
                        queue[tail++] = ni
                    }
                }
            }
            if (tail > 0) out.add(
                Component(tail, minX, maxX, minCy, maxCy, sumX / tail, sumY / tail)
            )
        }
        return out
    }

    private fun detectSupports(
        red: FloatArray,
        green: FloatArray,
        blue: FloatArray,
        gray: FloatArray,
        width: Int,
        height: Int,
        playTop: Int,
        pivotX: Float,
        pivotY: Float,
        blockedMask: BooleanArray
    ): List<TerrainSupport> {
        val solid = BooleanArray(width * height)
        val woodMask = BooleanArray(width * height)
        val barkMask = BooleanArray(width * height)
        val treeMask = BooleanArray(width * height)
        val branchMask = BooleanArray(width * height)
        for (i in solid.indices) {
            val r = red[i]
            val g = green[i]
            val b = blue[i]
            val l = gray[i]
            val warmRock = r > 0.25f && r > g * 1.035f && g > b * 1.035f && l > 0.24f
            val grayRock = l > 0.28f && abs(r - g) < 0.13f && abs(g - b) < 0.16f
            // Tight brown mask for loose wood; broad bark is accepted only as a coherent structure.
            val wood = r > g * 1.025f && g > b * 1.02f && r < 0.82f && l in 0.10f..0.72f
            barkMask[i] = !blockedMask[i] && r > b * 1.12f && g > b * 1.08f &&
                l in 0.12f..0.66f && r > g * 0.70f && r < g * 1.40f
            woodMask[i] = wood && !blockedMask[i]
            val x = i % width
            val y = i / width
            val texturedEdge = if (x in 1 until width - 1 && y in 1 until height - 1) {
                abs(gray[i - 1] - gray[i + 1]) + abs(gray[i - width] - gray[i + width]) > 0.12f
            } else false
            val neutralTexturedRock = l in 0.18f..0.84f && texturedEdge
            solid[i] = !blockedMask[i] && (warmRock || grayRock || wood || neutralTexturedRock)
        }

        // A tree trunk is a narrow, continuous bark-coloured vertical run.
        for (x in 3 until width - 3) {
            var runStart = -1
            for (y in maxOf(playTop, 8) until height - 2) {
                if (barkMask[y * width + x]) {
                    if (runStart < 0) runStart = y
                } else if (runStart >= 0) {
                    val runLength = y - runStart
                    if (runLength >= 8) {
                        for (yy in runStart until y) {
                            var widthCount = 0
                            for (xx in (x - 2)..(x + 2)) {
                                if (barkMask[yy * width + xx]) widthCount++
                            }
                            if (widthCount in 1..5) treeMask[yy * width + x] = true
                        }
                    }
                    runStart = -1
                }
            }
            if (runStart >= 0 && height - 2 - runStart >= 8) {
                for (yy in runStart until height - 2) {
                    var widthCount = 0
                    for (xx in (x - 2)..(x + 2)) {
                        if (barkMask[yy * width + xx]) widthCount++
                    }
                    if (widthCount in 1..5) treeMask[yy * width + x] = true
                }
            }
        }

        // Branches are short horizontal bark runs, not wide flat rock ledges.
        for (y in maxOf(playTop, 8) until height - 2) {
            var runStart = -1
            for (x in 3 until width - 3) {
                if (barkMask[y * width + x]) {
                    if (runStart < 0) runStart = x
                } else if (runStart >= 0) {
                    val runLength = x - runStart
                    if (runLength in 6..26) {
                        for (xx in runStart until x) branchMask[y * width + xx] = true
                    }
                    runStart = -1
                }
            }
            if (runStart >= 0) {
                val runLength = width - 3 - runStart
                if (runLength in 6..26) {
                    for (xx in runStart until width - 3) branchMask[y * width + xx] = true
                }
            }
        }

        for (i in solid.indices) {
            if (blockedMask[i]) continue
            if (treeMask[i] || branchMask[i]) {
                solid[i] = true
                woodMask[i] = true
            }
        }

        val bestByCell = HashMap<Int, TerrainSupport>()
        for (y in maxOf(playTop, 8) until height - 2 step 2) {
            for (x in 3 until width - 3 step 2) {
                val i = y * width + x
                if (!solid[i]) continue
                val dx = (x.toFloat() / (width - 1) - pivotX) * 1.45f
                val dy = y.toFloat() / (height - 1) - pivotY
                val distance = hypot(dx, dy)
                if (distance < 0.055f || distance > 0.38f) continue

                val above = solid[(y - 1) * width + x]
                val below = solid[(y + 1) * width + x]
                val left = solid[y * width + x - 1]
                val right = solid[y * width + x + 1]
                val edge = (!above || !below || !left || !right)
                if (!edge) continue

                var neighbours = 0
                for (ny in -1..1) for (nx in -1..1) {
                    if (solid[(y + ny) * width + x + nx]) neighbours++
                }
                if (neighbours < 3) continue
                val verticalGradient = abs(gray[(y + 1) * width + x] - gray[(y - 1) * width + x])
                val horizontalGradient = abs(gray[y * width + x + 1] - gray[y * width + x - 1])
                val edgeStrength = verticalGradient + horizontalGradient
                if (edgeStrength < 0.055f) continue
                val confidence = (0.36f + neighbours * 0.035f + edgeStrength * 0.45f)
                    .coerceIn(0.25f, 0.92f)
                val pointX = x.toFloat() / (width - 1)
                val pointY = y.toFloat() / (height - 1)
                var verticalWood = 0
                var horizontalWood = 0
                for (step in -7..7) {
                    val vy = (y + step).coerceIn(1, height - 2)
                    val hx = (x + step).coerceIn(1, width - 2)
                    if (woodMask[vy * width + x]) verticalWood++
                    if (woodMask[y * width + hx]) horizontalWood++
                }
                val kind = when {
                    verticalWood >= 7 -> "tree"
                    horizontalWood >= 7 -> "branch"
                    woodMask[i] -> "wood"
                    else -> "rock"
                }
                val structuralConfidence = if (kind == "tree" || kind == "branch") {
                    (confidence + 0.08f).coerceAtMost(0.96f)
                } else confidence
                val point = TerrainSupport(pointX, pointY, kind, structuralConfidence)
                val cell = (x / 3) * 1000 + (y / 3)
                val old = bestByCell[cell]
                if (old == null || point.confidence > old.confidence) bestByCell[cell] = point
            }
        }

        return bestByCell.values
            .sortedBy { hypot((it.x - pivotX) * 1.45f, it.y - pivotY) }
            .take(180)
    }

    private fun findDarkHandle(
        gray: FloatArray,
        red: FloatArray,
        green: FloatArray,
        blue: FloatArray,
        width: Int,
        height: Int,
        pivotX: Float,
        pivotY: Float
    ): Pair<Float, Float>? {
        var bestScore = 0f
        var bestPoint: Pair<Float, Float>? = null
        for (angleIndex in 0 until 72) {
            val angle = angleIndex * (Math.PI.toFloat() / 36f)
            val dx = kotlin.math.cos(angle)
            val dy = kotlin.math.sin(angle)
            var score = 0f
            var farthest = 0
            for (step in 5..26) {
                val x = (pivotX * (width - 1) + dx * step).roundToInt()
                val y = (pivotY * (height - 1) + dy * step).roundToInt()
                if (x !in 2 until width - 2 || y !in 2 until height - 2) continue
                val i = y * width + x
                // The rod can be any tint. Follow a continuous, high-contrast radial edge
                // rather than requiring the old dark-handle colour.
                val contrast = abs(gray[(y - 1) * width + x] - gray[(y + 1) * width + x]) +
                    abs(gray[y * width + x - 1] - gray[y * width + x + 1])
                if (gray[i] in 0.06f..0.96f && contrast > 0.085f) {
                    score += 1f + contrast
                    farthest = step
                }
            }
            if (score > bestScore && farthest >= 10) {
                bestScore = score
                val tipStep = (farthest + 2).coerceAtMost(29)
                bestPoint = (
                    (pivotX + dx * tipStep / (width - 1)).coerceIn(0f, 1f) to
                    (pivotY + dy * tipStep / (height - 1)).coerceIn(0f, 1f)
                )
            }
        }
        return if (bestScore >= 4.5f) bestPoint else null
    }
}
