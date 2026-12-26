package com.s7monitor.usb.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.s7monitor.core.LinkException
import com.s7monitor.core.LinkLayer
import com.s7monitor.core.LinkMonitor
import com.s7monitor.core.LinkStats
import com.s7monitor.core.S7ErrorException
import com.s7monitor.core.adapter.PcAdapterSession
import com.s7monitor.core.history.ChangeDetector
import com.s7monitor.core.history.EventCategory
import com.s7monitor.core.history.JournalEntry
import com.s7monitor.core.history.JournalLayout
import com.s7monitor.core.history.PlcEvent
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.plc.PlcValue
import com.s7monitor.core.s7.CpuMode
import com.s7monitor.core.s7.S7Client
import com.s7monitor.core.validation.GuidedTest
import com.s7monitor.core.validation.TestItem
import com.s7monitor.core.validation.TestResult
import com.s7monitor.core.validation.TestStep
import com.s7monitor.usb.data.AppSettings
import com.s7monitor.usb.data.MonitorDb
import com.s7monitor.usb.data.PlcProfile
import java.time.LocalDate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** OFFLINE: not asked to connect. ONLINE: the CPU answered an S7 request on this connection. */
enum class PlcStatus { OFFLINE, CONNECTING, ONLINE, RETRYING }

class Sample(val data: ByteArray, val timestamp: Long)

data class EngineState(
    val usb: UsbStatus = UsbStatus.ABSENT,
    val plc: PlcStatus = PlcStatus.OFFLINE,
    val profile: PlcProfile,
    /** Why the last attempt failed, with the layer that failed. */
    val problem: LinkException? = null,
    val cpuMode: CpuMode = CpuMode.UNKNOWN,
    val cpuIdentification: String = "",
    val adapterIdentity: String = "",
    val pduLength: Int = 0,
    /** Last values read. They keep their own timestamp and are stale unless [plc] is ONLINE. */
    val samples: Map<MemoryArea, Sample> = emptyMap(),
    val watch: Map<PlcAddress, Result<PlcValue>> = emptyMap(),
    val stats: LinkStats = LinkStats(),
    /** Last reading of the history stored by the PLC program, and what failed, by source id. */
    val sourcesReadAt: Long = 0,
    val sourceProblems: Map<Long, String> = emptyMap()
)

/**
 * Runs the PLC connection on one background thread: connect, poll, record changes, reconnect.
 * State is published on the main thread.
 */
