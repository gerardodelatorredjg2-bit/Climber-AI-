package com.climberai.control

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.climberai.SessionState
import com.climberai.capture.ClimberCaptureService
import com.climberai.learning.TinyAgent

class AgentActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val prefs = SessionState.prefs(context)

        when (action) {
            ACTION_CONFIRM_TARGET -> {
                val pending = prefs.getString(SessionState.PENDING_PACKAGE, null) ?: return
                ClimberAccessibilityService.resetForegroundTracking()
                val videoMode = prefs.getString(SessionState.CONTROL_MODE, "ai") == SessionState.VIDEO_MODE
                prefs.edit()
                    .putString(SessionState.TARGET_PACKAGE, pending)
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putBoolean(SessionState.LOCKED, true)
                    .putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.START_PENDING, !videoMode)
                    .putBoolean(SessionState.COUNTDOWN_DONE, false)
                    .putInt(SessionState.COUNTDOWN_REMAINING, if (videoMode) 0 else 3)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_READY, videoMode)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
                    .putInt(SessionState.VIDEO_PLAYBACK_PROGRESS, 0)
                    .putString(
                        SessionState.LAST_GESTURE_RESULT,
                        if (videoMode) "Juego confirmado para reproducir la secuencia del vídeo."
                        else "bloqueado durante la cuenta atrás y hasta volver al juego"
                    )
                    .putString(
                        SessionState.STATUS,
                        if (videoMode) "Getting Over It preparado. Abre la pestaña Repetidor y pulsa Reproducir."
                        else "Cuenta atrás: 3…"
                    )
                    .apply()
                if (!videoMode) ClimberCaptureService.startCountdown(context)
                else ClimberCaptureService.refreshNotification(context)
            }
            ACTION_CANCEL_TARGET -> {
                prefs.edit()
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putBoolean(SessionState.AWAITING_TARGET, false)
                    .putBoolean(SessionState.LOCKED, false)
                    .putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.START_PENDING, false)
                    .putBoolean(SessionState.COUNTDOWN_DONE, false)
                    .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                    .putString(SessionState.STATUS, "Detección cancelada")
                    .apply()
                ClimberCaptureService.refreshNotification(context)
            }
            ACTION_START_VIDEO_PLAYBACK -> {
                ClimberCaptureService.startVideoPlayback(context)
            }
            ACTION_STOP_VIDEO_PLAYBACK -> {
                ClimberCaptureService.stopVideoPlayback(context)
            }
            ACTION_REWARD -> {
                if (SessionState.isLocked(context)) {
                    val before = TinyAgent.stats(context).updates
                    TinyAgent.reward(context, 1f)
                    val after = TinyAgent.stats(context).updates
                    if (after == before) {
                        prefs.edit().putString(
                            SessionState.STATUS,
                            "No se aplicó el punto: todavía no hay un gesto completado que evaluar."
                        ).apply()
                    }
                }
                ClimberCaptureService.refreshNotification(context)
            }
            ACTION_PENALTY -> {
                if (SessionState.isLocked(context)) {
                    val before = TinyAgent.stats(context).updates
                    TinyAgent.reward(context, -1f)
                    val after = TinyAgent.stats(context).updates
                    if (after == before) {
                        prefs.edit().putString(
                            SessionState.STATUS,
                            "No se aplicó la penalización: todavía no hay un gesto completado que evaluar."
                        ).apply()
                    }
                }
                ClimberCaptureService.refreshNotification(context)
            }
            ACTION_START_LEARNING -> {
                if (SessionState.isLocked(context)) {
                    prefs.edit().putBoolean(SessionState.LEARNING, true)
                        .putBoolean(SessionState.START_PENDING, false)
                        .putBoolean(SessionState.COUNTDOWN_DONE, false)
                        .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                        .putString(SessionState.STATUS, "Aprendizaje activo").apply()
                }
                ClimberCaptureService.refreshNotification(context)
            }
            ACTION_PAUSE -> {
                prefs.edit().putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.START_PENDING, false)
                    .putBoolean(SessionState.COUNTDOWN_DONE, false)
                    .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
                    .putString(SessionState.STATUS, "Aprendizaje pausado").apply()
                ClimberCaptureService.stopVideoPlayback(context)
                ClimberCaptureService.refreshNotification(context)
            }
            ACTION_STOP -> {
                prefs.edit()
                    .putBoolean(SessionState.AWAITING_TARGET, false)
                    .putBoolean(SessionState.LOCKED, false)
                    .putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.START_PENDING, false)
                    .putBoolean(SessionState.COUNTDOWN_DONE, false)
                    .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_READY, false)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
                    .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putString(SessionState.TARGET_PACKAGE, null)
                    .putString(SessionState.STATUS, "Detenido desde la notificación")
                    .apply()
                ClimberCaptureService.stopVideoPlayback(context)
                ClimberCaptureService.requestStop(context, "Detenido desde la notificación")
            }
        }
    }

    companion object {
        const val ACTION_CONFIRM_TARGET = "com.climberai.CONFIRM_TARGET"
        const val ACTION_CANCEL_TARGET = "com.climberai.CANCEL_TARGET"
        const val ACTION_REWARD = "com.climberai.REWARD"
        const val ACTION_PENALTY = "com.climberai.PENALTY"
        const val ACTION_START_LEARNING = "com.climberai.START_LEARNING"
        const val ACTION_PAUSE = "com.climberai.PAUSE"
        const val ACTION_STOP = "com.climberai.STOP"
        const val ACTION_START_VIDEO_PLAYBACK = "com.climberai.START_VIDEO_PLAYBACK_NOTIFICATION"
        const val ACTION_STOP_VIDEO_PLAYBACK = "com.climberai.STOP_VIDEO_PLAYBACK_NOTIFICATION"
    }
}
