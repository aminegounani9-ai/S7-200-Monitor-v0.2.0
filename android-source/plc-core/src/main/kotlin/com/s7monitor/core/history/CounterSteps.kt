package com.s7monitor.core.history

/** One value of a counter that the PLC program keeps, and when the phone first read it. */
data class CounterReading(val time: Long, val value: Long)

/**
 * What a counter did between two readings. [increase] is null when the counter went down: it was
 * reset in between, so what was counted before the reset is unknown.
 */
data class CounterStep(val from: CounterReading, val to: CounterReading) {
    val increase: Long? get() = (to.value - from.value).takeIf { it >= 0 }
}

/** Steps between successive [readings], oldest first. */
fun counterSteps(readings: List<CounterReading>): List<CounterStep> = readings.zipWithNext(::CounterStep)

/** Time needed to count [amount] at [perMinute], in milliseconds. An estimate, never a measured running time. */
fun estimatedTime(amount: Long, perMinute: Double): Long {
    require(perMinute > 0) { "The rate must be above zero" }
    return (amount / perMinute * 60_000).toLong()
}
