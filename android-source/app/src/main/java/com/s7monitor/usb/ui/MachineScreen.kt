package com.s7monitor.usb.ui

import android.app.AlertDialog
import android.widget.Button
import android.widget.LinearLayout
import com.s7monitor.core.export.CsvWriter
import com.s7monitor.core.history.CounterReading
import com.s7monitor.core.history.JournalLayout
import com.s7monitor.core.history.MemoryProgram
import com.s7monitor.core.history.OnPeriod
import com.s7monitor.core.history.counterSteps
import com.s7monitor.core.history.estimatedTime
import com.s7monitor.core.history.onPeriods
import com.s7monitor.core.history.onTimePerDay
import com.s7monitor.core.plc.DataType
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.s7.S7Client
import com.s7monitor.usb.MainActivity
import com.s7monitor.usb.data.AppSettings
import com.s7monitor.usb.data.EventFilter
import com.s7monitor.usb.data.MachineSignal
import com.s7monitor.usb.data.PlcRecord
import com.s7monitor.usb.data.PlcSource
import com.s7monitor.usb.link.EngineState
import com.s7monitor.usb.link.MonitorEngine
import com.s7monitor.usb.link.PlcStatus
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The past of the machine, by origin: what the application saw, what the PLC program stored, and
 * what the CPU keeps but this application cannot read. The origins are never mixed.
 */
class MachineScreen(activity: MainActivity) : Screen(activity, ScreenId.MACHINE) {
    private val plcId = engine.state.profile.id
    private val signalNote = ui.muted("")
    private val signalList: LinearLayout = ui.column()

    private val readNow: Button = ui.button(tr("Lire maintenant", "Read now")) { read() }
    private val findDates: Button = ui.button(tr("Chercher des dates", "Find dates")) { findDates() }
    private val sourceStatus = ui.muted("")
    private val sourceList: LinearLayout = ui.column()
    private val recordList: LinearLayout = ui.column()

    private val findMemory: Button = ui.button(tr("Trouver le programme", "Find the program")) { findMemoryProgram() }
    private val memoryNote = ui.text("")

    private val checkInPlc = tr("Vérifier dans le PLC", "Check in the PLC")
    private var refreshedAt = 0L
    private var shownReading = 0L

    init {
        with(ui) {
            val work = body.card(tr("Fonctionnement et défauts", "Running time and faults"))
            work.addView(muted(tr(
                "Ajoutez les signaux de la machine : la sortie du moteur pour le temps de fonctionnement, une sortie d'alarme pour les défauts. Seul le temps où le téléphone lisait le PLC est compté.",
                "Add the machine's signals: the motor output for running time, an alarm output for faults. Only time when the phone was reading the PLC is counted."
            )))
            work.buttons(button(tr("Ajouter un signal", "Add a signal")) { addSignal() }, button("CSV") { exportPeriods() })
            work.addView(signalNote)
            work.addView(signalList)

            val memory = body.card(tr("Heures mémorisées par l'automate", "Hours stored by the PLC"))
            memory.addView(muted(tr(
                "Avec notre programme de mémorisation chargé par Micro/WIN, l'automate garde les heures de marche, les démarrages et les arrêts sans le téléphone. L'application les importe à chaque connexion. Elle n'écrit rien dans l'automate.",
                "With our memory program loaded by Micro/WIN, the PLC keeps running hours, starts and stops without the phone. The application imports them on each connection. It writes nothing to the PLC."
            )))
            memory.buttons(findMemory, button("CSV") { exportMemory() })
            memory.addView(memoryNote)

            val stored = body.card(tr("Mémorisé par le programme du PLC", "Stored by the PLC program"))
            stored.addView(muted(tr(
                "Compteurs, heures de marche ou dates que votre programme garde dans la mémoire du PLC, même quand le téléphone n'est pas là. Indiquez où ils se trouvent : l'application les relit à chaque connexion et garde les nouveaux. Les dates sont celles de l'horloge du PLC.",
                "Counters, running hours or dates your program keeps in PLC memory, even when the phone is away. Tell the application where they are: it reads them on each connection and keeps the new ones. Dates come from the PLC clock."
            )))
            stored.buttons(
                button(tr("Ajouter une valeur", "Add a value")) { addValue() },
                button(tr("Ajouter un journal", "Add a journal")) { addJournal(null) },
                findDates, readNow, button("CSV") { exportRecords() }
            )
            stored.addView(sourceStatus)
            stored.addView(sourceList)
            stored.addView(recordList)

            body.card(tr("Démarrages et défauts gardés par la CPU", "Start-ups and faults kept by the CPU")).addView(muted(tr(
                "Non disponible ici. Une CPU 226 récente garde ses 8 derniers événements : mise sous tension, passage en RUN, erreur fatale. Micro/WIN les affiche (« Event History »), mais la requête de lecture n'est pas publiée. L'enregistrement du trafic USB de Micro/WIN pendant cet affichage permettrait de l'ajouter.",
                "Not available here. A recent CPU 226 keeps its last 8 events: power-up, change to RUN, fatal error. Micro/WIN shows them (\"Event History\"), but the read request is not published. A recording of Micro/WIN's USB traffic while it shows them would make it possible to add."
            )))
        }
        showSignals()
        showStored()
    }

