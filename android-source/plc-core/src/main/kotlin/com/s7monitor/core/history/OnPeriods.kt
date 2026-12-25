package com.s7monitor.core.history

/**
 * A time during which a signal was seen at 1. When a bound is not exact, the signal was already
 * at 1 when observation began, or still at 1 when it ended. [end] is null while it is at 1 now.
 */
data class OnPeriod(val start: Long, val startExact: Boolean, val end: Long?, val endExact: Boolean) {
    fun duration(now: Long): Long = (end ?: now) - start
}

/**
 * ON periods of [address] from the recorded [events], oldest first. Time when the PLC was not
 * being read is never counted: a period stops at the interruption and resumes after it.
 */
fun onPeriods(events: Sequence<PlcEvent>, address: String): List<OnPeriod> {
    val periods = mutableListOf<OnPeriod>()
    var on = false
    var open: OnPeriod? = null
    var resumed = false

    fun close(time: Long, exact: Boolean) {
        open?.let { periods += it.copy(end = time, endExact = exact) }
        open = null
    }

    for (event in events) when {
        event.category == EventCategory.CONNECTION && event.newValue == "ONLINE" ->
            if (on && open == null) {
                open = OnPeriod(event.timestamp, false, null, false)
                resumed = true
            }
        event.category == EventCategory.CONNECTION || event.category == EventCategory.MONITORING ->
            close(event.timestamp, exact = false)
        event.address == address && (event.newValue == "0" || event.newValue == "1") -> {
            on = event.newValue == "1"
            val seen = event.detail.isEmpty()
            when {
                on && open == null -> open = OnPeriod(event.timestamp, seen, null, false)
                // It went off during the interruption, so it was not on when reading resumed.
                !on && !seen && resumed -> open = null
                !on -> close(event.timestamp, exact = seen)
            }
            resumed = false
        }
    }
    open?.let { periods += it }
    return periods
}
