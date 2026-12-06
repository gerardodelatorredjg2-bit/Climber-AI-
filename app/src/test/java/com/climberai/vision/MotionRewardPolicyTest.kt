package com.climberai.vision

import org.junit.Assert.assertEquals
import org.junit.Test

class MotionRewardPolicyTest {
    @Test fun motionlessPlayerNeverGetsProgressReward() {
        val reward = MotionRewardPolicy.reward(
            fallDetected = false,
            playerDetected = true,
            hasPreviousPlayerPosition = true,
            playerConfidence = 0.92f,
            verticalDelta = 0f,
            millisSinceLastReward = 10_000L
        )
        assertEquals(0f, reward, 0f)
    }

    @Test fun measuredUpwardMovementGetsProgressReward() {
        val reward = MotionRewardPolicy.reward(
            fallDetected = false,
            playerDetected = true,
            hasPreviousPlayerPosition = true,
            playerConfidence = 0.92f,
            verticalDelta = -0.04f,
            millisSinceLastReward = 2_000L
        )
        assertEquals(0.30f, reward, 0f)
    }

    @Test fun lowConfidenceDetectionDoesNotEarnProgressReward() {
        val reward = MotionRewardPolicy.reward(
            fallDetected = false,
            playerDetected = true,
            hasPreviousPlayerPosition = true,
            playerConfidence = 0.20f,
            verticalDelta = -0.08f,
            millisSinceLastReward = 5_000L
        )
        assertEquals(0f, reward, 0f)
    }

    @Test fun fallIsPenalized() {
        val reward = MotionRewardPolicy.reward(
            fallDetected = true,
            playerDetected = false,
            hasPreviousPlayerPosition = true,
            playerConfidence = 0f,
            verticalDelta = 0f,
            millisSinceLastReward = 0L
        )
        assertEquals(-0.9f, reward, 0f)
    }
}