    override fun update(state: EngineState) {
        val online = state.plc == PlcStatus.ONLINE
        readNow.isEnabled = online
        findDates.isEnabled = online
        findMemory.isEnabled = online
        if (state.sourcesReadAt != shownReading) {
            shownReading = state.sourcesReadAt
            showStored()
        }
        val now = System.currentTimeMillis()
        if (engine.running && now - refreshedAt > 5000) showSignals()
    }

    private fun addSignal() {
        val address = ui.input("Q0.0")
        val name = ui.input(tr("Nom, par exemple Moteur principal", "Name, for example Main motor"))
        var fault = false
        form(tr("Signal de la machine", "Machine signal"), tr("Ajouter", "Add"), listOf(
            tr("Adresse (entrée I, sortie Q ou mémento M)", "Address (input I, output Q or marker M)") to address,
            tr("Nom", "Name") to name,
            tr("Signification à 1", "Meaning when at 1") to ui.spinner(listOf(tr("La machine fonctionne", "The machine is running"), tr("Défaut ou alarme", "Fault or alarm")), 0) { fault = it == 1 }
        )) {
            val parsed = PlcAddress.parse(address.text.toString())
            require(parsed != null && parsed.type == DataType.BIT && parsed.area in RECORDED) { tr("Indiquez un bit, par exemple Q0.0, I0.3 ou M1.2", "Enter one bit, for example Q0.0, I0.3 or M1.2") }
            // Markers are read only up to the number of bytes chosen in the settings.
            if (parsed.area == MemoryArea.MARKERS && settings.markerBytes <= parsed.offset) settings.markerBytes = AppSettings.MARKER_CHOICES.first { it > parsed.offset }
            val others = settings.machineSignals(plcId).filter { it.address != parsed.toString() }
            settings.setMachineSignals(plcId, others + MachineSignal(parsed.toString(), fault, required(name.text)))
            showSignals()
        }
    }

    private fun showSignals() {
        refreshedAt = System.currentTimeMillis()
        val signals = settings.machineSignals(plcId)
        signalNote.text = if (signals.isEmpty()) tr("Aucun signal pour cette machine.", "No signal for this machine yet.") else ""
        activity.background({ periods(signals) }) { result ->
            if (signals != settings.machineSignals(plcId)) return@background
            result.onFailure { signalNote.text = it.message }.onSuccess { all ->
                signalList.removeAllViews()
                val now = System.currentTimeMillis()
                all.forEach { (signal, periods) -> signalList.addView(signalView(signal, periods, now)) }
            }
        }
    }

    private fun periods(signals: List<MachineSignal>): List<Pair<MachineSignal, List<OnPeriod>>> =
        signals.map { signal -> signal to db.stream(EventFilter(plcId = plcId)) { onPeriods(it, signal.address) } }

