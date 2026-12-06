package com.climberai.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.climberai.SessionState
import com.climberai.learning.TinyAgent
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

        fun isGestureInFlight(): Boolean = activeService?.gestureInFlight == true

        fun resetForegroundTracking() {
            activeService?.lastObservedPackage = null
        }

        fun performLearnedAction(action: Int, anchorX: Float? = null, anchorY: Float? = null): Boolean {
            return activeService?.performActionInternal(action, anchorX, anchorY) ?: false
        }
    }

    @Volatile private var lastObservedPackage: String? = null
    @Volatile private var gestureInFlight = false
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
        prefs.edit()
            .putString(SessionState.LAST_ACCESSIBILITY_PACKAGE, packageName)
            .putInt(
                SessionState.ACCESSIBILITY_EVENT_COUNT,
                prefs.getInt(SessionState.ACCESSIBILITY_EVENT_COUNT, 0) + 1
            )
            .apply()

        val isWindowState = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val isWindowsChanged = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        val awaiting = prefs.getBoolean(SessionState.AWAITING_TARGET, false)
        val locked = prefs.getBoolean(SessionState.LOCKED, false)
        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)

        // SystemUI owns the notification shade. It is an overlay, not a replacement for
        // the underlying game activity. Preserve the last real app window across it.
        if (isWindowState && packageName != "com.android.systemui") {
            lastObservedPackage = packageName
            prefs.edit()
                .putString(SessionState.ACTIVE_WINDOW_PACKAGE, packageName)
                .putString(SessionState.LAST_FOREGROUND_APP, packageName)
                .apply()
        }

        if (awaiting) {
            if (!isWindowState || packageName != EXPECTED_GAME_PACKAGE) return

            lastObservedPackage = packageName
            prefs.edit()
                .putBoolean(SessionState.AWAITING_TARGET, false)
                .putString(SessionState.PENDING_PACKAGE, packageName)
                .putString(SessionState.STATUS, "Getting Over It detectado. Confírmalo en la notificación.")
                .apply()
            ClimberCaptureService.refreshNotification(this)
            return
        }

        if (!locked) return

        if (isWindowState && packageName == "com.android.systemui") {
            prefs.edit()
                .putString(SessionState.ACTIVE_WINDOW_PACKAGE, packageName)
                .putString(SessionState.STATUS, "Panel de Android abierto; esperando a que vuelva el juego.")
                .apply()
            return
        }

        if (isWindowState && packageName == target && target == EXPECTED_GAME_PACKAGE) {
            lastObservedPackage = packageName
            prefs.edit()
                .putString(SessionState.ACTIVE_WINDOW_PACKAGE, packageName)
                .putString(SessionState.STATUS, "Getting Over It está activo.")
                .apply()
            ClimberCaptureService.checkPendingStart(this)
            return
        }

        // TYPE_WINDOWS_CHANGED can describe an overlay appearing/disappearing. Inspect
        // the active root but do not replace the underlying app identity with SystemUI.
        if (isWindowsChanged) {
            val rootPackage = try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
            if (rootPackage != null) {
                prefs.edit().putString(SessionState.ACTIVE_WINDOW_PACKAGE, rootPackage).apply()
                if (rootPackage != "com.android.systemui") {
                    lastObservedPackage = rootPackage
                }
                if (rootPackage == target && target == EXPECTED_GAME_PACKAGE) {
                    ClimberCaptureService.checkPendingStart(this)
                }
            }
        } else if (isWindowState && packageName != "com.android.systemui") {
            prefs.edit()
                .putString(SessionState.ACTIVE_WINDOW_PACKAGE, packageName)
                .putString(SessionState.STATUS, "Control pausado: $packageName está delante. Vuelve a Getting Over It.")
                .apply()
        }
    }

    private fun isTargetForeground(): Boolean {
        val prefs = SessionState.prefs(this)
        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
        if (!prefs.getBoolean(SessionState.LOCKED, false) || target != EXPECTED_GAME_PACKAGE) {
            return false
        }

        val activePackage = try {
            rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            null
        }

        val lastForegroundApp = prefs.getString(SessionState.LAST_FOREGROUND_APP, lastObservedPackage)
        val isForeground = ForegroundWindowResolver.isTargetForeground(
            targetPackage = target,
            activeRootPackage = activePackage,
            lastForegroundAppPackage = lastForegroundApp
        )

        prefs.edit()
            .putString(
                SessionState.ACTIVE_WINDOW_PACKAGE,
                activePackage ?: "sin raíz activa; última app: ${lastForegroundApp ?: "desconocida"}"
            )
            .apply()

        if (isForeground) {
            lastObservedPackage = target
            return true
        }

        // Keep the visible status useful when Android reports a different or missing root.
        val waitReason = when {
            activePackage == ForegroundWindowResolver.SYSTEM_UI_PACKAGE ->
                "El panel de notificaciones sigue delante; esperando que se cierre."
            activePackage != null ->
                "Android informa que la ventana activa es $activePackage, no Getting Over It."
            lastForegroundApp == target ->
                "Android no informa la raíz activa; se conserva el último evento del juego y se reintentará."
            else ->
                "No llega un evento de ventana de Getting Over It. Última aplicación: ${lastForegroundApp ?: "desconocida"}."
        }
        prefs.edit().putString(SessionState.STATUS, waitReason).apply()

        // A known different root or the open notification shade blocks all game gestures.
        if (activePackage != null) lastObservedPackage = activePackage
        return false
    }

    private fun performActionInternal(action: Int, anchorX: Float?, anchorY: Float?): Boolean {
        if (action !in ACTION_DIRECTIONS.indices) return false
        val prefs = SessionState.prefs(this)
        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
        if (!prefs.getBoolean(SessionState.LOCKED, false) ||
            !prefs.getBoolean(SessionState.LEARNING, false) ||
            target != EXPECTED_GAME_PACKAGE ||
            !isTargetForeground()
        ) {
            prefs.edit().putString(SessionState.LAST_GESTURE_RESULT, "bloqueado: el juego no está en primer plano").apply()
            return false
        }
        if (gestureInFlight) {
            prefs.edit().putString(SessionState.LAST_GESTURE_RESULT, "esperando a que termine el gesto anterior").apply()
            return false
        }

        val direction = ACTION_DIRECTIONS[action]
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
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

        // Prevent overlapping gestures while a previous accessibility callback is pending.
        gestureInFlight = true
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
            gestureInFlight = false
            TinyAgent.discardPendingDecision(this)
            prefs.edit().putString(SessionState.LAST_GESTURE_RESULT, "cancelado: el juego dejó de estar activo").apply()
            return false
        }

        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                    TinyAgent.commitPendingDecision(this@ClimberAccessibilityService)
                    val completed = prefs.getInt(SessionState.COMPLETED_GESTURES, 0) + 1
                    prefs.edit()
                        .putInt(SessionState.COMPLETED_GESTURES, completed)
                        .putString(SessionState.LAST_GESTURE_RESULT, "Android terminó el gesto · falta comprobar movimiento")
                        .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                        .apply()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                    TinyAgent.discardPendingDecision(this@ClimberAccessibilityService)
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
            gestureInFlight = false
            TinyAgent.discardPendingDecision(this)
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
        gestureInFlight = false
        TinyAgent.discardPendingDecision(this)
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
