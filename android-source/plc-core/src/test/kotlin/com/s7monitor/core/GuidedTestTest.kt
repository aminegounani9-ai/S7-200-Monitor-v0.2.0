package com.s7monitor.core

import com.s7monitor.core.adapter.BusConfig
import com.s7monitor.core.adapter.BusSpeed
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.validation.*
import org.junit.Assert.*
import org.junit.Test

class GuidedTestTest {
    private val adapter = SimulatedAdapter()

    private fun run(program: Boolean = true, finished: (TestStep) -> Unit = {}, cancelled: () -> Boolean = { false }) = GuidedTest(
        { adapter }, LinkMonitor(), BusConfig(BusSpeed.KBPS_187_5), 60, 2030, program, observeMs = 250, cancelled = cancelled, finished = finished
    ).run()

    private fun TestResult.outcome(item: TestItem) = steps.single { it.item == item }.outcome

    @Test fun findsTheSpeedAndReportsEachItemOnce() {
        adapter.plcSpeed = BusSpeed.KBPS_9_6.code
        adapter.program = ByteArray(300)
        adapter.memory[MemoryArea.INPUTS.code] = ByteArray(16)
        adapter.memory[MemoryArea.OUTPUTS.code] = ByteArray(16)
        adapter.memory[MemoryArea.VARIABLES.code] = ByteArray(5120).also {
            bytes(0x02, 0x12, 0x25, 0x14, 0x30, 0, 0, 4).copyInto(it, 1000)
        }
        val result = run()
        assertEquals(BusSpeed.KBPS_9_6, result.speed)
        assertEquals(TestItem.entries.toSet(), result.steps.map { it.item }.toSet())
        assertEquals(TestItem.entries.size, result.steps.size)
        for (item in listOf(TestItem.CONNECTION, TestItem.CPU_MODE, TestItem.INPUTS, TestItem.VARIABLES, TestItem.STORED_DATES, TestItem.PROGRAM)) {
            assertEquals("$item", TestOutcome.PASSED, result.outcome(item))
        }
        assertEquals("nothing moved", TestOutcome.EMPTY, result.outcome(TestItem.CHANGES))
        assertEquals("a refusal does not stop the test", TestOutcome.REFUSED, result.outcome(TestItem.MARKERS))
        assertEquals(300, result.program!!.size)
    }

    @Test fun seesAnInputMoveDuringTheObservation() {
        val states = ArrayDeque((0..200).map { ByteArray(16).also { b -> b[0] = (it / 2 % 2).toByte() } })
        adapter.memory[MemoryArea.INPUTS.code] = ByteArray(16)
        adapter.memory[MemoryArea.OUTPUTS.code] = ByteArray(16)
        val mover = Thread {
            try { while (true) { adapter.memory[MemoryArea.INPUTS.code] = states.removeFirst(); Thread.sleep(40) } } catch (ignored: Exception) { }
        }.apply { start() }
        val step = run(program = false).steps.single { it.item == TestItem.CHANGES }
        mover.interrupt()
        assertEquals(TestOutcome.PASSED, step.outcome)
        assertTrue(step.detail, step.detail.startsWith("I0.0 ("))
    }

    /** As on the first real CPU 226: neither the mode nor the program block is given. */
    @Test fun refusalsAreExplainedWithWhatTheCpuStillTells() {
        adapter.modeByte = null
        adapter.memory[MemoryArea.SPECIAL.code] = ByteArray(32).also { it[0] = 0xF1.toByte(); it[23] = 1 }
        adapter.memory[MemoryArea.INPUTS.code] = ByteArray(16)
        adapter.memory[MemoryArea.OUTPUTS.code] = ByteArray(16)
        val result = run()
        val mode = result.steps.single { it.item == TestItem.CPU_MODE }
        assertEquals(TestOutcome.REFUSED, mode.outcome)
        assertTrue(mode.detail, "0x8104" in mode.detail && "SMB0: F1 F1" in mode.detail && "SMW22: 1 1" in mode.detail)
        val program = result.steps.single { it.item == TestItem.PROGRAM }
        assertEquals(TestOutcome.REFUSED, program.outcome)
        assertTrue(program.detail, program.detail.endsWith("Blocks in the CPU: 08: 1 (1), 0B: 1"))
    }

    @Test fun withoutPlcEverySpeedIsTriedAndNothingElseIsClaimed() {
        adapter.plcPresent = false
        val result = run()
        assertNull(result.speed)
        val connection = result.steps.first()
        assertEquals(TestOutcome.FAILED, connection.outcome)
        assertEquals(3, connection.detail.lines().size)
        assertTrue(result.steps.drop(1).all { it.outcome == TestOutcome.SKIPPED })
    }

    @Test fun silentAdapterIsReportedForEverySpeed() {
        adapter.silent = true
        val detail = run().steps.first().detail
        // The speed is part of the adapter configuration, so an adapter fault does not end the search.
        assertEquals(3, detail.lines().count { "ADAPTER" in it })
    }

    @Test fun lostLinkIsReportedOnTheStepThatBroke() {
        adapter.memory[MemoryArea.INPUTS.code] = ByteArray(16)
        val result = run(finished = { if (it.item == TestItem.INPUTS) adapter.silent = true })
        assertEquals(TestOutcome.PASSED, result.outcome(TestItem.INPUTS))
        assertEquals(TestOutcome.FAILED, result.outcome(TestItem.OUTPUTS))
        assertEquals(TestOutcome.SKIPPED, result.outcome(TestItem.PROGRAM))
    }
}
