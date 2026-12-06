package com.climberai.control

import kotlin.math.hypot

data class TerrainSupport(
    val x: Float,
    val y: Float,
    val kind: String,
    val confidence: Float
)

data class ClimbObservation(
    val playerDetected: Boolean,
    val playerX: Float,
    val playerY: Float,
    val playerConfidence: Float,
    val hammerDetected: Boolean,
    val hammerX: Float,
    val hammerY: Float,
    val supports: List<TerrainSupport>,
    val relativeHeight: Float,
    val verticalDelta: Float,
    val fallDetected: Boolean
)

data class PlannedTouch(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val durationMs: Long,
    val keepTouch: Boolean,
    val phase: String,
    val reason: String
)

data class ClimbingStats(
    val attempts: Int,
    val successfulMoves: Int,
    val failedAttempts: Int,
    val totalScore: Float,
    val lastScoreChange: Float,
    val lastScoreLabel: String,
    val bestRelativeHeight: Float,
    val level: Int,
    val pointsToNextLevel: Float
)

/**
 * Deterministic visual-servo controller.
 * It chooses a reachable contact, holds the hammer through a short press/pull cycle,
 * releases, then scores only the measured result. Repeated failed anchors are cooled down.
 */
class ClimbingPlanner {
    private enum class Phase { SEEK_SUPPORT, PRESS, PULL, RELEASE, OBSERVE }

    private var phase = Phase.SEEK_SUPPORT
    private var anchor: TerrainSupport? = null
    private var attemptStartedAt = 0L
    private var heightAtAttempt = 0f
    private var playerYAtAttempt = 0f
    private var playerXAtAttempt = 0f
    private var verificationAt = 0L
    private var firstVerifyHeight = 0f
    private var firstVerifyPlayerY = 0f
    private var firstVerifyPlayerX = 0f
    private var torqueDirection = 1f
    private var lastCursorX = 0f
    private var lastCursorY = 0f
    private var lastAnchorX = -1f
    private var lastAnchorY = -1f
    private var lastAnchorAt = 0L
    private var preferredSide = 1f
    private var failedAttempts = 0
    private var successfulMoves = 0
    private var attempts = 0
    private var totalScore = 0f
    private var lastScoreChange = 0f
    private var lastScoreLabel = "Sin maniobras puntuadas todavía."
    private var bestRelativeHeight = Float.NEGATIVE_INFINITY
    private var fallCooldownUntil = 0L
    private val attemptedAnchors = HashMap<Long, Long>()
    private val supportKindBias = HashMap<String, Float>()
    private var lastStatus = "Buscando personaje y terreno."

    @Synchronized
    fun reset() {
        phase = Phase.SEEK_SUPPORT
        anchor = null
        attemptStartedAt = 0L
        heightAtAttempt = 0f
        playerYAtAttempt = 0f
        playerXAtAttempt = 0f
        verificationAt = 0L
        firstVerifyHeight = 0f
        firstVerifyPlayerY = 0f
        firstVerifyPlayerX = 0f
        torqueDirection = 1f
        lastCursorX = 0f
        lastCursorY = 0f
        lastAnchorX = -1f
        lastAnchorY = -1f
        lastAnchorAt = 0L
        preferredSide = 1f
        failedAttempts = 0
        successfulMoves = 0
        attempts = 0
        lastScoreChange = 0f
        lastScoreLabel = "Esperando la primera maniobra."
        bestRelativeHeight = Float.NEGATIVE_INFINITY
        fallCooldownUntil = 0L
        attemptedAnchors.clear()
        lastStatus = "Buscando personaje y terreno."
        // totalScore intentionally survives resets within the same app process.
    }

    @Synchronized
    fun restoreTotalScore(score: Float) {
        if (score.isFinite()) totalScore = score.coerceIn(-10_000f, 100_000f)
    }

    @Synchronized
    fun restoreBestRelativeHeight(height: Float) {
        if (height.isFinite() && height > 0f) bestRelativeHeight = height.coerceIn(0f, 1f)
    }

    @Synchronized
    fun restoreLastOutcome(points: Float, label: String?) {
        if (points.isFinite()) lastScoreChange = points.coerceIn(-3f, 4f)
        if (!label.isNullOrBlank()) lastScoreLabel = label.take(160)
    }

    @Synchronized
    fun restoreSupportBias(encoded: String?) {
        supportKindBias.clear()
        encoded.orEmpty().split(';').forEach { item ->
            val parts = item.split('=', limit = 2)
            if (parts.size == 2 && parts[0] in setOf("tree", "branch", "wood", "rock")) {
                val value = parts[1].toFloatOrNull()
                if (value != null && value.isFinite()) {
                    supportKindBias[parts[0]] = value.coerceIn(-0.5f, 0.5f)
                }
            }
        }
    }

