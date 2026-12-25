package com.s7monitor.usb.data

import android.content.Context
import java.util.Locale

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

    /** The signal that shows the machine is working, chosen by the user. */
    fun machineSignal(plcId: Long): String = store.getString("machine.$plcId", "").orEmpty()
    fun setMachineSignal(plcId: Long, address: String) = store.edit().putString("machine.$plcId", address).apply()

    fun watchList(plcId: Long): List<String> =
        store.getString("watch.$plcId", "").orEmpty().split(' ').filter { it.isNotEmpty() }

    fun setWatchList(plcId: Long, addresses: List<String>) =
        store.edit().putString("watch.$plcId", addresses.joinToString(" ")).apply()
}
