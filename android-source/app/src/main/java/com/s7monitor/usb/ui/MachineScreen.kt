package com.s7monitor.usb.ui

import android.app.AlertDialog
import android.widget.Button
import android.widget.LinearLayout
import com.s7monitor.core.export.CsvWriter
import com.s7monitor.core.history.JournalLayout
import com.s7monitor.core.history.OnPeriod
import com.s7monitor.core.history.onPeriods
import com.s7monitor.core.plc.DataType
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.s7.S7Client
import com.s7monitor.usb.MainActivity
import com.s7monitor.usb.data.EventFilter
import com.s7monitor.usb.data.PlcSource
import com.s7monitor.usb.link.EngineState
import com.s7monitor.usb.link.MonitorEngine
import com.s7monitor.usb.link.PlcStatus
import java.time.LocalDate

/**
 * The past of the machine, by origin: what the application saw, what the PLC program stored, and
 * what the CPU keeps but this application cannot read. The origins are never mixed.
 */
class MachineScreen(activity: MainActivity) : Screen(activity, ScreenId.MACHINE) {
    private val plcId = engine.state.profile.id
    private val signal: Button = ui.button("") { chooseSignal() }
    private val summary = ui.text("")
    private val periodList: LinearLayout = ui.column()
    private var periods = emptyList<OnPeriod>()

    private val readNow: Button = ui.button(tr("Lire maintenant", "Read now")) { read() }
    private val findDates: Button = ui.button(tr("Chercher des dates", "Find dates")) { findDates() }
    private val sourceStatus = ui.muted("")
    private val sourceList: LinearLayout = ui.column()
    private val recordList: LinearLayout = ui.column()

    private var refreshedAt = 0L
    private var shownReading = 0L

