package com.s7monitor.core.history

import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.u16
import com.s7monitor.core.u8
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Where `plc-program/memorisation-s7-200.awl` keeps running time, starts and stops. The user loads
 * that program with Micro/WIN; this application only reads what it stored.
 */
object MemoryProgram {
    const val START = 9000
    const val HEADER = 24
    val RUN_SECONDS: PlcAddress = PlcAddress.parse("VD9000")!!
    val STARTS: PlcAddress = PlcAddress.parse("VD9004")!!
    val JOURNAL = JournalLayout(9100, 10, 100, 8)

    private const val SIGNATURE = 0x5337
    private const val STARTED = "1"
    private const val STOPPED = "2"
    private const val INTERRUPTED = "3"

    data class Header(val runSeconds: Long, val starts: Long, val running: Boolean, val clock: LocalDateTime?)

    /** Reads the [HEADER] bytes from VB[START]. Null when the program is not in this PLC. */
    fun header(data: ByteArray): Header? {
        if (data.size < HEADER || data.u16(10) != SIGNATURE) return null
        return Header(data.u32(0), data.u32(4), data[22].u8() and 1 == 1, PlcDate.decode(data, 12))
    }

    private fun ByteArray.u32(offset: Int): Long = u16(offset).toLong() shl 16 or u16(offset + 2).toLong()

    /**
     * Complete runs, from [entries] in the order they were stored. A start or a stop without its
     * partner was overwritten in the PLC or is still to come: it gives no duration, so it is left out.
     * After a power cut the end is the last second the PLC saw the machine run, so it is not exact.
     */
    fun periods(entries: List<JournalEntry>, zone: ZoneId): List<OnPeriod> {
        fun JournalEntry.millis() = time.atZone(zone).toInstant().toEpochMilli()
        return entries.zipWithNext().filter { (from, to) ->
            from.value == STARTED && (to.value == STOPPED || to.value == INTERRUPTED) && to.time >= from.time
        }.map { (from, to) -> OnPeriod(from.millis(), true, to.millis(), to.value == STOPPED) }
    }

    /** The start of a run that had not ended at the last reading. */
    fun openStart(entries: List<JournalEntry>): LocalDateTime? = entries.lastOrNull()?.takeIf { it.value == STARTED }?.time
}
