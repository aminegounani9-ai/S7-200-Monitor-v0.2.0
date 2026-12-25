package com.s7monitor.core.history

import com.s7monitor.core.plc.MemoryArea

enum class EventCategory {
    INPUT, OUTPUT, MARKER, CPU_MODE, MONITORING, CONNECTION, COMMUNICATION_ERROR;

    companion object {
        fun of(area: MemoryArea): EventCategory = when (area) {
            MemoryArea.INPUTS -> INPUT
            MemoryArea.OUTPUTS -> OUTPUT
            else -> MARKER
        }
    }
}

/** One line of history. Always something the application itself observed. */
data class PlcEvent(
    val timestamp: Long,
    val plcId: Long,
    val plcName: String,
    val category: EventCategory,
    val address: String = "",
    val oldValue: String = "",
    val newValue: String = "",
    val detail: String = ""
)

data class BitChange(val area: MemoryArea, val byte: Int, val bit: Int, val old: Boolean, val new: Boolean, val afterGap: Boolean) {
    val address: String get() = "${area.symbol}$byte.$bit"
}

/**
 * Compares successive samples bit by bit. The first sample of an area is only a starting point:
 * it is not evidence that anything changed. After [markGap], differences are flagged, because the
 * change happened at an unknown moment while the PLC was not being read.
 */
class ChangeDetector {
    private val previous = mutableMapOf<MemoryArea, ByteArray>()
    private val afterGap = mutableSetOf<MemoryArea>()

    fun markGap() {
        afterGap += previous.keys
    }

    fun update(area: MemoryArea, sample: ByteArray): List<BitChange> {
        val before = previous.put(area, sample.copyOf())
        val gap = afterGap.remove(area)
        if (before == null || before.size != sample.size) return emptyList()
        val changes = mutableListOf<BitChange>()
        for (index in sample.indices) {
            val difference = before[index].toInt() xor sample[index].toInt()
            for (bit in 0..7) if ((difference shr bit) and 1 == 1) {
                val new = (sample[index].toInt() shr bit) and 1 == 1
                changes += BitChange(area, index, bit, !new, new, gap)
            }
        }
        return changes
    }
}
