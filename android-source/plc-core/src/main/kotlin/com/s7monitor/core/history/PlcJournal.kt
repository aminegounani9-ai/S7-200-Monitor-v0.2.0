package com.s7monitor.core.history

import com.s7monitor.core.plc.DataType
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.plc.PlcValue
import com.s7monitor.core.u8
import java.time.DateTimeException
import java.time.LocalDateTime

/**
 * The date format of the S7-200 READ_RTC instruction: year, month, day, hour, minute, second in
 * BCD, a reserved byte at 0, then the day of the week with 1 for Sunday.
 */
object PlcDate {
    const val SIZE = 8

    /** Null unless the six bytes at [offset] are a real date. The PLC clock has no time zone. */
    fun decode(data: ByteArray, offset: Int = 0): LocalDateTime? {
        if (offset + 6 > data.size) return null
        val part = (0 until 6).map { bcd(data[offset + it].u8()) ?: return null }
        return try {
            LocalDateTime.of(2000 + part[0], part[1], part[2], part[3], part[4], part[5])
        } catch (error: DateTimeException) {
            null
        }
    }

    private fun bcd(value: Int): Int? = if (value shr 4 > 9 || value and 0x0F > 9) null else (value shr 4) * 10 + (value and 0x0F)

    /** All eight bytes must fit: six arbitrary bytes look like a date far too easily. */
    internal fun decodeFull(data: ByteArray, offset: Int): LocalDateTime? {
        if (offset + SIZE > data.size || data[offset + 6].u8() != 0) return null
        return decode(data, offset)?.takeIf { it.dayOfWeek.value % 7 + 1 == data[offset + 7].u8() }
    }
}

data class JournalEntry(val time: LocalDateTime, val value: String)

/**
 * Records that the PLC program stores in V memory: [count] records of [recordSize] bytes from
 * VB[start]. Each begins with a date and may hold a value at [valueOffset].
 */
data class JournalLayout(
    val start: Int, val recordSize: Int, val count: Int, val valueOffset: Int? = null, val valueType: DataType = DataType.WORD
) {
    val length: Int get() = recordSize * count

    init {
        require(recordSize >= 6) { "A record holds at least 6 date bytes" }
        require(start >= 0 && count > 0 && start + length <= MemoryArea.VARIABLES.size) { "Outside V memory" }
        require(valueType == DataType.BYTE || valueType == DataType.WORD || valueType == DataType.DWORD) { "Unsupported value type" }
        require(valueOffset == null || valueOffset >= 6 && valueOffset + valueType.bytes <= recordSize) { "The value must follow the date, inside the record" }
    }

    /** Slots without a valid date are left out: they are empty, or the layout is wrong. */
    fun decode(data: ByteArray): List<JournalEntry> = (0 until count).mapNotNull { slot ->
        val offset = slot * recordSize
        PlcDate.decode(data, offset)?.let { time ->
            JournalEntry(time, valueOffset?.let {
                val raw = data.copyOfRange(offset + it, offset + it + valueType.bytes)
                PlcValue(PlcAddress(MemoryArea.VARIABLES, valueType, start + offset + it), raw, 0).decimal
            }.orEmpty())
        }
    }

    companion object {
        /**
         * Places in V memory that look like dates, grouped into evenly spaced records. These are
         * suggestions: only the PLC program tells what a date means.
         */
        fun find(memory: ByteArray, latestYear: Int): List<JournalLayout> {
            val offsets = memory.indices.filter { offset ->
                PlcDate.decodeFull(memory, offset)?.let { it.year <= latestYear } == true
            }
            val found = mutableListOf<JournalLayout>()
            var index = 0
            while (index < offsets.size) {
                val size = offsets.getOrNull(index + 1)?.minus(offsets[index])?.takeIf { it in PlcDate.SIZE..MAX_RECORD }
                var last = index
                if (size != null) while (last + 1 < offsets.size && offsets[last + 1] - offsets[last] == size) last++
                found += JournalLayout(offsets[index], if (last > index) size!! else PlcDate.SIZE, last - index + 1)
                index = last + 1
            }
            return found
        }

        private const val MAX_RECORD = 64
    }
}
