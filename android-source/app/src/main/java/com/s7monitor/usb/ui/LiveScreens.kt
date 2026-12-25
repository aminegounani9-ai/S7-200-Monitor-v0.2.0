package com.s7monitor.usb.ui

import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.s7monitor.core.TraceEntry
import com.s7monitor.core.history.PlcEvent
import com.s7monitor.core.plc.DataType
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.plc.PlcValue
import com.s7monitor.core.s7.CpuMode
import com.s7monitor.core.toHex
import com.s7monitor.usb.MainActivity
import com.s7monitor.usb.data.EventFilter
import com.s7monitor.usb.link.EngineState
import com.s7monitor.usb.link.PlcStatus
import com.s7monitor.usb.link.UsbStatus

class DashboardScreen(activity: MainActivity) : Screen(activity, ScreenId.DASHBOARD) {
    private val usb: TextView
    private val plc: TextView
    private val mode: TextView
    private val identification: TextView
    private val lastRead: TextView
    private val problem = ui.text("", 14f, Palette.ORANGE)
    private val connect: Button = ui.button("") { toggle() }
    private val permission: Button = ui.button(tr("Autoriser l'USB", "Allow USB")) { engine.requestPermission() }
    private val recent: LinearLayout
    private var refreshedAt = 0L

    init {
        with(ui) {
            val card = body.card(engine.state.profile.name)
            usb = card.field(tr("Adaptateur USB", "USB adapter"))
            plc = card.field(tr("Communication PLC", "PLC communication"))
            mode = card.field(tr("Mode CPU", "CPU mode"))
            identification = card.field(tr("Identification CPU", "CPU identification"))
            lastRead = card.field(tr("Dernière lecture valide", "Last valid read"))
            card.addView(problem)
            card.buttons(connect, permission)
            card.addView(muted(tr(
                "Le mode RUN/STOP est celui de la CPU. Il n'indique pas si la machine tourne.",
                "RUN/STOP is the CPU mode. It does not tell whether the machine is running."
            )))
            recent = body.card(tr("Derniers événements", "Latest events"))
        }
    }

    private fun toggle() = if (engine.running) engine.stop() else connect()

    override fun update(state: EngineState) {
        when (state.usb) {
            UsbStatus.ABSENT -> usb.show(tr("Non branché", "Not plugged in"), Palette.MUTED)
            UsbStatus.NO_PERMISSION -> usb.show(tr("Autorisation requise", "Permission needed"), Palette.ORANGE)
            UsbStatus.READY -> usb.show(tr("Prêt", "Ready"), Palette.GREEN)
        }
        plc.show(activity.plcText(state.plc), when (state.plc) {
            PlcStatus.ONLINE -> Palette.GREEN
            PlcStatus.OFFLINE -> Palette.MUTED
            PlcStatus.CONNECTING, PlcStatus.RETRYING -> Palette.ORANGE
        })
        when (state.cpuMode) {
            CpuMode.RUN -> mode.show("RUN", Palette.GREEN)
            CpuMode.STOP -> mode.show("STOP", Palette.RED)
            CpuMode.UNKNOWN -> mode.show(
                if (state.plc == PlcStatus.ONLINE) tr("Non fourni par la CPU", "Not provided by the CPU") else tr("Non lu", "Not read"),
                Palette.MUTED
            )
        }
        identification.text = state.cpuIdentification.ifEmpty { "-" }
        lastRead.text = state.samples.values.maxOfOrNull { it.timestamp }?.let(::formatTime) ?: "-"
        problem.text = state.problem?.let(::layerText).orEmpty()
        connect.text = if (engine.running) tr("Déconnecter", "Disconnect") else tr("Connecter au PLC", "Connect to PLC")
        connect.isEnabled = !engine.testing && (engine.running || state.usb == UsbStatus.READY)
        permission.isEnabled = state.usb == UsbStatus.NO_PERMISSION
        // The event list changes slowly; do not query the database on every poll.
        val now = System.currentTimeMillis()
        if (now - refreshedAt > 2000) {
            refreshedAt = now
            activity.background({ db.latest(EventFilter(plcId = state.profile.id), 6) }) { showRecent(it.getOrDefault(emptyList())) }
        }
    }

    private fun showRecent(events: List<PlcEvent>) {
        if (recent.childCount > 1) recent.removeViews(1, recent.childCount - 1)
        if (events.isEmpty()) recent.addView(ui.muted(tr("Aucun événement enregistré.", "No event recorded yet.")))
        events.forEach { recent.addView(eventView(ui, it)) }
    }
}

