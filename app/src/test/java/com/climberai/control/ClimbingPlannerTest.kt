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

    @Test fun failedAttemptNeverSwitchesIntoDisabledLeftHalf() {
        val planner = ClimbingPlanner()
        val right = TerrainSupport(0.62f, 0.70f, "rock", 0.8f)
        val left = TerrainSupport(0.38f, 0.70f, "rock", 0.8f)
        val scene = observation(listOf(right, left))

        val first = planner.next(scene, 0L)!!
        assertTrue(first.fromX >= TouchRegion.MIN_X)
        assertTrue(first.toX >= TouchRegion.MIN_X)

        planner.next(scene, 800L)
        planner.next(scene, 1600L)
        planner.next(scene, 2400L)
        planner.next(scene, 3000L)
        planner.next(scene, 3800L)
        assertEquals(1, planner.stats().failedAttempts)

        // The left support is filtered out. If it retries, the coordinates
        // must still remain inside the right-hand touch region.
        val second = planner.next(scene, 4000L)
        assertNotNull(second)
        assertTrue(second!!.fromX >= TouchRegion.MIN_X)
        assertTrue(second.toX >= TouchRegion.MIN_X)
        assertTrue(second.toX <= TouchRegion.MAX_X)
    }

    @Test fun leftHalfOnlySupportIsIgnoredRatherThanTapped() {
        val planner = ClimbingPlanner()
        val leftOnly = TerrainSupport(0.38f, 0.70f, "rock", 0.95f)

        assertNull(planner.next(observation(listOf(leftOnly)), 0L))
        assertTrue(planner.status().contains("ningún borde"))
    }

    @Test fun plannerClampsHammerStartIntoRightHandTouchZone() {
        val planner = ClimbingPlanner()
        val support = TerrainSupport(0.72f, 0.70f, "rock", 0.9f)
        val scene = observation(listOf(support)).copy(hammerX = 0.31f)

        val plan = planner.next(scene, 0L)!!
        assertTrue(plan.fromX >= TouchRegion.MIN_X)
        assertTrue(plan.toX in TouchRegion.MIN_X..TouchRegion.MAX_X)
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
        assertTrue(planner.stats().totalScore < 0f)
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

    @Test fun repeatedStagnationTriggersEightSegmentCircularRecoverySweep() {
        val planner = ClimbingPlanner()
        val right = TerrainSupport(0.55f, 0.70f, "rock", 0.9f)
        val left = TerrainSupport(0.69f, 0.70f, "tree", 0.9f)
        val scene = observation(listOf(right, left))

        // First unsuccessful anchor.
        planner.next(scene, 0L)
        planner.next(scene, 800L)
        planner.next(scene, 1600L)
        planner.next(scene, 2400L)
        planner.next(scene, 3000L)
        planner.next(scene, 3800L)
        assertEquals(1, planner.stats().failedAttempts)

        // The alternate side also fails; the planner must then explore a circle.
        planner.next(scene, 4000L)
        planner.next(scene, 4800L)
        planner.next(scene, 5600L)
        planner.next(scene, 6400L)
        planner.next(scene, 7000L)
        val firstSweep = planner.next(scene, 7800L)

        assertNotNull(firstSweep)
        assertTrue(firstSweep!!.phase.startsWith("BARRIDO CIRCULAR"))
        assertEquals("BARRIDO CIRCULAR", planner.phase())
        assertTrue(firstSweep.keepTouch)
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