    @Synchronized
    fun exportSupportBias(): String = supportKindBias.entries
        .sortedBy { it.key }
        .joinToString(";") { "${it.key}=${it.value}" }

    @Synchronized
    fun next(observation: ClimbObservation, now: Long): PlannedTouch? {
        if (observation.fallDetected) {
            if (phase != Phase.SEEK_SUPPORT) {
                applyOutcome(
                    ClimbRewardPolicy.evaluate(
                        fallDetected = true,
                        playerConfidence = observation.playerConfidence,
                        relativeHeightGain = 0f,
                        screenRise = 0f,
                        stagnationStreak = failedAttempts
                    )
                )
                anchor?.let { supportKindBias[it.kind] = ((supportKindBias[it.kind] ?: 0f) - 0.12f).coerceIn(-0.5f, 0.5f) }
                failedAttempts++
                anchor?.let { attemptedAnchors[anchorKey(it)] = now }
                anchor = null
                phase = Phase.SEEK_SUPPORT
                fallCooldownUntil = now + 1_400L
                preferredSide *= -1f
            }
            lastStatus = "Caída detectada · recuperando equilibrio antes de buscar otro apoyo. ${lastScoreLabel}"
            return null
        }

        if (now < fallCooldownUntil) {
            lastStatus = "Recuperación tras caída · esperando estabilidad."
            return null
        }

        if (!observation.playerDetected || observation.playerConfidence < 0.30f) {
            lastStatus = "No hay detección fiable del caldero/personaje; no envío toques."
            return null
        }
        if (!observation.hammerDetected) {
            lastStatus = "No se distingue la cabeza del martillo; detengo los toques para no adivinar coordenadas."
            return null
        }

        when (phase) {
            Phase.SEEK_SUPPORT -> {
                val candidate = chooseSupport(observation, now)
                if (candidate == null) {
                    lastStatus = if (observation.supports.isEmpty()) {
                        "No se detectan superficies sólidas alrededor del caldero. No tocaré a ciegas."
                    } else {
                        "Hay terreno, pero ningún borde parece alcanzable sin forzar el martillo."
                    }
                    return null
                }

                anchor = candidate
                heightAtAttempt = observation.relativeHeight
                playerYAtAttempt = observation.playerY
                playerXAtAttempt = observation.playerX
                verificationAt = 0L
                attemptStartedAt = now
                attempts++
                phase = Phase.PRESS
                lastAnchorX = candidate.x
                lastAnchorY = candidate.y
                lastAnchorAt = now
                attemptedAnchors[anchorKey(candidate)] = now
                pruneAttemptedAnchors(now)

                val startX = if (observation.hammerDetected) observation.hammerX else
                    (observation.playerX + 0.10f).coerceIn(0.05f, 0.95f)
                val startY = if (observation.hammerDetected) observation.hammerY else
                    (observation.playerY + 0.08f).coerceIn(0.05f, 0.90f)

                lastStatus = "Objetivo ${candidate.kind} · confianza ${(candidate.confidence * 100).toInt()}% · x=${(candidate.x * 100).toInt()} y=${(candidate.y * 100).toInt()}."
                return PlannedTouch(
                    startX, startY, candidate.x, candidate.y,
                    durationMs = 420L, keepTouch = true,
                    phase = "COLOCAR MARTILLO",
                    reason = lastStatus
                )
            }

            Phase.PRESS -> {
                val point = anchor ?: run {
                    phase = Phase.SEEK_SUPPORT
                    return null
                }
                phase = Phase.PULL
                lastCursorX = point.x
                lastCursorY = point.y
                lastStatus = "Contacto alcanzado · estabilizando el martillo."
                return PlannedTouch(
                    point.x, point.y,
                    point.x, point.y,
                    durationMs = 180L,
                    keepTouch = true,
                    phase = "CARGAR APOYO",
                    reason = "Mantengo el punto de contacto antes de aplicar torque."
                )
            }

            Phase.PULL -> {
                val point = anchor ?: run {
                    phase = Phase.SEEK_SUPPORT
                    return null
                }
                phase = Phase.RELEASE
                val rx = (point.x - playerXAtAttempt) * 1.45f
                val ry = point.y - playerYAtAttempt
                val radius = kotlin.math.hypot(rx, ry).coerceAtLeast(0.06f)
                val level = ClimbRewardPolicy.levelForScore(totalScore)
                val arcDistance = (0.045f + (level - 1) * 0.002f).coerceAtMost(0.055f)
                val tangentX = (ry / radius) * arcDistance * torqueDirection / 1.45f
                val tangentY = -(rx / radius) * arcDistance * torqueDirection
                lastCursorX = (point.x + tangentX).coerceIn(0.05f, 0.95f)
                lastCursorY = (point.y + tangentY).coerceIn(0.16f, 0.92f)
                lastStatus = "Torque tangencial ${if (torqueDirection < 0f) "A" else "B"} · tracción alrededor del caldero."
                return PlannedTouch(
                    point.x, point.y,
                    lastCursorX, lastCursorY,
                    durationMs = 420L,
                    keepTouch = true,
                    phase = "EMPUJAR / TIRAR",
                    reason = "Muevo el martillo en un arco corto alrededor del punto de apoyo."
                )
            }

            Phase.RELEASE -> {
                val point = anchor ?: run {
                    phase = Phase.SEEK_SUPPORT
                    return null
                }
                phase = Phase.OBSERVE
                lastStatus = "Soltando el martillo y esperando la respuesta física."
                return PlannedTouch(
                    lastCursorX, lastCursorY,
                    lastCursorX, lastCursorY,
                    durationMs = 70L,
                    keepTouch = false,
                    phase = "SOLTAR Y OBSERVAR",
                    reason = "Suelto el toque en el punto final del arco para medir altura y estabilidad."
                )
            }

            Phase.OBSERVE -> {
                if (now - attemptStartedAt < 1_000L) {
                    lastStatus = "Midiendo movimiento del caldero y cambio de altura relativa."
                    return null
                }

                if (verificationAt == 0L) {
                    firstVerifyHeight = observation.relativeHeight
                    firstVerifyPlayerY = observation.playerY
                    firstVerifyPlayerX = observation.playerX
                    verificationAt = now
                    lastStatus = "Posible movimiento detectado · confirmando que se mantiene en otro fotograma."
                    return null
                }
                if (now - verificationAt < 650L) {
                    lastStatus = "Confirmando estabilidad del avance antes de puntuar."
                    return null
                }

                // Require progress to persist across two separate frames. Use the smaller
                // measured gain so a single noisy support detection cannot inflate the score.
                val gainFirst = firstVerifyHeight - heightAtAttempt
                val gainSecond = observation.relativeHeight - heightAtAttempt
                val confirmedHeightGain = minOf(gainFirst, gainSecond)
                val riseFirst = playerYAtAttempt - firstVerifyPlayerY
                val riseSecond = playerYAtAttempt - observation.playerY
                val confirmedScreenRise = minOf(riseFirst, riseSecond)
                val shiftFirst = firstVerifyPlayerX - playerXAtAttempt
                val shiftSecond = observation.playerX - playerXAtAttempt
                val confirmedHorizontalShift = if (shiftFirst * shiftSecond > 0f) {
                    kotlin.math.sign(shiftFirst) * minOf(kotlin.math.abs(shiftFirst), kotlin.math.abs(shiftSecond))
                } else 0f

                val outcome = ClimbRewardPolicy.evaluate(
                    fallDetected = false,
                    playerConfidence = observation.playerConfidence,
                    relativeHeightGain = confirmedHeightGain,
                    screenRise = confirmedScreenRise,
                    stagnationStreak = failedAttempts,
                    horizontalShift = confirmedHorizontalShift
                )
                applyOutcome(outcome)
                val movedAnchor = anchor
                if (movedAnchor != null) {
                    val adjustment = when {
                        outcome.progress -> 0.10f
                        outcome.reposition -> 0.025f
                        else -> -0.12f
                    }
                    supportKindBias[movedAnchor.kind] =
                        ((supportKindBias[movedAnchor.kind] ?: 0f) + adjustment).coerceIn(-0.5f, 0.5f)
                }

                when {
                    outcome.progress -> {
                        successfulMoves++
                        failedAttempts = 0
                        preferredSide = if (movedAnchor != null && observation.playerX >= movedAnchor.x) -1f else 1f
                        lastStatus = "Avance confirmado en dos fotogramas · altura +${"%.3f".format(outcome.measuredGain)} · ${outcome.label}."
                    }
                    outcome.reposition -> {
                        failedAttempts = (failedAttempts - 1).coerceAtLeast(0)
                        preferredSide = if (confirmedHorizontalShift >= 0f) -1f else 1f
                        lastStatus = "Recolocación táctica confirmada · buscaré un apoyo desde el otro lado · ${outcome.label}."
                    }
                    else -> {
                        failedAttempts++
                        preferredSide *= -1f
                        torqueDirection *= -1f
                        lastStatus = "Sin progreso estable · cambiaré de apoyo y sentido de giro · ${outcome.label}."
                    }
                }

                if (observation.relativeHeight > bestRelativeHeight) {
                    bestRelativeHeight = observation.relativeHeight
                }
                verificationAt = 0L
                anchor = null
                phase = Phase.SEEK_SUPPORT
                return null
            }
        }
    }

