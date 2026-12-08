package com.climberai.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClimbingPlannerTest {
    private fun observation(
        supports: List<TerrainSupport>,
        relativeHeight: Float = 0.08f,
        verticalDelta: Float = 0f,
        fall: Boolean = false
    ) = ClimbObservation(
        playerDetected = true,
        playerX = 0.50f,
        playerY = 0.62f,
        playerConfidence = 0.85f,
        hammerDetected = true,
        hammerX = 0.62f,
        hammerY = 0.68f,
        supports = supports,
        relativeHeight = relativeHeight,
        verticalDelta = verticalDelta,
        fallDetected = fall
    )

    @Test fun noReliableSupportMeansNoTouch() {
        val planner = ClimbingPlanner()
        val plan = planner.next(
            observation(listOf(TerrainSupport(0.96f, 0.22f, "rock", 0.9f))),
            0L
        )
        assertNull(plan)
        assertTrue(planner.status().contains("alcanzable"))
    }

    @Test fun missingHammerHeadMeansNoTouch() {
        val planner = ClimbingPlanner()
        val observation = observation(listOf(TerrainSupport(0.62f, 0.70f, "rock", 0.9f)))
            .copy(hammerDetected = false)
        assertNull(planner.next(observation, 0L))
        assertTrue(planner.status().contains("cabeza del martillo"))
    }

    @Test fun firstMoveTargetsReachableSupportNotRandomDirection() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.62f, 0.70f, "rock", 0.8f)
        val plan = planner.next(observation(listOf(support)), 0L)
        assertNotNull(plan)
        assertEquals(0.62f, plan!!.toX, 0.0001f)
        assertEquals(0.70f, plan.toY, 0.0001f)
        assertEquals("COLOCAR MARTILLO", plan.phase)
        assertTrue(plan.keepTouch)
    }

    @Test fun contactPressPullReleaseAndObservationAreOrdered() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.62f, 0.70f, "wood", 0.8f)
        val scene = observation(listOf(support))

        assertEquals("COLOCAR MARTILLO", planner.next(scene, 0L)!!.phase)
        assertEquals("CARGAR APOYO", planner.next(scene, 800L)!!.phase)
        assertEquals("EMPUJAR / TIRAR", planner.next(scene, 1600L)!!.phase)
        val release = planner.next(scene, 2400L)!!
        assertEquals("SOLTAR Y OBSERVAR", release.phase)
        assertTrue(!release.keepTouch)

        val movedScene = observation(listOf(support), relativeHeight = 0.11f)
        planner.next(movedScene, 3000L)
        planner.next(movedScene, 3800L)
        assertEquals(1, planner.stats().successfulMoves)
        assertEquals(1, planner.stats().attempts)
    }

    @Test fun pullUsesShortArcAroundTheSupportRatherThanOnlyMovingDown() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.62f, 0.70f, "tree", 0.9f)
        val scene = observation(listOf(support))

        planner.next(scene, 0L)
        planner.next(scene, 800L)
        val pull = planner.next(scene, 1600L)!!

        assertEquals("EMPUJAR / TIRAR", pull.phase)
        assertTrue(kotlin.math.abs(pull.toX - support.x) > 0.005f)
        assertTrue(kotlin.math.abs(pull.toY - support.y) > 0.005f)
        assertTrue(pull.keepTouch)
    }

    @Test fun plannerCanTargetSupportOnLeftHalfOfFullScreen() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.34f, 0.70f, "rock", 0.9f)
        val scene = observation(listOf(support)).copy(playerX = 0.50f, hammerX = 0.38f)

        val plan = planner.next(scene, 0L)!!
        assertEquals("COLOCAR MARTILLO", plan.phase)
        assertEquals(0.34f, plan.toX, 0.0001f)
        assertTrue(plan.fromX < 0.50f)
    }

    @Test fun plannerCanStartTouchFromRightOrLeftHalf() {
        val planner = ClimbingPlanner()
        val leftSupport = TerrainSupport(0.30f, 0.70f, "rock", 0.9f)
        val scene = observation(listOf(leftSupport)).copy(playerX = 0.42f, hammerX = 0.28f)

        val plan = planner.next(scene, 0L)!!
        assertEquals(0.28f, plan.fromX, 0.0001f)
        assertEquals(0.30f, plan.toX, 0.0001f)
    }

    @Test fun transientHeightSpikeIsNotCountedAsProgress() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.62f, 0.70f, "rock", 0.8f)
        val scene = observation(listOf(support))

        planner.next(scene, 0L)
        planner.next(scene, 800L)
        planner.next(scene, 1600L)
        planner.next(scene, 2400L)
        planner.next(observation(listOf(support), relativeHeight = 0.15f), 3000L)
        planner.next(observation(listOf(support), relativeHeight = 0.08f), 3800L)

        assertEquals(0, planner.stats().successfulMoves)
        assertEquals(1, planner.stats().failedAttempts)
        assertEquals(0f, planner.stats().totalScore, 0f)
    }

    @Test fun restoreDropsOnlyLegacyPenaltyDebt() {
        val planner = ClimbingPlanner()
        planner.restoreTotalScore(-345.8f)
        assertEquals(0f, planner.stats().totalScore, 0f)
        planner.restoreTotalScore(12.5f)
        assertEquals(12.5f, planner.stats().totalScore, 0f)
    }

    @Test fun supportInsidePlayerBubbleIsIgnoredAndHammerReachIsPrioritized() {
        val planner = ClimbingPlanner()
        val nearBody = TerrainSupport(0.53f, 0.64f, "tree", 0.95f)
        val nearHammer = TerrainSupport(0.72f, 0.70f, "rock", 0.75f)
        val scene = observation(listOf(nearBody, nearHammer))
            .copy(playerX = 0.50f, playerY = 0.62f, hammerX = 0.66f, hammerY = 0.68f)
        val plan = planner.next(scene, 0L)
        assertNotNull(plan)
        assertEquals(nearHammer.x, plan!!.toX, 0.0001f)
        assertEquals(nearHammer.y, plan.toY, 0.0001f)
    }

    @Test fun confirmedLateralRepositionGetsCreditButIsNotAnAscent() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.62f, 0.70f, "tree", 0.9f)
        val scene = observation(listOf(support))

        planner.next(scene, 0L)
        planner.next(scene, 800L)
        planner.next(scene, 1600L)
        planner.next(scene, 2400L)
        val shifted = scene.copy(playerX = 0.58f)
        planner.next(shifted, 3000L)
        planner.next(shifted, 3800L)

        assertEquals(0, planner.stats().successfulMoves)
        assertEquals(0, planner.stats().failedAttempts)
        assertEquals(0.35f, planner.stats().lastScoreChange, 0f)
    }

    @Test fun plannerDoesNotPretendContactWhenHammerNeverReachesSupport() {
        val planner = ClimbingPlanner()
        // Keep the support reachable from the pot, but deliberately too far
        // from the hammer tip so the contact-retry path is exercised.
        val farSupport = TerrainSupport(0.76f, 0.68f, "rock", 0.9f)
        val scene = observation(listOf(farSupport)).copy(playerX = 0.60f)

        assertEquals("COLOCAR MARTILLO", planner.next(scene, 0L)!!.phase)
        assertEquals("CORREGIR CONTACTO", planner.next(scene, 800L)!!.phase)
        assertEquals("CORREGIR CONTACTO", planner.next(scene, 1600L)!!.phase)
        assertEquals("SOLTAR APOYO FALLIDO", planner.next(scene, 2400L)!!.phase)
        assertEquals(1, planner.stats().failedAttempts)
    }

    @Test fun sixSecondsWithoutProgressStartsHeldSpiralAndStopsOnDetectedGain() {
        val planner = ClimbingPlanner()
        val scene = observation(emptyList())

        assertNull(planner.next(scene, 0L))
        assertNull(planner.next(scene, 5750L))

        val firstSpiral = planner.next(scene, ClimbingPlanner.STALL_TRIGGER_MS)
        assertNotNull(firstSpiral)
        assertTrue(firstSpiral!!.phase.startsWith("REMOLINO EN ESPIRAL"))
        assertTrue(firstSpiral.keepTouch)
        assertEquals("REMOLINO EN ESPIRAL", planner.phase())

        val secondSpiral = planner.next(scene, 6250L)
        assertNotNull(secondSpiral)
        assertTrue(secondSpiral!!.keepTouch)
        assertTrue(kotlin.math.abs(secondSpiral.toX - firstSpiral.toX) > 0.001f ||
            kotlin.math.abs(secondSpiral.toY - firstSpiral.toY) > 0.001f)

        val possibleGain = scene.copy(relativeHeight = 0.10f)
        assertTrue(planner.next(possibleGain, 6500L)!!.keepTouch)
        val release = planner.next(possibleGain.copy(relativeHeight = 0.11f), 6750L)!!
        assertEquals("SOLTAR REMOLINO Y COMPROBAR", release.phase)
        assertTrue(!release.keepTouch)
        assertEquals("OBSERVAR AVANCE", planner.phase())

        planner.next(possibleGain, 7000L)
        planner.next(possibleGain.copy(relativeHeight = 0.11f), 7750L)
        assertEquals(1, planner.stats().successfulMoves)
        assertTrue(planner.stats().totalScore > 0f)
    }

    @Test fun stagnantSpiralHasTenSecondLimitAndReleasesFinger() {
        val planner = ClimbingPlanner()
        val scene = observation(emptyList())
        planner.next(scene, 0L)
        planner.next(scene, 6_000L)

        val timeout = planner.next(scene, 16_000L)!!
        assertEquals("SOLTAR REMOLINO Y COMPROBAR", timeout.phase)
        assertTrue(!timeout.keepTouch)
        assertEquals("OBSERVAR AVANCE", planner.phase())
    }

    @Test fun randomExplorationRunsTwentySecondsAndThenReleasesTouch() {
        val planner = ClimbingPlanner()
        val scene = observation(listOf(TerrainSupport(0.52f, 0.76f, "rock", 0.9f)))
        assertTrue(planner.startRandomExploration(scene, 1_000L))

        val first = planner.next(scene, 1_000L)!!
        assertTrue(first.keepTouch)
        assertEquals("EXPLORACIÓN ALEATORIA", planner.phase())
        assertTrue(first.toX in 0.05f..0.95f)
        assertTrue(first.toY in 0.16f..0.92f)

        val second = planner.next(scene, 1_250L)!!
        assertTrue(second.keepTouch)
        assertTrue(
            kotlin.math.abs(first.toX - second.toX) > 0.0001f ||
                kotlin.math.abs(first.toY - second.toY) > 0.0001f
        )

        val release = planner.next(scene, 21_000L)!!
        assertEquals("SOLTAR EXPLORACIÓN", release.phase)
        assertTrue(!release.keepTouch)
        assertEquals("BUSCAR APOYO", planner.phase())
    }

    @Test fun randomExplorationScoresOnlyConfirmedObservedGain() {
        val planner = ClimbingPlanner()
        val scene = observation(emptyList(), relativeHeight = 0.08f)
        assertTrue(planner.startRandomExploration(scene, 0L))
        planner.next(scene, 0L)
        planner.next(scene.copy(relativeHeight = 0.13f), 250L)
        planner.next(scene.copy(relativeHeight = 0.13f), 500L)
        planner.next(scene.copy(relativeHeight = 0.13f), 20_000L)

        assertTrue(planner.stats().totalScore > 0f)
        assertEquals(1, planner.stats().successfulMoves)
    }

    @Test fun randomExplorationWithoutGainDoesNotDeductPoints() {
        val planner = ClimbingPlanner()
        val scene = observation(emptyList(), relativeHeight = 0.08f)
        assertTrue(planner.startRandomExploration(scene, 0L))
        planner.next(scene, 0L)
        planner.next(scene, 5_000L)
        planner.next(scene, 20_000L)

        assertEquals(0f, planner.stats().totalScore, 0f)
        assertTrue(planner.stats().lastScoreLabel.contains("no se confirmó subida"))
    }

    @Test fun randomExplorationRequiresReliablePlayerAndHammer() {
        val planner = ClimbingPlanner()
        val scene = observation(emptyList()).copy(hammerDetected = false)
        assertTrue(!planner.startRandomExploration(scene, 0L))
        assertEquals("BUSCAR APOYO", planner.phase())
    }

    @Test fun fallCountsAsFailedAttemptAndPlannerKeepsSearching() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.62f, 0.70f, "rock", 0.8f)
        val scene = observation(listOf(support))

        planner.next(scene, 0L)
        planner.next(scene, 800L)
        planner.next(scene, 1600L)
        planner.next(scene, 2400L)
        planner.next(observation(listOf(support), fall = true), 3000L)

        assertEquals(1, planner.stats().failedAttempts)
        assertEquals("BUSCAR APOYO", planner.phase())
    }
}
