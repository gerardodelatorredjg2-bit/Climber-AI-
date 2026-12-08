package com.climberai.control

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class ClimbReward(
    val points: Float,
    val progress: Boolean,
    val reposition: Boolean,
    val measuredGain: Float,
    val label: String
)

/**
 * Reward is assigned once per completed climbing attempt, never per video frame.
 * Movement must exceed a confidence gate; a fall and repeated stagnation cost points.
 */
object ClimbRewardPolicy {
    fun evaluate(
        fallDetected: Boolean,
        playerConfidence: Float,
        relativeHeightGain: Float,
        screenRise: Float,
        stagnationStreak: Int,
        horizontalShift: Float = 0f
    ): ClimbReward {
        if (fallDetected) {
            return ClimbReward(-3.0f, false, false, 0f, "Caída · -3.0")
        }
        if (!playerConfidence.isFinite() || playerConfidence < 0.30f) {
            return ClimbReward(0f, false, false, 0f, "Detección insegura · sin puntuación")
        }

        // Camera tracking can keep the player nearly fixed on screen. The local distance
        // from the cauldron to nearby ground is therefore the main progress signal.
        val gain = max(relativeHeightGain, screenRise.coerceAtLeast(0f) * 0.35f)
        val confidenceScale = (0.70f + 0.30f * playerConfidence.coerceIn(0f, 1f))
        val points = when {
            gain >= 0.060f -> 4.0f * confidenceScale
            gain >= 0.035f -> 2.5f * confidenceScale
            gain >= 0.018f -> 1.4f * confidenceScale
            gain >= 0.010f -> 0.5f * confidenceScale
            else -> 0f
        }

        if (points > 0f) {
            val label = when {
                gain >= 0.060f -> "Gran subida · +${"%.1f".format(points)}"
                gain >= 0.035f -> "Buena subida · +${"%.1f".format(points)}"
                gain >= 0.018f -> "Progreso · +${"%.1f".format(points)}"
                else -> "Pequeño avance · +${"%.1f".format(points)}"
            }
            return ClimbReward(points, true, false, gain, label)
        }

        // Moving sideways/backwards to reach a different hook can be strategic.
        // Give a small credit, but do not count it as a vertical climbing success.
        if (abs(horizontalShift) >= 0.055f && gain < 0.018f) {
            return ClimbReward(0.35f, false, true, gain, "Recolocación táctica · +0.35")
        }

        // A lack of measured progress is not proof of a fall. The old rule deducted
        // points on every unsuccessful probe, pushing the score hundreds of points below
        // zero while the vision/controller was still misaligned.
        val label = if (abs(screenRise) >= 0.012f) {
            "Movimiento sin subida confirmada · 0 puntos"
        } else {
            "Sin subida confirmada · 0 puntos; cambiaré de apoyo"
        }
        return ClimbReward(0f, false, false, gain, label)
    }

    fun levelForScore(score: Float): Int = when {
        score >= 120f -> 6
        score >= 75f -> 5
        score >= 40f -> 4
        score >= 20f -> 3
        score >= 8f -> 2
        else -> 1
    }

    fun levelName(level: Int): String = when (level.coerceIn(1, 6)) {
        1 -> "Principiante"
        2 -> "Explorador"
        3 -> "Aprendiz de escalada"
        4 -> "Escalador"
        5 -> "Veterano"
        else -> "Maestro"
    }

    fun pointsToNextLevel(score: Float): Float {
        val next = when (levelForScore(score)) {
            1 -> 8f
            2 -> 20f
            3 -> 40f
            4 -> 75f
            5 -> 120f
            else -> return 0f
        }
        return (next - score).coerceAtLeast(0f)
    }
}
