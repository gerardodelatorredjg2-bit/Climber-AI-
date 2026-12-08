package com.climberai.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.content.pm.ServiceInfo
import com.climberai.MainActivity
import com.climberai.SessionState
import com.climberai.control.AgentActionReceiver
import com.climberai.control.ClimberAccessibilityService
import com.climberai.vision.SceneAnalyzer
import com.climberai.control.ClimbObservation
import com.climberai.control.ClimbingPlanner
class ClimberCaptureService : Service() {
    companion object {
        private const val CHANNEL_ID = "climber_session"
        private const val NOTIFICATION_ID = 7310
        const val ACTION_START_CAPTURE = "com.climberai.START_CAPTURE"
        const val ACTION_REFRESH = "com.climberai.REFRESH_NOTIFICATION"
        const val ACTION_STOP_CAPTURE = "com.climberai.STOP_CAPTURE"
        const val ACTION_START_COUNTDOWN = "com.climberai.START_COUNTDOWN"
        const val ACTION_CHECK_PENDING_START = "com.climberai.CHECK_PENDING_START"
        const val ACTION_RELOAD_CLIMB_MEMORY = "com.climberai.RELOAD_CLIMB_MEMORY"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun startCapture(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ClimberCaptureService::class.java)
                .setAction(ACTION_START_CAPTURE)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun refreshNotification(context: Context) {
            context.startService(Intent(context, ClimberCaptureService::class.java).setAction(ACTION_REFRESH))
        }

        fun startCountdown(context: Context) {
            context.startService(Intent(context, ClimberCaptureService::class.java).setAction(ACTION_START_COUNTDOWN))
        }

        fun checkPendingStart(context: Context) {
            context.startService(Intent(context, ClimberCaptureService::class.java).setAction(ACTION_CHECK_PENDING_START))
        }

        fun reloadClimbingMemory(context: Context) {
            context.startService(Intent(context, ClimberCaptureService::class.java).setAction(ACTION_RELOAD_CLIMB_MEMORY))
        }

        fun requestStop(context: Context, reason: String) {
            SessionState.prefs(context).edit()
                .putBoolean(SessionState.LEARNING, false)
                .putBoolean(SessionState.START_PENDING, false)
                .putBoolean(SessionState.COUNTDOWN_DONE, false)
                .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                .putBoolean(SessionState.LOCKED, false)
                .putBoolean(SessionState.CAPTURE_ACTIVE, false)
                .putString(SessionState.STATUS, reason)
                .apply()
            context.startService(Intent(context, ClimberCaptureService::class.java).setAction(ACTION_STOP_CAPTURE))
        }
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var lastDecisionAt = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var countdownRemaining = 3
    private var countdownRunnable: Runnable? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var displayManager: DisplayManager? = null
    private var displayListenerRegistered = false
    private var stopping = false
    private val climbingPlanner = ClimbingPlanner()

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                mainHandler.post { resizeCaptureForCurrentDisplay() }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CAPTURE -> beginCapture(intent)
            ACTION_STOP_CAPTURE -> stopCapture()
            ACTION_REFRESH -> updateNotification()
            ACTION_START_COUNTDOWN -> beginStartCountdown()
            ACTION_CHECK_PENDING_START -> maybeActivatePendingLearning()
            ACTION_RELOAD_CLIMB_MEMORY -> restorePlannerMemory()
        }
        return START_NOT_STICKY
    }

    private fun beginCapture(intent: Intent) {
        stopping = false
        createNotificationChannel()
        startAsForeground(buildNotification())
        if (projection != null) stopProjection()

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA) ?: run {
            stopSelf()
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, resultData)
        val activeProjection = projection ?: run {
            stopSelf()
            return
        }

        activeProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // Ignore a callback from an older projection being replaced, and preserve
                // explicit stop reasons from the app's own stop action.
                if (stopping || projection !== activeProjection) return
                SessionState.prefs(this@ClimberCaptureService).edit()
                    .putBoolean(SessionState.AWAITING_TARGET, false)
                    .putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.START_PENDING, false)
                    .putBoolean(SessionState.COUNTDOWN_DONE, false)
                    .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                    .putBoolean(SessionState.LOCKED, false)
                    .putBoolean(SessionState.CAPTURE_ACTIVE, false)
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putString(SessionState.TARGET_PACKAGE, null)
                    .putString(SessionState.STATUS, "Android detuvo la captura de pantalla. Pulsa «Activar visión» para autorizarla otra vez.")
                    .apply()
                projection = null
                stopCapture()
            }
        }, Handler(mainLooper))

        SceneAnalyzer.reset()
        climbingPlanner.reset()
        restorePlannerMemory()
        lastDecisionAt = 0L

        val displayMetrics = currentDisplayMetrics()
        val size = CaptureGeometry.scaledSize(displayMetrics.widthPixels, displayMetrics.heightPixels)

        worker = HandlerThread("ClimberVision").also { it.start() }
        workerHandler = Handler(worker!!.looper)
        captureWidth = size.width
        captureHeight = size.height
        imageReader = createImageReader(captureWidth, captureHeight)

        virtualDisplay = activeProjection.createVirtualDisplay(
            "Climber AI live screen",
            captureWidth,
            captureHeight,
            displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            workerHandler
        )
        displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        if (!displayListenerRegistered) {
            displayManager?.registerDisplayListener(displayListener, mainHandler)
            displayListenerRegistered = true
        }
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.CAPTURE_ACTIVE, true)
            .putString(SessionState.CAPTURE_SIZE, "${captureWidth}×${captureHeight} (${CaptureGeometry.orientationLabel(captureWidth, captureHeight)})")
            .putString(SessionState.STATUS, "Visión en directo activa · ${CaptureGeometry.orientationLabel(captureWidth, captureHeight)}")
            .apply()
        updateNotification()
    }

    private fun currentDisplayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        return metrics
    }

    private fun createImageReader(width: Int, height: Int): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).also { reader ->
            reader.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (_: Exception) { null }
                if (image != null) image.use { frame -> processFrame(frame) }
            }, workerHandler)
        }
    }

    /** Rebuild the buffer when the user rotates from the app's portrait UI into the landscape game. */
    private fun resizeCaptureForCurrentDisplay() {
        if (projection == null || virtualDisplay == null || workerHandler == null) return
        val metrics = try { currentDisplayMetrics() } catch (_: Exception) { return }
        val size = CaptureGeometry.scaledSize(metrics.widthPixels, metrics.heightPixels)
        if (size.width == captureWidth && size.height == captureHeight) return

        val replacement = try {
            createImageReader(size.width, size.height)
        } catch (error: Exception) {
            SessionState.prefs(this).edit()
                .putString(SessionState.STATUS, "No se pudo redimensionar la captura: ${error.message}")
                .apply()
            return
        }
        val previous = imageReader
        try {
            virtualDisplay?.resize(size.width, size.height, metrics.densityDpi)
            virtualDisplay?.setSurface(replacement.surface)
            imageReader = replacement
            captureWidth = size.width
            captureHeight = size.height
            previous?.setOnImageAvailableListener(null, null)
            previous?.close()
            SceneAnalyzer.reset()
            climbingPlanner.reset()
            lastDecisionAt = 0L
            SessionState.prefs(this).edit()
                .putString(SessionState.CAPTURE_SIZE, "${captureWidth}×${captureHeight} (${CaptureGeometry.orientationLabel(captureWidth, captureHeight)})")
                .putString(SessionState.STATUS, "Captura ajustada a ${CaptureGeometry.orientationLabel(captureWidth, captureHeight)}")
                .apply()
            updateNotification()
        } catch (error: Exception) {
            try { replacement.setOnImageAvailableListener(null, null); replacement.close() } catch (_: Exception) {}
            SessionState.prefs(this).edit()
                .putString(SessionState.STATUS, "Error al cambiar orientación de captura: ${error.message}")
                .apply()
        }
    }

    private fun beginStartCountdown() {
        countdownRunnable?.let { mainHandler.removeCallbacks(it) }
        countdownRemaining = 3
        runCountdownStep()
    }

    private fun runCountdownStep() {
        val prefs = SessionState.prefs(this)
        if (!prefs.getBoolean(SessionState.LOCKED, false) ||
            !prefs.getBoolean(SessionState.START_PENDING, false)
        ) return

        if (countdownRemaining > 0) {
            prefs.edit()
                .putInt(SessionState.COUNTDOWN_REMAINING, countdownRemaining)
                .putString(SessionState.STATUS, "Cuenta atrás: $countdownRemaining…")
                .apply()
            updateNotification()
            countdownRemaining--
            countdownRunnable = Runnable { runCountdownStep() }
            mainHandler.postDelayed(countdownRunnable!!, 1000L)
        } else {
            prefs.edit()
                .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                .putBoolean(SessionState.COUNTDOWN_DONE, true)
                .putString(SessionState.STATUS, "Cuenta atrás completada. Esperando a que el juego esté en primer plano.")
                .apply()
            updateNotification()
            pollPendingStart()
        }
    }

    private fun pollPendingStart() {
        maybeActivatePendingLearning()
        val prefs = SessionState.prefs(this)
        if (prefs.getBoolean(SessionState.LOCKED, false) &&
            prefs.getBoolean(SessionState.START_PENDING, false) &&
            prefs.getBoolean(SessionState.COUNTDOWN_DONE, false)
        ) {
            countdownRunnable = Runnable { pollPendingStart() }
            mainHandler.postDelayed(countdownRunnable!!, 500L)
        }
    }

    private fun maybeActivatePendingLearning() {
        val prefs = SessionState.prefs(this)
        if (!prefs.getBoolean(SessionState.LOCKED, false) ||
            !prefs.getBoolean(SessionState.START_PENDING, false) ||
            !prefs.getBoolean(SessionState.COUNTDOWN_DONE, false)
        ) return

        // Never start while the notification shade or another app is still in front.
        if (!ClimberAccessibilityService.isGameForeground()) return

        prefs.edit()
            .putBoolean(SessionState.START_PENDING, false)
            .putBoolean(SessionState.LEARNING, true)
            .putString(SessionState.STATUS, "Control de escalada activo · buscando apoyo cercano.")
            .putString(SessionState.LAST_GESTURE_RESULT, "inicio seguro completado; buscando primer apoyo")
            .apply()
        climbingPlanner.reset()
        SceneAnalyzer.reset()
        updateNotification()
    }

    private fun restorePlannerMemory() {
        val prefs = SessionState.prefs(this)
        climbingPlanner.restoreTotalScore(prefs.getFloat(SessionState.CLIMB_TOTAL_SCORE, 0f))
        climbingPlanner.restoreSupportBias(prefs.getString(SessionState.CLIMB_SUPPORT_BIAS, null))
        climbingPlanner.restoreBestRelativeHeight(prefs.getFloat(SessionState.CLIMB_BEST_HEIGHT, 0f))
        climbingPlanner.restoreLastOutcome(
            prefs.getFloat(SessionState.CLIMB_LAST_SCORE, 0f),
            prefs.getString(SessionState.CLIMB_LAST_SCORE_LABEL, null)
        )
    }

    private fun processFrame(image: android.media.Image) {
        if (!SessionState.isLocked(this) ||
            !SessionState.isLearning(this) ||
            !ClimberAccessibilityService.isGameForeground()
        ) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastDecisionAt < FrameCadence.ANALYSIS_INTERVAL_MS) return
        lastDecisionAt = now

        val analysis = try { SceneAnalyzer.analyze(image, now) } catch (error: Exception) {
            SessionState.prefs(this).edit()
                .putString(SessionState.SCENE_STATUS, "Error al analizar la escena: ${error.message}")
                .apply()
            return
        }

        val prefs = SessionState.prefs(this)
        val player = if (analysis.playerDetected) {
            (if (analysis.potDetected) "caldero detectado" else "personaje estimado") +
                " · ${(analysis.playerConfidence * 100).toInt()}% · x=${(analysis.playerX * 100).toInt()} y=${(analysis.playerY * 100).toInt()}"
        } else "sin detección fiable"
        val hammer = if (analysis.hammerDetected) {
            "punta estimada · ${(analysis.hammerConfidence * 100).toInt()}% · ${analysis.hammerAngle.toInt()}° · x=${(analysis.hammerX * 100).toInt()} y=${(analysis.hammerY * 100).toInt()}"
        } else "punta no confirmada"
        val nearestSupport = analysis.supports.minByOrNull {
            kotlin.math.hypot((it.x - analysis.playerX) * 1.45f, it.y - analysis.playerY)
        }
        val supportCounts = analysis.supports.groupingBy { it.kind }.eachCount()
        val support = if (nearestSupport != null) {
            "${analysis.supports.size} bordes alcanzables · árboles ${supportCounts["tree"] ?: 0}, ramas ${supportCounts["branch"] ?: 0}, madera ${supportCounts["wood"] ?: 0}, roca ${supportCounts["rock"] ?: 0} · más cercano: ${nearestSupport.kind} x=${(nearestSupport.x * 100).toInt()} y=${(nearestSupport.y * 100).toInt()}"
        } else "ningún suelo/roca/rama fiable al alcance"
        val plannerStats = climbingPlanner.stats()

        prefs.edit()
            .putString(SessionState.SCENE_STATUS, analysis.description)
            .putString(SessionState.SCENE_PLAYER, player)
            .putString(SessionState.SCENE_HAMMER, hammer)
            .putString(SessionState.SCENE_SUPPORT, support)
            .putString(SessionState.SCENE_ORIENTATION, analysis.orientation)
            .putFloat(SessionState.SCENE_REWARD, analysis.reward)
            .putFloat(SessionState.SCENE_HEIGHT, analysis.relativeHeight)
            .putString(SessionState.SCENE_POT, if (analysis.potDetected) "sí" else "estimado")
            .putString(SessionState.CLIMB_PHASE, climbingPlanner.phase())
            .putString(SessionState.CLIMB_STATUS, climbingPlanner.status())
            .putInt(SessionState.CLIMB_ATTEMPTS, plannerStats.attempts)
            .putInt(SessionState.CLIMB_SUCCESSES, plannerStats.successfulMoves)
            .putInt(SessionState.CLIMB_FAILURES, plannerStats.failedAttempts)
            .putFloat(SessionState.CLIMB_TOTAL_SCORE, plannerStats.totalScore)
            .putFloat(SessionState.CLIMB_LAST_SCORE, plannerStats.lastScoreChange)
            .putString(SessionState.CLIMB_LAST_SCORE_LABEL, plannerStats.lastScoreLabel)
            .putInt(SessionState.CLIMB_LEVEL, plannerStats.level)
            .putInt(SessionState.FRAME_COUNT, prefs.getInt(SessionState.FRAME_COUNT, 0) + 1)
            .apply()

        if (prefs.getBoolean(SessionState.CLIMB_GESTURE_FAILED, false)) {
            prefs.edit().putBoolean(SessionState.CLIMB_GESTURE_FAILED, false).apply()
            climbingPlanner.onGestureRejected("Android canceló el toque anterior")
        }
        if (ClimberAccessibilityService.isGestureInFlight()) return

        val observation = ClimbObservation(
            playerDetected = analysis.playerDetected,
            playerX = analysis.playerX,
            playerY = analysis.playerY,
            playerConfidence = analysis.playerConfidence,
            hammerDetected = analysis.hammerDetected,
            hammerX = analysis.hammerX,
            hammerY = analysis.hammerY,
            supports = analysis.supports,
            relativeHeight = analysis.relativeHeight,
            verticalDelta = analysis.verticalDelta,
            fallDetected = analysis.fallDetected
        )
        if (prefs.getBoolean(SessionState.RANDOM_EXPLORATION_REQUESTED, false) &&
            analysis.playerDetected && analysis.hammerDetected &&
            climbingPlanner.startRandomExploration(observation, now)
        ) {
            prefs.edit()
                .putBoolean(SessionState.RANDOM_EXPLORATION_REQUESTED, false)
                .putString(SessionState.CLIMB_PHASE, climbingPlanner.phase())
                .putString(SessionState.CLIMB_STATUS, climbingPlanner.status())
                .apply()
        }
        val plan = climbingPlanner.next(observation, now)
        if (plan != null) {
            val accepted = ClimberAccessibilityService.performPlannedTouch(plan)
            if (!accepted) {
                climbingPlanner.onGestureRejected("el servicio de accesibilidad no aceptó la orden")
            }
            prefs.edit()
                .putString(SessionState.LAST_GESTURE_RESULT, if (accepted) "plan enviado · ${plan.phase}" else "plan no enviado · ${plan.phase}")
                .apply()
        }
        val updated = climbingPlanner.stats()
        prefs.edit()
            .putString(SessionState.CLIMB_PHASE, climbingPlanner.phase())
            .putString(SessionState.CLIMB_STATUS, climbingPlanner.status())
            .putInt(SessionState.CLIMB_ATTEMPTS, updated.attempts)
            .putInt(SessionState.CLIMB_SUCCESSES, updated.successfulMoves)
            .putInt(SessionState.CLIMB_FAILURES, updated.failedAttempts)
            .putFloat(SessionState.CLIMB_TOTAL_SCORE, updated.totalScore)
            .putString(SessionState.CLIMB_SUPPORT_BIAS, climbingPlanner.exportSupportBias())
            .putFloat(SessionState.CLIMB_LAST_SCORE, updated.lastScoreChange)
            .putString(SessionState.CLIMB_LAST_SCORE_LABEL, updated.lastScoreLabel)
            .putFloat(SessionState.CLIMB_BEST_HEIGHT, updated.bestRelativeHeight)
            .putInt(SessionState.CLIMB_LEVEL, updated.level)
            .apply()
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Climber AI session",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Estado de captura, entrenamiento y bloqueo del juego"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val prefs = SessionState.prefs(this)
        val pending = prefs.getString(SessionState.PENDING_PACKAGE, null)
        val target = prefs.getString(SessionState.TARGET_PACKAGE, null)
        val learning = prefs.getBoolean(SessionState.LEARNING, false)
        val locked = prefs.getBoolean(SessionState.LOCKED, false)
        val status = prefs.getString(SessionState.STATUS, "Listo") ?: "Listo"

        val openApp = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Climber AI")
            .setContentText(
                when {
                    pending != null -> "Detectado $pending · confirma para desbloquear"
                    locked && prefs.getBoolean(SessionState.START_PENDING, false) -> status
                    locked && learning -> "Control de escalada activo en $target"
                    locked -> "Juego bloqueado: $target · aprendizaje pausado"
                    else -> status
                }
            )
            .setStyle(Notification.BigTextStyle().bigText(status))
            .setContentIntent(openApp)
            .setOngoing(projection != null)
            .setOnlyAlertOnce(true)

        if (pending != null) {
            builder.addAction(action("Confirmar juego", AgentActionReceiver.ACTION_CONFIRM_TARGET, 2))
            builder.addAction(action("Cancelar", AgentActionReceiver.ACTION_CANCEL_TARGET, 3))
        } else if (locked && prefs.getBoolean(SessionState.START_PENDING, false)) {
            // The safe-start countdown has no touch actions until the game is in front.
        } else if (locked) {
            if (learning) builder.addAction(action("Pausar", AgentActionReceiver.ACTION_PAUSE, 6))
            else builder.addAction(action("Iniciar IA", AgentActionReceiver.ACTION_START_LEARNING, 7))
        }
        builder.addAction(action("Detener", AgentActionReceiver.ACTION_STOP, 8))
        return builder.build()
    }

    private fun action(label: String, action: String, requestCode: Int): Notification.Action {
        val pendingIntent = PendingIntent.getBroadcast(
            this, requestCode,
            Intent(this, AgentActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_play),
            label,
            pendingIntent
        ).build()
    }

    private fun updateNotification() {
        if (projection == null) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    private fun stopProjection() {
        if (displayListenerRegistered) {
            try { displayManager?.unregisterDisplayListener(displayListener) } catch (_: Exception) {}
            displayListenerRegistered = false
        }
        displayManager = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        val oldProjection = projection
        projection = null
        try { oldProjection?.stop() } catch (_: Exception) {}
        worker?.quitSafely()
        worker = null
        workerHandler = null
        captureWidth = 0
        captureHeight = 0
    }

    private fun stopCapture() {
        if (stopping) return
        stopping = true
        countdownRunnable?.let { mainHandler.removeCallbacks(it) }
        countdownRunnable = null
        stopProjection()
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.CAPTURE_ACTIVE, false)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.RANDOM_EXPLORATION_REQUESTED, false)
            .apply()
        countdownRunnable?.let { mainHandler.removeCallbacks(it) }
        countdownRunnable = null
        stopProjection()
        super.onDestroy()
    }
}