    init {
        with(ui) {
            val work = body.card(tr("Marche et arrêt, vus par l'application", "On and off, seen by the application"))
            work.addView(muted(tr(
                "Choisissez le signal qui prouve que la machine travaille, par exemple la sortie du moteur. Seul le temps où le téléphone lisait le PLC est compté.",
                "Choose the signal that proves the machine is working, for example the motor output. Only time when the phone was reading the PLC is counted."
            )))
            work.buttons(signal, button("CSV") { exportPeriods() })
            work.addView(summary)
            work.addView(periodList)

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
        showPeriods()
        showStored()
    }

    override fun update(state: EngineState) {
        val online = state.plc == PlcStatus.ONLINE
        readNow.isEnabled = online
        findDates.isEnabled = online
        if (state.sourcesReadAt != shownReading) {
            shownReading = state.sourcesReadAt
            showStored()
        }
        val now = System.currentTimeMillis()
        if (engine.running && now - refreshedAt > 5000) showPeriods()
    }

    private fun chooseSignal() = activity.background({ db.changedAddresses(plcId).filter { '.' in it } }) { result ->
        val available = result.getOrDefault(emptyList())
        if (available.isEmpty()) activity.toast(tr("Aucun signal enregistré. Connectez-vous d'abord au PLC.", "No signal recorded yet. Connect to the PLC first."))
        else choose(tr("Signal de marche", "Running signal"), available) { settings.setMachineSignal(plcId, available[it]); showPeriods() }
    }

    private fun showPeriods() {
        refreshedAt = System.currentTimeMillis()
        val address = settings.machineSignal(plcId)
        signal.text = address.ifEmpty { tr("Choisir le signal", "Choose the signal") }
        if (address.isEmpty()) return
        activity.background({ db.stream(EventFilter(plcId = plcId)) { onPeriods(it, address) } }) { result ->
            if (address != settings.machineSignal(plcId)) return@background
            result.onFailure { summary.text = it.message }.onSuccess {
                periods = it
                val now = System.currentTimeMillis()
                val seen = it.count { period -> period.startExact }
                summary.text = if (it.isEmpty()) tr("$address n'a jamais été vu à 1.", "$address was never seen at 1.")
                else tr("$address : $seen mises en marche vues, ${duration(it.sumOf { p -> p.duration(now) })} de marche observée",
                    "$address: $seen starts seen, ${duration(it.sumOf { p -> p.duration(now) })} of running time observed")
                periodList.removeAllViews()
                it.takeLast(SHOWN).reversed().forEach { period -> periodList.addView(periodView(period, now)) }
                if (it.size > SHOWN) periodList.addView(ui.muted(tr("Les $SHOWN plus récentes. Le CSV contient tout.", "Latest $SHOWN. The CSV has them all.")))
            }
        }
    }

    private fun startText(period: OnPeriod) = formatTime(period.start).take(19) +
        if (period.startExact) "" else tr(" (déjà en marche)", " (already on)")

    private fun endText(period: OnPeriod) = period.end?.let {
        formatTime(it).take(19) + if (period.endExact) "" else tr(" (fin non vue)", " (end not seen)")
    } ?: tr("en marche", "still on")

    private fun periodView(period: OnPeriod, now: Long) = ui.column().apply {
        setPadding(0, ui.dp(6), 0, ui.dp(2))
        addView(ui.text(duration(period.duration(now)), 15f, if (period.end == null) Palette.GREEN else Palette.TEXT, bold = true))
        addView(ui.muted("${startText(period)}\n${endText(period)}"))
    }

    private fun duration(milliseconds: Long): String {
        val seconds = milliseconds / 1000
        return "%d h %02d min %02d s".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun exportPeriods() {
        val shown = periods
        val now = System.currentTimeMillis()
        if (shown.isEmpty()) return activity.toast(tr("Rien à exporter.", "Nothing to export."))
        activity.saveDocument("machine-${settings.machineSignal(plcId)}.csv", "text/csv") { output ->
            CsvWriter.write(output, listOf(tr("Début", "Start"), tr("Fin", "End"), tr("Durée (s)", "Duration (s)")), shown.asSequence().map {
                listOf(startText(it), endText(it), "${it.duration(now) / 1000}")
            })
        }
    }

    private fun showStored() {
        activity.background({ db.sources(plcId) to db.records(plcId, SHOWN) }) { result ->
            val (sources, records) = result.getOrElse { sourceStatus.text = it.message; return@background }
            sourceList.removeAllViews()
            sources.forEach { source ->
                sourceList.addView(ui.button("${source.name}  (${place(source)})") { removeSource(source) })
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

    private fun place(source: PlcSource) = source.address?.toString()
        ?: source.journal!!.let { "VB${it.start}, ${it.count} x ${it.recordSize}" }

    private fun read() {
        sourceStatus.text = tr("Lecture...", "Reading...")
        engine.readSources { result ->
            sourceStatus.text = result.exceptionOrNull()?.let(::layerText) ?: tr("Lecture terminée", "Reading finished")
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
        form(tr("Valeur mémorisée", "Stored value"), listOf(tr("Nom", "Name") to name, tr("Adresse", "Address") to address, tr("Unité", "Unit") to unit)) {
            val parsed = requireNotNull(PlcAddress.parse(address.text.toString())?.takeIf { it.type != DataType.ELEMENT }) {
                tr("Adresse non valide. Les compteurs C et temporisateurs T ne sont pas encore décodés.", "Not a valid address. Counters C and timers T are not decoded yet.")
            }
            val source = PlcSource(plcId = plcId, name = required(name.text), unit = unit.text.toString().trim(), address = parsed)
            preview(source) { client -> listOf(client.read(parsed).decimal + " " + source.unit) }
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
        form(tr("Journal dans la mémoire V", "Journal in V memory"), listOf(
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
    private fun preview(source: PlcSource, read: (S7Client) -> List<String>) {
        if (engine.state.plc != PlcStatus.ONLINE) return activity.toast(tr("Connectez-vous au PLC pour vérifier cet emplacement.", "Connect to the PLC to check this place."))
        engine.request(read) { result ->
            result.onFailure { ui.message(source.name, layerText(it)) }.onSuccess { lines ->
                if (lines.isEmpty()) return@onSuccess ui.message(source.name, tr("Aucune date valide à cet endroit.", "No valid date at this place."))
                ui.confirm(
                    tr("Est-ce le bon contenu ?", "Is this the right content?"),
                    "${source.name}, ${place(source)}\n\n" + lines.joinToString("\n"), tr("Oui, ajouter", "Yes, add")
                ) {
                    db.addSource(source)
                    showStored()
                    read()
                }
            }
        }
    }

    private fun form(title: String, fields: List<Pair<String, android.view.View>>, accept: () -> Unit) {
        val content = ui.column().apply { setPadding(ui.dp(20), 0, ui.dp(20), 0) }
        with(ui) { fields.forEach { (label, view) -> content.labelled(label, view) } }
        val dialog = AlertDialog.Builder(activity).setTitle(title).setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setPositiveButton(tr("Vérifier dans le PLC", "Check in the PLC"), null).setNegativeButton(tr("Annuler", "Cancel"), null).show()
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
    }
}