internal fun TextView.show(value: String, color: Int) {
    text = value
    setTextColor(color)
}

internal fun eventSummary(ui: Ui, event: PlcEvent): String {
    val change = if (event.oldValue.isEmpty() && event.newValue.isEmpty()) ""
    else "${event.oldValue.ifEmpty { "-" }} → ${event.newValue}"
    return listOf(event.address.ifEmpty { categoryText(ui, event.category) }, change, detailText(ui, event.detail))
        .filter { it.isNotEmpty() }.joinToString("   ")
}

internal fun eventView(ui: Ui, event: PlcEvent) = ui.column().apply {
    setPadding(0, ui.dp(5), 0, ui.dp(5))
    addView(ui.text(eventSummary(ui, event), 14f))
    addView(ui.text("${formatTime(event.timestamp)}  ${event.plcName}", 12f, Palette.MUTED))
}

/** Lines of a value table: address, type, value, then hex and binary. */
internal fun valueView(ui: Ui, value: PlcValue) = ui.column().apply {
    setPadding(0, ui.dp(6), 0, ui.dp(6))
    val type = if (value.address.type == DataType.ELEMENT) ui.tr("brut", "raw") else value.address.type.label
    addView(ui.text("${value.address}  $type  ${value.decimal}", 15f, bold = true))
    addView(ui.text("${value.hex}   ${value.binary}", 12f, Palette.MUTED, mono = true))
    addView(ui.text(formatTime(value.timestamp), 12f, Palette.MUTED))
}

class OnlineScreen(activity: MainActivity) : Screen(activity, ScreenId.ONLINE) {
    private val input = ui.input("I0.0  QB0  VW100  T37")
    private val list: LinearLayout
    private val note = ui.muted("")

    init {
        with(ui) {
            val add = body.card(tr("Adresses surveillées", "Watched addresses"))
            add.addView(input)
            add.buttons(ui.button(tr("Ajouter", "Add")) { add() })
            add.addView(note)
            list = body.card()
        }
    }

    private fun add() {
        val address = PlcAddress.parse(input.text.toString())
        if (address == null) {
            input.error = tr("Adresse S7-200 invalide", "Not a valid S7-200 address")
            return
        }
        val plc = engine.state.profile.id
        settings.setWatchList(plc, (settings.watchList(plc) + address.toString()).distinct())
        input.text.clear()
        update(engine.state)
    }

    override fun update(state: EngineState) {
        note.text = if (state.plc == PlcStatus.ONLINE) tr("Lecture en cours", "Reading live")
        else tr("PLC non connecté : aucune valeur n'est affichée.", "PLC not connected: no value is shown.")
        list.removeAllViews()
        val watched = settings.watchList(state.profile.id)
        if (watched.isEmpty()) list.addView(ui.muted(tr("Ajoutez une adresse pour la lire en continu.", "Add an address to read it continuously.")))
        watched.mapNotNull(PlcAddress::parse).forEach { address ->
            val result = state.watch[address].takeIf { state.plc == PlcStatus.ONLINE }
            val line = result?.fold({ valueView(ui, it) }, { ui.text("$address  ${layerText(it)}", 14f, Palette.ORANGE) })
                ?: ui.text("$address  -", 15f)
            list.addView(ui.row().apply {
                addView(line, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ui.button(tr("Retirer", "Remove")) {
                    settings.setWatchList(state.profile.id, watched - address.toString())
                    update(engine.state)
                })
            })
        }
    }
}

class IoScreen(activity: MainActivity) : Screen(activity, ScreenId.IO) {
    private val areas = listOf(MemoryArea.INPUTS, MemoryArea.OUTPUTS, MemoryArea.MARKERS)
    private val freshness = areas.associateWith { ui.muted("") }
    private val rows: Map<MemoryArea, List<BitRow>>

    init {
        rows = with(ui) {
            areas.associateWith { area ->
                val title = when (area) {
                    MemoryArea.INPUTS -> tr("Entrées I", "Inputs I")
                    MemoryArea.OUTPUTS -> tr("Sorties Q", "Outputs Q")
                    else -> tr("Mémentos M", "Markers M")
                }
                val card = body.card(title)
                card.addView(freshness[area])
                val count = if (area == MemoryArea.MARKERS) settings.markerBytes else 16
                List(count) { index -> BitRow(ui, "${area.symbol}B$index").also(card::addView) }
            }
        }
        body.addView(ui.muted(tr(
            "Q est l'image des sorties dans la CPU. Les adresses sans module physique peuvent aussi répondre.",
            "Q is the CPU output image. Addresses without a physical module may answer too."
        )))
    }