    private fun signalView(signal: MachineSignal, periods: List<OnPeriod>, now: Long) = ui.column().apply {
        setPadding(0, ui.dp(10), 0, ui.dp(4))
        val color = if (signal.fault) Palette.RED else Palette.GREEN
        val on = periods.lastOrNull()?.end == null && periods.isNotEmpty()
        addView(ui.text("${signal.name}  (${signal.address})", 16f, if (on) color else Palette.TEXT, bold = true))
        val starts = periods.count { it.startExact }
        val total = duration(periods.sumOf { it.duration(now) })
        addView(ui.text(when {
            periods.isEmpty() -> tr("Jamais vu à 1 jusqu'ici.", "Never seen at 1 so far.")
            signal.fault -> tr("Défauts vus : $starts, durée totale $total", "Faults seen: $starts, total time $total")
            else -> tr("Temps de fonctionnement : $total\nMises en marche vues : $starts", "Running time: $total\nStarts seen: $starts")
        }))
        onTimePerDay(periods, now, ZoneId.systemDefault()).entries.take(DAYS).forEach { (day, time) -> addView(ui.muted("$day   ${duration(time)}")) }
        with(ui) {
            buttons(
                button(tr("Détail", "Details")) { showDetail(signal, periods, now) },
                button(tr("Retirer", "Remove")) { removeSignal(signal) }
            )
        }
    }

    private fun showDetail(signal: MachineSignal, periods: List<OnPeriod>, now: Long) = ui.message(
        "${signal.name} (${signal.address})",
        periods.takeLast(SHOWN).reversed().joinToString("\n\n") { "${duration(it.duration(now))}\n${startText(it)}\n${endText(it)}" }
            .ifEmpty { tr("Rien d'enregistré.", "Nothing recorded.") } +
            if (periods.size > SHOWN) "\n\n" + tr("Les $SHOWN plus récentes. Le CSV contient tout.", "Latest $SHOWN. The CSV has them all.") else ""
    )

    /** The recorded changes stay in the history: only the name goes. */
    private fun removeSignal(signal: MachineSignal) = ui.confirm(
        signal.name, tr("Retirer ce signal de l'écran ? L'historique enregistré est conservé.", "Remove this signal from the screen? The recorded history is kept."), tr("Retirer", "Remove")
    ) {
        settings.setMachineSignals(plcId, settings.machineSignals(plcId) - signal)
        showSignals()
    }

    private fun startText(period: OnPeriod) = formatTime(period.start).take(19) +
        if (period.startExact) "" else tr(" (déjà à 1)", " (already on)")

    private fun endText(period: OnPeriod) = period.end?.let {
        formatTime(it).take(19) + if (period.endExact) "" else tr(" (fin non vue)", " (end not seen)")
    } ?: tr("encore à 1", "still on")

