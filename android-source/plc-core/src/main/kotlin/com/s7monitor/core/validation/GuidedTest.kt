package com.s7monitor.core.validation

import com.s7monitor.core.LinkException
import com.s7monitor.core.LinkLayer
import com.s7monitor.core.LinkMonitor
import com.s7monitor.core.S7ErrorException
import com.s7monitor.core.adapter.BusConfig
import com.s7monitor.core.adapter.BusSpeed
import com.s7monitor.core.adapter.PcAdapterSession
import com.s7monitor.core.adapter.UsbBulkPort
import com.s7monitor.core.history.ChangeDetector
import com.s7monitor.core.history.Evidence
import com.s7monitor.core.history.JournalLayout
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.s7.CpuMode
import com.s7monitor.core.s7.PlcBlock
import com.s7monitor.core.s7.S7Client
import com.s7monitor.core.toHex
import com.s7monitor.core.u16

enum class TestItem {
    CONNECTION, IDENTIFICATION, CPU_MODE, INPUTS, OUTPUTS, MARKERS, SPECIAL, ANALOG, TIMERS, COUNTERS, CHANGES, VARIABLES, STORED_DATES, PROGRAM
}

/** REFUSED: the CPU answered and said no. FAILED: no usable answer. EMPTY: read, but nothing to see. */
enum class TestOutcome { PASSED, EMPTY, REFUSED, FAILED, SKIPPED }

data class TestStep(val item: TestItem, val outcome: TestOutcome, val detail: String)

class TestResult(val steps: List<TestStep>, val speed: BusSpeed?, val identification: String, val program: ByteArray?)

/**
 * Tries every read the application relies on, once, against the real PLC. Read only, like the
 * rest of the application. A refusal does not stop the test; a lost link does.
 */
