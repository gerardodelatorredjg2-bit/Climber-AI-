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
import com.climberai.playback.VideoPointerPoint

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

        fun startVideoSequence(points: List<VideoPointerPoint>): Boolean =
            activeService?.startVideoSequenceInternal(points) ?: false

        fun stopVideoSequence() {
            activeService?.requestStopVideoSequence()
        }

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
    private var videoSequence: List<VideoPointerPoint>? = null
    private var videoSequenceIndex = 1
    private var videoLastPointIndex = 0
    private var videoStroke: GestureDescription.StrokeDescription? = null
    private var videoSequenceRunning = false
    private var videoStopRequested = false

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

    private fun startVideoSequenceInternal(points: List<VideoPointerPoint>): Boolean {
        val prefs = SessionState.prefs(this)
        if (points.size < 2 ||
            !SessionState.isLocked(this) ||
            !SessionState.isCaptureActive(this) ||
            prefs.getString(SessionState.CONTROL_MODE, "ai") != SessionState.VIDEO_MODE ||
            !isTargetForeground() ||
            videoSequenceRunning
        ) return false

        videoSequence = points
        videoSequenceIndex = 1
        videoLastPointIndex = 0
        videoStroke = null
        videoStopRequested = false
        videoSequenceRunning = true
        gestureInFlight = true
        prefs.edit()
            .putString(SessionState.STATUS, "Reproduciendo recorrido del cursor del vídeo…")
            .putInt(SessionState.VIDEO_PLAYBACK_PROGRESS, 0)
            .apply()
        dispatchNextVideoSegment()
        return true
    }

    private fun dispatchNextVideoSegment() {
        val points = videoSequence ?: run {
            finishVideoSequence("Reproducción cancelada: no hay recorrido cargado.")
            return
        }
        val prefs = SessionState.prefs(this)

        if (videoStopRequested || !prefs.getBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false) ||
            !isTargetForeground()
        ) {
            releaseVideoPointer("Reproducción detenida o juego fuera de primer plano.")
            return
        }

        if (videoSequenceIndex >= points.size) {
            finishVideoSequence("Recorrido del vídeo completado.")
            return
        }

        val from = points[videoSequenceIndex - 1]
        val to = points[videoSequenceIndex]
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)

        fun screenX(value: Float) =
            (value.coerceIn(0.02f, 0.98f) * metrics.widthPixels).coerceIn(1f, metrics.widthPixels - 1f)
        fun screenY(value: Float) =
            (value.coerceIn(0.02f, 0.98f) * metrics.heightPixels).coerceIn(1f, metrics.heightPixels - 1f)

        val fromX = screenX(from.x)
        val fromY = screenY(from.y)
        val toX = screenX(to.x)
        val toY = screenY(to.y)
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }
        val duration = (to.timeMs - from.timeMs).coerceIn(60L, 900L)
        val willContinue = videoSequenceIndex < points.lastIndex

        val stroke = try {
            if (Build.VERSION.SDK_INT >= 26) {
                val previous = videoStroke
                if (previous != null && previous.willContinue()) {
                    previous.continueStroke(path, 0L, duration, willContinue)
                } else {
                    GestureDescription.StrokeDescription(path, 0L, duration, willContinue)
                }
            } else {
                GestureDescription.StrokeDescription(path, 0L, duration)
            }
        } catch (_: Exception) {
            finishVideoSequence("Android no pudo continuar el toque del vídeo.")
            return
        }

        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    videoStroke = stroke
                    videoLastPointIndex = videoSequenceIndex
                    prefs.edit()
                        .putInt(SessionState.VIDEO_PLAYBACK_PROGRESS, videoSequenceIndex)
                        .putInt(SessionState.COMPLETED_GESTURES, prefs.getInt(SessionState.COMPLETED_GESTURES, 0) + 1)
                        .putString(
                            SessionState.LAST_GESTURE_RESULT,
                            "Reproducción: tramo del cursor completado " + videoSequenceIndex + "/" + points.lastIndex
                        )
                        .putLong(SessionState.LAST_GESTURE_AT, System.currentTimeMillis())
                        .apply()

                    if (videoStopRequested ||
                        !prefs.getBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false) ||
                        !isTargetForeground()
                    ) {
                        releaseVideoPointer("Reproducción detenida.")
                        return
                    }

                    if (!willContinue) {
                        finishVideoSequence("Recorrido del vídeo completado.")
                        return
                    }

                    videoSequenceIndex++
                    dispatchNextVideoSegment()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    prefs.edit()
                        .putInt(SessionState.CANCELLED_GESTURES, prefs.getInt(SessionState.CANCELLED_GESTURES, 0) + 1)
                        .putString(SessionState.LAST_GESTURE_RESULT, "Android canceló la reproducción del vídeo.")
                        .apply()
                    finishVideoSequence("Android canceló la reproducción. Vuelve al juego y prueba otra vez.")
                }
            },
            mainHandler
        )
        if (accepted) {
            videoStroke = stroke
            prefs.edit()
                .putString(
                    SessionState.LAST_GESTURE_COORDS,
                    "cursor del vídeo " + videoSequenceIndex + "/" + points.lastIndex +
                        ": x=" + (to.x * 100).toInt() + "% y=" + (to.y * 100).toInt() + "%"
                )
                .putString(SessionState.LAST_GESTURE_RESULT, "Android aceptó el siguiente tramo del cursor del vídeo.")
                .apply()
        } else {
            finishVideoSequence("Android rechazó el toque del cursor del vídeo.")
        }
    }

    private fun requestStopVideoSequence() {
        videoStopRequested = true
        if (!videoSequenceRunning) {
            finishVideoSequence("Reproducción detenida.")
        }
    }

    private fun releaseVideoPointer(reason: String) {
        val previous = videoStroke
        if (Build.VERSION.SDK_INT >= 26 && previous != null && previous.willContinue()) {
            val points = videoSequence
            val currentIndex = videoLastPointIndex.coerceIn(0, (points?.lastIndex ?: 0))
            val point = points?.getOrNull(currentIndex)
            if (point != null) {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
                val x = (point.x.coerceIn(0.02f, 0.98f) * metrics.widthPixels).coerceIn(1f, metrics.widthPixels - 1f)
                val y = (point.y.coerceIn(0.02f, 0.98f) * metrics.heightPixels).coerceIn(1f, metrics.heightPixels - 1f)
                val path = Path().apply { moveTo(x, y); lineTo(x, y) }
                try {
                    val release = previous.continueStroke(path, 0L, 60L, false)
                    val accepted = dispatchGesture(
                        GestureDescription.Builder().addStroke(release).build(),
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                finishVideoSequence(reason)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                finishVideoSequence(reason)
                            }
                        },
                        mainHandler
                    )
                    if (accepted) return
                } catch (_: Exception) {
                    // Fall through and clear the playback state.
                }
            }
        }
        finishVideoSequence(reason)
    }

    private fun finishVideoSequence(reason: String) {
        videoSequenceRunning = false
        videoStopRequested = false
        videoSequence = null
        videoSequenceIndex = 1
        videoStroke = null
        gestureInFlight = false
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
            .putString(SessionState.STATUS, reason)
            .apply()
        ClimberCaptureService.refreshNotification(this)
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
        requestStopVideoSequence()
        SessionState.prefs(this).edit()
            .putString(SessionState.LAST_GESTURE_RESULT, "servicio de accesibilidad interrumpido")
            .apply()
    }

    override fun onDestroy() {
        requestStopVideoSequence()
        gestureInFlight = false
        TinyAgent.discardPendingDecision(this)
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
