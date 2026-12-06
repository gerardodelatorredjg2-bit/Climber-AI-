package com.climberai.learning

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ExperienceStore(context: Context) :
    SQLiteOpenHelper(context, "climber_experiences.db", null, 1) {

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
        // Keep the private replay log bounded on lower-memory phones.
        writableDatabase.execSQL(
            "DELETE FROM experiences WHERE id NOT IN (SELECT id FROM experiences ORDER BY id DESC LIMIT 12000)"
        )
    }

    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM experiences", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun FloatArray.toBytes(): ByteArray {
        val buffer = ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (value in this) buffer.putFloat(value)
        return buffer.array()
    }
}
