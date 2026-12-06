package com.climberai

import android.content.Context

object SessionState {
    private const val PREFS = "climber_session"
    const val AWAITING_TARGET = "awaiting_target"
    const val PENDING_PACKAGE = "pending_package"
    const val TARGET_PACKAGE = "target_package"
    const val LOCKED = "locked"
    const val LEARNING = "learning"
    const val CAPTURE_ACTIVE = "capture_active"
    const val STATUS = "status"

    fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isLocked(context: Context) = prefs(context).getBoolean(LOCKED, false)
    fun isLearning(context: Context) = prefs(context).getBoolean(LEARNING, false)
    fun isCaptureActive(context: Context) = prefs(context).getBoolean(CAPTURE_ACTIVE, false)
    fun target(context: Context) = prefs(context).getString(TARGET_PACKAGE, null)
}
