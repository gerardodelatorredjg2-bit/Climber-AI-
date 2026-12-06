package com.climberai.vision

/** Rewards only measured upward movement or a detected fall; a motionless scene is neutral. */
object MotionRewardPolicy {
    fun reward(
        fallDetected: Boolean,
        playerDetected: Boolean,
        hasPreviousPlayerPosition: Boolean,
        playerConfidence: Float,
        verticalDelta: Float,
        millisSinceLastReward: Long
    ): Float {
        if (fallDetected) return -0.9f
        if (playerDetected && hasPreviousPlayerPosition && playerConfidence >= 0.35f &&
            verticalDelta < -0.025f && millisSinceLastReward > 1800L
        ) return 0.30f
        return 0f
    }
}
