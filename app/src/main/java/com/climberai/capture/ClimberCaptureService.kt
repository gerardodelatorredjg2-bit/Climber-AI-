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
import com.climberai.learning.TinyAgent
import com.climberai.playback.VideoActionSequence
import com.climberai.vision.FrameEncoder
import com.climberai.vision.SceneAnalyzer

class ClimberCaptureService : Service() {
    companion object {
        private const val CHANNEL_ID = "climber_session"
        private const val NOTIFICATION_ID = 7310
        const val ACTION_START_CAPTURE = "com.climberai.START_CAPTURE"
        const val ACTION_REFRESH = "com.climberai.REFRESH_NOTIFICATION"
        const val ACTION_STOP_CAPTURE = "com.climberai.STOP_CAPTURE"
        const val ACTION_START_COUNTDOWN = "com.climberai.START_COUNTDOWN"
        const val ACTION_CHECK_PENDING_START = "com.climberai.CHECK_PENDING_START"
        const val ACTION_START_VIDEO_PLAYBACK = "com.climberai.START_VIDEO_PLAYBACK"
        const val ACTION_STOP_VIDEO_PLAYBACK = "com.climberai.STOP_VIDEO_PLAYBACK"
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

        fun startVideoPlayback(context: Context) {
            context.startService(Intent(context, ClimberCaptureService::class.java).setAction(ACTION_START_VIDEO_PLAYBACK))
        }

        fun stopVideoPlayback(context: Context) {
            context.startService(Intent(context, ClimberCaptureService::class.java).setAction(ACTION_STOP_VIDEO_PLAYBACK))
        }

        fun requestStop(context: Context, reason: String) {
            SessionState.prefs(context).edit()
                .putBoolean(SessionState.LEARNING, false)
                .putBoolean(SessionState.START_PENDING, false)
                .putBoolean(SessionState.COUNTDOWN_DONE, false)
                .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                .putBoolean(SessionState.VIDEO_PLAYBACK_READY, false)
                .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
                .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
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
    private var videoCountdownRemaining = 3
    private var videoCountdownRunnable: Runnable? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var displayManager: DisplayManager? = null
    private var displayListenerRegistered = false
    private var stopping = false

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
            ACTION_START_VIDEO_PLAYBACK -> beginVideoPlayback()
            ACTION_STOP_VIDEO_PLAYBACK -> stopVideoPlayback("Reproducción detenida por el usuario.")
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
                    .putBoolean(SessionState.VIDEO_PLAYBACK_READY, false)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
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

        FrameEncoder.reset()
        SceneAnalyzer.reset()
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
            FrameEncoder.reset()
            SceneAnalyzer.reset()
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
            .putString(SessionState.STATUS, "Getting Over It en primer plano: aprendizaje activo.")
            .putString(SessionState.LAST_GESTURE_RESULT, "inicio seguro completado; esperando el primer gesto")
            .apply()
        updateNotification()
    }

    private fun beginVideoPlayback() {
        val prefs = SessionState.prefs(this)
        if (!SessionState.isCaptureActive(this) ||
            !SessionState.isLocked(this) ||
            prefs.getString(SessionState.CONTROL_MODE, "ai") != SessionState.VIDEO_MODE
        ) {
            prefs.edit()
                .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
                .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
                .putString(SessionState.STATUS, "Para reproducir el vídeo, activa la captura, detecta Getting Over It y confirma el juego.")
                .apply()
            updateNotification()
            return
        }
        if (prefs.getBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false) ||
            prefs.getBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
        ) return

        videoCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        videoCountdownRemaining = 3
        prefs.edit()
            .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, true)
            .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
            .putBoolean(SessionState.LEARNING, false)
            .putInt(SessionState.VIDEO_PLAYBACK_PROGRESS, 0)
            .putString(SessionState.STATUS, "Modo vídeo preparado. Abriendo el juego y esperando el primer plano…")
            .apply()
        updateNotification()
        checkVideoPlaybackStart()
    }

    private fun checkVideoPlaybackStart() {
        val prefs = SessionState.prefs(this)
        if (!prefs.getBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)) return

        if (!ClimberAccessibilityService.isGameForeground()) {
            prefs.edit()
                .putString(SessionState.STATUS, "Esperando a que Getting Over It esté visible para iniciar la ruta del vídeo.")
                .apply()
            updateNotification()
            videoCountdownRunnable = Runnable { checkVideoPlaybackStart() }
            mainHandler.postDelayed(videoCountdownRunnable!!, 500L)
            return
        }

        if (videoCountdownRemaining > 0) {
            prefs.edit()
                .putString(SessionState.STATUS, "Reproducción del vídeo en " + videoCountdownRemaining + "…")
                .apply()
            updateNotification()
            videoCountdownRemaining--
            videoCountdownRunnable = Runnable { checkVideoPlaybackStart() }
            mainHandler.postDelayed(videoCountdownRunnable!!, 1000L)
            return
        }

        prefs.edit()
            .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, true)
            .putInt(SessionState.VIDEO_PLAYBACK_PROGRESS, 0)
            .putString(SessionState.STATUS, "Reproduciendo recorrido del cursor del vídeo (59 s).")
            .apply()
        updateNotification()

        val started = ClimberAccessibilityService.startVideoSequence(VideoActionSequence.points)
        if (!started) {
            prefs.edit()
                .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
                .putString(SessionState.STATUS, "No se pudo iniciar el recorrido. Comprueba que el juego siga delante y que el control táctil esté activo.")
                .apply()
            updateNotification()
        }
    }

    private fun stopVideoPlayback(reason: String) {
        videoCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        videoCountdownRunnable = null
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
            .putString(SessionState.STATUS, reason)
            .apply()
        ClimberAccessibilityService.stopVideoSequence()
        updateNotification()
    }

    private fun processFrame(image: android.media.Image) {
        if (!SessionState.isLocked(this) ||
            !SessionState.isLearning(this) ||
            !ClimberAccessibilityService.isGameForeground() ||
            ClimberAccessibilityService.isGestureInFlight()
        ) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastDecisionAt < 850L) return
        lastDecisionAt = now

        val analysis = try { SceneAnalyzer.analyze(image, now) } catch (_: Exception) { null }
        if (analysis != null) {
            val prefs = SessionState.prefs(this)
            val player = if (analysis.playerDetected) {
                "detectado · " + (analysis.playerConfidence * 100).toInt() + "% · x=" + (analysis.playerX * 100).toInt() + " y=" + (analysis.playerY * 100).toInt()
            } else "buscando"
            val hammer = if (analysis.hammerDetected) {
                "estimado · " + (analysis.hammerConfidence * 100).toInt() + "% · " + analysis.hammerAngle.toInt() + "° · x=" + (analysis.hammerX * 100).toInt() + " y=" + (analysis.hammerY * 100).toInt()
            } else "sin confirmar"
            val support = if (analysis.platformDetected) {
                "plataforma estimada · y=" + (analysis.platformY * 100).toInt() + "%"
            } else if (analysis.cliffRisk) "posible borde / precipicio" else "sin apoyo confirmado"
            prefs.edit()
                .putString(SessionState.SCENE_STATUS, analysis.description)
                .putString(SessionState.SCENE_PLAYER, player)
                .putString(SessionState.SCENE_HAMMER, hammer)
                .putString(SessionState.SCENE_SUPPORT, support)
                .putString(SessionState.SCENE_ORIENTATION, analysis.orientation)
                .putFloat(SessionState.SCENE_REWARD, analysis.reward)
                .putInt(SessionState.FRAME_COUNT, prefs.getInt(SessionState.FRAME_COUNT, 0) + 1)
                .apply()
            if (analysis.reward != 0f) TinyAgent.reward(this, analysis.reward)
        }

        val features = try { FrameEncoder.encode(image) } catch (_: Exception) { return }
        val action = TinyAgent.initialize(this).chooseAction(features)
        // The heuristic hammer-tip detector is not reliable enough to place touches yet.
        // On the known opening scene, 50%,68% is near the visible hammer head.
        val dispatched = ClimberAccessibilityService.performLearnedAction(action)
        if (!dispatched) {
            TinyAgent.discardPendingDecision(this)
            SessionState.prefs(this).edit()
                .putString(SessionState.LAST_GESTURE_RESULT, "gesto no enviado; esta decisión no se guardó como experiencia")
                .apply()
        }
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
                    locked && prefs.getBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false) -> status
                    locked && prefs.getBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false) -> status
                    locked && prefs.getBoolean(SessionState.VIDEO_PLAYBACK_READY, false) -> status
                    locked && prefs.getBoolean(SessionState.START_PENDING, false) -> status
                    locked && learning -> "Aprendiendo en $target"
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
        } else if (locked && prefs.getBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)) {
            builder.addAction(action("Detener vídeo", AgentActionReceiver.ACTION_STOP_VIDEO_PLAYBACK, 9))
        } else if (locked && prefs.getBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)) {
            builder.addAction(action("Detener vídeo", AgentActionReceiver.ACTION_STOP_VIDEO_PLAYBACK, 9))
        } else if (locked && prefs.getBoolean(SessionState.VIDEO_PLAYBACK_READY, false)) {
            builder.addAction(action("Reproducir vídeo", AgentActionReceiver.ACTION_START_VIDEO_PLAYBACK, 10))
        } else if (locked && prefs.getBoolean(SessionState.START_PENDING, false)) {
            // Keep the startup countdown unskippable; only the stop action remains available.
        } else if (locked && prefs.getString(SessionState.CONTROL_MODE, "ai") == SessionState.VIDEO_MODE) {
            builder.addAction(action("Reproducir vídeo", AgentActionReceiver.ACTION_START_VIDEO_PLAYBACK, 10))
        } else if (locked) {
            builder.addAction(action("+1 progreso", AgentActionReceiver.ACTION_REWARD, 4))
            builder.addAction(action("-1 caída", AgentActionReceiver.ACTION_PENALTY, 5))
            if (learning) builder.addAction(action("Pausar", AgentActionReceiver.ACTION_PAUSE, 6))
            else builder.addAction(action("Aprender", AgentActionReceiver.ACTION_START_LEARNING, 7))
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
        videoCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        videoCountdownRunnable = null
        ClimberAccessibilityService.stopVideoSequence()
        stopProjection()
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.CAPTURE_ACTIVE, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_READY, false)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        countdownRunnable?.let { mainHandler.removeCallbacks(it) }
        countdownRunnable = null
        videoCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        videoCountdownRunnable = null
        ClimberAccessibilityService.stopVideoSequence()
        stopProjection()
        super.onDestroy()
    }
}
