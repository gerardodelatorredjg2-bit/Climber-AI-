package com.climberai.control

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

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
    private enum class Phase { SEEK_SUPPORT, PRESS, PULL, RELEASE, OBSERVE, STAGNANT_SWIRL, RANDOM_EXPLORATION }

    companion object {
        const val STALL_TRIGGER_MS = 6_000L
        const val SWIRL_MAX_DURATION_MS = 10_000L
        const val SWIRL_STEP_DURATION_MS = 130L
        const val RANDOM_EXPLORATION_DURATION_MS = 20_000L
        const val RANDOM_EXPLORATION_STEP_MS = 145L
    }

    private var phase = Phase.SEEK_SUPPORT
    private var anchor: TerrainSupport? = null
    private var attemptStartedAt = 0L
    private var heightAtAttempt = 0f
    private var playerYAtAttempt = 0f
    private var playerXAtAttempt = 0f
    private var contactRetries = 0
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
    private var lastProgressAt: Long? = null
    private var watchdogHeight: Float? = null
    private var watchdogPlayerX: Float? = null
    private var watchdogPlayerY: Float? = null
    private var swirlStartedAt = 0L
    private var swirlStep = 0
    private var swirlCenterX = 0f
    private var swirlCenterY = 0f
    private var swirlBaseHeight = 0f
    private var swirlBasePlayerX = 0f
    private var swirlBasePlayerY = 0f
    private var swirlAngle = 0.0
    private var swirlDirection = 1.0
    private var swirlLastX = 0f
    private var swirlLastY = 0f
    private var swirlProgressFrames = 0
    private var swirlCooldownUntil = 0L
    private var explorationStartedAt = 0L
    private var explorationEndsAt = 0L
    private var explorationStep = 0
    private var explorationNextDirectionChange = 6
    private var explorationCenterX = 0f
    private var explorationCenterY = 0f
    private var explorationBaseHeight = 0f
    private var explorationBasePlayerX = 0f
    private var explorationBasePlayerY = 0f
    private var explorationCursorX = 0f
    private var explorationCursorY = 0f
    private var explorationAngle = 0.0
    private var explorationDirection = 1.0
    private var explorationRadius = 0.10f
    private var explorationMissingFrames = 0
    private var explorationCandidateGain = 0f
    private var explorationCandidateScreenRise = 0f
    private var explorationCandidateHorizontal = 0f
    private var explorationCandidateFrames = 0
    private var explorationConfirmedGain = 0f
    private var explorationConfirmedScreenRise = 0f
    private var explorationConfirmedHorizontal = 0f
    private var explorationLastSupportKind: String? = null
    private var explorationHadFall = false

    @Synchronized
    fun reset() {
        phase = Phase.SEEK_SUPPORT
        anchor = null
        attemptStartedAt = 0L
        heightAtAttempt = 0f
        playerYAtAttempt = 0f
        playerXAtAttempt = 0f
        contactRetries = 0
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
        // Keep the all-session score, best height and last scored outcome across runs.
        fallCooldownUntil = 0L
        attemptedAnchors.clear()
        lastStatus = "Buscando personaje y terreno."
        lastProgressAt = null
        watchdogHeight = null
        watchdogPlayerX = null
        watchdogPlayerY = null
        swirlStartedAt = 0L
        swirlStep = 0
        swirlProgressFrames = 0
        swirlCooldownUntil = 0L
        explorationStartedAt = 0L
        explorationEndsAt = 0L
        explorationStep = 0
        explorationMissingFrames = 0
        explorationCandidateGain = 0f
        explorationCandidateScreenRise = 0f
        explorationCandidateHorizontal = 0f
        explorationCandidateFrames = 0
        explorationConfirmedGain = 0f
        explorationConfirmedScreenRise = 0f
        explorationConfirmedHorizontal = 0f
        explorationLastSupportKind = null
        explorationHadFall = false
        // totalScore intentionally survives resets within the same app process.
    }

    @Synchronized
    fun restoreTotalScore(score: Float) {
        if (!score.isFinite()) return
        // Scores below -15 came from the old "penalize every missed probe" bug, not
        // meaningful gameplay feedback. Keep normal/positive progress, discard that debt.
        totalScore = if (score < -15f) 0f else score.coerceIn(0f, 100_000f)
        if (score < -15f) {
            lastScoreChange = 0f
            lastScoreLabel = "Puntuación antigua reiniciada: los intentos sin subida ya no restan puntos."
        }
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

    /** Starts a bounded, opt-in 20-second random circular exploration session. */
    @Synchronized
    fun startRandomExploration(observation: ClimbObservation, now: Long): Boolean {
        if (!observation.playerDetected || observation.playerConfidence < 0.30f ||
            !observation.hammerDetected
        ) return false

        anchor = null
        phase = Phase.RANDOM_EXPLORATION
        explorationStartedAt = now
        explorationEndsAt = now + RANDOM_EXPLORATION_DURATION_MS
        explorationStep = 0
        explorationNextDirectionChange = Random.nextInt(5, 9)
        explorationCenterX = observation.playerX.coerceIn(0.08f, 0.92f)
        explorationCenterY = observation.playerY.coerceIn(0.22f, 0.88f)
        explorationBaseHeight = observation.relativeHeight
        explorationBasePlayerX = observation.playerX
        explorationBasePlayerY = observation.playerY
        explorationCursorX = observation.hammerX.coerceIn(0.04f, 0.96f)
        explorationCursorY = observation.hammerY.coerceIn(0.16f, 0.92f)
        val dx = (observation.hammerX - observation.playerX) * 1.45f
        val dy = observation.hammerY - observation.playerY
        explorationAngle = atan2(dy.toDouble(), dx.toDouble())
        explorationDirection = if (Random.nextBoolean()) 1.0 else -1.0
        explorationRadius = 0.075f + Random.nextFloat() * 0.075f
        explorationMissingFrames = 0
        explorationCandidateGain = 0f
        explorationCandidateScreenRise = 0f
        explorationCandidateHorizontal = 0f
        explorationCandidateFrames = 0
        explorationConfirmedGain = 0f
        explorationConfirmedScreenRise = 0f
        explorationConfirmedHorizontal = 0f
        explorationLastSupportKind = null
        explorationHadFall = false
        markProgressBaseline(observation, now)
        lastStatus = "Exploración aleatoria iniciada · 20 segundos de giros y búsqueda de apoyos."
        return true
    }

    @Synchronized
    fun exportSupportBias(): String = supportKindBias.entries
        .sortedBy { it.key }
        .joinToString(";") { "${it.key}=${it.value}" }

    @Synchronized
    fun next(observation: ClimbObservation, now: Long): PlannedTouch? {
        if (phase == Phase.RANDOM_EXPLORATION) return nextRandomExploration(observation, now)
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

        updateProgressWatchdog(observation, now)

        if (!observation.hammerDetected) {
            lastStatus = "No se distingue la cabeza del martillo; detengo los toques para no adivinar coordenadas."
            return null
        }

        if (phase != Phase.STAGNANT_SWIRL && phase != Phase.OBSERVE &&
            now >= swirlCooldownUntil &&
            lastProgressAt?.let { now - it >= STALL_TRIGGER_MS } == true
        ) {
            return beginStagnantSwirl(observation, now)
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
                contactRetries = 0
                attemptStartedAt = now
                attempts++
                phase = Phase.PRESS
                lastAnchorX = candidate.x
                lastAnchorY = candidate.y
                lastAnchorAt = now
                attemptedAnchors[anchorKey(candidate)] = now
                pruneAttemptedAnchors(now)

                val startX = (if (observation.hammerDetected) observation.hammerX else
                    (observation.playerX + 0.10f)).coerceIn(0.04f, 0.96f)
                val startY = if (observation.hammerDetected) observation.hammerY else
                    (observation.playerY + 0.08f).coerceIn(0.05f, 0.90f)

                lastStatus = "Objetivo ${candidate.kind} · confianza ${(candidate.confidence * 100).toInt()}% · x=${(candidate.x * 100).toInt()} y=${(candidate.y * 100).toInt()}."
                return PlannedTouch(
                    startX, startY, candidate.x, candidate.y,
                    durationMs = 180L, keepTouch = true,
                    phase = "COLOCAR MARTILLO",
                    reason = lastStatus
                )
            }

            Phase.PRESS -> {
                val point = anchor ?: run {
                    phase = Phase.SEEK_SUPPORT
                    return null
                }
                val hammerGap = hypot((observation.hammerX - point.x) * 1.45f, observation.hammerY - point.y)
                if (hammerGap > 0.115f && contactRetries < 2) {
                    contactRetries++
                    lastStatus = "El martillo aún no ha llegado al apoyo · corrigiendo contacto ${contactRetries}/2."
                    return PlannedTouch(
                        observation.hammerX, observation.hammerY, point.x, point.y,
                        durationMs = 190L, keepTouch = true,
                        phase = "CORREGIR CONTACTO",
                        reason = "No simulo un agarre: vuelvo a llevar la punta detectada al punto elegido."
                    )
                }
                if (hammerGap > 0.18f) {
                    attemptedAnchors[anchorKey(point)] = now
                    anchor = null
                    phase = Phase.SEEK_SUPPORT
                    failedAttempts++
                    preferredSide *= -1f
                    torqueDirection *= -1f
                    lastStatus = "No hubo contacto real con el apoyo · lo descarto y pruebo otro."
                    return PlannedTouch(
                        observation.hammerX, observation.hammerY,
                        observation.hammerX, observation.hammerY,
                        durationMs = 60L, keepTouch = false,
                        phase = "SOLTAR APOYO FALLIDO", reason = lastStatus
                    )
                }
                phase = Phase.PULL
                lastCursorX = point.x
                lastCursorY = point.y
                lastStatus = "Contacto alcanzado · estabilizando el martillo."
                return PlannedTouch(
                    point.x, point.y,
                    point.x, point.y,
                    durationMs = 90L,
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
                    durationMs = 180L,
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
                    durationMs = 60L,
                    keepTouch = false,
                    phase = "SOLTAR Y OBSERVAR",
                    reason = "Suelto el toque en el punto final del arco para medir altura y estabilidad."
                )
            }

            Phase.STAGNANT_SWIRL -> {
                val heightGain = observation.relativeHeight - swirlBaseHeight
                val screenRise = swirlBasePlayerY - observation.playerY
                val movementDetected = heightGain >= 0.012f || screenRise >= 0.020f
                swirlProgressFrames = if (movementDetected) swirlProgressFrames + 1 else 0

                if (swirlProgressFrames >= 2) {
                    return finishStagnantSwirl(observation, now, "posible avance detectado; suelto para confirmarlo")
                }
                if (now - swirlStartedAt >= SWIRL_MAX_DURATION_MS) {
                    swirlCooldownUntil = now + 3_000L
                    return finishStagnantSwirl(observation, now, "remolino limitado a 10 segundos; comprobando el resultado")
                }
                return nextSwirlTouch(now)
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
                if (outcome.progress || outcome.reposition) {
                    markProgressBaseline(observation, now)
                }
                return null
            }
            Phase.RANDOM_EXPLORATION -> return nextRandomExploration(observation, now)
        }
    }

    private fun nextRandomExploration(observation: ClimbObservation, now: Long): PlannedTouch? {
        if (observation.fallDetected) {
            explorationHadFall = true
            applyOutcome(
                ClimbRewardPolicy.evaluate(
                    fallDetected = true,
                    playerConfidence = observation.playerConfidence,
                    relativeHeightGain = 0f,
                    screenRise = 0f,
                    stagnationStreak = failedAttempts
                )
            )
            failedAttempts++
            return finishRandomExploration("Caída detectada durante la exploración", now)
        }

        if (!observation.playerDetected || !observation.hammerDetected ||
            observation.playerConfidence < 0.30f
        ) {
            explorationMissingFrames++
            if (explorationMissingFrames >= 2) {
                return finishRandomExploration("Detenida: se perdió la detección fiable", now)
            }
        } else {
            explorationMissingFrames = 0
            val heightGain = (observation.relativeHeight - explorationBaseHeight).coerceAtLeast(0f)
            val screenRise = (explorationBasePlayerY - observation.playerY).coerceAtLeast(0f)
            val measuredGain = max(heightGain, screenRise * 0.35f)
            val horizontal = observation.playerX - explorationBasePlayerX
            if (measuredGain >= 0.010f) {
                if (explorationCandidateFrames == 0 || measuredGain < explorationCandidateGain * 0.72f) {
                    explorationCandidateFrames = 1
                    explorationCandidateGain = measuredGain
                    explorationCandidateScreenRise = screenRise
                    explorationCandidateHorizontal = horizontal
                } else {
                    explorationCandidateFrames++
                    if (measuredGain > explorationCandidateGain) {
                        explorationCandidateGain = measuredGain
                        explorationCandidateScreenRise = screenRise
                        explorationCandidateHorizontal = horizontal
                    }
                }
                if (explorationCandidateFrames >= 2 && explorationCandidateGain > explorationConfirmedGain) {
                    explorationConfirmedGain = explorationCandidateGain
                    explorationConfirmedScreenRise = explorationCandidateScreenRise
                    explorationConfirmedHorizontal = explorationCandidateHorizontal
                }
            } else {
                explorationCandidateFrames = 0
            }
            if (observation.relativeHeight > bestRelativeHeight) bestRelativeHeight = observation.relativeHeight
            markProgressBaseline(observation, now)
        }

        if (now >= explorationEndsAt) {
            return finishRandomExploration("Tiempo completado: 20 segundos", now)
        }
        if (!observation.playerDetected || !observation.hammerDetected) {
            lastStatus = "Exploración aleatoria · esperando una detección fiable antes del siguiente giro."
            return null
        }

        explorationStep++
        if (explorationStep >= explorationNextDirectionChange) {
            explorationDirection = if (Random.nextBoolean()) -explorationDirection else {
                if (Random.nextBoolean()) 1.0 else -1.0
            }
            explorationRadius = 0.065f + Random.nextFloat() * 0.11f
            explorationNextDirectionChange = explorationStep + Random.nextInt(5, 9)
        }
        explorationAngle += explorationDirection * (0.48 + Random.nextDouble() * 0.78)

        // Every fourth stroke, target a visible support below the player when one exists.
        val lowerSupports = if (explorationStep % 4 == 0) {
            observation.supports.filter { support ->
                val playerGap = hypot((support.x - observation.playerX) * 1.45f, support.y - observation.playerY)
                val hammerGap = hypot((support.x - observation.hammerX) * 1.45f, support.y - observation.hammerY)
                support.confidence >= 0.48f &&
                    support.y > observation.playerY + 0.012f &&
                    playerGap in 0.075f..0.34f &&
                    hammerGap <= 0.34f
            }.sortedByDescending { it.confidence }.take(5)
        } else emptyList()

        val supportTarget = lowerSupports.randomOrNull()
        val targetX: Float
        val targetY: Float
        if (supportTarget != null) {
            targetX = supportTarget.x
            targetY = supportTarget.y
            explorationLastSupportKind = supportTarget.kind
            lastStatus = "Exploración · giro y contacto con apoyo inferior ${supportTarget.kind}."
        } else {
            val radius = (explorationRadius * (0.82f + Random.nextFloat() * 0.36f)).coerceIn(0.06f, 0.19f)
            targetX = (explorationCenterX + cos(explorationAngle).toFloat() * radius / 1.45f)
                .coerceIn(0.05f, 0.95f)
            targetY = (explorationCenterY + sin(explorationAngle).toFloat() * radius)
                .coerceIn(0.16f, 0.92f)
            lastStatus = "Exploración aleatoria · giro ${if (explorationDirection > 0) "horario" else "antihorario"} · barrido ${explorationStep}."
        }

        val fromX = explorationCursorX
        val fromY = explorationCursorY
        explorationCursorX = targetX
        explorationCursorY = targetY
        val remaining = ((explorationEndsAt - now).coerceAtLeast(0L) / 1_000f)
        lastStatus += " · quedan ${"%.1f".format(remaining)} s · midiendo si gana altura."
        return PlannedTouch(
            fromX, fromY, targetX, targetY,
            durationMs = RANDOM_EXPLORATION_STEP_MS + Random.nextLong(-20L, 26L),
            keepTouch = true,
            phase = "EXPLORACIÓN ALEATORIA · 20 S",
            reason = lastStatus
        )
    }

    private fun finishRandomExploration(reason: String, now: Long): PlannedTouch {
        if (!explorationHadFall) {
            val reward = ClimbRewardPolicy.evaluate(
                fallDetected = false,
                playerConfidence = 0.85f,
                relativeHeightGain = explorationConfirmedGain,
                screenRise = explorationConfirmedScreenRise,
                stagnationStreak = failedAttempts,
                horizontalShift = explorationConfirmedHorizontal
            )
            applyOutcome(reward)
            if (reward.progress) {
                successfulMoves++
                failedAttempts = 0
                explorationLastSupportKind?.let { kind ->
                    supportKindBias[kind] = ((supportKindBias[kind] ?: 0f) + 0.12f).coerceIn(-0.5f, 0.5f)
                }
                lastStatus = "$reason · avance observado y guardado: ${reward.label}."
            } else {
                lastStatus = "$reason · no se confirmó subida; no se descuentan puntos. Cambiaré la maniobra."
            }
        } else {
            lastStatus = "$reason · ${lastScoreLabel}."
        }
        phase = Phase.SEEK_SUPPORT
        anchor = null
        explorationEndsAt = 0L
        explorationStartedAt = 0L
        swirlCooldownUntil = now + 1_500L
        return PlannedTouch(
            explorationCursorX, explorationCursorY,
            explorationCursorX, explorationCursorY,
            durationMs = 70L,
            keepTouch = false,
            phase = "SOLTAR EXPLORACIÓN",
            reason = lastStatus
        )
    }

    private fun beginStagnantSwirl(observation: ClimbObservation, now: Long): PlannedTouch {
        anchor = null
        swirlStartedAt = now
        swirlStep = 0
        swirlProgressFrames = 0
        swirlCenterX = observation.playerX.coerceIn(0.06f, 0.94f)
        swirlCenterY = observation.playerY.coerceIn(0.20f, 0.90f)
        swirlBaseHeight = observation.relativeHeight
        swirlBasePlayerX = observation.playerX
        swirlBasePlayerY = observation.playerY
        val dx = (observation.hammerX - observation.playerX) * 1.45f
        val dy = observation.hammerY - observation.playerY
        swirlAngle = atan2(dy.toDouble(), dx.toDouble())
        swirlDirection = if (torqueDirection < 0f) -1.0 else 1.0
        swirlLastX = observation.hammerX.coerceIn(0.04f, 0.96f)
        swirlLastY = observation.hammerY.coerceIn(0.16f, 0.92f)
        phase = Phase.STAGNANT_SWIRL
        lastStatus = "Llevaba 6 segundos sin avance · inicio un remolino manteniendo el dedo presionado."
        return nextSwirlTouch(now)
    }

    /** Emits one short held segment of an expanding spiral around the cauldron. */
    private fun nextSwirlTouch(now: Long): PlannedTouch {
        swirlStep++
        val expansion = (swirlStep / 32f).coerceIn(0f, 1f)
        val radius = 0.055f + expansion * 0.145f
        val angle = swirlAngle + swirlDirection * swirlStep * 0.72
        val targetX = (swirlCenterX + cos(angle).toFloat() * radius / 1.45f).coerceIn(0.04f, 0.96f)
        val targetY = (swirlCenterY + sin(angle).toFloat() * radius).coerceIn(0.16f, 0.92f)
        val fromX = swirlLastX
        val fromY = swirlLastY
        swirlLastX = targetX
        swirlLastY = targetY
        val elapsedSeconds = ((now - swirlStartedAt).coerceAtLeast(0L) / 1_000f)
        lastStatus = "Remolino en espiral · ${"%.1f".format(elapsedSeconds)} s · paso $swirlStep · dedo mantenido buscando subida."
        return PlannedTouch(
            fromX, fromY, targetX, targetY,
            durationMs = SWIRL_STEP_DURATION_MS,
            keepTouch = true,
            phase = "REMOLINO EN ESPIRAL · $swirlStep",
            reason = "Giro continuo con presión táctil; detendré el remolino al detectar avance o al cumplir 10 segundos."
        )
    }

    private fun finishStagnantSwirl(
        observation: ClimbObservation,
        now: Long,
        reason: String
    ): PlannedTouch {
        heightAtAttempt = swirlBaseHeight
        playerYAtAttempt = swirlBasePlayerY
        playerXAtAttempt = swirlBasePlayerX
        attemptStartedAt = now - 1_000L
        verificationAt = 0L
        phase = Phase.OBSERVE
        markProgressBaseline(observation, now)
        lastStatus = "$reason · soltando y verificando el movimiento en más fotogramas."
        return PlannedTouch(
            swirlLastX, swirlLastY, swirlLastX, swirlLastY,
            durationMs = 70L,
            keepTouch = false,
            phase = "SOLTAR REMOLINO Y COMPROBAR",
            reason = lastStatus
        )
    }

    private fun updateProgressWatchdog(observation: ClimbObservation, now: Long) {
        val previousHeight = watchdogHeight
        val previousX = watchdogPlayerX
        val previousY = watchdogPlayerY
        if (lastProgressAt == null || previousHeight == null || previousX == null || previousY == null) {
            markProgressBaseline(observation, now)
            return
        }

        val heightChanged = abs(observation.relativeHeight - previousHeight) >= 0.012f
        val horizontalMoved = abs(observation.playerX - previousX) >= 0.035f
        val verticalMoved = abs(observation.playerY - previousY) >= 0.035f
        val frameMotion = abs(observation.verticalDelta) >= 0.020f
        if (heightChanged || horizontalMoved || verticalMoved || frameMotion) {
            markProgressBaseline(observation, now)
        }
    }

    private fun markProgressBaseline(observation: ClimbObservation, now: Long) {
        lastProgressAt = now
        watchdogHeight = observation.relativeHeight
        watchdogPlayerX = observation.playerX
        watchdogPlayerY = observation.playerY
    }

    @Synchronized
    fun onGestureRejected(reason: String) {
        anchor = null
        phase = Phase.SEEK_SUPPORT
        explorationEndsAt = 0L
        explorationStartedAt = 0L
        lastStatus = "Gesto no enviado: $reason. La exploración se detuvo sin penalizar el juego."
        // Android rejecting/cancelling an injected gesture is an input-system failure,
        // not evidence that the chosen game strategy failed. Do not punish or flip policy.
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
        Phase.STAGNANT_SWIRL -> "REMOLINO EN ESPIRAL"
        Phase.RANDOM_EXPLORATION -> "EXPLORACIÓN ALEATORIA"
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
            .filter { it.confidence >= 0.38f }
            .filter { it.x in 0.05f..0.95f && it.y in 0.18f..0.92f }
            .mapNotNull { point ->
                val dx = (point.x - px) * 1.45f
                val dy = point.y - py
                val playerDistance = hypot(dx, dy)
                // Edges immediately adjacent to the cauldron are usually its own outline
                // or foliage noise, not a useful hook for the hammer.
                if (playerDistance < 0.085f || playerDistance > maxReach) return@mapNotNull null

                val hammerDistance = hypot(
                    (point.x - observation.hammerX) * 1.45f,
                    point.y - observation.hammerY
                )
                if (hammerDistance > 0.34f) return@mapNotNull null

                val side = if (point.x >= px) 1f else -1f
                val attemptedAt = attemptedAnchors[anchorKey(point)] ?: 0L
                val recentlyTried = attemptedAt > 0L && now - attemptedAt < 12_000L

                // Rank by a combination of how far the ledge is from the player and,
                // crucially, how close it is to the currently detected hammer tip.
                var score = playerDistance * 0.30f + hammerDistance * 0.70f
                score -= point.confidence * 0.045f
                score -= (supportKindBias[point.kind] ?: 0f) * 0.07f
                if (dy < -0.025f) score -= 0.045f
                if (dy > 0.015f && dy < 0.14f) score -= 0.025f
                if (side == preferredSide) score -= 0.015f
                when (point.kind) {
                    "tree" -> score -= 0.012f
                    "branch" -> score -= 0.020f
                    "wood" -> score -= 0.010f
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