    @Synchronized
    fun onGestureRejected(reason: String) {
        anchor = null
        phase = Phase.SEEK_SUPPORT
        lastStatus = "Gesto no enviado: $reason. No se puntúa como fallo del juego; buscaré otro apoyo."
        failedAttempts++
        preferredSide *= -1f
        torqueDirection *= -1f
    }

    @Synchronized
    fun status(): String = lastStatus

    @Synchronized
    fun phase(): String = when (phase) {
        Phase.SEEK_SUPPORT -> "BUSCAR APOYO"
        Phase.PRESS -> "COLOCAR MARTILLO"
        Phase.PULL -> "CARGAR APOYO"
        Phase.RELEASE -> "EMPUJAR / TIRAR"
        Phase.OBSERVE -> "OBSERVAR AVANCE"
    }

    @Synchronized
    fun stats(): ClimbingStats {
        val level = ClimbRewardPolicy.levelForScore(totalScore)
        return ClimbingStats(
            attempts = attempts,
            successfulMoves = successfulMoves,
            failedAttempts = failedAttempts,
            totalScore = totalScore,
            lastScoreChange = lastScoreChange,
            lastScoreLabel = lastScoreLabel,
            bestRelativeHeight = if (bestRelativeHeight.isFinite()) bestRelativeHeight else 0f,
            level = level,
            pointsToNextLevel = ClimbRewardPolicy.pointsToNextLevel(totalScore)
        )
    }

