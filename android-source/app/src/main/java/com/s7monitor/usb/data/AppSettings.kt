package com.s7monitor.usb.data

import android.content.Context
import java.util.Locale

/** What a bit means on the machine: it is working, or it has a fault. */
data class MachineSignal(val address: String, val fault: Boolean, val name: String)

class AppSettings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var french: Boolean
        get() = store.getBoolean("french", Locale.getDefault().language == "fr")
        set(value) = store.edit().putBoolean("french", value).apply()

    var refreshMs: Int
        get() = store.getInt("refreshMs", 1000)
        set(value) = store.edit().putInt("refreshMs", value).apply()

    var timeoutMs: Int
        get() = store.getInt("timeoutMs", 1000)
        set(value) = store.edit().putInt("timeoutMs", value).apply()

    /** Marker bytes read and recorded from MB0. 0 turns marker recording off. */
    var markerBytes: Int
        get() = store.getInt("markerBytes", 0)
        set(value) = store.edit().putInt("markerBytes", value).apply()

    var selectedPlc: Long
        get() = store.getLong("selectedPlc", 0)
        set(value) = store.edit().putLong("selectedPlc", value).apply()

    /** When the user authorised tests with the adapter protocol, or 0. */
    var liveTestAuthorisedAt: Long
        get() = store.getLong("liveTestAuthorisedAt", 0)
        set(value) = store.edit().putLong("liveTestAuthorisedAt", value).apply()

    /** Last time the PLC was being monitored, or 0 after a normal stop. Android can kill the app without notice. */
    fun lastSeen(plcId: Long): Long = store.getLong("lastSeen.$plcId", 0)
    fun setLastSeen(plcId: Long, time: Long) = store.edit().putLong("lastSeen.$plcId", time).apply()

    /** Signals the user named for a machine, in the order they were added. */
    fun machineSignals(plcId: Long): List<MachineSignal> = store.getString("signals.$plcId", "").orEmpty().lines().mapNotNull { line ->
        val parts = line.split('|', limit = 3)
        if (parts.size == 3) MachineSignal(parts[0], parts[1] == "FAULT", parts[2]) else null
    }

    fun setMachineSignals(plcId: Long, signals: List<MachineSignal>) = store.edit().putString("signals.$plcId", signals.joinToString("\n") {
        "${it.address}|${if (it.fault) "FAULT" else "RUN"}|${it.name.replace('\n', ' ')}"
    }).apply()

    /** Rate per minute of a stored value that is a counter, 0 when no rate is given, null when it is not a counter. */
    fun counterRate(sourceId: Long): Double? = store.getString("counter.$sourceId", null)?.toDoubleOrNull()

    fun setCounterRate(sourceId: Long, perMinute: Double?) = store.edit().putString("counter.$sourceId", perMinute?.toString()).apply()

    fun watchList(plcId: Long): List<String> =
        store.getString("watch.$plcId", "").orEmpty().split(' ').filter { it.isNotEmpty() }

    fun setWatchList(plcId: Long, addresses: List<String>) =
        store.edit().putString("watch.$plcId", addresses.joinToString(" ")).apply()

    companion object {
        /** Offered lengths of the marker area to record. The last one is the whole area. */
        val MARKER_CHOICES = listOf(0, 4, 8, 16, 32)
    }
}
