package com.climberai.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.climberai.SessionState
import com.climberai.capture.ClimberCaptureService

class ClimberAccessibilityService : AccessibilityService() {
    companion object {
        const val EXPECTED_GAME_PACKAGE = "com.noodlecake.gettingoverit"

        @Volatile var activeService: ClimberAccessibilityService? = null
            private set

        private val ACTION_DIRECTIONS = arrayOf(
            -1f to -1f, 0f to -1f, 1f to -1f, -1f to 0f,
            1f to 0f, -1f to 1f, 0f to 1f, 1f to 1f
        )

        fun isGameForeground(): Boolean = activeService?.isTargetForeground() == true

        fun resetForegroundTracking() {
            activeService?.lastObservedPackage = null
        }

        fun performLearnedAction(action: Int, anchorX: Float? = null, anchorY: Float? = null): Boolean {
            return activeService?.performActionInternal(action, anchorX, anchorY) ?: false
        }
    }

    @Volatile private var lastObservedPackage: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        SessionState.prefs(this).edit()
            .putString(SessionState.STATUS, "Control táctil conectado")
            .apply()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        val prefs = SessionState.prefs(this)
        val awaiting = prefs.getBoolean(SessionState.AWAITING_TARGET, false)
        val locked = prefs.getBoolean(SessionState.LOCKED, false)

        // Keep the foreground package current, including the first event that detects the game.
        if (packageName == EXPECTED_GAME_PACKAGE) {
            lastObservedPackage = packageName
        } else if (packageName == "com.android.systemui" &&
            (locked || prefs.getBoolean(SessionState.START_PENDING, false))
        ) {
            lastObservedPackage = packageName
        }

        if (awaiting) {
            if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
            if (packageName != EXPECTED_GAME_PACKAGE) return

            // Critical: record the game as foreground before returning to the notification flow.
            lastObservedPackage = packageName
            prefs.edit()
                .putBoolean(SessionState.AWAITING_TARGET, false)
                .putString(SessionState.PENDING_PACKAGE, packageName)
                .putString(SessionState.STATUS, "Getting Over It detectado. Confírmalo en la notificación.")
                .apply()
            ClimberCaptureService.refreshNotification(this)
            return
        }

        if (!locked ||
            (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED)
        ) return

        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
        if (packageName == target && target == EXPECTED_GAME_PACKAGE) {
            lastObservedPackage = packageName
            ClimberCaptureService.checkPendingStart(this)
            return
        }
        // Android's notification shade is allowed, but it is never a valid gesture target.
        if (packageName == "com.android.systemui") {
            lastObservedPackage = packageName
            return
        }
        stopLockedSession("Game Lock: se salió de Getting Over It ($packageName).")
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
            target == EXPECTED_GAME_PACKAGE &&
            lastObservedPackage == target
    }

    private fun performActionInternal(action: Int, anchorX: Float?, anchorY: Float?): Boolean {
        if (action !in ACTION_DIRECTIONS.indices) return false
        val prefs = SessionState.prefs(this)
        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
        if (!prefs.getBoolean(SessionState.LOCKED, false) ||
            !prefs.getBoolean(SessionState.LEARNING, false) ||
            target != EXPECTED_GAME_PACKAGE ||
            lastObservedPackage != target
        ) {
            prefs.edit().putString(SessionState.LAST_GESTURE_RESULT, "bloqueado: el juego no está en primer plano").apply()
            return false
        }

        val direction = ACTION_DIRECTIONS[action]
        val metrics = resources.displayMetrics
        val startX = anchorX?.takeIf { it.isFinite() }?.coerceIn(0.08f, 0.92f)
            ?.times(metrics.widthPixels) ?: metrics.widthPixels * 0.50f
        // Keep all touch paths inside the playable area, never on the system bars.
        val startY = anchorY?.takeIf { it.isFinite() }?.coerceIn(0.18f, 0.82f)
            ?.times(metrics.heightPixels) ?: metrics.heightPixels * 0.68f
        val endX = (startX + direction.first * metrics.widthPixels * 0.22f)
            .coerceIn(metrics.widthPixels * 0.08f, metrics.widthPixels * 0.92f)
        val endY = (startY + direction.second * metrics.heightPixels * 0.22f)
            .coerceIn(metrics.heightPixels * 0.16f, metrics.heightPixels * 0.84f)

        prefs.edit().putString(
            SessionState.LAST_GESTURE_COORDS,
            "inicio %.0f%%, %.0f%% → fin %.0f%%, %.0f%%".format(
                startX / metrics.widthPixels * 100f,
                startY / metrics.heightPixels * 100f,
                endX / metrics.widthPixels * 100f,
                endY / metrics.heightPixels * 100f
            )
        ).apply()

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 520))
            .build()

        // Accessibility gestures are dispatched on the main thread even though vision runs on a worker.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { dispatchOnMain(gesture, action) }
            return true
        }
        return dispatchOnMain(gesture, action)
    }

    private fun dispatchOnMain(gesture: GestureDescription, action: Int): Boolean {
        val prefs = SessionState.prefs(this)
        if (!isTargetForeground() || !SessionState.isLearning(this)) {
            prefs.edit().putString(SessionState.LAST_GESTURE_RESULT, "cancelado: el juego dejó de estar activo").apply()
            return false
        }

        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    val completed = prefs.getInt(SessionState.COMPLETED_GESTURES, 0) + 1
                    prefs.edit()
                        .putInt(SessionState.COMPLETED_GESTURES, completed)
                        .putString(SessionState.LAST_GESTURE_RESULT, "gesto completado por Android · acción $action")
                        .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                        .apply()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    val cancelled = prefs.getInt(SessionState.CANCELLED_GESTURES, 0) + 1
                    prefs.edit()
                        .putInt(SessionState.CANCELLED_GESTURES, cancelled)
                        .putString(SessionState.LAST_GESTURE_RESULT, "gesto cancelado por Android · acción $action")
                        .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                        .apply()
                }
            },
            mainHandler
        )
        if (accepted) {
            val count = prefs.getInt(SessionState.GESTURE_COUNT, 0) + 1
            prefs.edit()
                .putInt(SessionState.GESTURE_COUNT, count)
                .putString(SessionState.LAST_GESTURE_RESULT, "aceptado por Android; esperando resultado · acción $action")
                .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                .apply()
        } else {
            prefs.edit().putString(SessionState.LAST_GESTURE_RESULT, "Android rechazó el gesto").apply()
        }
        return accepted
    }

    override fun onInterrupt() {
        SessionState.prefs(this).edit()
            .putString(SessionState.LAST_GESTURE_RESULT, "servicio de accesibilidad interrumpido")
            .apply()
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