    private fun applyOutcome(outcome: ClimbReward) {
        totalScore = (totalScore + outcome.points).coerceIn(-10_000f, 100_000f)
        lastScoreChange = outcome.points
        lastScoreLabel = outcome.label
    }

    private fun chooseSupport(observation: ClimbObservation, now: Long): TerrainSupport? {
        val px = observation.playerX
        val py = observation.playerY
        pruneAttemptedAnchors(now)
        val levelReach = (ClimbRewardPolicy.levelForScore(totalScore) - 1).coerceAtLeast(0) * 0.008f
        val maxReach = (0.34f + levelReach).coerceAtMost(0.38f)
        val candidates = observation.supports
            .asSequence()
            .filter { it.confidence >= 0.34f }
            .filter { it.x in 0.05f..0.95f && it.y in 0.18f..0.92f }
            .mapNotNull { point ->
                val dx = (point.x - px) * 1.45f
                val dy = point.y - py
                val distance = hypot(dx, dy)
                if (distance < 0.055f || distance > maxReach) return@mapNotNull null

                val side = if (point.x >= px) 1f else -1f
                val attemptedAt = attemptedAnchors[anchorKey(point)] ?: 0L
                val recentlyTried = attemptedAt > 0L && now - attemptedAt < 12_000L

                var score = distance
                score -= point.confidence * 0.045f
                score -= (supportKindBias[point.kind] ?: 0f) * 0.07f
                if (dy < -0.025f) score -= 0.035f
                if (dy > 0.015f && dy < 0.14f) score -= 0.045f
                if (side == preferredSide) score -= 0.025f else score += 0.012f
                when (point.kind) {
                    "tree" -> score -= 0.035f
                    "branch" -> score -= 0.045f
                    "wood" -> score -= 0.020f
                }
                if (recentlyTried) score += 0.30f
                if (now - lastAnchorAt < 3_500L &&
                    hypot((point.x - lastAnchorX) * 1.45f, point.y - lastAnchorY) < 0.045f
                ) score += 0.20f

                point to score
            }
            .sortedBy { it.second }
            .toList()
        return candidates.firstOrNull()?.first
    }

    private fun anchorKey(point: TerrainSupport): Long {
        val x = (point.x * 80f).toInt().coerceIn(0, 80)
        val y = (point.y * 60f).toInt().coerceIn(0, 60)
        return (x.toLong() shl 32) or y.toLong()
    }

    private fun pruneAttemptedAnchors(now: Long) {
        val iterator = attemptedAnchors.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value > 20_000L) iterator.remove()
        }
    }
}
