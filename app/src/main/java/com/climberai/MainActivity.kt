package com.climberai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.climberai.capture.ClimberCaptureService
import com.climberai.learning.TinyAgent

class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private val captureRequestCode = 7301

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TinyAgent.initialize(this)
        buildScreen()
        requestNotificationPermissionIfNeeded()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun buildScreen() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(24))
            setBackgroundColor(0xFF101820.toInt())
        }
        val scroll = ScrollView(this).apply { addView(page) }

        val title = TextView(this).apply {
            text = "CLIMBER AI"
            textSize = 28f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        }
        page.addView(title, matchWrap())

        val subtitle = TextView(this).apply {
            text = "Aprendizaje local para Getting Over It"
            textSize = 15f
            setTextColor(0xFFB8C7D9.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(18))
        }
        page.addView(subtitle, matchWrap())

        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFE7EDF4.toInt())
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setBackgroundColor(0xFF1D2A35.toInt())
        }
        page.addView(statusView, matchWrap())

        addButton(page, "1 · HABILITAR CONTROL TÁCTIL") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        addButton(page, "2 · ACTIVAR VISIÓN EN DIRECTO") {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), captureRequestCode)
        }
        addButton(page, "3 · DETECTAR JUEGO") {
            if (!isAccessibilityEnabled()) {
                Toast.makeText(this, "Primero habilita el servicio de accesibilidad.", Toast.LENGTH_LONG).show()
            } else {
                SessionState.prefs(this).edit()
                    .putBoolean(SessionState.AWAITING_TARGET, true)
                    .putBoolean(SessionState.LOCKED, false)
                    .putBoolean(SessionState.LEARNING, false)
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putString(SessionState.TARGET_PACKAGE, null)
                    .putString(SessionState.STATUS, "Esperando que abras el juego…")
                    .apply()
                Toast.makeText(this, "Ahora cambia directamente a Getting Over It. Confirma el juego desde la notificación antes de que pueda mover nada.", Toast.LENGTH_LONG).show()
                ClimberCaptureService.refreshNotification(this)
                refreshStatus()
            }
        }
        addButton(page, "4 · INICIAR APRENDIZAJE") {
            if (SessionState.isLocked(this)) {
                SessionState.prefs(this).edit()
                    .putBoolean(SessionState.LEARNING, true)
                    .putString(SessionState.STATUS, "Aprendizaje activo")
                    .apply()
                ClimberCaptureService.refreshNotification(this)
                Toast.makeText(this, "La IA ya puede experimentar dentro del juego.", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Primero detecta y confirma Getting Over It en la notificación.", Toast.LENGTH_LONG).show()
            }
            refreshStatus()
        }
        addButton(page, "DETENER TODO") {
            SessionState.prefs(this).edit()
                .putBoolean(SessionState.AWAITING_TARGET, false)
                .putBoolean(SessionState.LOCKED, false)
                .putBoolean(SessionState.LEARNING, false)
                .putString(SessionState.PENDING_PACKAGE, null)
                .putString(SessionState.TARGET_PACKAGE, null)
                .putString(SessionState.STATUS, "Detenido por el usuario")
                .apply()
            ClimberCaptureService.requestStop(this, "Detenido por el usuario")
            refreshStatus()
        }

        val note = TextView(this).apply {
            text = "SEGURIDAD\nLa app procesa fotogramas reducidos en memoria; no guarda capturas ni lee mensajes. Al cambiar a otra aplicación, la sesión se bloquea. La confirmación del paquete en la notificación es obligatoria. Los botones +1 y -1 enseñan a la IA qué resultado fue bueno o malo."
            textSize = 13f
            setTextColor(0xFFB8C7D9.toInt())
            setPadding(0, dp(18), 0, 0)
        }
        page.addView(note, matchWrap())
        setContentView(scroll)
    }

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setOnClickListener { action() }
        }
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
        parent.addView(button, params)
    }

    private fun refreshStatus() {
        if (!::statusView.isInitialized) return
        val p = SessionState.prefs(this)
        val pending = p.getString(SessionState.PENDING_PACKAGE, null)
        val target = SessionState.target(this)
        val stats = TinyAgent.stats(this)
        statusView.text = buildString {
            append("ESTADO: ").append(p.getString(SessionState.STATUS, "Listo")).append("\n")
            append("Accesibilidad: ").append(if (isAccessibilityEnabled()) "ACTIVA" else "desactivada").append("\n")
            append("Juego pendiente: ").append(pending ?: "ninguno").append("\n")
            append("Juego confirmado: ").append(target ?: "ninguno").append("\n")
            append("Aprendizaje: ").append(if (SessionState.isLearning(this@MainActivity)) "ACTIVO" else "pausado").append("\n\n")
            append("Experiencias guardadas: ").append(stats.experiences).append("\n")
            append("Recompensa acumulada: ").append(stats.totalReward).append("\n")
            append("Actualizaciones del modelo: ").append(stats.updates)
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = "$packageName/com.climberai.control.ClimberAccessibilityService"
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        return splitter.any { it.equals(expected, ignoreCase = true) }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequestCode && resultCode == RESULT_OK && data != null) {
            ClimberCaptureService.startCapture(this, resultCode, data)
            Toast.makeText(this, "Visión activada. Ahora detecta el juego.", Toast.LENGTH_LONG).show()
            SessionState.prefs(this).edit().putString(SessionState.STATUS, "Visión en directo activa").apply()
        }
        refreshStatus()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7302)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
}
