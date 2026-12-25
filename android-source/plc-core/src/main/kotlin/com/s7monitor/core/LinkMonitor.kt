package com.s7monitor.core

data class TraceEntry(val timestamp: Long, val direction: Direction, val data: ByteArray, val note: String) {
    enum class Direction { TX, RX, INFO }
}

data class LinkStats(
    val requests: Long = 0,
    val responses: Long = 0,
    val timeouts: Long = 0,
    val errors: Long = 0,
    val lastSuccess: Long? = null,
    val lastRoundTripMs: Long? = null,
    val averageRoundTripMs: Double? = null
) {
    /** Share of requests that got a valid answer, or null before the first request. */
    val qualityPercent: Int?
        get() = if (requests == 0L) null else ((responses * 100) / requests).toInt()
}

/** Counts exchanges and keeps the most recent raw frames for the exported diagnostic log. */
class LinkMonitor(
    private val capacity: Int = 2000,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val trace = ArrayDeque<TraceEntry>()
    private var current = LinkStats()

    @Synchronized fun stats(): LinkStats = current
    @Synchronized fun entries(): List<TraceEntry> = trace.toList()

    @Synchronized
    fun frame(direction: TraceEntry.Direction, data: ByteArray, note: String = "") {
        if (trace.size >= capacity) trace.removeFirst()
        trace.addLast(TraceEntry(clock(), direction, data.copyOf(), note))
    }

    fun info(note: String) = frame(TraceEntry.Direction.INFO, ByteArray(0), note)

    /** Runs one request, recording its outcome. A refusal by the PLC still counts as a response. */
    fun <T> measure(block: () -> T): T {
        val start = clock()
        synchronized(this) { current = current.copy(requests = current.requests + 1) }
        try {
            return block().also { answered(start) }
        } catch (error: S7ErrorException) {
            answered(start)
            throw error
        } catch (error: LinkTimeoutException) {
            synchronized(this) { current = current.copy(timeouts = current.timeouts + 1) }
            throw error
        } catch (error: LinkException) {
            synchronized(this) { current = current.copy(errors = current.errors + 1) }
            throw error
        }
    }

    @Synchronized
    private fun answered(start: Long) {
        val now = clock()
        val elapsed = now - start
        val count = current.responses + 1
        val average = ((current.averageRoundTripMs ?: 0.0) * (count - 1) + elapsed) / count
        current = current.copy(
            responses = count, lastSuccess = now, lastRoundTripMs = elapsed, averageRoundTripMs = average
        )
    }
}
