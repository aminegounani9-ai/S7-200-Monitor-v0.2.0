package com.s7monitor.usb.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.s7monitor.core.adapter.BusConfig
import com.s7monitor.core.adapter.BusSpeed
import com.s7monitor.core.history.EventCategory
import com.s7monitor.core.history.PlcEvent

data class PlcProfile(
    val id: Long = 0,
    val name: String,
    val machine: String = "",
    val unit: String = "",
    val notes: String = "",
    val station: Int = 2,
    val localStation: Int = 0,
    val speed: BusSpeed = BusSpeed.KBPS_187_5
) {
    val bus: BusConfig get() = BusConfig(speed, station, localStation)
}

data class EventFilter(
    val plcId: Long? = null,
    val category: EventCategory? = null,
    val text: String = "",
    val from: Long? = null,
    val to: Long? = null
)

/** PLC profiles and recorded history. Upgrades only ever add tables: history is never dropped. */
class MonitorDb(context: Context) : SQLiteOpenHelper(context, "s7_io_history.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) = createVersion2(db)

    /** Version 1 (0.3.x) stored whole I/Q images in io_history. That table is left untouched. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createVersion2(db)
    }

    private fun createVersion2(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE plc (
                id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, machine TEXT NOT NULL,
                unit TEXT NOT NULL, notes TEXT NOT NULL, station INTEGER NOT NULL,
                local_station INTEGER NOT NULL, speed TEXT NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE event (
                id INTEGER PRIMARY KEY AUTOINCREMENT, timestamp_ms INTEGER NOT NULL,
                plc_id INTEGER NOT NULL, plc_name TEXT NOT NULL, category TEXT NOT NULL,
                address TEXT NOT NULL, old_value TEXT NOT NULL, new_value TEXT NOT NULL,
                detail TEXT NOT NULL)"""
        )
        db.execSQL("CREATE INDEX idx_event_time ON event(timestamp_ms)")
        db.execSQL("CREATE INDEX idx_event_address ON event(plc_id, address, timestamp_ms)")
        db.insertOrThrow("plc", null, values(PlcProfile(name = "S7-200 CPU 226")))
    }

    fun profiles(): List<PlcProfile> =
        readableDatabase.rawQuery("SELECT * FROM plc ORDER BY name COLLATE NOCASE", null).use { cursor ->
            List(cursor.count) { cursor.moveToNext(); profile(cursor) }
        }

    /** The selected profile, or the first one. There is always at least one. */
    fun profile(id: Long): PlcProfile = profiles().let { all -> all.firstOrNull { it.id == id } ?: all.first() }

    fun save(profile: PlcProfile): Long =
        if (profile.id == 0L) writableDatabase.insertOrThrow("plc", null, values(profile))
        else profile.id.also {
            writableDatabase.update("plc", values(profile), "id=?", arrayOf(it.toString()))
        }

    /** Removes the profile only. Its recorded events carry the PLC name and are kept. */
    fun deleteProfile(id: Long) {
        writableDatabase.delete("plc", "id=? AND (SELECT COUNT(*) FROM plc) > 1", arrayOf(id.toString()))
    }

    fun add(events: List<PlcEvent>) {
        if (events.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            events.forEach { event ->
                db.insertOrThrow("event", null, ContentValues().apply {
                    put("timestamp_ms", event.timestamp)
                    put("plc_id", event.plcId)
                    put("plc_name", event.plcName)
                    put("category", event.category.name)
                    put("address", event.address)
                    put("old_value", event.oldValue)
                    put("new_value", event.newValue)
                    put("detail", event.detail)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun count(filter: EventFilter): Long {
        val (where, arguments) = where(filter)
        return readableDatabase.rawQuery("SELECT COUNT(*) FROM event $where", arguments)
            .use { it.moveToFirst(); it.getLong(0) }
    }

    /** Newest first, for the screen. */
    fun latest(filter: EventFilter, limit: Int): List<PlcEvent> {
        val (where, arguments) = where(filter)
        return readableDatabase.rawQuery("SELECT * FROM event $where ORDER BY id DESC LIMIT $limit", arguments)
            .use { cursor -> List(cursor.count) { cursor.moveToNext(); event(cursor) } }
    }

    /** Streams every matching event, oldest first, so an export is never cut short. */
    fun <T> stream(filter: EventFilter, block: (Sequence<PlcEvent>) -> T): T {
        val (where, arguments) = where(filter)
        return readableDatabase.rawQuery("SELECT * FROM event $where ORDER BY id", arguments).use { cursor ->
            block(generateSequence { if (cursor.moveToNext()) event(cursor) else null })
        }
    }

    /** Addresses with at least one recorded change, for the trend selector. */
    fun changedAddresses(plcId: Long): List<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT address FROM event WHERE plc_id=? AND address<>'' ORDER BY address", arrayOf(plcId.toString())
    ).use { cursor -> List(cursor.count) { cursor.moveToNext(); cursor.getString(0) } }

    private fun where(filter: EventFilter): Pair<String, Array<String>> {
        val conditions = mutableListOf<String>()
        val arguments = mutableListOf<String>()
        fun condition(sql: String, vararg values: Any) {
            conditions += sql
            values.forEach { arguments += it.toString() }
        }
        filter.plcId?.let { condition("plc_id=CAST(? AS INTEGER)", it) }
        filter.category?.let { condition("category=?", it.name) }
        filter.from?.let { condition("timestamp_ms>=CAST(? AS INTEGER)", it) }
        filter.to?.let { condition("timestamp_ms<CAST(? AS INTEGER)", it) }
        if (filter.text.isNotBlank()) {
            val escaped = filter.text.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            condition("(address LIKE ? ESCAPE '\\' OR detail LIKE ? ESCAPE '\\')", "%$escaped%", "%$escaped%")
        }
        val sql = if (conditions.isEmpty()) "" else "WHERE " + conditions.joinToString(" AND ")
        return sql to arguments.toTypedArray()
    }

    private fun values(profile: PlcProfile) = ContentValues().apply {
        put("name", profile.name)
        put("machine", profile.machine)
        put("unit", profile.unit)
        put("notes", profile.notes)
        put("station", profile.station)
        put("local_station", profile.localStation)
        put("speed", profile.speed.name)
    }

    private fun Cursor.text(column: String) = getString(getColumnIndexOrThrow(column))
    private fun Cursor.long(column: String) = getLong(getColumnIndexOrThrow(column))

    private fun profile(cursor: Cursor) = PlcProfile(
        cursor.long("id"), cursor.text("name"), cursor.text("machine"), cursor.text("unit"), cursor.text("notes"),
        cursor.long("station").toInt(), cursor.long("local_station").toInt(), BusSpeed.valueOf(cursor.text("speed"))
    )

    private fun event(cursor: Cursor) = PlcEvent(
        cursor.long("timestamp_ms"), cursor.long("plc_id"), cursor.text("plc_name"),
        EventCategory.valueOf(cursor.text("category")), cursor.text("address"),
        cursor.text("old_value"), cursor.text("new_value"), cursor.text("detail")
    )
}