    private fun duration(milliseconds: Long): String {
        val seconds = milliseconds / 1000
        return "%d h %02d min %02d s".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun exportPeriods() {
        val signals = settings.machineSignals(plcId)
        if (signals.isEmpty()) return activity.toast(tr("Ajoutez d'abord un signal.", "Add a signal first."))
        activity.saveDocument("machine-history.csv", "text/csv") { output ->
            val now = System.currentTimeMillis()
            val header = listOf(tr("Signal", "Signal"), tr("Adresse", "Address"), tr("Début", "Start"), tr("Fin", "End"), tr("Durée (s)", "Duration (s)"))
            CsvWriter.write(output, header, periods(signals).asSequence().flatMap { (signal, periods) ->
                periods.map { listOf(signal.name, signal.address, startText(it), endText(it), "${it.duration(now) / 1000}") }
            })
        }
    }

    private fun showStored() {
        activity.background({
            val sources = db.sources(plcId)
            val counters = sources.filter { settings.counterRate(it.id) != null }.associate { it.id to db.counterReadings(it.id) }
            Stored(sources, counters, db.records(plcId, SHOWN), memoryText(sources))
        }) { result ->
            val (sources, counters, records, memory) = result.getOrElse { sourceStatus.text = it.message; return@background }
            memoryNote.text = memory
            sourceList.removeAllViews()
            sources.forEach { source ->
                sourceList.addView(ui.button("${source.name}  (${place(source)})") { sourceMenu(source, counters[source.id]) })
                counters[source.id]?.let { sourceList.addView(ui.text(production(source, it), 14f)) }
                engine.state.sourceProblems[source.id]?.let { sourceList.addView(ui.text(it, 13f, Palette.ORANGE)) }
            }
            if (sources.isEmpty()) sourceList.addView(ui.muted(tr(
                "Rien d'indiqué. Le programme automate montre où chercher ; sinon « Chercher des dates » parcourt la mémoire V.",
                "Nothing set yet. The Program explorer shows where to look; otherwise \"Find dates\" searches V memory."
            )))
            recordList.removeAllViews()
            records.forEach { record ->
                recordList.addView(ui.column().apply {
                    setPadding(0, ui.dp(6), 0, ui.dp(2))
                    addView(ui.text(listOf(record.plcTime, record.value, record.unit).filter { it.isNotEmpty() }.joinToString("  "), 15f, bold = true))
                    addView(ui.muted("${record.sourceName}, ${tr("lu le", "read")} ${formatTime(record.readAt).take(19)}"))
                })
            }
        }
    }

    private data class Stored(val sources: List<PlcSource>, val counters: Map<Long, List<CounterReading>>, val records: List<PlcRecord>, val memory: String)

    private fun findMemoryProgram() = engine.request({ client -> client.readRange(MemoryArea.VARIABLES, MemoryProgram.START, MemoryProgram.HEADER) }) { result ->
        result.onFailure { memoryNote.text = layerText(it) }.onSuccess { data ->
            val header = MemoryProgram.header(data)
            if (header == null) {
                memoryNote.text = tr("Le programme de mémorisation n'est pas dans cet automate.", "The memory program is not in this PLC.")
                return@onSuccess
            }
            ui.confirm(
                tr("Programme trouvé", "Program found"),
                tr("Temps de marche : ", "Running time: ") + duration(header.runSeconds * 1000) + "\n" + tr("Démarrages : ", "Starts: ") + header.starts +
                    "\n" + tr("Machine : ", "Machine: ") + (if (header.running) tr("en marche", "running") else tr("arrêtée", "stopped")) +
                    "\n" + tr("Horloge de l'automate : ", "PLC clock: ") + clockText(header.clock),
                tr("Importer", "Import")
            ) {
                val known = db.sources(plcId)
                val name = tr("Automate : ", "PLC: ")
                listOf(
                    PlcSource(plcId = plcId, name = name + tr("secondes de marche", "running seconds"), unit = "s", address = MemoryProgram.RUN_SECONDS),
                    PlcSource(plcId = plcId, name = name + tr("démarrages", "starts"), address = MemoryProgram.STARTS),
                    PlcSource(plcId = plcId, name = name + tr("marche 1, arrêt 2, coupure 3", "start 1, stop 2, power cut 3"), journal = MemoryProgram.JOURNAL)
                ).filter { new -> known.none { it.address == new.address && it.journal == new.journal } }.forEach { db.addSource(it) }
                read()
            }
        }
    }

    private fun clockText(clock: LocalDateTime?): String {
        if (clock == null) return tr("non lisible. Réglez-la avec Micro/WIN.", "not readable. Set it with Micro/WIN.")
        val wrong = Duration.between(clock, LocalDateTime.now()).abs() > CLOCK_TOLERANCE
        return clock.toString().replace('T', ' ') + if (wrong) tr("\nElle n'est pas à l'heure : les dates seront fausses, les heures de marche restent justes. Réglez-la avec Micro/WIN.", "\nIt is wrong: dates will be wrong, running hours stay right. Set it with Micro/WIN.") else ""
    }

    private fun memoryText(sources: List<PlcSource>): String {
        val journal = sources.firstOrNull { it.journal == MemoryProgram.JOURNAL } ?: return ""
        fun last(address: PlcAddress) = sources.firstOrNull { it.address == address }?.let { db.counterReadings(it.id).lastOrNull() }
        val seconds = last(MemoryProgram.RUN_SECONDS) ?: return ""
        val entries = db.journal(journal.id)
        val zone = ZoneId.systemDefault()
        val periods = MemoryProgram.periods(entries, zone)
        val lines = mutableListOf(
            tr("Temps de marche total : ", "Total running time: ") + duration(seconds.value * 1000),
            tr("Démarrages : ", "Starts: ") + (last(MemoryProgram.STARTS)?.value ?: "-")
        )
        MemoryProgram.openStart(entries)?.let { lines += tr("En marche au dernier relevé, depuis ", "Running at the last reading, since ") + it.toString().replace('T', ' ') }
        val days = onTimePerDay(periods, 0, zone).entries.take(DAYS)
        if (days.isNotEmpty()) lines += "\n" + tr("Par jour, marches terminées :", "Per day, finished runs:")
        days.forEach { (day, time) -> lines += "$day   ${duration(time)}" }
        if (periods.isNotEmpty()) lines += "\n" + tr("Dernières marches :", "Latest runs:")
        periods.takeLast(RUNS).reversed().forEach { lines += "${startText(it)}  ${duration(it.duration(0))}" + if (it.endExact) "" else tr(" (coupure)", " (power cut)") }
        return lines.joinToString("\n")
    }

    private fun exportMemory() = activity.background({
        db.sources(plcId).firstOrNull { it.journal == MemoryProgram.JOURNAL }?.let { MemoryProgram.periods(db.journal(it.id), ZoneId.systemDefault()) }.orEmpty()
    }) { result ->
        val periods = result.getOrDefault(emptyList())
        if (periods.isEmpty()) return@background activity.toast(tr("Aucune marche terminée à exporter.", "No finished run to export."))
        activity.saveDocument("plc-running-hours.csv", "text/csv") { output ->
            val header = listOf(tr("Début", "Start"), tr("Fin", "End"), tr("Durée (s)", "Duration (s)"), tr("Fin par coupure", "Ended by power cut"))
            CsvWriter.write(output, header, periods.asSequence().map {
                listOf(formatTime(it.start).take(19), formatTime(it.end!!).take(19), "${it.duration(0) / 1000}", if (it.endExact) tr("non", "no") else tr("oui", "yes"))
            })
        }
    }

    private fun place(source: PlcSource) = source.address?.toString()
        ?: source.journal!!.let { "VB${it.start}, ${it.count} x ${it.recordSize}" }

    private fun read() {
        sourceStatus.text = tr("Lecture...", "Reading...")
        engine.readSources { result ->
            sourceStatus.text = result.exceptionOrNull()?.let(::layerText) ?: tr("Lecture terminée", "Reading finished")
        }
    }

    private fun sourceMenu(source: PlcSource, readings: List<CounterReading>?) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (readings != null) actions += tr("Production entre les relevés", "Production between readings") to { showProduction(source, readings) }
        if (source.address != null && source.address.type != DataType.BIT) actions += tr("Compteur et cadence", "Counter and rate") to { editCounter(source) }
        actions += tr("Retirer", "Remove") to { removeSource(source) }
        choose(source.name, actions.map { it.first }) { actions[it].second() }
    }

