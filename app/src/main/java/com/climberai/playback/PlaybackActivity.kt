package com.climberai.playback

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.climberai.MainActivity
import com.climberai.SessionState
import com.climberai.capture.ClimberCaptureService
import com.climberai.control.ClimberAccessibilityService
import java.util.Locale

class PlaybackActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var playButton: Button
    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 700L)
        }
    }

    private val bg = 0xFF0B111A.toInt()
    private val panel = 0xFF141F2B.toInt()
    private val textColor = 0xFFF3F7FB.toInt()
    private val muted = 0xFFA7B8C9.toInt()
    private val accent = 0xFF4EE0C1.toInt()
    private val blue = 0xFF70A7FF.toInt()
    private val red = 0xFFFF7B83.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SessionState.prefs(this).edit()
            .putString(SessionState.CONTROL_MODE, SessionState.VIDEO_MODE)
            .putBoolean(SessionState.LEARNING, false)
            .putBoolean(SessionState.START_PENDING, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_READY, SessionState.isLocked(this))
            .apply()
        ClimberCaptureService.refreshNotification(this)
        buildScreen()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        super.onDestroy()
    }

    private fun buildScreen() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(28))
            setBackgroundColor(bg)
        }
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            addView(page)
        }

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(24), dp(20), dp(22))
            background = rounded(0xFF172D38.toInt(), accent, 24)
        }
        hero.addView(label("CLIMBER", 13f, accent, true).apply { letterSpacing = 0.22f }, matchWrap())
        hero.addView(label("REPETIDOR", 28f, textColor, true).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
        }, matchWrap())
        hero.addView(label("SECUENCIA DE MOVIMIENTOS DEL VÍDEO", 11f, muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, 0)
        }, matchWrap())
        page.addView(hero, matchWrap())

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(4))
        }
        tabs.addView(tabButton("IA", false) {
            SessionState.prefs(this).edit()
                .putString(SessionState.CONTROL_MODE, "ai")
                .putBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
                .putBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
                .putBoolean(SessionState.VIDEO_PLAYBACK_READY, false)
                .apply()
            ClimberCaptureService.stopVideoPlayback(this)
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }, LinearLayout.LayoutParams(0, dp(46), 1f))
        tabs.addView(tabButton("REPETIDOR", true) {}, LinearLayout.LayoutParams(0, dp(46), 1f))
        page.addView(tabs, matchWrap())

        section(page, "RECORRIDO DETECTADO", "Punto blanco del cursor extraído del vídeo que enviaste")
        page.addView(infoCard(
            "Duración aproximada  ·  59 segundos\n" +
                "Puntos reconstruidos  ·  " + VideoActionSequence.points.size + "\n" +
                "Frecuencia de la ruta  ·  4 posiciones por segundo\n" +
                "Control  ·  un toque continuo que sigue el cursor",
            textColor
        ), matchWrap())

        page.addView(infoCard(
            "IMPORTANTE: la grabación muestra el punto blanco del cursor, pero no incluye el registro interno de los toques originales. Esta ruta se reconstruyó visualmente a partir de ese punto; puede no reproducir exactamente el mismo resultado si cambia la posición inicial o la física del juego.",
            muted
        ), matchWrap().apply { topMargin = dp(8) })

        section(page, "ESTADO DEL MODO VÍDEO", "Usa la misma captura de pantalla y accesibilidad que la IA")
        statusView = label("Comprobando permisos y estado…", 13f, textColor, false).apply {
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = rounded(panel, 0xFF263747.toInt(), 18)
            setLineSpacing(dp(4).toFloat(), 1.0f)
        }
        page.addView(statusView, matchWrap())

        button(page, "Configurar captura y detectar juego", blue) {
            startActivity(Intent(this, MainActivity::class.java))
        }
        button(page, "Reproducir vídeo · abrir juego", accent) {
            prepareAndLaunchGame()
        }.also { playButton = it }
        button(page, "Detener reproducción", red) {
            ClimberCaptureService.stopVideoPlayback(this)
            Toast.makeText(this, "Reproducción detenida.", Toast.LENGTH_SHORT).show()
            refreshStatus()
        }

        page.addView(label(
            "Para que funcione: activa el control táctil y la captura; abre Getting Over It, pulsa «Detectar juego» y confirma desde la notificación. Después vuelve aquí y pulsa Reproducir. La app abrirá el juego, esperará a que esté delante y hará una cuenta atrás 3, 2, 1.",
            11f, muted, false
        ).apply {
            setPadding(dp(3), dp(18), dp(3), 0)
            setLineSpacing(dp(3).toFloat(), 1.0f)
        }, matchWrap())

        setContentView(scroll)
    }

    private fun prepareAndLaunchGame() {
        val prefs = SessionState.prefs(this)
        if (!SessionState.isCaptureActive(this)) {
            toast("Primero activa la captura de pantalla desde la pestaña IA.")
            return
        }
        if (!isAccessibilityEnabled()) {
            toast("Primero habilita el control táctil de Climber AI.")
            return
        }
        if (!SessionState.isLocked(this) ||
            SessionState.target(this) != ClimberAccessibilityService.EXPECTED_GAME_PACKAGE
        ) {
            toast("Primero detecta Getting Over It y confirma el juego en la notificación.")
            return
        }

        prefs.edit()
            .putString(SessionState.CONTROL_MODE, SessionState.VIDEO_MODE)
            .putBoolean(SessionState.LEARNING, false)
            .putBoolean(SessionState.VIDEO_PLAYBACK_READY, true)
            .apply()
        ClimberCaptureService.startVideoPlayback(this)

        val launch = packageManager.getLaunchIntentForPackage(ClimberAccessibilityService.EXPECTED_GAME_PACKAGE)
        if (launch == null) {
            ClimberCaptureService.stopVideoPlayback(this)
            toast("No encuentro Getting Over It instalado.")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(launch)
        finish()
    }

    private fun refreshStatus() {
        if (!::statusView.isInitialized) return
        val prefs = SessionState.prefs(this)
        val active = prefs.getBoolean(SessionState.VIDEO_PLAYBACK_ACTIVE, false)
        val pending = prefs.getBoolean(SessionState.VIDEO_PLAYBACK_PENDING, false)
        val ready = prefs.getBoolean(SessionState.VIDEO_PLAYBACK_READY, false)
        val index = prefs.getInt(SessionState.VIDEO_PLAYBACK_PROGRESS, 0)
        val count = VideoActionSequence.points.size - 1
        val status = prefs.getString(SessionState.STATUS, "Listo") ?: "Listo"

        statusView.text = buildString {
            append("SESIÓN  ·  ").append(status).append("\n")
            append("Modo seleccionado  ·  VÍDEO / REPETIDOR\n")
            append("Accesibilidad  ·  ").append(if (isAccessibilityEnabled()) "ACTIVA" else "FALTA ACTIVAR").append("\n")
            append("Captura de pantalla  ·  ").append(if (SessionState.isCaptureActive(this@PlaybackActivity)) "ACTIVA" else "INACTIVA").append("\n")
            append("Juego confirmado  ·  ").append(if (SessionState.isLocked(this@PlaybackActivity)) "SÍ" else "NO").append("\n")
            append("Ruta  ·  ").append(
                when {
                    active -> "REPRODUCIENDO · " + index + "/" + count
                    pending -> "ESPERANDO EL JUEGO / CUENTA ATRÁS"
                    ready -> "LISTA PARA REPRODUCIR"
                    else -> "PENDIENTE DE CONFIRMAR EL JUEGO"
                }
            )
        }
        playButton.isEnabled = !active && !pending
        playButton.alpha = if (playButton.isEnabled) 1f else 0.55f
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = "$packageName/com.climberai.control.ClimberAccessibilityService"
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        return splitter.any { it.equals(expected, ignoreCase = true) }
    }

    private fun section(parent: LinearLayout, title: String, subtitle: String) {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(20), dp(2), dp(9))
        }
        block.addView(label(title, 14f, textColor, true), matchWrap())
        block.addView(label(subtitle, 11f, muted, false).apply { setPadding(0, dp(3), 0, 0) }, matchWrap())
        parent.addView(block, matchWrap())
    }

    private fun infoCard(value: String, color: Int): TextView =
        label(value, 13f, color, false).apply {
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = rounded(panel, 0xFF263747.toInt(), 18)
            setLineSpacing(dp(4).toFloat(), 1.0f)
        }

    private fun tabButton(title: String, selected: Boolean, action: () -> Unit): Button =
        Button(this).apply {
            text = title
            isAllCaps = false
            textSize = 12f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(if (selected) bg else textColor)
            background = rounded(if (selected) accent else panel, if (selected) accent else 0xFF263747.toInt(), 14)
            setOnClickListener { action() }
        }

    private fun button(parent: LinearLayout, title: String, color: Int, action: () -> Unit): Button {
        val result = Button(this).apply {
            text = title
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(bg)
            background = rounded(color, color, 14)
            minHeight = dp(52)
            setOnClickListener { action() }
        }
        parent.addView(result, matchWrap().apply { topMargin = dp(9) })
        return result
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun rounded(color: Int, stroke: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), stroke)
        }

    private fun toast(value: String) {
        Toast.makeText(this, value, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
}