    override fun update(state: EngineState) {
        val online = state.plc == PlcStatus.ONLINE
        areas.forEach { area ->
            val sample = state.samples[area]
            freshness.getValue(area).text = when {
                area == MemoryArea.MARKERS && settings.markerBytes == 0 -> tr("Lecture désactivée dans Paramètres.", "Reading is off in Application settings.")
                sample == null -> tr("Non lu", "Not read")
                online -> tr("Lu le ", "Read at ") + formatTime(sample.timestamp)
                else -> tr("PLC déconnecté. Dernière valeur du ", "PLC disconnected. Last value from ") + formatTime(sample.timestamp)
            }
            rows.getValue(area).forEachIndexed { index, row ->
                row.show(sample?.data?.getOrNull(index)?.let { it.toInt() and 0xFF }, online)
            }
        }
    }
}

class DiagnosticsScreen(activity: MainActivity) : Screen(activity, ScreenId.DIAGNOSTICS) {
    private val values = mutableMapOf<String, TextView>()
    private val adapter: TextView
    private val frames = ui.text("", 11f, Palette.MUTED, mono = true)

    init {
        with(ui) {
            val link = body.card(tr("Liaison", "Link"))
            fun add(key: String, fr: String, en: String) { values[key] = link.field(tr(fr, en)) }
            add("plc", "Communication PLC", "PLC communication")
            add("problem", "Dernier problème", "Last problem")
            add("station", "Station PLC / locale", "PLC / local station")
            add("speed", "Vitesse demandée", "Requested speed")
            add("adapter", "Réponse adaptateur", "Adapter answer")
            add("cpu", "Identification CPU", "CPU identification")
            add("pdu", "Taille message S7", "S7 message size")
            add("requests", "Requêtes / réponses", "Requests / responses")
            add("timeouts", "Timeouts / erreurs", "Timeouts / errors")
            add("quality", "Qualité", "Quality")
            add("time", "Temps moyen / dernier", "Average / last time")
            add("success", "Dernière réponse valide", "Last valid answer")
            adapter = ui.text(size = 13f, mono = true)
            body.card(tr("Adaptateur USB", "USB adapter")).addView(adapter)
            val log = body.card(tr("Trames récentes", "Recent frames"))
            log.buttons(
                ui.button(tr("Actualiser", "Refresh")) { showFrames() },
                ui.button(tr("Exporter le journal", "Export log")) { exportLog(activity) }
            )
            log.addView(frames)
        }
        showFrames()
    }

    private fun showFrames() {
        frames.text = engine.monitor.entries().takeLast(30).joinToString("\n") { traceLine(it) }
            .ifEmpty { tr("Aucune trame échangée.", "No frame exchanged.") }
    }

    override fun update(state: EngineState) {
        fun set(key: String, value: String) { values.getValue(key).text = value }
        val stats = state.stats
        set("plc", activity.plcText(state.plc))
        set("problem", state.problem?.let(::layerText) ?: "-")
        set("station", "${state.profile.station} / ${state.profile.localStation}")
        set("speed", state.profile.speed.label)
        set("adapter", state.adapterIdentity.ifEmpty { "-" })
        set("cpu", state.cpuIdentification.ifEmpty { "-" })
        set("pdu", if (state.pduLength > 0) "${state.pduLength}" else "-")
        set("requests", "${stats.requests} / ${stats.responses}")
        set("timeouts", "${stats.timeouts} / ${stats.errors}")
        set("quality", stats.qualityPercent?.let { "$it %" } ?: "-")
        set("time", stats.averageRoundTripMs?.let { "%.0f / %d ms".format(it, stats.lastRoundTripMs) } ?: "-")
        set("success", stats.lastSuccess?.let(::formatTime) ?: "-")
        adapter.text = engine.adapterDescription() ?: tr("Non branché", "Not plugged in")
    }
}

internal fun traceLine(entry: TraceEntry) =
    "${formatTime(entry.timestamp)} ${entry.direction} ${entry.data.toHex()}${entry.note}"

internal fun exportLog(activity: MainActivity) {
    val log = diagnosticLog(activity)
    activity.saveDocument("s7-200-diagnostic.txt", "text/plain") { output -> output.bufferedWriter().use(log) }
}

