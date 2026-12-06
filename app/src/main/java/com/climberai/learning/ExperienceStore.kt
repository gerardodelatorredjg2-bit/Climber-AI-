package com.climberai.learning

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ExperienceStore(context: Context) :
    SQLiteOpenHelper(context, "climber_experiences_v2.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE experiences (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at INTEGER NOT NULL,
                state BLOB NOT NULL,
                action INTEGER NOT NULL,
                reward REAL NOT NULL
            )""".trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun add(state: FloatArray, action: Int, reward: Float) {
        val values = ContentValues().apply {
            put("created_at", System.currentTimeMillis())
            put("state", state.toBytes())
            put("action", action)
            put("reward", reward)
        }
        writableDatabase.insert("experiences", null, values)
        writableDatabase.execSQL(
            "DELETE FROM experiences WHERE id NOT IN (SELECT id FROM experiences ORDER BY id DESC LIMIT 12000)"
        )
    }

    /** Similar-scene recall: successful actions are reused when the coarse scene looks alike. */
    @Synchronized
    fun actionBias(state: FloatArray): FloatArray {
        val rewardSums = FloatArray(8)
        val similaritySums = FloatArray(8)
        readableDatabase.rawQuery(
            "SELECT state, action, reward FROM experiences ORDER BY id DESC LIMIT 240", null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val stored = cursor.getBlob(0).toFloatArray()
                if (stored.size != state.size) continue
                val action = cursor.getInt(1).coerceIn(0, 7)
                val reward = cursor.getFloat(2).coerceIn(-1f, 1f)
                // Compare the coarse luminance layout first; it is cheap enough for older phones.
                val n = minOf(96, state.size)
                var distance = 0f
                for (i in 0 until n) {
                    val delta = state[i] - stored[i]
                    distance += delta * delta
                }
                distance /= n.toFloat()
                val similarity = 1f / (0.06f + distance)
                rewardSums[action] += similarity * reward
                similaritySums[action] += similarity
            }
        }
        return FloatArray(8) { action ->
            if (similaritySums[action] <= 0f) 0f
            else ((rewardSums[action] / similaritySums[action]).coerceIn(-1f, 1f) *
                (similaritySums[action] / 3f).coerceIn(0f, 1f) * 0.40f)
        }
    }

    @Synchronized
    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM experiences", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    /** Compact, portable JSON: states are quantized to signed 8-bit values and Base64 encoded. */
    @Synchronized
    fun exportJson(): JSONArray {
        val result = JSONArray()
        readableDatabase.rawQuery(
            "SELECT created_at, state, action, reward FROM experiences ORDER BY id ASC", null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val bytes = cursor.getBlob(1)
                val floats = bytes.toFloatArray()
                val quantized = ByteArray(floats.size) { i ->
                    (floats[i].coerceIn(-1f, 1f) * 127f).toInt().toByte()
                }
                result.put(JSONObject()
                    .put("t", cursor.getLong(0))
                    .put("a", cursor.getInt(2))
                    .put("r", cursor.getDouble(3))
                    .put("n", floats.size)
                    .put("s", Base64.encodeToString(quantized, Base64.NO_WRAP)))
            }
        }
        return result
    }

    @Synchronized
    fun replaceFromJson(items: JSONArray) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("experiences", null, null)
            val start = (items.length() - 12000).coerceAtLeast(0)
            for (i in start until items.length()) {
                val item = items.getJSONObject(i)
                val count = item.getInt("n").coerceIn(1, 4096)
                val packed = Base64.decode(item.getString("s"), Base64.NO_WRAP)
                require(packed.size == count) { "Experiencia JSON dañada" }
                val state = FloatArray(count) { index -> packed[index].toInt() / 127f }
                val values = ContentValues().apply {
                    put("created_at", item.optLong("t", System.currentTimeMillis()))
                    put("state", state.toBytes())
                    put("action", item.getInt("a").coerceIn(0, 7))
                    put("reward", item.getDouble("r").toFloat().coerceIn(-1f, 1f))
                }
                db.insertOrThrow("experiences", null, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun FloatArray.toBytes(): ByteArray {
        val buffer = ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (value in this) buffer.putFloat(value)
        return buffer.array()
    }

    private fun ByteArray.toFloatArray(): FloatArray {
        if (isEmpty()) return FloatArray(0)
        val count = size / 4
        val buffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { buffer.float }
    }
}
