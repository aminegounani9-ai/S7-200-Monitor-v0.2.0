package com.s7monitor.usb

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class IoHistoryEntry(
    val timestamp: Long,
    val inputsHex: String,
    val outputsHex: String
)

class IoHistoryDb(context: Context) :
    SQLiteOpenHelper(context, "s7_io_history.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE io_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp_ms INTEGER NOT NULL,
                inputs_hex TEXT NOT NULL,
                outputs_hex TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_io_history_timestamp ON io_history(timestamp_ms DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Keep existing history; schema upgrades must be additive.
    }

    @Synchronized
    fun add(inputs: ByteArray, outputs: ByteArray, timestamp: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("timestamp_ms", timestamp)
            put("inputs_hex", inputs.toHex())
            put("outputs_hex", outputs.toHex())
        }
        writableDatabase.insertOrThrow("io_history", null, values)
    }

    @Synchronized
    fun latest(limit: Int = 500): List<IoHistoryEntry> {
        val rows = mutableListOf<IoHistoryEntry>()
        readableDatabase.rawQuery(
            "SELECT timestamp_ms, inputs_hex, outputs_hex FROM io_history ORDER BY timestamp_ms DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 5000).toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(IoHistoryEntry(cursor.getLong(0), cursor.getString(1), cursor.getString(2)))
            }
        }
        return rows
    }

    @Synchronized
    fun count(): Long {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM io_history", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}