/** Captures the state now, and returns what writes it. */
internal fun diagnosticLog(activity: MainActivity): (java.io.Writer) -> Unit {
    val state = activity.app.engine.state
    val monitor = activity.app.engine.monitor
    val entries = monitor.entries()
    val stats = monitor.stats()
    val adapter = activity.app.engine.adapterDescription()
    return { writer ->
        writer.write("S7-200 Monitor ${activity.app.versionName}\n${formatTime(System.currentTimeMillis())}\n")
        writer.write("Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL}\n$adapter\n")
        writer.write("PLC ${state.plc}, station ${state.profile.station}, local ${state.profile.localStation}, ${state.profile.speed.label}\n")
        writer.write("CPU '${state.cpuIdentification}', adapter '${state.adapterIdentity}', PDU ${state.pduLength}\n")
        writer.write("Problem: ${state.problem?.layer} ${state.problem?.message}\n$stats\n\n")
        entries.forEach { writer.write(traceLine(it) + "\n") }
    }
}

class MemoryScreen(activity: MainActivity) : Screen(activity, ScreenId.MEMORY) {
    private val types = listOf(DataType.BYTE, DataType.WORD, DataType.DWORD, DataType.BIT)
    private var area = MemoryArea.VARIABLES
    private var type = DataType.BYTE
    private val start = ui.input("0", "0", number = true)
    private val count = ui.input("16", "16", number = true)
    private val find = ui.input("VW100")
    private val read: Button = ui.button(tr("Lire", "Read")) { read() }
    private val status = ui.muted("")
    private val results: LinearLayout

    init {
        with(ui) {
            val form = body.card(tr("Lecture seule", "Read only"))
            form.labelled(tr("Zone", "Area"), spinner(MemoryArea.entries.map { it.symbol }, area.ordinal) { area = MemoryArea.entries[it] })
            form.labelled(tr("Regrouper en", "Group as"), spinner(types.map { it.label }, 0) { type = types[it] })
            form.labelled(tr("Première adresse", "First address"), start)
            form.labelled(tr("Nombre (1 à 64)", "Count (1 to 64)"), count)
            form.buttons(read)
            form.labelled(tr("Ou une adresse précise", "Or one exact address"), find)
            form.buttons(ui.button(tr("Rechercher", "Find")) {
                val address = PlcAddress.parse(find.text.toString())
                if (address == null) find.error = tr("Adresse S7-200 invalide", "Not a valid S7-200 address") else read(listOf(address))
            })
            form.addView(status)
            results = body.card()
            results.addView(muted(tr(
                "Les temporisateurs T et compteurs C s'affichent en octets bruts : leur format reste à valider sur la CPU.",
                "Timers T and counters C are shown as raw bytes: their layout still has to be validated on the CPU."
            )))
        }
    }

    private fun read() {
        val first = start.text.toString().toIntOrNull() ?: 0
        val number = (count.text.toString().toIntOrNull() ?: 0).coerceIn(1, 64)
        val addresses = (0 until number).mapNotNull { index ->
            val text = when (area.unit) {
                MemoryArea.Unit.ELEMENT -> "${area.symbol}${first + index}"
                MemoryArea.Unit.WORD -> "${area.symbol}W${(first and 1.inv()) + index * 2}"
                MemoryArea.Unit.BYTE -> when (type) {
                    DataType.BIT -> "${area.symbol}${first + index / 8}.${index % 8}"
                    DataType.WORD -> "${area.symbol}W${first + index * 2}"
                    DataType.DWORD -> "${area.symbol}D${first + index * 4}"
                    else -> "${area.symbol}B${first + index}"
                }
            }
            PlcAddress.parse(text)
        }
        if (addresses.isEmpty()) status.text = tr("Adresse hors de la zone.", "Address outside this area.") else read(addresses)
    }

    private fun read(addresses: List<PlcAddress>) {
        status.text = tr("Lecture...", "Reading...")
        engine.request({ client -> addresses.map(client::read) }) { result ->
            results.removeAllViews()
            result.onSuccess { values ->
                status.text = tr("Lecture réussie", "Read successful")
                values.forEach { results.addView(valueView(ui, it)) }
            }.onFailure { status.text = layerText(it) }
        }
    }

    override fun update(state: EngineState) {
        read.isEnabled = state.plc == PlcStatus.ONLINE
        if (state.plc != PlcStatus.ONLINE) status.text = tr("PLC non connecté", "PLC not connected")
    }
}