    /** The PLC counts while the phone is away: two readings give what was produced in between. */
    private fun production(source: PlcSource, readings: List<CounterReading>): String {
        val steps = counterSteps(readings)
        if (steps.isEmpty()) return tr("Premier relevé fait. La production s'affichera quand la valeur aura changé.", "First reading done. Production shows once the value has changed.")
        val resets = steps.count { it.increase == null }
        val total = amount(source, steps.sumOf { it.increase ?: 0 })
        return tr("Dernier changement : ", "Last change: ") + (steps.last().increase?.let { amount(source, it) } ?: resetText()) +
            "\n" + tr("Total depuis le ${formatTime(readings.first().time).take(16)} : $total", "Total since ${formatTime(readings.first().time).take(16)}: $total") +
            if (resets == 0) "" else "\n" + tr("Remises à zéro vues : $resets. Le total réel est plus grand.", "Resets seen: $resets. The real total is higher.")
    }

    private fun amount(source: PlcSource, increase: Long): String {
        val rate = settings.counterRate(source.id) ?: 0.0
        val time = if (rate > 0) duration(estimatedTime(increase, rate)).substringBeforeLast(' ').substringBeforeLast(' ') else null
        return "+$increase ${source.unit}".trim() + time?.let { tr(", environ $it de marche (estimation)", ", about $it running (estimate)") }.orEmpty()
    }

    private fun resetText() = tr("remis à zéro, production inconnue", "reset, production unknown")

    private fun showProduction(source: PlcSource, readings: List<CounterReading>) {
        val steps = counterSteps(readings)
        ui.message(source.name, steps.takeLast(SHOWN).reversed().joinToString("\n\n") {
            "${formatTime(it.from.time).take(16)}  ${it.from.value}\n${formatTime(it.to.time).take(16)}  ${it.to.value}\n" + (it.increase?.let { more -> amount(source, more) } ?: resetText())
        }.ifEmpty { production(source, readings) })
    }

