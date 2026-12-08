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
import com.climberai.capture.ClimberCaptureService

class ClimberAccessibilityService : AccessibilityService() {
    companion object {
        const val EXPECTED_GAME_PACKAGE = "com.noodlecake.gettingoverit"

        @Volatile var activeService: ClimberAccessibilityService? = null
            private set

        fun isGameForeground(): Boolean = activeService?.isTargetForeground() == true

        fun isGestureInFlight(): Boolean = activeService?.gestureInFlight == true

        fun resetForegroundTracking() {
            activeService?.lastObservedPackage = null
        }

        fun performPlannedTouch(plan: PlannedTouch): Boolean =
            activeService?.performPlannedTouchInternal(plan) ?: false
    }

    @Volatile private var lastObservedPackage: String? = null
    @Volatile private var gestureInFlight = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var aiStroke: GestureDescription.StrokeDescription? = null
    private var aiLastX: Float? = null
    private var aiLastY: Float? = null
    private var releasePointerAfterGesture = false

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
            releaseAiPointer()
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
            releaseAiPointer()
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

    private fun performPlannedTouchInternal(plan: PlannedTouch): Boolean {
        val prefs = SessionState.prefs(this)
        if (!prefs.getBoolean(SessionState.LOCKED, false) ||
            !prefs.getBoolean(SessionState.LEARNING, false) ||
            prefs.getString(SessionState.TARGET_PACKAGE, null) != EXPECTED_GAME_PACKAGE
        ) {
            prefs.edit().putString(SessionState.LAST_GESTURE_RESULT, "control bloqueado: sesión no activa").apply()
            return false
        }
        if (gestureInFlight) return false

        gestureInFlight = true
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { dispatchPlannedTouchOnMain(plan) }
            return true
        }
        return dispatchPlannedTouchOnMain(plan)
    }

    private fun dispatchPlannedTouchOnMain(plan: PlannedTouch): Boolean {
        val prefs = SessionState.prefs(this)
        if (!isTargetForeground() || !SessionState.isLearning(this)) {
            gestureInFlight = false
            releasePointerAfterGesture = false
            releaseAiPointer()
            prefs.edit()
                .putBoolean(SessionState.CLIMB_GESTURE_FAILED, true)
                .putString(SessionState.LAST_GESTURE_RESULT, "toque cancelado: Getting Over It no es la ventana activa")
                .apply()
            return false
        }

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)

        // Gestures are allowed across the full game surface in both directions.
        val startX = aiLastX ?: (plan.fromX.coerceIn(0.04f, 0.96f) * width)
        val startY = aiLastY ?: (plan.fromY.coerceIn(0.16f, 0.92f) * height)
        val endX = (plan.toX.coerceIn(0.04f, 0.96f) * width).coerceIn(1f, width - 1f)
        val endY = (plan.toY.coerceIn(0.16f, 0.92f) * height).coerceIn(1f, height - 1f)

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val duration = plan.durationMs.coerceIn(60L, 900L)
        val canContinue = Build.VERSION.SDK_INT >= 26
        val willContinue = plan.keepTouch && canContinue
        val stroke = try {
            val previous = aiStroke
            if (canContinue && previous != null && previous.willContinue()) {
                previous.continueStroke(path, 0L, duration, willContinue)
            } else {
                GestureDescription.StrokeDescription(path, 0L, duration, willContinue)
            }
        } catch (error: Exception) {
            gestureInFlight = false
            releasePointerAfterGesture = false
            releaseAiPointer()
            prefs.edit()
                .putBoolean(SessionState.CLIMB_GESTURE_FAILED, true)
                .putString(SessionState.LAST_GESTURE_RESULT, "no se pudo crear el toque: ${error.message}")
                .apply()
            return false
        }

        val accepted = dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                    aiLastX = endX
                    aiLastY = endY
                    aiStroke = if (willContinue) stroke else null
                    val shouldRelease = releasePointerAfterGesture && willContinue
                    if (!willContinue) {
                        // The finger has been lifted. The next independent gesture must
                        // begin at the planner's fresh hammer coordinate, not this stale end.
                        aiLastX = null
                        aiLastY = null
                        releasePointerAfterGesture = false
                    }
                    val completed = prefs.getInt(SessionState.COMPLETED_GESTURES, 0) + 1
                    prefs.edit()
                        .putInt(SessionState.COMPLETED_GESTURES, completed)
                        .putString(
                            SessionState.LAST_GESTURE_RESULT,
                            "toque completado · ${plan.phase} · ${if (plan.keepTouch && canContinue) "dedo mantenido" else "dedo soltado"}"
                        )
                        .putString(SessionState.LAST_GESTURE_COORDS, "(${(startX / width * 100).toInt()}%, ${(startY / height * 100).toInt()}) → (${(endX / width * 100).toInt()}%, ${(endY / height * 100).toInt()})")
                        .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                        .apply()
                    if (shouldRelease) {
                        releasePointerAfterGesture = false
                        mainHandler.post { releaseAiPointer() }
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                    aiStroke = null
                    aiLastX = null
                    aiLastY = null
                    releasePointerAfterGesture = false
                    val cancelled = prefs.getInt(SessionState.CANCELLED_GESTURES, 0) + 1
                    prefs.edit()
                        .putInt(SessionState.CANCELLED_GESTURES, cancelled)
                        .putBoolean(SessionState.CLIMB_GESTURE_FAILED, true)
                        .putString(SessionState.LAST_GESTURE_RESULT, "Android canceló el toque · ${plan.phase}")
                        .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                        .apply()
                }
            },
            mainHandler
        )
        if (accepted) {
            prefs.edit()
                .putInt(SessionState.GESTURE_COUNT, prefs.getInt(SessionState.GESTURE_COUNT, 0) + 1)
                .putString(SessionState.LAST_GESTURE_RESULT, "Android aceptó el toque · ${plan.phase}")
                .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                .apply()
        } else {
            gestureInFlight = false
            releasePointerAfterGesture = false
            releaseAiPointer()
            prefs.edit()
                .putBoolean(SessionState.CLIMB_GESTURE_FAILED, true)
                .putString(SessionState.LAST_GESTURE_RESULT, "Android rechazó el toque · ${plan.phase}")
                .apply()
        }
        return accepted
    }

    private fun releaseAiPointer() {
        if (gestureInFlight) {
            // If a drag is already being dispatched, release as soon as its callback arrives.
            releasePointerAfterGesture = true
            return
        }
        val previous = aiStroke
        if (Build.VERSION.SDK_INT < 26 || previous == null || !previous.willContinue()) {
            aiStroke = null
            aiLastX = null
            aiLastY = null
            releasePointerAfterGesture = false
            return
        }
        val x = aiLastX ?: return
        val y = aiLastY ?: return
        val path = Path().apply { moveTo(x, y); lineTo(x, y) }
        val release = try { previous.continueStroke(path, 0L, 70L, false) } catch (_: Exception) {
            aiStroke = null
            aiLastX = null
            aiLastY = null
            return
        }
        gestureInFlight = true
        val accepted = dispatchGesture(
            GestureDescription.Builder().addStroke(release).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                    aiStroke = null
                    aiLastX = null
                    aiLastY = null
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                    aiStroke = null
                    aiLastX = null
                    aiLastY = null
                }
            },
            mainHandler
        )
        if (!accepted) {
            gestureInFlight = false
            aiStroke = null
            aiLastX = null
            aiLastY = null
        }
    }

    override fun onInterrupt() {
        releaseAiPointer()
        SessionState.prefs(this).edit()
            .putString(SessionState.LAST_GESTURE_RESULT, "servicio de accesibilidad interrumpido")
            .apply()
    }

    override fun onDestroy() {
        gestureInFlight = false
        aiStroke = null
        aiLastX = null
        aiLastY = null
        releasePointerAfterGesture = false
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
