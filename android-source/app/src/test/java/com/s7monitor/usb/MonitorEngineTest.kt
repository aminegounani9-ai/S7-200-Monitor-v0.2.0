package com.s7monitor.usb

import android.app.Application
import android.app.PendingIntent
import com.s7monitor.core.LinkLayer
import com.s7monitor.core.SimulatedAdapter
import com.s7monitor.core.history.EventCategory
import com.s7monitor.core.history.JournalLayout
import com.s7monitor.core.history.OnPeriod
import com.s7monitor.core.history.PlcEvent
import com.s7monitor.core.history.onPeriods
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.s7.CpuMode
import com.s7monitor.core.validation.TestItem
import com.s7monitor.core.validation.TestResult
import com.s7monitor.usb.data.AppSettings
import com.s7monitor.usb.data.EventFilter
import com.s7monitor.usb.data.MonitorDb
import com.s7monitor.usb.data.PlcSource
import com.s7monitor.usb.link.AdapterSource
import com.s7monitor.usb.link.MonitorEngine
import com.s7monitor.usb.link.PlcStatus
import com.s7monitor.usb.link.UsbStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The engine with the simulated adapter: threads, reconnection and what reaches the history. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class MonitorEngineTest {
    private val context = RuntimeEnvironment.getApplication()
    private val simulated = SimulatedAdapter()
    private val source = object : AdapterSource {
        override fun status() = UsbStatus.READY
        override fun describe() = "simulated"
        override fun requestPermission(answer: PendingIntent) = Unit
        override fun open() = simulated
    }
    private val settings = AppSettings(context).apply { refreshMs = 20; timeoutMs = 60 }
    private val db = MonitorDb(context)
    private val engine = MonitorEngine(context, db, settings, source)

    @Before fun memory() {
        simulated.memory[MemoryArea.INPUTS.code] = ByteArray(16)
        simulated.memory[MemoryArea.OUTPUTS.code] = ByteArray(16)
    }

    @After fun stop() {
        engine.stop()
        Thread.sleep(200)
        db.close()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 6_000_000_000
        while (!condition()) {
            assertTrue("Timeout: $what, ${engine.state.problem?.message}", System.nanoTime() < end)
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
    }

    private fun events(category: EventCategory) = db.stream(EventFilter(category = category)) { it.toList() }

    @Test fun nothingIsSentWithoutAuthorisation() {
        assertThrows(IllegalStateException::class.java) { engine.start() }
        assertTrue(simulated.received.isEmpty())
    }

    @Test fun recordsChangesModeAndInterruptions() {
        settings.liveTestAuthorisedAt = 1
        engine.start()
        waitFor("online") { engine.state.plc == PlcStatus.ONLINE && engine.state.samples.size == 2 }
        waitFor("mode") { engine.state.cpuMode == CpuMode.RUN }
        assertTrue(events(EventCategory.INPUT).isEmpty())

        simulated.memory[MemoryArea.INPUTS.code] = ByteArray(16).also { it[0] = 4 }
        waitFor("input change") { events(EventCategory.INPUT).isNotEmpty() }
        events(EventCategory.INPUT).single().let {
            assertEquals(listOf("I0.2", "0", "1", ""), listOf(it.address, it.oldValue, it.newValue, it.detail))
        }
        simulated.modeByte = 0x03
        waitFor("stop") { events(EventCategory.CPU_MODE).isNotEmpty() }
        assertEquals("STOP", events(EventCategory.CPU_MODE).single().newValue)

        simulated.silent = true
        waitFor("loss") { engine.state.plc == PlcStatus.RETRYING }
        assertEquals(LinkLayer.PLC, engine.state.problem?.layer)
        assertEquals(CpuMode.UNKNOWN, engine.state.cpuMode)
        simulated.memory[MemoryArea.OUTPUTS.code] = ByteArray(16).also { it[1] = 1 }
        simulated.silent = false
        waitFor("reconnection") { events(EventCategory.OUTPUT).isNotEmpty() }
        assertTrue(events(EventCategory.OUTPUT).single().detail.isNotEmpty())
        assertEquals(listOf("ONLINE", "LOST", "ONLINE"), events(EventCategory.CONNECTION).map { it.newValue })
    }

    @Test fun killedSessionIsClosedAndStaleStatesAreCorrected() {
        db.add(listOf(
            PlcEvent(1000, 1, "PLC", EventCategory.CONNECTION, newValue = "ONLINE"),
            PlcEvent(2000, 1, "PLC", EventCategory.OUTPUT, "Q0.0", "0", "1")
        ))
        settings.setLastSeen(1, 9000)
        settings.liveTestAuthorisedAt = 1
        val next = MonitorEngine(context, db, settings, source)
        assertEquals(9000L, events(EventCategory.MONITORING).single().timestamp)
        assertEquals(0L, settings.lastSeen(1))
        next.start()
        try {
            waitFor("corrected state") { events(EventCategory.OUTPUT).size == 2 }
        } finally {
            next.stop()
        }
        assertEquals("0", events(EventCategory.OUTPUT).last().newValue)
        val period = db.stream(EventFilter()) { onPeriods(it, "Q0.0") }.single()
        assertEquals(OnPeriod(2000, true, 9000, false), period)
        waitFor("stop event") { events(EventCategory.MONITORING).last().detail == "Monitoring stopped" }
    }

    @Test fun importsWhatTheProgramStored() {
        simulated.memory[MemoryArea.VARIABLES.code] = ByteArray(5120).also {
            byteArrayOf(0x02, 0x12, 0x25, 0x14, 0x30, 0, 0, 4, 0, 7).copyInto(it, 1010)
            it[203] = 42
        }
        db.addSource(PlcSource(plcId = 1, name = "Starts", journal = JournalLayout(1000, 10, 3, 8)))
        db.addSource(PlcSource(plcId = 1, name = "Hours", address = PlcAddress.parse("VD200")))
        val refused = db.addSource(PlcSource(plcId = 1, name = "Marker", address = PlcAddress.parse("MB0")))
        settings.liveTestAuthorisedAt = 1
        engine.start()
        waitFor("records") { engine.state.sourcesReadAt > 0 }
        assertEquals(listOf("" to "42", "2002-12-25 14:30:00" to "7"), db.records(1).map { it.plcTime to it.value })
        assertEquals(setOf(refused), engine.state.sourceProblems.keys)
        assertEquals(PlcStatus.ONLINE, engine.state.plc)
    }

    @Test fun guidedTestRunsAloneAndKeepsItsResults() {
        assertThrows(IllegalStateException::class.java) { engine.guidedTest(false) {} }
        settings.liveTestAuthorisedAt = 1
        simulated.plcPresent = false
        var result: TestResult? = null
        engine.guidedTest(true) { result = it.getOrThrow() }
        engine.start()
        assertTrue("monitoring waits for the test", !engine.running)
        waitFor("test") { result != null }
        assertEquals(null, result!!.speed)
        assertEquals(TestItem.entries.size, engine.testSteps.size)
        simulated.plcPresent = true
        engine.start()
        waitFor("online after the test") { engine.state.plc == PlcStatus.ONLINE }
        assertThrows(IllegalStateException::class.java) { engine.guidedTest(false) {} }
    }

    @Test fun guidedTestCanFollowMonitoringThatNeverConnected() {
        settings.liveTestAuthorisedAt = 1
        simulated.plcPresent = false
        engine.start()
        waitFor("retrying") { engine.state.plc == PlcStatus.RETRYING }
        engine.stop()
        var result: TestResult? = null
        engine.guidedTest(false) { result = it.getOrThrow() }
        waitFor("test") { result != null }
        assertEquals(TestItem.entries.size, result!!.steps.size)
    }

    @Test fun answersScreenRequestsAndRefusals() {
        settings.liveTestAuthorisedAt = 1
        engine.start()
        waitFor("online") { engine.state.plc == PlcStatus.ONLINE }
        var good: ByteArray? = null
        var refused: Throwable? = null
        engine.request({ it.readRange(MemoryArea.INPUTS, 0, 2) }) { good = it.getOrNull() }
        engine.request({ it.readRange(MemoryArea.VARIABLES, 0, 2) }) { refused = it.exceptionOrNull() }
        waitFor("answers") { good != null && refused != null }
        assertEquals(PlcStatus.ONLINE, engine.state.plc)
        engine.stop()
        assertEquals(PlcStatus.OFFLINE, engine.state.plc)
        waitFor("stop event") { events(EventCategory.MONITORING).size == 2 }
    }
}
