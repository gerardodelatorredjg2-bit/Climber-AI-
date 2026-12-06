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

/** Deterministic contact-seeking controller; it never samples random directions. */
class ClimbingPlanner {
    private enum class Phase { SEEK_SUPPORT, PRESS, PULL, RELEASE, OBSERVE }

    private var phase = Phase.SEEK_SUPPORT
    private var anchor: TerrainSupport? = null
    private var attemptStartedAt = 0L
    private var heightAtAttempt = 0f
    private var lastAnchorX = -1f
    private var lastAnchorY = -1f
    private var lastAnchorAt = 0L
    private var preferredSide = 1f
    private var failedAttempts = 0
    private var successfulMoves = 0
    private var attempts = 0
    private var lastStatus = "Buscando personaje y terreno."

    @Synchronized
    fun reset() {
        phase = Phase.SEEK_SUPPORT
        anchor = null
        attemptStartedAt = 0L
        heightAtAttempt = 0f
        lastAnchorX = -1f
        lastAnchorY = -1f
        lastAnchorAt = 0L
        preferredSide = 1f
        failedAttempts = 0
        successfulMoves = 0
        attempts = 0
        lastStatus = "Buscando personaje y terreno."
    }

    @Synchronized
    fun next(observation: ClimbObservation, now: Long): PlannedTouch? {
        if (!observation.playerDetected || observation.playerConfidence < 0.20f) {
            lastStatus = "No hay detección fiable del caldero/personaje; no envío toques."
            return null
        }

        when (phase) {
            Phase.SEEK_SUPPORT -> {
                val pivotX = observation.playerX
                val pivotY = observation.playerY
                val candidate = chooseSupport(observation, now)
                if (candidate == null) {
                    lastStatus = "No encuentro suelo, roca o rama alcanzable alrededor del caldero."
                    return null
                }

                anchor = candidate
                heightAtAttempt = observation.relativeHeight
                attemptStartedAt = now
                attempts++
                phase = Phase.PRESS
                lastAnchorX = candidate.x
                lastAnchorY = candidate.y
                lastAnchorAt = now

                val startX = if (observation.hammerDetected) observation.hammerX else
                    (pivotX + 0.10f).coerceIn(0.05f, 0.95f)
                val startY = if (observation.hammerDetected) observation.hammerY else
                    (pivotY + 0.08f).coerceIn(0.05f, 0.90f)

                lastStatus = "Buscando apoyo: ${candidate.kind} · x=${(candidate.x * 100).toInt()}% y=${(candidate.y * 100).toInt()}%."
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
                lastStatus = "Contacto buscado · cargando el apoyo."
                return PlannedTouch(
                    point.x, point.y,
                    point.x,
                    (point.y + 0.035f).coerceAtMost(0.90f),
                    durationMs = 360L,
                    keepTouch = true,
                    phase = "CARGAR APOYO",
                    reason = "Muevo el cursor hacia abajo para presionar el apoyo."
                )
            }

            Phase.PULL -> {
                val point = anchor ?: run {
                    phase = Phase.SEEK_SUPPORT
                    return null
                }
                phase = Phase.RELEASE
                lastStatus = "Tracción corta sobre el apoyo."
                return PlannedTouch(
                    point.x,
                    (point.y + 0.035f).coerceAtMost(0.90f),
                    point.x,
                    (point.y + 0.065f).coerceAtMost(0.92f),
                    durationMs = 420L,
                    keepTouch = true,
                    phase = "EMPUJAR / TIRAR",
                    reason = "Aplico una tracción corta; después comprobaré si el caldero subió."
                )
            }

            Phase.RELEASE -> {
                val point = anchor ?: run {
                    phase = Phase.SEEK_SUPPORT
                    return null
                }
                phase = Phase.OBSERVE
                lastStatus = "Soltando el martillo y midiendo el resultado."
                return PlannedTouch(
                    point.x,
                    (point.y + 0.065f).coerceAtMost(0.92f),
                    point.x,
                    (point.y + 0.065f).coerceAtMost(0.92f),
                    durationMs = 70L,
                    keepTouch = false,
                    phase = "SOLTAR Y OBSERVAR",
                    reason = "Suelto el toque para medir el movimiento real."
                )
            }

            Phase.OBSERVE -> {
                if (now - attemptStartedAt < 1_000L) {
                    lastStatus = "Observando el caldero para medir si ganó altura."
                    return null
                }

                val heightGain = observation.relativeHeight - heightAtAttempt
                val screenRise = -observation.verticalDelta
                if (!observation.fallDetected &&
                    (heightGain >= 0.012f || screenRise >= 0.018f)
                ) {
                    successfulMoves++
                    failedAttempts = 0
                    lastStatus = "Avance detectado · ganancia relativa ${"%.3f".format(heightGain)}."
                    preferredSide = if (observation.playerX >= (anchor?.x ?: observation.playerX)) -1f else 1f
                } else {
                    failedAttempts++
                    preferredSide *= -1f
                    lastStatus = if (observation.fallDetected) {
                        "Caída detectada · cambiaré de apoyo y probaré una recuperación."
                    } else {
                        "Sin avance medible · descarto este apoyo y pruebo el otro lado."
                    }
                }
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
        lastStatus = "Gesto no enviado: $reason. Buscando otro apoyo."
        failedAttempts++
        preferredSide *= -1f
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
    fun stats(): Triple<Int, Int, Int> = Triple(attempts, successfulMoves, failedAttempts)

    private fun chooseSupport(observation: ClimbObservation, now: Long): TerrainSupport? {
        val px = observation.playerX
        val py = observation.playerY
        return observation.supports
            .asSequence()
            .filter { it.confidence >= 0.25f }
            .filter { it.x in 0.05f..0.95f && it.y in 0.18f..0.92f }
            .mapNotNull { point ->
                val dx = (point.x - px) * 1.45f
                val dy = point.y - py
                val distance = hypot(dx, dy)
                if (distance !in 0.055f..0.34f) return@mapNotNull null

                var score = distance
                if (dy < -0.025f) score -= 0.055f
                if (dy > 0.015f && dy < 0.14f) score -= 0.035f
                val side = if (point.x >= px) 1f else -1f
                if (side == preferredSide) score -= 0.035f else score += 0.018f
                if (point.kind == "wood") score -= 0.012f
                if (now - lastAnchorAt < 3_500L &&
                    hypot((point.x - lastAnchorX) * 1.45f, point.y - lastAnchorY) < 0.045f
                ) score += 0.22f
                point to score
            }
            .minByOrNull { it.second }
            ?.first
    }
}
