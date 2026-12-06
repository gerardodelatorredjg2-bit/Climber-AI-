package com.climberai.control

/** Resolves the game window without letting a dismissed SystemUI shade erase the app below it. */
object ForegroundWindowResolver {
    const val SYSTEM_UI_PACKAGE = "com.android.systemui"

    fun isTargetForeground(
        targetPackage: String,
        activeRootPackage: String?,
        lastForegroundAppPackage: String?
    ): Boolean {
        if (activeRootPackage == SYSTEM_UI_PACKAGE) return false
        if (activeRootPackage != null) return activeRootPackage == targetPackage
        return lastForegroundAppPackage == targetPackage
    }
}
