package com.climberai

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import com.climberai.capture.ClimberCaptureService
import com.climberai.control.ClimberAccessibilityService
import com.climberai.learning.TinyAgent
import com.climberai.learning.VideoTrainingEngine
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var visionView: TextView
    private lateinit var statsView: TextView
    private val captureRequestCode = 7301
    private val exportRequestCode = 7303
    private val importRequestCode = 7304
    private val videoTrainRequestCode = 7305
    private val videoTrainingExecutor = Executors.newSingleThreadExecutor()
    private var videoTrainingRunning = false
    private var videoProgressDialog: ProgressDialog? = null
    private var videoTrainingStatus: String? = null
    private lateinit var videoTrainingView: TextView
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshStatus()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val bg = 0xFF0B111A.toInt()
    private val panel = 0xFF141F2B.toInt()
    private val text = 0xFFF3F7FB.toInt()
    private val muted = 0xFFA7B8C9.toInt()
    private val accent = 0xFF4EE0C1.toInt()
    private val blue = 0xFF70A7FF.toInt()
    private val orange = 0xFFFFBB70.toInt()
    private val red = 0xFFFF7B83.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0
        buildScreen()
        requestNotificationPermissionIfNeeded()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.post(refreshRunnable)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshRunnable)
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
        hero.addView(label("AI", 42f, text, true).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.06f
        }, matchWrap())
        hero.addView(label("ENTRENADOR VISUAL PARA GETTING OVER IT", 11f, muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, 0)
        }, matchWrap())
        page.addView(hero, matchWrap())

        addSectionHeader(page, "CENTRO DE CONTROL", "Estado de permisos, juego y gestos")
        statusView = label("Comprobando estado…", 13f, text, false).apply {
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = rounded(panel, 0xFF263747.toInt(), 18)
            setLineSpacing(dp(4).toFloat(), 1.05f)
        }
        page.addView(statusView, matchWrap())

        addSectionHeader(page, "PONERLO A FUNCIONAR", "Sigue estos pasos en orden la primera vez")
        addAction(page, "01", "Habilitar control táctil", "Activa el servicio de accesibilidad de Climber AI.", blue) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        addAction(page, "02", "Activar visión en directo", "Acepta la ventana de Android para compartir la pantalla. La captura seguirá en una notificación aunque cambies al juego.", accent) {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), captureRequestCode)
        }
        addAction(page, "03", "Detectar Getting Over It", "Con el juego abierto, vuelve aquí y toca Detectar juego.", orange) {
            if (!isAccessibilityEnabled()) {
                toast("Primero habilita el servicio de accesibilidad.")
            } else if (!SessionState.isCaptureActive(this)) {
                toast("Primero activa la visión en directo y acepta la captura.")
            } else {
                SessionState.prefs(this).edit()
                    .putBoolean(SessionState.AWAITING_TARGET, true)
                    .putBoolean(SessionState.LOCKED, false)
                    .putBoolean(SessionState.LEARNING, false)
                    .putBoolean(SessionState.START_PENDING, false)
                    .putBoolean(SessionState.COUNTDOWN_DONE, false)
                    .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                    .putString(SessionState.PENDING_PACKAGE, null)
                    .putString(SessionState.TARGET_PACKAGE, null)
                    .putString(SessionState.STATUS, "Esperando que abras Getting Over It…")
                    .apply()
                ClimberCaptureService.refreshNotification(this)
                toast("Vuelve al juego. Cuando aparezca en la notificación, pulsa «Confirmar juego».")
            }
        }
        addAction(page, "04", "Abrir Getting Over It", "Después de detectarlo, vuelve al juego desde aquí.", blue) {
            val launch = packageManager.getLaunchIntentForPackage(ClimberAccessibilityService.EXPECTED_GAME_PACKAGE)
            if (launch != null) startActivity(launch) else toast("No encuentro Getting Over It instalado con el paquete esperado.")
        }

        addAction(page, "↻", "Exploración aleatoria · 20 segundos", "La IA hace giros circulares cortos, prueba apoyos visibles por debajo del caldero y analiza si consigue subir. Se detiene sola al terminar.", orange) {
            val prefs = SessionState.prefs(this)
            val target = SessionState.target(this)
            if (!SessionState.isCaptureActive(this) || !SessionState.isLocked(this) ||
                target != ClimberAccessibilityService.EXPECTED_GAME_PACKAGE
            ) {
                toast("Primero activa la captura, detecta Getting Over It y confirma el juego.")
            } else if (prefs.getBoolean(SessionState.RANDOM_EXPLORATION_REQUESTED, false)) {
                toast("La exploración ya está solicitada.")
            } else {
                prefs.edit()
                    .putBoolean(SessionState.RANDOM_EXPLORATION_REQUESTED, true)
                    .putString(
                        SessionState.CLIMB_STATUS,
                        if (SessionState.isLearning(this))
                            "Exploración aleatoria solicitada · comenzará al confirmar la detección del martillo."
                        else
                            "Exploración preparada · inicia la IA desde la notificación para empezar."
                    )
                    .apply()
                toast(
                    if (SessionState.isLearning(this))
                        "Exploración aleatoria preparada: durará 20 segundos."
                    else
                        "Exploración preparada. Pulsa «Iniciar IA» en la notificación."
                )
            }
        }

        val notice = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(0xFF263126.toInt(), 0xFF566D50.toInt(), 16)
        }
        notice.addView(label("IMPORTANTE · INICIAR EL MOVIMIENTO", 12f, 0xFFB7F3A7.toInt(), true), matchWrap())
        notice.addView(label(
            "Al confirmar el juego, Climber AI hará una cuenta atrás 3, 2, 1. La captura se ajusta automáticamente al giro horizontal del juego y no toca hasta comprobar la ventana activa. No pulses «Detener» en la notificación de captura.",
            13f, text, false
        ).apply { setPadding(0, dp(7), 0, 0); setLineSpacing(dp(3).toFloat(), 1.0f) }, matchWrap())
        page.addView(notice, matchWrap().apply { topMargin = dp(10) })

        addSectionHeader(page, "ANÁLISIS DE VÍDEOS", "Memoria visual de partidas (no puede ver los toques del jugador)")
        videoTrainingView = label(VideoTrainingEngine.summary(this), 12f, text, false).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(panel, 0xFF263747.toInt(), 18)
            setLineSpacing(dp(3).toFloat(), 1.0f)
        }
        page.addView(videoTrainingView, matchWrap())
        addAction(page, "▶", "Analizar vídeo de partida", "Selecciona un vídeo de hasta 3 minutos. Analiza fotogramas y cambios de escena. Mostrará el resultado al terminar; un vídeo sin datos táctiles no enseña por sí solo los gestos exactos.", orange) {
            if (SessionState.isLearning(this)) {
                toast("Pausa primero el control del juego para analizar un vídeo.")
            } else if (videoTrainingRunning) {
                toast("Ya se está analizando un vídeo.")
            } else {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "video/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(intent, videoTrainRequestCode)
            }
        }

        addSectionHeader(page, "VISIÓN DEL JUEGO", "Estimaciones en directo mientras está aprendiendo")
        visionView = label("Aún no hay análisis de escena.", 13f, text, false).apply {
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = rounded(panel, 0xFF263747.toInt(), 18)
            setLineSpacing(dp(4).toFloat(), 1.05f)
        }
        page.addView(visionView, matchWrap())

        addSectionHeader(page, "PLAN DE ESCALADA Y PROGRESIÓN", "La puntuación depende de la altura ganada, no de cuántos toques envía Android")
        statsView = label("Cargando estadísticas…", 13f, muted, false).apply {
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = rounded(panel, 0xFF263747.toInt(), 18)
            setLineSpacing(dp(4).toFloat(), 1.05f)
        }
        page.addView(statsView, matchWrap())

        addAction(page, "↗", "Exportar progreso y preferencias", "Guarda la puntuación, nivel, apoyos aprendidos y la memoria heredada.", blue) {
            if (SessionState.isLearning(this)) toast("Pausa el aprendizaje desde la notificación antes de exportar.")
            else {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "climber-ai-backup.json")
                }
                startActivityForResult(intent, exportRequestCode)
            }
        }
        addAction(page, "↙", "Importar progreso y preferencias", "Restaura la puntuación y los apoyos que han funcionado.", accent) {
            if (SessionState.isLearning(this)) toast("Pausa el aprendizaje desde la notificación antes de importar.")
            else {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(intent, importRequestCode)
            }
        }

        addAction(page, "Ⅱ", "Detener todo", "Detiene la captura, el aprendizaje y el control táctil.", red) {
            SessionState.prefs(this).edit()
                .putBoolean(SessionState.AWAITING_TARGET, false)
                .putBoolean(SessionState.LOCKED, false)
                .putBoolean(SessionState.LEARNING, false)
                .putBoolean(SessionState.START_PENDING, false)
                .putBoolean(SessionState.COUNTDOWN_DONE, false)
                .putInt(SessionState.COUNTDOWN_REMAINING, 0)
                .putString(SessionState.PENDING_PACKAGE, null)
                .putString(SessionState.TARGET_PACKAGE, null)
                .putBoolean(SessionState.RANDOM_EXPLORATION_REQUESTED, false)
                .putString(SessionState.STATUS, "Detenido por el usuario")
                .apply()
            ClimberCaptureService.requestStop(this, "Detenido por el usuario")
            refreshStatus()
            toast("Climber AI detenido.")
        }

        page.addView(label(
            "El controlador nuevo busca apoyos físicos, coloca el martillo y comprueba si el caldero gana altura antes de probar otra maniobra. No debe girar al azar ni tocar si no encuentra un apoyo fiable. La detección visual sigue siendo heurística y necesita validación en el juego real.",
            11f, muted, false
        ).apply { setPadding(dp(3), dp(20), dp(3), 0); setLineSpacing(dp(3).toFloat(), 1.0f) }, matchWrap())

        setContentView(scroll)
    }

    private fun addSectionHeader(parent: LinearLayout, title: String, subtitle: String) {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(22), dp(2), dp(9))
        }
        block.addView(label(title, 14f, text, true), matchWrap())
        block.addView(label(subtitle, 11f, muted, false).apply { setPadding(0, dp(3), 0, 0) }, matchWrap())
        parent.addView(block, matchWrap())
    }

    private fun addAction(parent: LinearLayout, number: String, title: String, description: String, color: Int, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = rounded(panel, 0xFF253545.toInt(), 16)
            isClickable = true
            isFocusable = true
        }
        val badge = TextView(this).apply {
            this.text = number
            textSize = 13f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(bg)
            background = rounded(color, color, 12)
        }
        row.addView(badge, LinearLayout.LayoutParams(dp(42), dp(42)))
        val copy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
        }
        copy.addView(label(title, 14f, text, true), matchWrap())
        copy.addView(label(description, 11f, muted, false).apply {
            setPadding(0, dp(3), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1.0f)
        }, matchWrap())
        row.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label("›", 26f, color, true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setOnClickListener { action() }
        parent.addView(row, matchWrap().apply { topMargin = dp(8) })
    }

    private fun refreshStatus() {
        if (!::statusView.isInitialized) return
        val prefs = SessionState.prefs(this)
        val pending = prefs.getString(SessionState.PENDING_PACKAGE, null)
        val target = SessionState.target(this)
        val gestures = prefs.getInt(SessionState.GESTURE_COUNT, 0)
        val completedGestures = prefs.getInt(SessionState.COMPLETED_GESTURES, 0)
        val cancelledGestures = prefs.getInt(SessionState.CANCELLED_GESTURES, 0)
        val lastGesture = prefs.getString(SessionState.LAST_GESTURE_RESULT, "todavía ninguno")
        val lastGestureCoords = prefs.getString(SessionState.LAST_GESTURE_COORDS, "todavía ninguno")
        val captureSize = prefs.getString(SessionState.CAPTURE_SIZE, "sin datos")
        val activeWindow = prefs.getString(SessionState.ACTIVE_WINDOW_PACKAGE, "sin comprobar")
        val lastAccessibilityPackage = prefs.getString(SessionState.LAST_ACCESSIBILITY_PACKAGE, "sin eventos")
        val lastForegroundApp = prefs.getString(SessionState.LAST_FOREGROUND_APP, "sin datos")
        val accessibilityEvents = prefs.getInt(SessionState.ACCESSIBILITY_EVENT_COUNT, 0)
        val learningStatus = when {
            !SessionState.isLearning(this) -> "PAUSADO"
            activeWindow == "com.android.systemui" -> "PAUSADO · PANEL DE ANDROID DELANTE"
            activeWindow == target || (activeWindow?.startsWith("sin raíz activa") == true && lastForegroundApp == target) ->
                "EN MARCHA"
            activeWindow != "sin comprobar" && activeWindow != "no disponible" -> "ESPERANDO · $activeWindow"
            else -> "EN MARCHA · VENTANA PENDIENTE DE VERIFICAR"
        }
        statusView.text = buildString {
            append("SESIÓN  ·  ").append(prefs.getString(SessionState.STATUS, "Lista")).append("\n")
            append("Accesibilidad  ·  ").append(if (isAccessibilityEnabled()) "ACTIVA" else "FALTA ACTIVAR").append("\n")
            append("Captura de pantalla  ·  ").append(if (SessionState.isCaptureActive(this@MainActivity)) "ACTIVA" else "INACTIVA").append("\n")
            append("Tamaño de captura  ·  ").append(captureSize).append("\n")
            append("Ritmo de análisis  ·  cada 250 ms (hasta 4 fotogramas/s)\n")
            append("Zona táctil  ·  pantalla completa (izquierda y derecha)\n")
            append("Rescate  ·  remolino tras 6 s sin avance; máximo 10 s\n")
            append("Ventana realmente activa  ·  ").append(activeWindow).append("\n")
            append("Última aplicación real (sin cortina Android)  ·  ").append(lastForegroundApp).append("\n")
            append("Último evento de accesibilidad  ·  ").append(lastAccessibilityPackage).append("\n")
            append("Eventos de accesibilidad  ·  ").append(accessibilityEvents).append("\n")
            append("Juego detectado  ·  ").append(pending ?: target ?: "todavía no").append("\n")
            append("Aprendizaje  ·  ").append(learningStatus).append("\n")
            append("Gestos aceptados por Android  ·  ").append(gestures).append("\n")
            append("Gestos completados por Android (no prueba movimiento)  ·  ").append(completedGestures).append("\n")
            append("Gestos cancelados  ·  ").append(cancelledGestures).append("\n")
            append("Último recorrido táctil  ·  ").append(lastGestureCoords).append("\n")
            append("Último resultado  ·  ").append(lastGesture)
        }
        visionView.text = buildString {
            append(prefs.getString(SessionState.SCENE_STATUS, "Aún no hay análisis de escena.")).append("\n\n")
            append("Caldero / personaje  ·  ").append(prefs.getString(SessionState.SCENE_PLAYER, "sin datos")).append("\n")
            append("Cabeza del martillo  ·  ").append(prefs.getString(SessionState.SCENE_HAMMER, "sin datos")).append("\n")
            append("Terreno alcanzable  ·  ").append(prefs.getString(SessionState.SCENE_SUPPORT, "sin datos")).append("\n")
            append("Ángulo estimado  ·  ").append(prefs.getString(SessionState.SCENE_ORIENTATION, "sin datos")).append("\n")
            append("Separación del suelo  ·  ").append("%.3f".format(prefs.getFloat(SessionState.SCENE_HEIGHT, 0f))).append("\n")
            append("Fase del controlador  ·  ").append(prefs.getString(SessionState.CLIMB_PHASE, "BUSCAR APOYO")).append("\n")
            append("Estado del plan  ·  ").append(prefs.getString(SessionState.CLIMB_STATUS, "Esperando análisis de escena"))
        }
        if (::videoTrainingView.isInitialized) {
            videoTrainingView.text = videoTrainingStatus ?: VideoTrainingEngine.summary(this)
        }
        val climbScore = prefs.getFloat(SessionState.CLIMB_TOTAL_SCORE, 0f)
        val climbLevel = prefs.getInt(SessionState.CLIMB_LEVEL, 1)
        val nextLevelPoints = com.climberai.control.ClimbRewardPolicy.pointsToNextLevel(climbScore)
        statsView.text = buildString {
            append("PUNTUACIÓN  ·  ").append("%.1f".format(climbScore)).append(" puntos").append("\n")
            append("NIVEL  ·  ").append(com.climberai.control.ClimbRewardPolicy.levelName(climbLevel)).append(" (").append(climbLevel).append("/6)").append("\n")
            if (nextLevelPoints > 0f) append("Para el siguiente nivel  ·  ").append("%.1f".format(nextLevelPoints)).append(" puntos").append("\n")
            else append("Progresión  ·  nivel máximo alcanzado").append("\n")
            append("Última puntuación  ·  ").append(prefs.getString(SessionState.CLIMB_LAST_SCORE_LABEL, "Sin maniobras puntuadas")).append("\n")
            append("Maniobras intentadas  ·  ").append(prefs.getInt(SessionState.CLIMB_ATTEMPTS, 0)).append("\n")
            append("Subidas confirmadas  ·  ").append(prefs.getInt(SessionState.CLIMB_SUCCESSES, 0)).append("\n")
            append("Mejor altura relativa  ·  ").append("%.3f".format(prefs.getFloat(SessionState.CLIMB_BEST_HEIGHT, 0f))).append("\n")
            append("Intentos sin avance  ·  ").append(prefs.getInt(SessionState.CLIMB_FAILURES, 0)).append("\n")
            append("Gestos completados por Android  ·  ").append(completedGestures).append("\n")
            append("Fotogramas analizados  ·  ").append(prefs.getInt(SessionState.FRAME_COUNT, 0)).append("\n\n")
            append("Puntuación: subida grande +4, buena +2.5, progreso +1.4, pequeña +0.5; recolocación útil +0.35; estancamiento resta de 0.65 a 1.9 y una caída resta 3. La subida se confirma en dos fotogramas.")
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = "$packageName/com.climberai.control.ClimberAccessibilityService"
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        return splitter.any { it.equals(expected, ignoreCase = true) }
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean): TextView {
        return TextView(this).apply {
            this.text = value
            textSize = size
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun rounded(color: Int, stroke: Int, radius: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), stroke)
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequestCode) {
            if (resultCode == RESULT_OK && data != null) {
                ClimberCaptureService.startCapture(this, resultCode, data)
                SessionState.prefs(this).edit().putString(SessionState.STATUS, "Iniciando visión en directo").apply()
                toast("Visión activada. Ahora detecta el juego.")
            } else toast("No se concedió el permiso de captura.")
        } else if (resultCode == RESULT_OK && data?.data != null) {
            when (requestCode) {
                exportRequestCode -> exportBackup(data.data!!)
                importRequestCode -> importBackup(data.data!!)
                videoTrainRequestCode -> startVideoTraining(data.data!!)
            }
        }
        refreshStatus()
    }

    private fun startVideoTraining(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // Some document providers grant a temporary read permission only.
        }
        videoTrainingRunning = true
        videoTrainingStatus = "Preparando el vídeo…"
        if (::videoTrainingView.isInitialized) videoTrainingView.text = videoTrainingStatus
        videoProgressDialog = ProgressDialog.show(
            this,
            "Analizando partida",
            "Abriendo el vídeo…",
            true,
            false
        )
        videoTrainingExecutor.execute {
            try {
                val report = VideoTrainingEngine.train(applicationContext, uri) { progress ->
                    mainHandler.post {
                        videoTrainingStatus = "Analizando vídeo… $progress%\nExtrayendo formas, contornos y desplazamientos de escena."
                        videoProgressDialog?.setMessage(videoTrainingStatus)
                        if (::videoTrainingView.isInitialized) videoTrainingView.text = videoTrainingStatus
                    }
                }
                mainHandler.post {
                    videoTrainingRunning = false
                    videoProgressDialog?.dismiss()
                    videoProgressDialog = null
                    videoTrainingStatus = report.summary
                    refreshStatus()
                    AlertDialog.Builder(this)
                        .setTitle("Análisis de vídeo terminado")
                        .setMessage(report.summary + "\n\nNota: esto guarda referencias visuales y movimiento de cámara; no extrae los toques exactos del jugador.")
                        .setPositiveButton("Aceptar", null)
                        .show()
                }
            } catch (error: Exception) {
                mainHandler.post {
                    videoTrainingRunning = false
                    videoProgressDialog?.dismiss()
                    videoProgressDialog = null
                    videoTrainingStatus = "No se pudo analizar el vídeo: ${error.message}"
                    refreshStatus()
                    AlertDialog.Builder(this)
                        .setTitle("No se pudo analizar el vídeo")
                        .setMessage(error.message ?: "El formato o acceso al vídeo no es compatible.")
                        .setPositiveButton("Aceptar", null)
                        .show()
                }
            }
        }
    }

    private fun exportBackup(uri: Uri) {
        try {
            val prefs = SessionState.prefs(this)
            val progress = JSONObject()
                .put("score", prefs.getFloat(SessionState.CLIMB_TOTAL_SCORE, 0f).toDouble())
                .put("level", prefs.getInt(SessionState.CLIMB_LEVEL, 1))
                .put("best_height", prefs.getFloat(SessionState.CLIMB_BEST_HEIGHT, 0f).toDouble())
                .put("support_bias", prefs.getString(SessionState.CLIMB_SUPPORT_BIAS, "") ?: "")
                .put("last_score_label", prefs.getString(SessionState.CLIMB_LAST_SCORE_LABEL, "") ?: "")
            val backup = JSONObject()
                .put("format", "climber-ai-progress-v1")
                .put("progress", progress)
                .put("legacy_model", TinyAgent.exportBackup(this))
                .put("video_memory", VideoTrainingEngine.exportMemory(this))
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(backup.toString(2))
            } ?: throw IllegalStateException("No se pudo abrir el archivo de destino.")
            toast("Progreso y preferencias exportados correctamente.")
        } catch (error: Exception) {
            toast("Error al exportar: ${error.message}")
        }
    }

    private fun importBackup(uri: Uri) {
        try {
            val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("No se pudo leer el archivo.")
            val root = JSONObject(json)
            if (root.optString("format") == "climber-ai-progress-v1") {
                val legacyModel = root.optString("legacy_model")
                if (legacyModel.isNotBlank()) TinyAgent.importBackup(this, legacyModel)
                val videoMemory = root.optString("video_memory", "")
                if (videoMemory.isNotBlank()) VideoTrainingEngine.importMemory(this, videoMemory)
                val progress = root.optJSONObject("progress")
                    ?: throw IllegalArgumentException("La copia no contiene datos de progresión.")
                SessionState.prefs(this).edit()
                    .putFloat(SessionState.CLIMB_TOTAL_SCORE, progress.optDouble("score", 0.0).toFloat())
                    .putInt(SessionState.CLIMB_LEVEL, progress.optInt("level", 1))
                    .putFloat(SessionState.CLIMB_BEST_HEIGHT, progress.optDouble("best_height", 0.0).toFloat())
                    .putString(SessionState.CLIMB_SUPPORT_BIAS, progress.optString("support_bias", ""))
                    .putString(SessionState.CLIMB_LAST_SCORE_LABEL, progress.optString("last_score_label", "Progreso importado"))
                    .apply()
                if (SessionState.isCaptureActive(this)) {
                    ClimberCaptureService.reloadClimbingMemory(this)
                }
                refreshStatus()
                toast("Puntuación, nivel y preferencias de apoyos restaurados.")
            } else {
                // Backward compatibility with JSON backups created before progress tracking.
                TinyAgent.importBackup(this, json)
                toast("Memoria heredada restaurada. La progresión nueva se conserva aparte.")
            }
        } catch (error: Exception) {
            toast("No se importó la copia: ${error.message}")
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7302)
        }
    }
}
