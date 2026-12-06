package com.climberai.control

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundWindowResolverTest {
    private val game = "com.noodlecake.gettingoverit"

    @Test fun gameRootIsForeground() {
        assertTrue(ForegroundWindowResolver.isTargetForeground(game, game, game))
    }

    @Test fun dismissedShadeCanFallBackToLastRealAppWindow() {
        assertTrue(ForegroundWindowResolver.isTargetForeground(game, null, game))
    }

    @Test fun notificationShadeNeverReceivesGameTouches() {
        assertFalse(
            ForegroundWindowResolver.isTargetForeground(
                game, ForegroundWindowResolver.SYSTEM_UI_PACKAGE, game
            )
        )
    }

    @Test fun anotherAppInFrontBlocksGameTouches() {
        assertFalse(ForegroundWindowResolver.isTargetForeground(game, "com.android.launcher3", game))
    }
}
