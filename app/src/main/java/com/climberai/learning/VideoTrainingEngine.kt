package com.climberai.learning

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class VideoTrainingReport(
    val durationMs: Long,
    val framesAnalyzed: Int,
    val upwardEpisodes: Int,
    val downwardEpisodes: Int,
    val lateralEpisodes: Int,
    val visualPatternsSaved: Int,
    val summary: String
)

/**
 * On-device, colour-independent video study.
 *
 * The video is decoded in memory and reduced to grayscale/edge fingerprints.
 * Camera/scene translation is estimated by block correlation. No original video
 * or extracted frame is written to storage.
 *
 * A normal video does not reveal the player's touchscreen input, so labels describe
 * observed scene movement rather than pretending to know the exact touch gesture.
 */
object VideoTrainingEngine {
    const val MAX_DURATION_MS = 180_000L
    const val SAMPLE_INTERVAL_MS = 500L
    private const val GRID_WIDTH = 16
    private const val GRID_HEIGHT = 12
    private const val GRID_SIZE = GRID_WIDTH * GRID_HEIGHT
    private const val MAX_PATTERNS = 180
    private const val PREFS = "climber_video_learning"
    private const val MEMORY_KEY = "visual_motion_memory_v1"
    private const val REPORT_KEY = "last_video_report"
    private const val VIDEOS_KEY = "videos_analyzed"
    private const val FRAMES_KEY = "frames_analyzed"
    private const val UP_KEY = "upward_episodes"
    private const val DOWN_KEY = "downward_episodes"
    private const val SIDE_KEY = "lateral_episodes"

    private data class Fingerprint(val gray: ByteArray, val edges: ByteArray)