    private fun editCounter(source: PlcSource) {
        val current = settings.counterRate(source.id)
        var counter = current != null
        val rate = ui.input(tr("vide si inconnue", "empty if unknown"), current?.takeIf { it > 0 }?.toString().orEmpty())
        form(source.name, tr("Enregistrer", "Save"), listOf(
            tr("Cette valeur est", "This value is") to ui.spinner(listOf(tr("Une valeur simple", "A plain value"), tr("Un compteur qui augmente", "A counter that goes up")), if (counter) 1 else 0) { counter = it == 1 },
            tr("Cadence réelle par minute, pour estimer le temps de marche", "Real rate per minute, to estimate running time") to rate
        )) {
            val text = rate.text.toString().trim().replace(',', '.')
            val perMinute = if (text.isEmpty()) 0.0 else requireNotNull(text.toDoubleOrNull()?.takeIf { it > 0 && it < 1_000_000 }) { tr("Cadence non valide", "Not a valid rate") }
            settings.setCounterRate(source.id, if (counter) perMinute else null)
            showStored()
        }
    }

    private fun removeSource(source: PlcSource) = choose(source.name, listOf(
        tr("Ne plus lire, garder l'historique", "Stop reading, keep its history"),
        tr("Ne plus lire et effacer son historique du téléphone", "Stop reading and erase its history from the phone")
    )) { choice ->
        db.deleteSource(source.id, withRecords = choice == 1)
        showStored()
    }

    private fun addValue() {
        val name = ui.input(tr("Nom, par exemple Heures de marche", "Name, for example Running hours"))
        val address = ui.input("VD200")
        val unit = ui.input(tr("Unité, par exemple h", "Unit, for example h"))
        var counter = false
        form(tr("Valeur mémorisée", "Stored value"), checkInPlc, listOf(tr("Nom", "Name") to name, tr("Adresse", "Address") to address, tr("Unité", "Unit") to unit,
            tr("Cette valeur est", "This value is") to ui.spinner(listOf(tr("Une valeur simple", "A plain value"), tr("Un compteur qui augmente", "A counter that goes up")), 0) { counter = it == 1 }
        )) {
            val parsed = requireNotNull(PlcAddress.parse(address.text.toString())?.takeIf { it.type != DataType.ELEMENT }) {
                tr("Adresse non valide. Les compteurs C et temporisateurs T ne sont pas encore décodés.", "Not a valid address. Counters C and timers T are not decoded yet.")
            }
            val source = PlcSource(plcId = plcId, name = required(name.text), unit = unit.text.toString().trim(), address = parsed)
            require(!counter || parsed.type != DataType.BIT) { tr("Un bit ne peut pas être un compteur", "A bit cannot be a counter") }
            preview(source, counter) { client -> listOf(client.read(parsed).decimal + " " + source.unit) }
        }
    }

    private fun addJournal(found: JournalLayout?) {
        val name = ui.input(tr("Nom, par exemple Démarrages", "Name, for example Starts"))
        val start = ui.input("1000", found?.start?.toString().orEmpty(), number = true)
        val size = ui.input("10", found?.recordSize?.toString() ?: "8", number = true)
        val count = ui.input("20", found?.count?.toString().orEmpty(), number = true)
        val offset = ui.input(tr("vide si aucune", "empty if none"), number = true)
        val unit = ui.input(tr("Unité de la valeur", "Unit of the value"))
        val types = listOf(DataType.WORD, DataType.DWORD, DataType.BYTE)
        var type = DataType.WORD
        form(tr("Journal dans la mémoire V", "Journal in V memory"), checkInPlc, listOf(
            tr("Nom", "Name") to name,
            tr("Premier octet (VB)", "First byte (VB)") to start,
            tr("Octets par enregistrement", "Bytes per record") to size,
            tr("Nombre d'enregistrements", "Number of records") to count,
            tr("Position de la valeur dans l'enregistrement", "Position of the value in the record") to offset,
            tr("Type de la valeur", "Type of the value") to ui.spinner(types.map { it.label }, 0) { type = types[it] },
            tr("Unité", "Unit") to unit
        )) {
            fun number(text: CharSequence) = requireNotNull(text.toString().toIntOrNull()) { tr("Nombre manquant", "A number is missing") }
            val layout = JournalLayout(number(start.text), number(size.text), number(count.text), offset.text.toString().toIntOrNull(), type)
            val source = PlcSource(plcId = plcId, name = required(name.text), unit = unit.text.toString().trim(), journal = layout)
            preview(source) { client ->
                val entries = MonitorEngine.readJournal(client, layout)
                if (entries.isEmpty()) emptyList() else listOf(tr("${entries.size} dates valides sur ${layout.count}", "${entries.size} valid dates out of ${layout.count}")) +
                    entries.sortedByDescending { it.time }.take(8).map { "${it.time.toString().replace('T', ' ')}  ${it.value} ${source.unit}" }
            }
        }
    }

