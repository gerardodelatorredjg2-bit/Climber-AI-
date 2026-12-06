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
import android.os.SystemClock
import android.content.pm.ServiceInfo
import com.climberai.MainActivity
import com.climberai.SessionState
import com.climberai.control.AgentActionReceiver
import com.climberai.control.ClimberAccessibilityService
import com.climberai.learning.TinyAgent
import com.climberai.vision.FrameEncoder

class ClimberCaptureService : Service() {
    companion object {
        private const val CHANNEL_ID = "climber_session"
        private const val NOTIFICATION_ID = 7310
        const val ACTION_START_CAPTURE = "com.climberai.START_CAPTURE"
        const val ACTION_REFRESH = "com.climberai.REFRESH_NOTIFICATION"
        const val ACTION_STOP_CAPTURE = "com.climberai.STOP_CAPTURE"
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

        fun requestStop(context: Context, reason: String) {
            SessionState.prefs(context).edit()
                .putBoolean(SessionState.LEARNING, false)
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CAPTURE -> beginCapture(intent)
            ACTION_STOP_CAPTURE -> stopCapture()
            ACTION_REFRESH -> updateNotification()
        }
        return START_NOT_STICKY
    }

    private fun beginCapture(intent: Intent) {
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
                SessionState.prefs(this@ClimberCaptureService).edit()
                    .putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.LOCKED, false)
                    .putBoolean(SessionState.CAPTURE_ACTIVE, false)
                    .putString(SessionState.STATUS, "Android detuvo la captura de pantalla.")
                    .apply()
                stopCapture()
            }
        }, Handler(mainLooper))

        FrameEncoder.reset()
        lastDecisionAt = 0L

        val density = resources.displayMetrics.densityDpi
        val fullWidth = resources.displayMetrics.widthPixels
        val fullHeight = resources.displayMetrics.heightPixels
        val width = (fullWidth / 2).coerceAtLeast(240)
        val height = (fullHeight / 2).coerceAtLeast(240)

        worker = HandlerThread("ClimberVision").also { it.start() }
        workerHandler = Handler(worker!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).also { reader ->
            reader.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (_: Exception) { null }
                if (image != null) image.use { frame -> processFrame(frame) }
            }, workerHandler)
        }

        virtualDisplay = activeProjection.createVirtualDisplay(
            "Climber AI live screen",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            workerHandler
        )
        SessionState.prefs(this).edit()
            .putBoolean(SessionState.CAPTURE_ACTIVE, true)
            .putString(SessionState.STATUS, "Visión en directo activa")
            .apply()
        updateNotification()
    }

    private fun processFrame(image: android.media.Image) {
        if (!SessionState.isLocked(this) ||
            !SessionState.isLearning(this) ||
            !ClimberAccessibilityService.isGameForeground()
        ) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastDecisionAt < 1500L) return
        lastDecisionAt = now

        val features = try { FrameEncoder.encode(image) } catch (_: Exception) { return }
        val action = TinyAgent.initialize(this).chooseAction(features)
        ClimberAccessibilityService.performLearnedAction(action)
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
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        worker?.quitSafely()
        worker = null
        workerHandler = null
    }

    private fun stopCapture() {
        stopProjection()
        SessionState.prefs(this).edit().putBoolean(SessionState.CAPTURE_ACTIVE, false).apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopProjection()
        super.onDestroy()
    }
}
