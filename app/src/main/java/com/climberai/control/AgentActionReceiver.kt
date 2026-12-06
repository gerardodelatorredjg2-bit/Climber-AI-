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
                prefs.edit()
                    .putString(SessionState.TARGET_PACKAGE, pending)
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putBoolean(SessionState.LOCKED, true)
                    .putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.START_PENDING, true)
                    .putBoolean(SessionState.COUNTDOWN_DONE, false)
                    .putInt(SessionState.COUNTDOWN_REMAINING, 3)
                    .putString(SessionState.LAST_GESTURE_RESULT, "bloqueado durante la cuenta atrás y hasta volver al juego")
                    .putString(SessionState.STATUS, "Cuenta atrás: 3…")
                    .apply()
                ClimberCaptureService.startCountdown(context)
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
                    .putString(SessionState.STATUS, "Aprendizaje pausado").apply()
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
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putString(SessionState.TARGET_PACKAGE, null)
                    .putString(SessionState.STATUS, "Detenido desde la notificación")
                    .apply()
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
    }
}