    private fun required(text: CharSequence): String = text.toString().trim().also { require(it.isNotEmpty()) { tr("Nom manquant", "A name is missing") } }

    /** Shows what the PLC really holds there before the source is accepted. No line means nothing valid. */
    private fun preview(source: PlcSource, counter: Boolean = false, read: (S7Client) -> List<String>) {
        if (engine.state.plc != PlcStatus.ONLINE) return activity.toast(tr("Connectez-vous au PLC pour vérifier cet emplacement.", "Connect to the PLC to check this place."))
        engine.request(read) { result ->
            result.onFailure { ui.message(source.name, layerText(it)) }.onSuccess { lines ->
                if (lines.isEmpty()) return@onSuccess ui.message(source.name, tr("Aucune date valide à cet endroit.", "No valid date at this place."))
                ui.confirm(
                    tr("Est-ce le bon contenu ?", "Is this the right content?"),
                    "${source.name}, ${place(source)}\n\n" + lines.joinToString("\n"), tr("Oui, ajouter", "Yes, add")
                ) {
                    val id = db.addSource(source)
                    if (counter) settings.setCounterRate(id, 0.0)
                    showStored()
                    read()
                }
            }
        }
    }

    private fun form(title: String, action: String, fields: List<Pair<String, android.view.View>>, accept: () -> Unit) {
        val content = ui.column().apply { setPadding(ui.dp(20), 0, ui.dp(20), 0) }
        with(ui) { fields.forEach { (label, view) -> content.labelled(label, view) } }
        val dialog = AlertDialog.Builder(activity).setTitle(title).setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setPositiveButton(action, null).setNegativeButton(tr("Annuler", "Cancel"), null).show()
        // Set here so that a mistake keeps the form open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                accept()
                dialog.dismiss()
            } catch (error: IllegalArgumentException) {
                activity.toast(error.message.orEmpty())
            }
        }
    }

    private fun findDates() {
        sourceStatus.text = tr("Lecture de la mémoire V...", "Reading V memory...")
        engine.request({ client -> client.readAvailable(MemoryArea.VARIABLES).let { it to JournalLayout.find(it, LocalDate.now().year + 1) } }) { result ->
            result.onFailure { sourceStatus.text = layerText(it) }.onSuccess { (memory, found) ->
                if (found.isEmpty()) {
                    sourceStatus.text = tr("Aucune date trouvée dans ${memory.size} octets.", "No date found in ${memory.size} bytes.")
                    return@onSuccess
                }
                sourceStatus.text = tr("${found.size} emplacements ressemblent à des dates. Seul le programme dit ce qu'elles signifient.", "${found.size} places look like dates. Only the program tells what they mean.")
                choose(tr("Dates possibles", "Possible dates"), found.map { layout ->
                    val latest = layout.decode(memory.copyOfRange(layout.start, layout.start + layout.length)).maxOf { it.time }
                    "VB${layout.start}, ${layout.count} x ${layout.recordSize}: ${latest.toString().replace('T', ' ')}"
                }) { addJournal(found[it]) }
            }
        }
    }

    private fun exportRecords() = activity.saveDocument("plc-records.csv", "text/csv") { output ->
        CsvWriter.write(
            output, listOf(tr("Source", "Source"), tr("Date du PLC", "PLC date"), tr("Valeur", "Value"), tr("Unité", "Unit"), tr("Lu le", "Read")),
            db.records(plcId).asSequence().map { listOf(it.sourceName, it.plcTime, it.value, it.unit, formatTime(it.readAt)) }
        )
    }

    private companion object {
        const val SHOWN = 100
        const val DAYS = 7
        const val RUNS = 10
        val CLOCK_TOLERANCE: Duration = Duration.ofMinutes(5)
        val RECORDED = setOf(MemoryArea.INPUTS, MemoryArea.OUTPUTS, MemoryArea.MARKERS)
    }
}