class MonitorEngine(
    private val context: Context,
    private val db: MonitorDb,
    private val settings: AppSettings,
    private val adapter: AdapterSource = AndroidAdapterSource(context)
) {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(EngineState) -> Unit>()
    private val tasks = LinkedBlockingQueue<Task>()

    /** Main thread only. Each run has its own flag, so a stopped worker can never restart itself. */
    private var run: Run? = null

    var monitor = LinkMonitor()
        private set

    var state = EngineState(profile = db.profile(settings.selectedPlc))
        private set

    val running: Boolean get() = run != null

    /** Main thread only. Set while a guided test uses the adapter. */
    var testing = false
        private set
    @Volatile private var testCancelled = false

    /** Main thread only. Results of the current or last test, kept while the user visits other screens. */
    var testSteps = emptyList<TestStep>()
        private set
    var testCurrent: TestItem? = null
        private set

    /** One user of the adapter at a time, including a worker that is still closing its connection. */
    private val adapterLock = Any()

    private class Run(val profile: PlcProfile, val monitor: LinkMonitor) {
        @Volatile var active = true
    }

    private class Task(val run: Run?, val work: (S7Client) -> Unit, val fail: (Exception) -> Unit)

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refreshUsb()
        }
        val filter = IntentFilter(PERMISSION_ACTION).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        // The flag does not exist before Android 13. A forged broadcast only re-reads the USB status.
        //noinspection UnspecifiedRegisterReceiverFlag
        else context.registerReceiver(receiver, filter)
        closeInterruptedSessions()
        refreshUsb()
    }

    /** Dates the end of a session that Android killed, so the time since then never looks observed. */
    private fun closeInterruptedSessions() = db.profiles().forEach { profile ->
        val seen = settings.lastSeen(profile.id)
        if (seen == 0L) return@forEach
        db.add(listOf(PlcEvent(
            maxOf(seen, db.lastEventTime(profile.id)), profile.id, profile.name, EventCategory.MONITORING, detail = "Monitoring interrupted"
        )))
        settings.setLastSeen(profile.id, 0)
    }

    fun addListener(listener: (EngineState) -> Unit) {
        listeners += listener
        listener(state)
    }

    fun removeListener(listener: (EngineState) -> Unit) {
        listeners -= listener
    }

    fun refreshUsb() = publish { it.copy(usb = adapter.status()) }

    fun requestPermission() {
        val intent = Intent(PERMISSION_ACTION).setPackage(context.packageName)
        // Mutable because Android adds the answer to the intent.
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        adapter.requestPermission(PendingIntent.getBroadcast(context, 0, intent, flags))
    }

    fun adapterDescription(): String? = adapter.describe()

    fun selectProfile(profile: PlcProfile) {
        check(!running && !testing) { "Stop monitoring before changing PLC" }
        settings.selectedPlc = profile.id
        publish { EngineState(usb = it.usb, profile = profile) }
    }

    fun start() {
        if (running || testing) return
        check(settings.liveTestAuthorisedAt > 0) { "Live tests are not authorised" }
        check(adapter.status() == UsbStatus.READY) { "Adapter is not ready" }
        val next = Run(db.profile(settings.selectedPlc), LinkMonitor())
        run = next
        monitor = next.monitor
        publish { EngineState(usb = adapter.status(), plc = PlcStatus.CONNECTING, profile = next.profile) }
        // Not startForegroundService: Android kills the app if that service is stopped before it shows.
        context.startService(Intent(context, MonitorService::class.java))
        Thread({ synchronized(adapterLock) { work(next) } }, "plc-link").start()
    }

    /** Runs the guided test instead of monitoring. Listeners are told of each step; [done] comes on the main thread. */
    fun guidedTest(copyProgram: Boolean, done: (Result<TestResult>) -> Unit) {
        check(!running && !testing) { "Stop monitoring before the test" }
        check(settings.liveTestAuthorisedAt > 0) { "Live tests are not authorised" }
        testing = true
        testCancelled = false
        testSteps = emptyList()
        val profile = db.profile(settings.selectedPlc)
        // Large enough to keep every frame of the test for the report.
        monitor = LinkMonitor(capacity = 20_000)
        val test = GuidedTest(
            adapter::open, monitor, profile.bus, settings.timeoutMs, LocalDate.now().year + 1, copyProgram,
            cancelled = { testCancelled },
            starting = { item -> main.post { testCurrent = item; publish { it } } },
            finished = { step -> main.post { testSteps = testSteps + step; publish { it } } }
        )
        Thread({
            val result = runCatching { synchronized(adapterLock) { test.run() } }
            main.post {
                testing = false
                testCurrent = null
                refreshUsb()
                done(result)
            }
        }, "plc-test").start()
    }

    fun cancelTest() {
        testCancelled = true
    }

    fun stop() {
        val current = run ?: return
        current.active = false
        run = null
        tasks.offer(Task(null, {}, {})) // wakes the worker
        context.stopService(Intent(context, MonitorService::class.java))
        publish { it.copy(plc = PlcStatus.OFFLINE, cpuMode = CpuMode.UNKNOWN) }
    }

    /** Runs [work] between two polls. [done] is called on the main thread. */
    fun <T> request(work: (S7Client) -> T, done: (Result<T>) -> Unit) {
        val current = run
        if (current == null || state.plc != PlcStatus.ONLINE) {
            done(Result.failure(LinkException(LinkLayer.PLC, "PLC not connected")))
            return
        }
        tasks.offer(Task(
            current,
            { client -> val value = work(client); main.post { done(Result.success(value)) } },
            { error -> main.post { done(Result.failure(error)) } }
        ))
    }

    /** Reads now what the PLC program stores. The result reaches the screens through [state]. */
    fun readSources(done: (Result<Unit>) -> Unit) {
        val current = run
        request({ client -> readSources(current!!, client) }, done)
    }

    private fun readSources(run: Run, client: S7Client) {
        val problems = mutableMapOf<Long, String>()
        for (source in db.sources(run.profile.id)) {
            refusable {
                val now = System.currentTimeMillis()
                source.address?.let { db.addValue(source, client.read(it).decimal, now) }
                source.journal?.let { db.addJournal(source, readJournal(client, it), now) }
            }.onFailure { problems[source.id] = it.message.orEmpty() }
        }
        val now = System.currentTimeMillis()
        publish(run) { it.copy(sourcesReadAt = now, sourceProblems = problems) }
    }

    private fun publish(change: (EngineState) -> EngineState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { publish(change) }
            return
        }
        state = change(state)
        listeners.toList().forEach { it(state) }
    }

    /** Publishes from a worker, unless that run was stopped in the meantime. */
    private fun publish(run: Run, change: (EngineState) -> EngineState) {
        main.post { if (run === this.run) publish(change) }
    }

    private fun work(run: Run) {
        val detector = ChangeDetector { area -> db.lastStates(run.profile.id, EventCategory.of(area)) }
        var lastMode = CpuMode.UNKNOWN
        var attempt = 0
        var everOnline = false
        val reported = mutableSetOf<String>()
        var seenAt = 0L
        var sourcesAt = 0L
        record(run, EventCategory.MONITORING, detail = "Monitoring started")
        while (run.active) {
            var online = false
            try {
                adapter.open().use { port ->
                    val session = PcAdapterSession(port, run.profile.bus, run.monitor, settings.timeoutMs)
                    try {
                        session.openAdapter()
                        session.connectPlc()
                        val client = S7Client(session, run.monitor).apply { setup() }
                        val identification = optional { client.readIdentification() }.orEmpty()
                        online = true
                        attempt = 0
                        reported.clear()
                        record(run, EventCategory.CONNECTION, newValue = "ONLINE", detail = if (everOnline) "Reconnected" else "Connected")
                        everOnline = true
                        publish(run) {
                            it.copy(
                                plc = PlcStatus.ONLINE, problem = null, pduLength = client.pduLength,
                                cpuIdentification = identification, adapterIdentity = session.adapterIdentity.orEmpty()
                            )
                        }
                        val unsupported = mutableSetOf<MemoryArea>()
                        var modeSupported = true
                        while (run.active) {
                            val started = System.nanoTime()
                            val samples = poll(run, client, detector, unsupported)
                            var mode = CpuMode.UNKNOWN
                            if (modeSupported) {
                                val read = optional { client.readCpuMode() }
                                modeSupported = read != null
                                mode = read ?: CpuMode.UNKNOWN
                            }
                            if (mode != CpuMode.UNKNOWN && mode != lastMode) {
                                // The first reading is a starting point, not a transition.
                                if (lastMode != CpuMode.UNKNOWN) {
                                    record(run, EventCategory.CPU_MODE, oldValue = lastMode.name, newValue = mode.name)
                                }
                                lastMode = mode
                            }
                            val watch = settings.watchList(run.profile.id).mapNotNull(PlcAddress::parse)
                                .associateWith { address -> refusable { client.read(address) } }
                            publish(run) {
                                it.copy(
                                    samples = it.samples + samples, watch = watch, cpuMode = mode, stats = run.monitor.stats()
                                )
                            }
                            val now = System.currentTimeMillis()
                            if (now - seenAt > SEEN_INTERVAL_MS) {
                                seenAt = now
                                settings.setLastSeen(run.profile.id, now)
                            }
                            if (now - sourcesAt > SOURCES_INTERVAL_MS) {
                                sourcesAt = now
                                readSources(run, client)
                            }
                            serve(run, session, client, started)
                        }
                    } finally {
                        session.close()
                    }
                }
            } catch (error: Exception) {
                val problem = error as? LinkException ?: LinkException(LinkLayer.APP, error.message ?: error.javaClass.simpleName, error)
                run.monitor.info("${problem.layer}: ${problem.message}")
                if (online) {
                    detector.markGap()
                    record(run, EventCategory.CONNECTION, oldValue = "ONLINE", newValue = "LOST", detail = "${problem.layer}: ${problem.message}")
                } else if (reported.size < MAX_ERRORS_PER_OUTAGE && reported.add("${problem.layer}: ${problem.message}")) {
                    // Each different error once per outage: repeated retries would bury the real history,
                    // but a later error can explain the first one.
                    record(run, EventCategory.COMMUNICATION_ERROR, detail = "${problem.layer}: ${problem.message}")
                }
                publish(run) {
                    it.copy(
                        usb = adapter.status(), plc = PlcStatus.RETRYING, problem = problem,
                        cpuMode = CpuMode.UNKNOWN, stats = run.monitor.stats()
                    )
                }
                rejectTasks()
                pause(run, RETRY_SECONDS[attempt.coerceAtMost(RETRY_SECONDS.lastIndex)] * 1000L)
                attempt++
            }
        }
        rejectTasks()
        record(run, EventCategory.MONITORING, detail = "Monitoring stopped")
        settings.setLastSeen(run.profile.id, 0)
    }

    private fun poll(run: Run, client: S7Client, detector: ChangeDetector, unsupported: MutableSet<MemoryArea>): Map<MemoryArea, Sample> {
        val lengths = linkedMapOf(MemoryArea.INPUTS to 16, MemoryArea.OUTPUTS to 16)
        if (settings.markerBytes > 0) lengths[MemoryArea.MARKERS] = settings.markerBytes
        val samples = mutableMapOf<MemoryArea, Sample>()
        for ((area, length) in lengths) {
            if (area in unsupported) continue
            val data = optional { client.readRange(area, 0, length) }
            if (data == null) {
                unsupported += area
                record(run, EventCategory.COMMUNICATION_ERROR, address = area.symbol, detail = "The PLC refused to read this area")
                continue
            }
            val now = System.currentTimeMillis()
            samples[area] = Sample(data, now)
            db.add(detector.update(area, data).map { change ->
                PlcEvent(
                    now, run.profile.id, run.profile.name, EventCategory.of(area), change.address,
                    change.old?.let { if (it) "1" else "0" }.orEmpty(), if (change.new) "1" else "0", change.evidence.detail
                )
            })
        }
        return samples
    }

    /** Waits for the next poll while answering requests from the screens. */
    private fun serve(run: Run, session: PcAdapterSession, client: S7Client, started: Long) {
        while (run.active) {
            val wait = settings.refreshMs - (System.nanoTime() - started) / 1_000_000
            val task = if (wait > 0) tasks.poll(minOf(wait, KEEP_ALIVE_INTERVAL_MS), TimeUnit.MILLISECONDS) else tasks.poll()
            if (task == null) {
                if (wait <= KEEP_ALIVE_INTERVAL_MS) return
                session.keepAlive()
                continue
            }
            if (task.run !== run) continue
            try {
                task.work(client)
            } catch (error: S7ErrorException) {
                task.fail(error)
            } catch (error: Exception) {
                task.fail(error)
                throw error
            }
        }
    }

    private fun pause(run: Run, duration: Long) {
        val end = System.nanoTime() + duration * 1_000_000
        while (run.active) {
            val remaining = (end - System.nanoTime()) / 1_000_000
            if (remaining <= 0) return
            tasks.poll(remaining, TimeUnit.MILLISECONDS)?.fail?.invoke(LinkException(LinkLayer.PLC, "PLC not connected"))
        }
    }

    private fun rejectTasks() {
        while (true) (tasks.poll() ?: return).fail(LinkException(LinkLayer.PLC, "PLC not connected"))
    }

    /** Null when the PLC refuses the request. Any other failure ends the connection. */
    private fun <T> optional(block: () -> T): T? = refusable(block).getOrNull()

    private fun <T> refusable(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: S7ErrorException) {
        Result.failure(error)
    }

    private fun record(
        run: Run, category: EventCategory, address: String = "", oldValue: String = "", newValue: String = "", detail: String = ""
    ) = db.add(listOf(PlcEvent(System.currentTimeMillis(), run.profile.id, run.profile.name, category, address, oldValue, newValue, detail)))

    companion object {
        /** Read twice: the PLC may be writing a record while we read. Only what both readings show is kept. */
        fun readJournal(client: S7Client, layout: JournalLayout): List<JournalEntry> {
            fun read() = layout.decode(client.readRange(MemoryArea.VARIABLES, layout.start, layout.length))
            val first = read()
            return read().filter { it in first }
        }

        private const val PERMISSION_ACTION = "com.s7monitor.usb.USB_PERMISSION"
        private const val KEEP_ALIVE_INTERVAL_MS = 1000L
        private const val MAX_ERRORS_PER_OUTAGE = 5
        private const val SEEN_INTERVAL_MS = 10_000L
        private const val SOURCES_INTERVAL_MS = 60_000L
        private val RETRY_SECONDS = intArrayOf(2, 5, 10, 30)
    }
}