class GuidedTest(
    private val open: () -> UsbBulkPort,
    private val monitor: LinkMonitor,
    private val config: BusConfig,
    private val timeoutMs: Int,
    private val latestYear: Int,
    private val copyProgram: Boolean,
    private val observeMs: Long = 20_000,
    private val cancelled: () -> Boolean = { false },
    private val starting: (TestItem) -> Unit = {},
    private val finished: (TestStep) -> Unit = {}
) {
    private val steps = mutableListOf<TestStep>()
    private var speed: BusSpeed? = null
    private var identification = ""
    private var program: ByteArray? = null

    fun run(): TestResult {
        // The configured speed first, then the others: the user may not know it.
        val speeds = listOf(config.speed) + (BusSpeed.entries - config.speed)
        val failures = mutableListOf<String>()
        starting(TestItem.CONNECTION)
        for (candidate in speeds) {
            if (cancelled()) break
            try {
                if (trySpeed(candidate)) break
            } catch (error: LinkException) {
                if (speed != null) {
                    // The link worked, then broke during a later step.
                    TestItem.entries.firstOrNull { item -> steps.none { it.item == item } }
                        ?.let { add(it, TestOutcome.FAILED, "${error.layer}: ${error.message}") }
                    break
                }
                failures += "${candidate.label}: ${error.layer}: ${error.message}"
                // Another speed cannot repair the cable or the permission. It may change what the adapter
                // does, because the speed is part of its configuration.
                if (error.layer == LinkLayer.USB) break
            }
        }
        if (speed == null) add(TestItem.CONNECTION, TestOutcome.FAILED, failures.joinToString("\n").ifEmpty { "Cancelled" })
        for (item in TestItem.entries) if (steps.none { it.item == item }) add(item, TestOutcome.SKIPPED, "")
        return TestResult(steps, speed, identification, program)
    }

    private fun trySpeed(candidate: BusSpeed): Boolean = open().use { port ->
        val session = PcAdapterSession(port, config.copy(speed = candidate), monitor, timeoutMs)
        try {
            session.openAdapter()
            session.connectPlc()
            val client = S7Client(session, monitor).apply { setup() }
            speed = candidate
            add(TestItem.CONNECTION, TestOutcome.PASSED, "${candidate.label}, station ${config.plcStation}, PDU ${client.pduLength}, adapter ${session.adapterIdentity ?: "-"}")
            readAll(client)
            true
        } finally {
            session.close()
        }
    }

    private fun readAll(client: S7Client) {
        step(TestItem.IDENTIFICATION) { client.readIdentification().let { identification = it; it to it.isNotBlank() } }
        step(TestItem.CPU_MODE) {
            explained({ scanEvidence(client) }) { client.readCpuMode().let { it.name to (it != CpuMode.UNKNOWN) } }
        }
        for ((item, area) in listOf(TestItem.INPUTS to MemoryArea.INPUTS, TestItem.OUTPUTS to MemoryArea.OUTPUTS, TestItem.MARKERS to MemoryArea.MARKERS)) {
            step(item) { client.readRange(area, 0, 16).toHex() to true }
        }
        step(TestItem.SPECIAL) { client.readRange(MemoryArea.SPECIAL, 0, 32).toHex() to true }
        step(TestItem.ANALOG) { client.readRange(MemoryArea.ANALOG_IN, 0, 8).toHex() to true }
        step(TestItem.TIMERS) { elements(client, "T0", "T37", "T101") to true }
        step(TestItem.COUNTERS) { elements(client, "C0", "C1", "C2") to true }
        step(TestItem.CHANGES) { observe(client).let { (it.ifEmpty { "0" }) to it.isNotEmpty() } }
        var memory = ByteArray(0)
        step(TestItem.VARIABLES) { memory = client.readAvailable(MemoryArea.VARIABLES); "VB0-VB${memory.size - 1}" to true }
        if (memory.isNotEmpty()) step(TestItem.STORED_DATES) {
            JournalLayout.find(memory, latestYear).let { found ->
                found.joinToString("\n") { layout ->
                    val dates = layout.decode(memory.copyOfRange(layout.start, layout.start + layout.length)).map { it.time }
                    "VB${layout.start}, ${layout.count} x ${layout.recordSize}: ${dates.min()} - ${dates.max()}"
                } to found.isNotEmpty()
            }
        }
        if (copyProgram) step(TestItem.PROGRAM) {
            explained({ "Blocks in the CPU: ${client.listBlocks().ifEmpty { "none" }}" }) {
                client.readBlock(PlcBlock.PROGRAM).also { program = it }.let { "${it.size} bytes, ${it.copyOf(minOf(48, it.size)).toHex()}" to true }
            }
        }
    }

    /** Adds to a refusal what the CPU can still tell about it. */
    private fun <T> explained(more: () -> String, read: () -> T): T = try {
        read()
    } catch (error: S7ErrorException) {
        val detail = try { more() } catch (second: S7ErrorException) { second.message.orEmpty() }
        throw S7ErrorException(error.code, "${error.message}\n$detail")
    }

    /**
     * SMB0 holds the clock and scan bits and the switch position, SMW22 the last scan time. Raw
     * values, to compare a CPU in RUN with the same CPU in STOP. No mode is deduced from them.
     */
    private fun scanEvidence(client: S7Client): String {
        val samples = List(8) { client.readRange(MemoryArea.SPECIAL, 0, 24) }
        return "SMB0: ${samples.joinToString(" ") { it.copyOf(1).toHex() }}, SMW22: ${samples.joinToString(" ") { it.u16(22).toString() }}"
    }

    private fun elements(client: S7Client, vararg addresses: String) =
        addresses.joinToString(", ") { "$it: ${client.read(PlcAddress.parse(it)!!).hex}" }

    /** Input and output changes seen while the user operates something by hand. */
    private fun observe(client: S7Client): String {
        val detector = ChangeDetector()
        val seen = linkedMapOf<String, Int>()
        val end = System.nanoTime() + observeMs * 1_000_000
        while (System.nanoTime() < end && !cancelled()) {
            for (area in listOf(MemoryArea.INPUTS, MemoryArea.OUTPUTS)) {
                detector.update(area, client.readRange(area, 0, 16)).filter { it.evidence == Evidence.SEEN }
                    .forEach { seen[it.address] = (seen[it.address] ?: 0) + 1 }
            }
            Thread.sleep(OBSERVE_PAUSE_MS)
        }
        return seen.entries.joinToString(", ") { "${it.key} (${it.value})" }
    }

    /** [read] returns the detail, and whether it holds anything. */
    private fun step(item: TestItem, read: () -> Pair<String, Boolean>) {
        if (cancelled()) return
        starting(item)
        try {
            val (detail, found) = read()
            add(item, if (found) TestOutcome.PASSED else TestOutcome.EMPTY, detail)
        } catch (error: S7ErrorException) {
            add(item, TestOutcome.REFUSED, error.message.orEmpty())
        }
    }

    private fun add(item: TestItem, outcome: TestOutcome, detail: String) {
        val step = TestStep(item, outcome, detail)
        steps += step
        finished(step)
    }

    private companion object {
        const val OBSERVE_PAUSE_MS = 100L
    }
}
