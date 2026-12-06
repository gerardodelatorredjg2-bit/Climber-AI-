package com.climberai.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import com.climberai.SessionState
import com.climberai.capture.ClimberCaptureService

class ClimberAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var activeService: ClimberAccessibilityService? = null
            private set

        private val ACTION_DIRECTIONS = arrayOf(
            -1f to -1f, 0f to -1f, 1f to -1f, -1f to 0f,
            1f to 0f, -1f to 1f, 0f to 1f, 1f to 1f
        )

        fun isGameForeground(): Boolean = activeService?.isTargetForeground() == true

        fun performLearnedAction(action: Int): Boolean {
            return activeService?.performActionInternal(action) ?: false
        }
    }

    @Volatile private var lastObservedPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) return

        val prefs = SessionState.prefs(this)
        val awaiting = prefs.getBoolean(SessionState.AWAITING_TARGET, false)
        val locked = prefs.getBoolean(SessionState.LOCKED, false)

        if (awaiting) {
            if (isIgnoredDuringDetection(packageName)) return
            prefs.edit()
                .putBoolean(SessionState.AWAITING_TARGET, false)
                .putString(SessionState.PENDING_PACKAGE, packageName)
                .putString(SessionState.STATUS, "Detectado: $packageName. Confírmalo en la notificación.")
                .apply()
            ClimberCaptureService.refreshNotification(this)
            return
        }

        if (locked) {
            val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
            if (packageName == target) {
                lastObservedPackage = packageName
                return
            }
            // System UI is allowed only for notification actions; gestures are disabled there.
            if (packageName == "com.android.systemui") {
                lastObservedPackage = packageName
                return
            }
            stopLockedSession("Game Lock: se salió del juego ($packageName).")
        }
    }

    private fun isIgnoredDuringDetection(packageName: String): Boolean {
        return packageName == applicationContext.packageName ||
            packageName == "com.android.systemui" ||
            packageName == "com.android.settings" ||
            packageName == "com.android.permissioncontroller" ||
            packageName == "com.google.android.permissioncontroller" ||
            packageName == "com.android.packageinstaller" ||
            packageName.contains("launcher", ignoreCase = true)
    }

    private fun stopLockedSession(reason: String) {
        lastObservedPackage = null
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.AWAITING_TARGET, false)
            .putBoolean(SessionState.LOCKED, false)
            .putBoolean(SessionState.LEARNING, false)
            .putString(SessionState.PENDING_PACKAGE, null)
            .putString(SessionState.TARGET_PACKAGE, null)
            .putString(SessionState.STATUS, reason)
            .apply()
        ClimberCaptureService.requestStop(this, reason)
    }

    private fun isTargetForeground(): Boolean {
        val prefs = SessionState.prefs(this)
        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
        return prefs.getBoolean(SessionState.LOCKED, false) &&
            target != null && lastObservedPackage == target
    }

    private fun performActionInternal(action: Int): Boolean {
        if (action !in ACTION_DIRECTIONS.indices) return false
        val prefs = SessionState.prefs(this)
        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
        if (!prefs.getBoolean(SessionState.LOCKED, false) ||
            !prefs.getBoolean(SessionState.LEARNING, false) ||
            target == null ||
            lastObservedPackage != target
        ) return false

        val direction = ACTION_DIRECTIONS[action]
        val metrics = resources.displayMetrics
        val startX = metrics.widthPixels * 0.50f
        val startY = metrics.heightPixels * 0.68f
        val endX = (startX + direction.first * metrics.widthPixels * 0.20f)
            .coerceIn(2f, metrics.widthPixels - 2f)
        val endY = (startY + direction.second * metrics.heightPixels * 0.20f)
            .coerceIn(2f, metrics.heightPixels - 2f)

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 280))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
