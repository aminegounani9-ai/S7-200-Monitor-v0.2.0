package com.s7monitor.usb.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.s7monitor.core.adapter.BusConfig
import com.s7monitor.core.adapter.BusSpeed
import com.s7monitor.core.history.CounterReading
import com.s7monitor.core.history.EventCategory
import com.s7monitor.core.history.JournalEntry
import com.s7monitor.core.history.JournalLayout
import com.s7monitor.core.history.PlcEvent
import com.s7monitor.core.plc.DataType
import com.s7monitor.core.plc.PlcAddress
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class PlcProfile(
    val id: Long = 0,
    val name: String,
    val machine: String = "",
    val unit: String = "",
    val notes: String = "",
    val station: Int = 2,
    val localStation: Int = 0,
    val speed: BusSpeed = BusSpeed.KBPS_9_6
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

/** Where the PLC program keeps a trace of the past: one value, or a journal of dated records. */
data class PlcSource(
    val id: Long = 0, val plcId: Long, val name: String, val unit: String = "",
    val address: PlcAddress? = null, val journal: JournalLayout? = null
) {
    init { require((address == null) != (journal == null)) { "A source is either a value or a journal" } }
}

/** Something the PLC program stored. [plcTime] comes from the PLC clock and is empty for a plain value. */
data class PlcRecord(val sourceName: String, val plcTime: String, val value: String, val unit: String, val readAt: Long)

/** PLC profiles and recorded history. Upgrades only ever add tables: history is never dropped. */
class MonitorDb(context: Context) : SQLiteOpenHelper(context, "s7_io_history.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        createVersion2(db)
        createVersion3(db)
    }

    /** Version 1 (0.3.x) stored whole I/Q images in io_history. That table is left untouched. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createVersion2(db)
        if (oldVersion < 3) createVersion3(db)
    }

    private fun createVersion3(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE plc_source (
                id INTEGER PRIMARY KEY AUTOINCREMENT, plc_id INTEGER NOT NULL, name TEXT NOT NULL, unit TEXT NOT NULL,
                address TEXT, start INTEGER, record_size INTEGER, record_count INTEGER,
                value_offset INTEGER, value_type TEXT)"""
        )
        db.execSQL(
            """CREATE TABLE plc_record (
                id INTEGER PRIMARY KEY AUTOINCREMENT, source_id INTEGER NOT NULL, plc_id INTEGER NOT NULL,
                source_name TEXT NOT NULL, plc_time TEXT NOT NULL, value TEXT NOT NULL, unit TEXT NOT NULL,
                read_at INTEGER NOT NULL)"""
        )
        // The PLC overwrites its journal in a circle: the same record is read many times but kept once.
        db.execSQL("CREATE UNIQUE INDEX idx_plc_record ON plc_record(source_id, plc_time, value) WHERE plc_time<>''")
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

    fun sources(plcId: Long): List<PlcSource> =
        readableDatabase.rawQuery("SELECT * FROM plc_source WHERE plc_id=? ORDER BY name COLLATE NOCASE", arrayOf(plcId.toString())).use { cursor ->
            List(cursor.count) {
                cursor.moveToNext()
                val address = cursor.getString(cursor.getColumnIndexOrThrow("address"))
                val valueOffset = cursor.getColumnIndexOrThrow("value_offset")
                PlcSource(
                    cursor.long("id"), plcId, cursor.text("name"), cursor.text("unit"), address?.let { PlcAddress.parse(it) },
                    if (address != null) null else JournalLayout(
                        cursor.long("start").toInt(), cursor.long("record_size").toInt(), cursor.long("record_count").toInt(),
                        if (cursor.isNull(valueOffset)) null else cursor.getInt(valueOffset), DataType.valueOf(cursor.text("value_type"))
                    )
                )
            }
        }

    fun addSource(source: PlcSource): Long = writableDatabase.insertOrThrow("plc_source", null, ContentValues().apply {
        put("plc_id", source.plcId)
        put("name", source.name)
        put("unit", source.unit)
        put("address", source.address?.toString())
        source.journal?.let {
            put("start", it.start)
            put("record_size", it.recordSize)
            put("record_count", it.count)
            put("value_offset", it.valueOffset)
            put("value_type", it.valueType.name)
        }
    })

    fun deleteSource(id: Long, withRecords: Boolean) {
        writableDatabase.delete("plc_source", "id=?", arrayOf(id.toString()))
        if (withRecords) writableDatabase.delete("plc_record", "source_id=?", arrayOf(id.toString()))
    }

    /** Keeps journal records not seen before. Returns how many were new. */
    fun addJournal(source: PlcSource, entries: List<JournalEntry>, readAt: Long): Int = entries.sortedBy { it.time }.count {
        writableDatabase.insertWithOnConflict(
            "plc_record", null, record(source, it.time.format(PLC_TIME), it.value, readAt), SQLiteDatabase.CONFLICT_IGNORE
        ) != -1L
    }

    /** Keeps a value only when it differs from the last one kept. */
    fun addValue(source: PlcSource, value: String, readAt: Long): Boolean {
        val last = readableDatabase.rawQuery(
            "SELECT value FROM plc_record WHERE source_id=? ORDER BY id DESC LIMIT 1", arrayOf(source.id.toString())
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        if (last == value) return false
        writableDatabase.insertOrThrow("plc_record", null, record(source, "", value, readAt))
        return true
    }

    private fun record(source: PlcSource, plcTime: String, value: String, readAt: Long) = ContentValues().apply {
        put("source_id", source.id)
        put("plc_id", source.plcId)
        put("source_name", source.name)
        put("plc_time", plcTime)
        put("value", value)
        put("unit", source.unit)
        put("read_at", readAt)
    }

    /** Newest first: by PLC date for journal records, by reading date for plain values. */
    fun records(plcId: Long, limit: Int = -1): List<PlcRecord> = readableDatabase.rawQuery(
        "SELECT * FROM plc_record WHERE plc_id=? ORDER BY plc_time='' DESC, plc_time DESC, id DESC LIMIT $limit", arrayOf(plcId.toString())
    ).use { cursor ->
        List(cursor.count) {
            cursor.moveToNext()
            PlcRecord(cursor.text("source_name"), cursor.text("plc_time"), cursor.text("value"), cursor.text("unit"), cursor.long("read_at"))
        }
    }

    /** Dated records kept from one journal, by PLC date. */
    fun journal(sourceId: Long): List<JournalEntry> = readableDatabase.rawQuery(
        "SELECT plc_time, value FROM plc_record WHERE source_id=? AND plc_time<>'' ORDER BY plc_time, id", arrayOf(sourceId.toString())
    ).use { cursor -> List(cursor.count) { cursor.moveToNext(); JournalEntry(LocalDateTime.parse(cursor.getString(0), PLC_TIME), cursor.getString(1)) } }

    /** Every value kept for a counter, oldest first. Text that is not a whole number is left out. */
    fun counterReadings(sourceId: Long): List<CounterReading> = readableDatabase.rawQuery(
        "SELECT value, read_at FROM plc_record WHERE source_id=? ORDER BY id", arrayOf(sourceId.toString())
    ).use { cursor ->
        // A high value is kept as "65535 (-1)": a counter is the unsigned part.
        List(cursor.count) { cursor.moveToNext(); cursor.getString(0).substringBefore(' ').toLongOrNull()?.let { CounterReading(cursor.getLong(1), it) } }.filterNotNull()
    }

    /** Last recorded state of each bit, to compare with the first reading of a new session. */
    fun lastStates(plcId: Long, category: EventCategory): Map<String, Boolean> = readableDatabase.rawQuery(
        "SELECT address, new_value FROM event WHERE id IN (SELECT MAX(id) FROM event WHERE plc_id=? AND category=? AND address LIKE '%.%' GROUP BY address)",
        arrayOf(plcId.toString(), category.name)
    ).use { cursor -> List(cursor.count) { cursor.moveToNext(); cursor.getString(0) to (cursor.getString(1) == "1") }.toMap() }

    fun lastEventTime(plcId: Long): Long = readableDatabase.rawQuery(
        "SELECT MAX(timestamp_ms) FROM event WHERE plc_id=?", arrayOf(plcId.toString())
    ).use { it.moveToFirst(); it.getLong(0) }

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

    private companion object {
        val PLC_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
    }
}