    fun train(context: Context, uri: Uri, onProgress: (Int) -> Unit = {}): VideoTrainingReport {
        val app = context.applicationContext
        val retriever = MediaMetadataRetriever()
        val additions = JSONArray()
        var frames = 0
        var upward = 0
        var downward = 0
        var lateral = 0
        var previousGray: ByteArray? = null
        var previousMotion = 0
        var opened = false
        try {
            retriever.setDataSource(app, uri)
            opened = true
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            require(duration in 1L..MAX_DURATION_MS) {
                "El vídeo debe durar entre 1 segundo y 3 minutos."
            }

            val sampleCount = ceil(duration.toDouble() / SAMPLE_INTERVAL_MS).toInt()
                .coerceIn(1, 360)
            for (index in 0 until sampleCount) {
                val timeMs = min(index * SAMPLE_INTERVAL_MS, duration - 1L)
                var raw: Bitmap? = null
                var scaled: Bitmap? = null
                try {
                    raw = if (Build.VERSION.SDK_INT >= 27) {
                        try {
                            retriever.getScaledFrameAtTime(
                                timeMs * 1_000L,
                                MediaMetadataRetriever.OPTION_CLOSEST,
                                96,
                                54
                            )
                        } catch (_: Exception) {
                            retriever.getFrameAtTime(timeMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                        }
                    } else {
                        retriever.getFrameAtTime(timeMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                    }

                    if (raw != null) {
                        val frame = if (raw.width == 96 && raw.height == 54) raw else {
                            Bitmap.createScaledBitmap(raw, 96, 54, true).also { scaled = it }
                        }
                        val fingerprint = fingerprint(frame)
                        val old = previousGray
                        var motion = 0
                        if (old != null) {
                            val shift = estimateTranslation(old, fingerprint.gray, GRID_WIDTH, GRID_HEIGHT)
                            motion = classifyMotion(shift.first, shift.second)
                            when {
                                motion == 1 && previousMotion != 1 -> upward++
                                motion == -1 && previousMotion != -1 -> downward++
                                motion == 2 && previousMotion != 2 -> lateral++
                            }
                        }
                        previousMotion = motion
                        previousGray = fingerprint.gray
                        frames++

                        // Keep a bounded set of examples, with extra coverage when motion changes.
                        if (index % 2 == 0 || motion != 0) {
                            if (additions.length() < MAX_PATTERNS) {
                                additions.put(JSONObject()
                                    .put("t", timeMs)
                                    .put("m", motion)
                                    .put("g", Base64.encodeToString(fingerprint.gray, Base64.NO_WRAP))
                                    .put("e", Base64.encodeToString(fingerprint.edges, Base64.NO_WRAP)))
                            }
                        }
                    }
                } finally {
                    if (scaled != null && scaled !== raw) scaled?.recycle()
                    raw?.recycle()
                }
                onProgress(((index + 1) * 100 / sampleCount).coerceIn(0, 100))
            }
            require(frames > 1) { "No se pudieron extraer suficientes fotogramas del vídeo." }

            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val oldMemory = try {
                JSONObject(prefs.getString(MEMORY_KEY, null) ?: emptyMemory().toString())
            } catch (_: Exception) {
                emptyMemory()
            }
            val oldPatterns = oldMemory.optJSONArray("patterns") ?: JSONArray()
            val merged = JSONArray()
            val totalToKeep = min(MAX_PATTERNS, oldPatterns.length() + additions.length())
            val startOld = max(0, oldPatterns.length() - (totalToKeep - additions.length()).coerceAtLeast(0))
            for (i in startOld until oldPatterns.length()) merged.put(oldPatterns.getJSONObject(i))
            for (i in 0 until additions.length()) {
                if (merged.length() >= MAX_PATTERNS) break
                merged.put(additions.getJSONObject(i))
            }

            val reportText = buildString {
                append("Último vídeo: ").append(frames).append(" fotogramas analizados en ")
                    .append("%.1f".format(duration / 1_000.0)).append(" s.\n")
                append("Cambios de escena compatibles con subida: ").append(upward).append("\n")
                append("Cambios compatibles con bajada/caída: ").append(downward).append("\n")
                append("Desplazamientos laterales: ").append(lateral).append("\n")
                append("Memoria visual guardada: ").append(merged.length()).append(" patrones en gris y contornos.").append("\n")
                append("Límite: el vídeo no registra los toques de pantalla; estos datos describen movimiento de escena, no órdenes táctiles aprendidas.")
            }
            val memory = JSONObject()
                .put("format", "climber-video-memory-v1")
                .put("videos", oldMemory.optInt("videos", 0) + 1)
                .put("frames", oldMemory.optInt("frames", 0) + frames)
                .put("upwardEpisodes", oldMemory.optInt("upwardEpisodes", 0) + upward)
                .put("downwardEpisodes", oldMemory.optInt("downwardEpisodes", 0) + downward)
                .put("lateralEpisodes", oldMemory.optInt("lateralEpisodes", 0) + lateral)
                .put("patterns", merged)

            prefs.edit()
                .putString(MEMORY_KEY, memory.toString())
                .putString(REPORT_KEY, reportText)
                .putInt(VIDEOS_KEY, memory.optInt("videos"))
                .putInt(FRAMES_KEY, memory.optInt("frames"))
                .putInt(UP_KEY, memory.optInt("upwardEpisodes"))
                .putInt(DOWN_KEY, memory.optInt("downwardEpisodes"))
                .putInt(SIDE_KEY, memory.optInt("lateralEpisodes"))
                .apply()

            return VideoTrainingReport(
                duration, frames, upward, downward, lateral, merged.length(), reportText
            )
        } finally {
            if (opened) {
                try { retriever.release() } catch (_: Exception) {}
            } else {
                try { retriever.release() } catch (_: Exception) {}
            }
        }
    }

    fun summary(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getString(REPORT_KEY, null)
            ?: "Todavía no has entrenado la IA con vídeos."
        return buildString {
            append(previous).append("\n")
            append("Historial: ").append(prefs.getInt(VIDEOS_KEY, 0)).append(" vídeos · ")
                .append(prefs.getInt(FRAMES_KEY, 0)).append(" fotogramas acumulados.")
        }
    }

    fun exportMemory(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(MEMORY_KEY, null) ?: emptyMemory().toString()
    }

    fun importMemory(context: Context, json: String) {
        val root = JSONObject(json)
        require(root.optString("format") == "climber-video-memory-v1") {
            "La memoria de vídeo no tiene un formato compatible."
        }
        val patterns = root.optJSONArray("patterns") ?: JSONArray()
        val checked = JSONArray()
        val start = (patterns.length() - MAX_PATTERNS).coerceAtLeast(0)
        for (i in start until patterns.length()) {
            val item = patterns.getJSONObject(i)
            val gray = Base64.decode(item.getString("g"), Base64.NO_WRAP)
            val edges = Base64.decode(item.getString("e"), Base64.NO_WRAP)
            require(gray.size == GRID_SIZE && edges.size == GRID_SIZE) {
                "Hay un patrón visual incompleto en la copia."
            }
            checked.put(JSONObject()
                .put("t", item.optLong("t", 0L).coerceAtLeast(0L))
                .put("m", item.optInt("m", 0).coerceIn(-1, 2))
                .put("g", Base64.encodeToString(gray, Base64.NO_WRAP))
                .put("e", Base64.encodeToString(edges, Base64.NO_WRAP)))
        }
        val memory = JSONObject()
            .put("format", "climber-video-memory-v1")
            .put("videos", root.optInt("videos", 0).coerceAtLeast(0))
            .put("frames", root.optInt("frames", 0).coerceAtLeast(0))
            .put("upwardEpisodes", root.optInt("upwardEpisodes", 0).coerceAtLeast(0))
            .put("downwardEpisodes", root.optInt("downwardEpisodes", 0).coerceAtLeast(0))
            .put("lateralEpisodes", root.optInt("lateralEpisodes", 0).coerceAtLeast(0))
            .put("patterns", checked)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(MEMORY_KEY, memory.toString())
            .putString(REPORT_KEY, "Memoria visual de vídeos importada: ${checked.length()} patrones.")
            .putInt(VIDEOS_KEY, memory.optInt("videos"))
            .putInt(FRAMES_KEY, memory.optInt("frames"))
            .putInt(UP_KEY, memory.optInt("upwardEpisodes"))
            .putInt(DOWN_KEY, memory.optInt("downwardEpisodes"))
            .putInt(SIDE_KEY, memory.optInt("lateralEpisodes"))
            .apply()
    }

    private fun fingerprint(bitmap: Bitmap): Fingerprint {
        val gray = ByteArray(GRID_SIZE)
        for (y in 0 until GRID_HEIGHT) for (x in 0 until GRID_WIDTH) {
            val sx = ((x + 0.5f) * bitmap.width / GRID_WIDTH).toInt().coerceIn(0, bitmap.width - 1)
            val sy = ((y + 0.5f) * bitmap.height / GRID_HEIGHT).toInt().coerceIn(0, bitmap.height - 1)
            val pixel = bitmap.getPixel(sx, sy)
            val r = (pixel shr 16) and 255
            val g = (pixel shr 8) and 255
            val b = pixel and 255
            gray[y * GRID_WIDTH + x] = (0.299f * r + 0.587f * g + 0.114f * b).toInt().coerceIn(0, 255).toByte()
        }
        val edges = ByteArray(GRID_SIZE)
        for (y in 0 until GRID_HEIGHT) for (x in 0 until GRID_WIDTH) {
            val left = gray[y * GRID_WIDTH + (x - 1).coerceAtLeast(0)].toInt() and 255
            val right = gray[y * GRID_WIDTH + (x + 1).coerceAtMost(GRID_WIDTH - 1)].toInt() and 255
            val top = gray[(y - 1).coerceAtLeast(0) * GRID_WIDTH + x].toInt() and 255
            val bottom = gray[(y + 1).coerceAtMost(GRID_HEIGHT - 1) * GRID_WIDTH + x].toInt() and 255
            edges[y * GRID_WIDTH + x] = ((abs(right - left) + abs(bottom - top)) / 2).coerceIn(0, 255).toByte()
        }
        return Fingerprint(gray, edges)
    }

    internal fun estimateTranslation(
        previous: ByteArray,
        current: ByteArray,
        width: Int,
        height: Int
    ): Pair<Int, Int> {
        require(width >= 5 && height >= 5 && previous.size == width * height && current.size == width * height)
        var bestError = Double.POSITIVE_INFINITY
        var bestX = 0
        var bestY = 0
        for (dy in -2..2) for (dx in -2..2) {
            var error = 0.0
            var count = 0
            for (y in 2 until height - 2) for (x in 2 until width - 2) {
                val oldX = x - dx
                val oldY = y - dy
                if (oldX !in 0 until width || oldY !in 0 until height) continue
                val oldValue = previous[oldY * width + oldX].toInt() and 255
                val newValue = current[y * width + x].toInt() and 255
                error += abs(newValue - oldValue)
                count++
            }
            if (count > 0) {
                val meanError = error / count
                if (meanError < bestError) {
                    bestError = meanError
                    bestX = dx
                    bestY = dy
                }
            }
        }
        return bestX to bestY
    }

    internal fun classifyMotion(dx: Int, dy: Int): Int = when {
        dy >= 1 -> 1       // scene content moved down: likely player/camera moved upward
        dy <= -1 -> -1
        abs(dx) >= 1 -> 2
        else -> 0
    }

    private fun emptyMemory() = JSONObject()
        .put("format", "climber-video-memory-v1")
        .put("videos", 0)
        .put("frames", 0)
        .put("upwardEpisodes", 0)
        .put("downwardEpisodes", 0)
        .put("lateralEpisodes", 0)
        .put("patterns", JSONArray())
}
