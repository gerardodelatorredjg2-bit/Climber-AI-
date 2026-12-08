package com.climberai.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClimbRewardPolicyTest {
    @Test fun largeClimbGetsMorePointsThanSmallClimb() {
        val small = ClimbRewardPolicy.evaluate(false, 0.9f, 0.020f, 0f, 0)
        val large = ClimbRewardPolicy.evaluate(false, 0.9f, 0.080f, 0f, 0)
        assertTrue(small.points > 0f)
        assertTrue(large.points > small.points)
    }

    @Test fun noProgressDoesNotDrainScoreWhileTheDetectorIsStillLearning() {
        val first = ClimbRewardPolicy.evaluate(false, 0.9f, 0f, 0f, 0)
        val repeated = ClimbRewardPolicy.evaluate(false, 0.9f, 0f, 0f, 4)
        assertEquals(0f, first.points, 0f)
        assertEquals(0f, repeated.points, 0f)
        assertFalse(first.progress)
    }

    @Test fun fallHasStrongestPenalty() {
        val fall = ClimbRewardPolicy.evaluate(true, 0.9f, 0f, 0f, 0)
        val idle = ClimbRewardPolicy.evaluate(false, 0.9f, 0f, 0f, 0)
        assertTrue(fall.points < idle.points)
        assertEquals(-3f, fall.points, 0f)
    }

    @Test fun uncertainDetectionDoesNotChangeScore() {
        val result = ClimbRewardPolicy.evaluate(false, 0.15f, 0.2f, 0.1f, 0)
        assertEquals(0f, result.points, 0f)
        assertFalse(result.progress)
    }

    @Test fun usefulLateralRepositionGetsSmallCreditWithoutCallingItAClimb() {
        val result = ClimbRewardPolicy.evaluate(
            fallDetected = false,
            playerConfidence = 0.9f,
            relativeHeightGain = 0f,
            screenRise = 0f,
            stagnationStreak = 2,
            horizontalShift = 0.08f
        )
        assertEquals(0.35f, result.points, 0f)
        assertTrue(result.reposition)
        assertFalse(result.progress)
    }

    @Test fun scoreAdvancesLevelsAtDefinedMilestones() {
        assertEquals(1, ClimbRewardPolicy.levelForScore(0f))
        assertEquals(2, ClimbRewardPolicy.levelForScore(8f))
        assertEquals(3, ClimbRewardPolicy.levelForScore(20f))
        assertEquals(4, ClimbRewardPolicy.levelForScore(40f))
        assertEquals(5, ClimbRewardPolicy.levelForScore(75f))
        assertEquals(6, ClimbRewardPolicy.levelForScore(120f))
    }

    @Test fun pointsToNextLevelNeverGoesNegative() {
        assertEquals(3f, ClimbRewardPolicy.pointsToNextLevel(5f), 0f)
        assertEquals(0f, ClimbRewardPolicy.pointsToNextLevel(150f), 0f)
    }
}
