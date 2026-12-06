package com.climberai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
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
    private val exportRequestCode = 7303
    private val importRequestCode = 7304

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
            } else if (!SessionState.isCaptureActive(this)) {
                Toast.makeText(this, "Primero activa la visión en directo y acepta la captura de pantalla.", Toast.LENGTH_LONG).show()
            } else {
                SessionState.prefs(this).edit()
                    .putBoolean(SessionState.AWAITING_TARGET, true)
                    .putBoolean(SessionState.LOCKED, false)
                    .putBoolean(SessionState.LEARNING, false)
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putString(SessionState.TARGET_PACKAGE, null)
                    .putString(SessionState.STATUS, "Esperando que abras el juego…")
                    .apply()
                Toast.makeText(this, "Ahora cambia directamente a Getting Over It. Confirma el paquete en la notificación antes de que pueda mover nada.", Toast.LENGTH_LONG).show()
                ClimberCaptureService.refreshNotification(this)
                refreshStatus()
            }
        }
        addButton(page, "4 · INICIAR DESDE LA NOTIFICACIÓN") {
            Toast.makeText(this, "Para no salir del juego, vuelve a Getting Over It y pulsa «Aprender» en la notificación de Climber AI.", Toast.LENGTH_LONG).show()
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

        addButton(page, "EXPORTAR CEREBRO Y EXPERIENCIAS · JSON") {
            if (SessionState.isLearning(this)) {
                Toast.makeText(this, "Pausa el aprendizaje antes de exportar.", Toast.LENGTH_LONG).show()
            } else {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "climber-ai-backup.json")
                }
                startActivityForResult(intent, exportRequestCode)
            }
        }
        addButton(page, "IMPORTAR CEREBRO Y EXPERIENCIAS · JSON") {
            if (SessionState.isLearning(this)) {
                Toast.makeText(this, "Pausa el aprendizaje antes de importar.", Toast.LENGTH_LONG).show()
            } else {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(intent, importRequestCode)
            }
        }

        val note = TextView(this).apply {
            text = "SEGURIDAD Y COPIAS\nLa visión usa una cuadrícula espacial y cambios entre fotogramas; todavía no identifica objetos como una persona. No se guardan capturas. Exporta el cerebro a JSON antes de reinstalar o cambiar de versión. La copia incluye pesos, estadísticas y experiencias."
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
            append("Visión en directo: ").append(if (SessionState.isCaptureActive(this@MainActivity)) "ACTIVA" else "apagada").append("\n")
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
        if (resultCode == RESULT_OK && data?.data != null) {
            when (requestCode) {
                exportRequestCode -> exportBackup(data.data!!)
                importRequestCode -> importBackup(data.data!!)
            }
        }
        if (requestCode == captureRequestCode && resultCode == RESULT_OK && data != null) {
            ClimberCaptureService.startCapture(this, resultCode, data)
            Toast.makeText(this, "Visión activada. Ahora detecta el juego.", Toast.LENGTH_LONG).show()
            SessionState.prefs(this).edit().putString(SessionState.STATUS, "Iniciando visión en directo").apply()
        }
        refreshStatus()
    }

    private fun exportBackup(uri: Uri) {
        try {
            val json = TinyAgent.exportBackup(this)
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(json) }
                ?: throw IllegalStateException("No se pudo abrir el archivo de destino.")
            Toast.makeText(this, "Copia JSON exportada correctamente.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Error al exportar: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun importBackup(uri: Uri) {
        try {
            val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("No se pudo leer el archivo.")
            TinyAgent.importBackup(this, json)
            Toast.makeText(this, "Cerebro y experiencias restaurados.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "No se importó la copia: ${error.message}", Toast.LENGTH_LONG).show()
        }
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
