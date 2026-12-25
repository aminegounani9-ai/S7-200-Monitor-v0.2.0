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

/** How the application knows about a change. Only [SEEN] gives its exact time. */
enum class Evidence(val detail: String) {
    SEEN(""),
    AFTER_GAP("Changed during an interruption, exact time unknown"),
    WHILE_STOPPED("Changed while not monitored, exact time unknown"),
    FIRST_READ("State at the first reading")
}

/** [old] is null when no earlier state is known. */
data class BitChange(val area: MemoryArea, val byte: Int, val bit: Int, val old: Boolean?, val new: Boolean, val evidence: Evidence) {
    val address: String get() = "${area.symbol}$byte.$bit"
}

/**
 * Compares successive samples bit by bit. The first sample of an area is compared with [lastKnown],
 * the states already in the history, so that a stale state is never carried into a new session.
 * After [markGap], differences are flagged, because the change happened at an unknown moment
 * while the PLC was not being read.
 */
class ChangeDetector(private val lastKnown: (MemoryArea) -> Map<String, Boolean> = { emptyMap() }) {
    private val previous = mutableMapOf<MemoryArea, ByteArray>()
    private val afterGap = mutableSetOf<MemoryArea>()

    fun markGap() {
        afterGap += previous.keys
    }

    fun update(area: MemoryArea, sample: ByteArray): List<BitChange> {
        val before = previous.put(area, sample.copyOf())
        val gap = afterGap.remove(area)
        if (before == null) return firstSample(area, sample)
        if (before.size != sample.size) return emptyList()
        val changes = mutableListOf<BitChange>()
        for (index in sample.indices) {
            val difference = before[index].toInt() xor sample[index].toInt()
            for (bit in 0..7) if ((difference shr bit) and 1 == 1) {
                val new = isSet(sample, index, bit)
                changes += BitChange(area, index, bit, !new, new, if (gap) Evidence.AFTER_GAP else Evidence.SEEN)
            }
        }
        return changes
    }

    /** Signals never recorded and at 0 are left out: their first change says they were at 0. */
    private fun firstSample(area: MemoryArea, sample: ByteArray): List<BitChange> {
        val known = lastKnown(area)
        return sample.indices.flatMap { index ->
            (0..7).mapNotNull { bit ->
                val new = isSet(sample, index, bit)
                val old = known["${area.symbol}$index.$bit"]
                when {
                    old == null && new -> BitChange(area, index, bit, null, true, Evidence.FIRST_READ)
                    old != null && old != new -> BitChange(area, index, bit, old, new, Evidence.WHILE_STOPPED)
                    else -> null
                }
            }
        }
    }

    private fun isSet(sample: ByteArray, index: Int, bit: Int) = (sample[index].toInt() shr bit) and 1 == 1
}
