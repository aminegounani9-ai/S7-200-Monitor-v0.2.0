package com.s7monitor.usb.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import com.s7monitor.core.backup.BackupArchive
import com.s7monitor.core.backup.BackupInfo
import com.s7monitor.core.backup.BackupKind
import com.s7monitor.core.export.CsvWriter
import com.s7monitor.core.export.XlsxWriter
import com.s7monitor.core.history.EventCategory
import com.s7monitor.core.history.Evidence
import com.s7monitor.core.history.PlcEvent
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.program.AwlProgram
import com.s7monitor.core.s7.PlcBlock
import com.s7monitor.core.toHex
import com.s7monitor.usb.MainActivity
import com.s7monitor.usb.data.BackupStore
import com.s7monitor.usb.data.EventFilter
import com.s7monitor.usb.link.EngineState
import com.s7monitor.usb.link.PlcStatus
import com.s7monitor.usb.report.PdfReport
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Calendar

internal fun categoryText(ui: Ui, category: EventCategory): String = when (category) {
    EventCategory.INPUT -> ui.tr("Entrée", "Input")
    EventCategory.OUTPUT -> ui.tr("Sortie", "Output")
    EventCategory.MARKER -> ui.tr("Mémento", "Marker")
    EventCategory.CPU_MODE -> ui.tr("Mode CPU", "CPU mode")
    EventCategory.MONITORING -> ui.tr("Surveillance", "Monitoring")
    EventCategory.CONNECTION -> ui.tr("Connexion", "Connection")
    EventCategory.COMMUNICATION_ERROR -> ui.tr("Erreur de communication", "Communication error")
}

private fun eventHeader(ui: Ui) = listOf(
    ui.tr("Date et heure", "Date and time"), "PLC", ui.tr("Catégorie", "Category"), ui.tr("Adresse", "Address"),
    ui.tr("Ancienne valeur", "Previous value"), ui.tr("Nouvelle valeur", "New value"), ui.tr("Détail", "Detail")
)

private fun eventRow(ui: Ui, event: PlcEvent) = listOf(
    formatTime(event.timestamp), event.plcName, categoryText(ui, event.category), event.address,
    event.oldValue, event.newValue, detailText(ui, event.detail)
)

/** The history stores details in English; those the application wrote itself are translated here. */
internal fun detailText(ui: Ui, detail: String): String = when (detail) {
    Evidence.AFTER_GAP.detail -> ui.tr("Changé pendant une interruption, heure exacte inconnue", detail)
    Evidence.WHILE_STOPPED.detail -> ui.tr("Changé hors surveillance, heure exacte inconnue", detail)
    Evidence.FIRST_READ.detail -> ui.tr("État à la première lecture", detail)
    "Monitoring started" -> ui.tr("Surveillance démarrée", detail)
    "Monitoring stopped" -> ui.tr("Surveillance arrêtée", detail)
    "Monitoring interrupted" -> ui.tr("Surveillance interrompue par Android", "Monitoring interrupted by Android")
    "Connected" -> ui.tr("Connecté", detail)
    "Reconnected" -> ui.tr("Reconnecté", detail)
    else -> detail
}

internal fun historyPdf(activity: MainActivity, filter: EventFilter) {
    val ui = activity.ui
    activity.saveDocument("s7-200-history.pdf", "application/pdf") { output ->
        val db = activity.app.db
        val total = db.count(filter)
        val report = PdfReport(ui.tr("Historique PLC", "PLC history"), "Page")
        report.fact(ui.tr("Créé le", "Created"), formatTime(System.currentTimeMillis()))
        report.fact(ui.tr("Période", "Period"), "${filter.from?.let(::formatTime) ?: "..."} - ${filter.to?.let(::formatTime) ?: "..."}")
        report.fact(ui.tr("Événements", "Events"), "$total")
        if (total > PDF_LIMIT) report.fact(ui.tr("Attention", "Warning"), ui.tr(
            "Seuls les $PDF_LIMIT premiers figurent ici. L'export CSV est complet.", "Only the first $PDF_LIMIT are listed here. The CSV export is complete."
        ))
        report.paragraph(ui.tr(
            "Événements observés par l'application pendant la surveillance. Ce qui s'est passé hors connexion n'y figure pas.",
            "Events observed by the application while monitoring. What happened while disconnected is not included."
        ))
        report.section(ui.tr("Événements", "Events"))
        db.stream(filter) { events ->
            report.table(eventHeader(ui), listOf(2.4f, 1.6f, 1.5f, 1f, 1f, 1f, 3f), events.take(PDF_LIMIT).map { eventRow(ui, it) })
        }
        report.write(output)
    }
}

private const val PDF_LIMIT = 5000

class HistoryScreen(activity: MainActivity) : Screen(activity, ScreenId.HISTORY) {
    private var filter = EventFilter(plcId = engine.state.profile.id)
    private val from: Button = ui.button("") { pickTime(filter.from) { filter = filter.copy(from = it); reload() } }
    private val to: Button = ui.button("") { pickTime(filter.to) { filter = filter.copy(to = it); reload() } }
    private val count = ui.muted("")
    private val list: LinearLayout
    private val chart = SignalChart(activity)
    private val chartNote = ui.muted("")
    private var signals = emptyList<String>()

    init {
        with(ui) {
            val form = body.card(tr("Filtres", "Filters"))
            val categories = listOf(tr("Toutes catégories", "All categories")) + EventCategory.entries.map { categoryText(ui, it) }
            form.addView(spinner(listOf(engine.state.profile.name, tr("Tous les automates", "All PLCs")), 0) {
                filter = filter.copy(plcId = if (it == 0) engine.state.profile.id else null); reload()
            })
            form.addView(spinner(categories, 0) { filter = filter.copy(category = EventCategory.entries.getOrNull(it - 1)); reload() })
            form.addView(input(tr("Rechercher une adresse ou un texte", "Search an address or text")).apply {
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(text: Editable) { filter = filter.copy(text = text.toString()); reload() }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                })
            })
            form.buttons(from, to, button(tr("Toute la période", "Whole period")) { filter = filter.copy(from = null, to = null); reload() }, button(tr("Actualiser", "Refresh")) { reload() })
            form.buttons(button("CSV") { export(false) }, button("Excel") { export(true) }, button("PDF") { historyPdf(activity, filter) })

            val trend = body.card(tr("Chronogramme", "Timeline"))
            trend.buttons(button(tr("Choisir un signal", "Choose a signal")) { chooseSignal() }, button(tr("Effacer", "Clear")) { signals = emptyList(); reload() })
            trend.addView(chart)
            trend.addView(chartNote)

            list = body.card(tr("Événements", "Events"))
            list.addView(count)
            body.addView(muted(tr(
                "L'historique commence quand l'application surveille le PLC. Les événements antérieurs ne sont récupérables que si le programme du PLC les mémorise lui-même : à vérifier dans son code source.",
                "History starts when the application monitors the PLC. Earlier events can be recovered only if the PLC program stores them itself, which its source code would show."
            )))
        }
        reload()
    }

    private fun reload() {
        val wanted = filter
        from.text = tr("Du : ", "From: ") + (wanted.from?.let { formatTime(it).take(16) } ?: "...")
        to.text = tr("Au : ", "To: ") + (wanted.to?.let { formatTime(it).take(16) } ?: "...")
        activity.background({ db.count(wanted) to db.latest(wanted, LIMIT) }) { result ->
            if (wanted != filter) return@background
            while (list.childCount > 2) list.removeViewAt(2)
            result.onSuccess { (total, events) ->
                count.text = if (total > events.size) tr("$total événements, les $LIMIT plus récents sont affichés", "$total events, latest $LIMIT shown")
                else tr("$total événements", "$total events")
                events.forEach { list.addView(eventView(ui, it)) }
            }.onFailure { count.text = it.message }
        }
        drawChart()
    }

    private fun chooseSignal() = activity.background({ db.changedAddresses(engine.state.profile.id) }) { result ->
        val available = result.getOrDefault(emptyList()).filter { '.' in it && it !in signals }
        if (available.isEmpty()) activity.toast(tr("Aucun changement enregistré à tracer.", "No recorded change to draw."))
        else choose(tr("Signal", "Signal"), available) { signals = (signals + available[it]).takeLast(8); drawChart() }
    }

    private fun drawChart() {
        val shown = signals
        val period = filter
        val plc = engine.state.profile.id
        chart.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        chartNote.text = if (shown.isEmpty()) tr("Choisissez jusqu'à 8 signaux ayant changé.", "Choose up to 8 signals that changed.")
        else tr("Vert : 1. Gris : 0. Zone orange : PLC non lu.", "Green: 1. Grey: 0. Orange area: PLC not read.")
        if (shown.isEmpty()) return
        activity.background({
            // The last change before the period gives the state at its start.
            db.stream(EventFilter(plcId = plc, to = period.to)) { events ->
                val lanes = shown.associateWith { mutableListOf<PlcEvent>() }
                val gaps = mutableListOf<LongRange>()
                var lostAt: Long? = null
                var last = 0L
                events.forEach { event ->
                    last = event.timestamp
                    lanes[event.address]?.add(event)
                    val online = event.category == EventCategory.CONNECTION && event.newValue == "ONLINE"
                    val offline = event.category == EventCategory.CONNECTION && event.newValue == "LOST" ||
                        event.category == EventCategory.MONITORING
                    if (offline && lostAt == null) lostAt = event.timestamp
                    if (online) lostAt?.let { gaps += it..event.timestamp; lostAt = null }
                }
                val end = period.to ?: System.currentTimeMillis()
                lostAt?.let { gaps += it..maxOf(end, it) }
                val first = lanes.values.mapNotNull { it.firstOrNull()?.timestamp }.minOrNull() ?: end
                Triple(lanes.map { SignalChart.Lane(it.key, it.value) }, gaps, (period.from ?: first) to maxOf(end, last))
            }
        }) { result ->
            result.onSuccess { (lanes, gaps, range) -> if (shown == signals) chart.show(lanes, gaps, range.first, range.second) }
                .onFailure { chartNote.text = it.message }
        }
    }

    private fun export(excel: Boolean) {
        val wanted = filter
        val name = "s7-200-history." + if (excel) "xlsx" else "csv"
        val type = if (excel) "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" else "text/csv"
        activity.saveDocument(name, type) { output ->
            check(!excel || db.count(wanted) < XlsxWriter.MAX_ROWS) {
                tr("Trop de lignes pour Excel, utilisez le CSV", "Too many rows for Excel, use CSV")
            }
            db.stream(wanted) { events ->
                val rows = events.map { eventRow(ui, it) }
                if (excel) XlsxWriter.write(output, "History", eventHeader(ui), rows) else CsvWriter.write(output, eventHeader(ui), rows)
            }
        }
    }

    private fun pickTime(initial: Long?, chosen: (Long) -> Unit) {
        val time = Calendar.getInstance().apply { initial?.let { timeInMillis = it } }
        DatePickerDialog(activity, { _, year, month, day ->
            TimePickerDialog(activity, { _, hour, minute ->
                time.set(year, month, day, hour, minute, 0)
                time.set(Calendar.MILLISECOND, 0)
                chosen(time.timeInMillis)
            }, time[Calendar.HOUR_OF_DAY], time[Calendar.MINUTE], true).show()
        }, time[Calendar.YEAR], time[Calendar.MONTH], time[Calendar.DAY_OF_MONTH]).show()
    }

    private companion object {
        const val LIMIT = 200
    }
}

class BackupScreen(activity: MainActivity) : Screen(activity, ScreenId.BACKUP) {
    private val store = activity.app.backups
    private val description = ui.input(tr("Description", "Description"))
    private val notes = ui.input(tr("Notes de maintenance", "Maintenance notes"), lines = 3)
    private val export: Button = ui.button(tr("Exporter les données", "Export data")) { exportData() }
    private val status = ui.muted("")
    private val list: LinearLayout

    init {
        with(ui) {
            val create = body.card(tr("Nouvelle sauvegarde", "New backup"))
            create.addView(description)
            create.addView(notes)
            create.buttons(export, button(tr("Archiver un fichier", "Archive a file")) { activity.openDocument(::importFile) })
            create.addView(status)
            create.addView(muted(tr(
                "Exporter les données lit V, M et SM : c'est un export partiel, il ne permet pas de restaurer un automate. Archiver un fichier conserve votre projet Micro/WIN (.mwp) avec son empreinte SHA-256.",
                "Export data reads V, M and SM: it is a partial export and cannot restore a PLC. Archive a file keeps your Micro/WIN project (.mwp) with its SHA-256."
            )))
            val limits = body.card(tr("Non disponible", "Not available"))
            limits.addView(muted(tr(
                "Sauvegarde complète et restauration : désactivées. La copie du programme compilé se fait dans l'écran Programme automate ; elle ne permet pas de restaurer un automate. Utilisez STEP 7-Micro/WIN pour ces opérations.",
                "Full backup and restore are disabled. The compiled program can be copied from the Program explorer screen; that copy cannot restore a PLC. Use STEP 7-Micro/WIN for these operations."
            )))
            list = body.card(tr("Sauvegardes enregistrées", "Saved backups"))
        }
        reload()
    }

    private fun info(kind: BackupKind, cpu: String = "") = engine.state.profile.let {
        BackupInfo(
            kind, System.currentTimeMillis(), it.name, it.machine, it.unit, description.text.toString().trim(),
            notes.text.toString().trim(), cpu, activity.app.versionName
        )
    }

    private fun exportData() {
        status.text = tr("Lecture de la mémoire...", "Reading memory...")
        val info = info(BackupKind.PARTIAL_DATA_EXPORT, engine.state.cpuIdentification)
        engine.request({ client ->
            listOf(MemoryArea.VARIABLES, MemoryArea.MARKERS, MemoryArea.SPECIAL).associate { area ->
                val data = client.readAvailable(area)
                "${area.symbol}0-${area.symbol}${data.size - 1}.bin" to data
            }
        }) { result -> result.onSuccess { save(info, it) }.onFailure { status.text = layerText(it) } }
    }

    private fun importFile(uri: Uri) {
        val info = info(BackupKind.IMPORTED_PROJECT_FILE)
        activity.background({ readFile(activity, uri) }) { result ->
            result.onSuccess { (name, data) -> save(info, mapOf(name to data)) }.onFailure { status.text = it.message }
        }
    }

    private fun save(info: BackupInfo, files: Map<String, ByteArray>) = activity.background({ store.save(info, files) }) { result ->
        result.onSuccess { status.text = tr("Enregistré : ", "Saved: ") + it.name; reload() }.onFailure { status.text = it.message }
    }

    private fun reload() = activity.background({ store.list() }) { result ->
        while (list.childCount > 1) list.removeViewAt(1)
        val items = result.getOrDefault(emptyList())
        if (items.isEmpty()) list.addView(ui.muted(tr("Aucune sauvegarde.", "No backup yet.")))
        items.forEach { item -> list.addView(itemView(item, items)) }
    }

    private fun itemView(item: BackupStore.Item, all: List<BackupStore.Item>) = ui.column().apply {
        setPadding(0, ui.dp(8), 0, ui.dp(8))
        val info = item.contents?.info
        if (info == null) {
            addView(ui.text("${item.file.name}: ${item.problem}", 14f, Palette.RED))
            return@apply
        }
        val kind = when (info.kind) {
            BackupKind.PARTIAL_DATA_EXPORT -> tr("Export partiel de données", "Partial data export")
            BackupKind.PROGRAM_BLOCK_COPY -> tr("Copie du programme compilé", "Copy of the compiled program")
            BackupKind.IMPORTED_PROJECT_FILE -> tr("Fichier importé", "Imported file")
        }
        addView(ui.text(listOf(info.plcName, info.machine, info.unit).filter { it.isNotEmpty() }.joinToString(" / "), 15f, bold = true))
        addView(ui.text("$kind, ${formatTime(info.createdAt).take(19)}", 13f, Palette.MUTED))
        if (info.description.isNotEmpty()) addView(ui.text(info.description))
        if (info.notes.isNotEmpty()) addView(ui.muted(info.notes))
        if (info.cpuIdentification.isNotEmpty()) addView(ui.muted("CPU: ${info.cpuIdentification}"))
        with(ui) {
            buttons(
                button(tr("Vérifier", "Verify")) { verify(item) },
                button(tr("Partager", "Share")) { activity.startActivity(Intent.createChooser(BackupStore.shareIntent(item.file), item.file.name)) },
                button(tr("Enregistrer sous", "Save as")) {
                    activity.saveDocument(item.file.name, "application/zip") { output -> item.file.inputStream().use { it.copyTo(output) } }
                },
                button(tr("Comparer", "Compare")) {
                    val others = all.filter { it !== item && it.contents != null }
                    if (others.isEmpty()) activity.toast(tr("Aucune autre sauvegarde.", "No other backup."))
                    else choose(tr("Comparer avec", "Compare with"), others.map { it.file.name }) { compare(item, others[it]) }
                }
            )
        }
    }

    private fun verify(item: BackupStore.Item) = activity.background({ BackupArchive.verify(item.file) }) { result ->
        result.onSuccess { contents ->
            ui.message(tr("Fichiers intacts", "Files are intact"), contents.hashes.entries.joinToString("\n\n") { "${it.key}\n${it.value}" })
        }.onFailure { ui.message(tr("Sauvegarde altérée", "Backup is damaged"), it.message.orEmpty()) }
    }

    private fun compare(first: BackupStore.Item, second: BackupStore.Item) {
        val a = first.contents!!
        val b = second.contents!!
        val lines = (a.hashes.keys + b.hashes.keys).sorted().map { name ->
            val state = when {
                name !in b.hashes -> tr("seulement dans la première", "only in the first")
                name !in a.hashes -> tr("seulement dans la seconde", "only in the second")
                a.hashes[name] == b.hashes[name] -> tr("identique", "identical")
                else -> tr("différent", "different")
            }
            "$name : $state"
        }
        val cpu = if (a.info.cpuIdentification == b.info.cpuIdentification) tr("CPU identique", "Same CPU") else "CPU: ${a.info.cpuIdentification.ifEmpty { "-" }} / ${b.info.cpuIdentification.ifEmpty { "-" }}"
        ui.message(tr("Comparaison", "Comparison"), "${first.file.name}\n${second.file.name}\n\n$cpu\n" + lines.joinToString("\n"))
    }

    override fun update(state: EngineState) {
        export.isEnabled = state.plc == PlcStatus.ONLINE
    }
}

/** Reads a chosen file, refusing anything too large to be a Micro/WIN project. */
private fun readFile(activity: MainActivity, uri: Uri): Pair<String, ByteArray> {
    val limit = 20 * 1024 * 1024
    val name = activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
    val stream: InputStream = activity.contentResolver.openInputStream(uri) ?: error("Cannot open the file")
    val data = stream.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            require(output.size() <= limit) { "File is larger than 20 MB" }
        }
        output.toByteArray()
    }
    return name.replace('/', '_').replace('\\', '_') to data
}

class ProgramScreen(activity: MainActivity) : Screen(activity, ScreenId.PROGRAM) {
    private val search = ui.input(tr("Adresse, par exemple Q0.1", "Address, for example Q0.1"))
    private val content: LinearLayout
    private var program: AwlProgram? = null
    private val saved = java.io.File(activity.filesDir, "programs/${engine.state.profile.id}.awl")
    private val copyBlock: Button = ui.button(tr("Copier le programme", "Copy the program")) { copyProgram() }
    private val copyStatus = ui.muted("")

    init {
        with(ui) {
            val card = body.card(tr("Source Micro/WIN", "Micro/WIN source"))
            card.addView(muted(tr(
                "Dans Micro/WIN : Fichier, Exporter, puis ouvrez ici le fichier .awl. Rien ne prouve que ce fichier correspond au programme présent dans la CPU.",
                "In Micro/WIN: File, Export, then open the .awl file here. Nothing proves that this file matches the program in the CPU."
            )))
            card.buttons(button(tr("Ouvrir un fichier AWL", "Open an AWL file")) { activity.openDocument(::load) })
            card.addView(search)
            card.buttons(
                button(tr("Références croisées", "Cross references")) { showReferences() },
                button(tr("Blocs et réseaux", "Blocks and networks")) { showBlocks() },
                button(tr("Exporter les références", "Export references")) { exportReferences() },
                button(tr("Historique dans le programme", "History in the program")) { showHints() }
            )
            content = body.card()
            content.addView(muted(tr("Aucun fichier ouvert.", "No file opened.")))
            val copy = body.card(tr("Copier le programme de la CPU", "Copy the program from the CPU"))
            copy.addView(muted(tr(
                "Lecture seule, pas encore réussie : la première CPU 226 essayée a répondu que ce bloc n'existe pas. La copie est du code compilé : l'application l'archive et détecte s'il a changé, mais ne sait pas le traduire en réseaux lisibles. Pour voir le programme : chargez-le depuis la CPU avec Micro/WIN, exportez-le en .awl et ouvrez-le ci-dessus. Si la CPU a un mot de passe, elle refuse et l'application ne le contourne pas.",
                "Read only, not successful yet: the first CPU 226 tested answered that this block does not exist. The copy is compiled code: the application archives it and detects whether it changed, but cannot turn it into readable networks. To see the program, upload it from the CPU with Micro/WIN, export it as .awl and open it above. If the CPU has a password it refuses, and the application does not bypass it."
            )))
            copy.buttons(copyBlock)
            copy.addView(copyStatus)
        }
        // The last source opened for this PLC comes back by itself.
        activity.background({ if (saved.exists()) saved.readText() else null }) { result ->
            result.getOrNull()?.let { program = AwlProgram.parse(it); showBlocks() }
        }
    }

    private fun copyProgram() = ui.confirm(
        tr("Copier le programme ?", "Copy the program?"),
        tr(
            "L'application demande à la CPU une copie du bloc programme. Elle n'écrit rien et ne change pas le mode RUN/STOP. Ces requêtes viennent de libnodave, pas de Siemens, et n'ont jamais été essayées sur votre CPU.",
            "The application asks the CPU for a copy of the program block. It writes nothing and does not change the RUN/STOP mode. These requests come from libnodave, not Siemens, and were never tried on your CPU."
        ),
        tr("Copier", "Copy"), tr("La machine est arrêtée et sécurisée.", "The machine is stopped and safe.")
    ) {
        copyStatus.text = tr("Lecture du programme...", "Reading the program...")
        val state = engine.state
        val info = BackupInfo(
            BackupKind.PROGRAM_BLOCK_COPY, System.currentTimeMillis(), state.profile.name, state.profile.machine, state.profile.unit,
            cpuIdentification = state.cpuIdentification, appVersion = activity.app.versionName
        )
        engine.request({ it.readBlock(PlcBlock.PROGRAM) }) { result ->
            result.onSuccess { data -> archive(info, data) }.onFailure { copyStatus.text = layerText(it) }
        }
    }

    private fun archive(info: BackupInfo, data: ByteArray) = activity.background({
        val name = "${PlcBlock.PROGRAM.label}.bin"
        val previous = activity.app.backups.list().mapNotNull { it.contents }
            .firstOrNull { it.info.kind == BackupKind.PROGRAM_BLOCK_COPY && it.info.plcName == info.plcName }?.hashes?.get(name)
        activity.app.backups.save(info, mapOf(name to data))
        previous?.let { it == BackupArchive.sha256(data.inputStream()) }
    }) { result ->
        result.onSuccess { same ->
            copyStatus.text = tr("${data.size} octets copiés dans Sauvegardes. ", "${data.size} bytes copied to Backups. ") + when (same) {
                null -> ""
                true -> tr("Identique à la copie précédente.", "Same as the previous copy.")
                false -> tr("Différent de la copie précédente.", "Different from the previous copy.")
            }
        }.onFailure { copyStatus.text = it.message }
    }

    override fun update(state: EngineState) {
        copyBlock.isEnabled = state.plc == PlcStatus.ONLINE
    }

    private fun showHints() {
        val hints = loaded()?.historyHints() ?: return
        show(listOf(ui.muted(tr(
            "Instructions qui gardent une trace du passé. Les adresses indiquées peuvent être ajoutées dans Historique machine.",
            "Instructions that keep a trace of the past. The addresses shown can be added in Machine history."
        ))) + hints.map { hint ->
            ui.column().apply {
                setPadding(0, ui.dp(8), 0, 0)
                addView(ui.text("${hint.instruction.mnemonic}  ${hint.instruction.operands.joinToString(", ")}", 14f, mono = true))
                addView(ui.muted("${hint.block}, ${tr("réseau", "network")} ${hint.network}: ${hintText(hint.instruction.mnemonic)}"))
            }
        } + if (hints.isEmpty()) listOf(ui.text(tr("Aucune trouvée : ce programme ne semble pas garder d'historique.", "None found: this program does not seem to keep a history."))) else emptyList())
    }

    private fun hintText(mnemonic: String) = when (mnemonic) {
        "TODR", "TODRX" -> tr("lit l'horloge du PLC", "reads the PLC clock")
        "CTU", "CTD", "CTUD" -> tr("compteur", "counter")
        "BITIM", "CITIM" -> tr("mesure une durée", "measures a duration")
        "ATT" -> tr("ajoute une valeur à une table", "adds a value to a table")
        else -> tr("écrit un journal dans la cartouche mémoire", "writes a data log to the memory cartridge")
    }

    private fun load(uri: Uri) = activity.background({
        val (name, data) = readFile(activity, uri)
        // Micro/WIN exports use the Windows code page.
        val text = String(data, charset("windows-1252"))
        require(AwlProgram.isAwl(text)) { tr("$name n'est pas un export AWL de Micro/WIN", "$name is not a Micro/WIN AWL export") }
        AwlProgram.parse(text).also { saved.apply { parentFile!!.mkdirs() }.writeText(text) }
    }) { result ->
        result.onSuccess { program = it; showBlocks() }.onFailure { show(listOf(ui.text(it.message.orEmpty(), color = Palette.ORANGE))) }
    }

    private fun show(views: List<View>) {
        content.removeAllViews()
        views.forEach(content::addView)
    }

    private fun loaded(): AwlProgram? = program ?: null.also { activity.toast(tr("Ouvrez d'abord un fichier AWL.", "Open an AWL file first.")) }

    private fun showBlocks() {
        val blocks = loaded()?.blocks ?: return
        show(blocks.map { block ->
            ui.button("${block.name}  (${block.networks.size} ${tr("réseaux", "networks")})") { showBlock(block) }
        })
    }

    private fun showBlock(block: com.s7monitor.core.program.ProgramBlock) = show(buildList {
        add(ui.text(block.name + if (block.title.isEmpty()) "" else " - ${block.title}", 16f, bold = true))
        block.networks.forEach { network ->
            add(ui.text("${tr("Réseau", "Network")} ${network.number}  ${network.title}", 14f, bold = true).apply { setPadding(0, ui.dp(10), 0, 0) })
            network.comments.forEach { add(ui.muted(it)) }
            add(ui.text(network.instructions.joinToString("\n") { line ->
                line.mnemonic.padEnd(7) + line.operands.joinToString(", ") + if (line.comment.isEmpty()) "" else "  // ${line.comment}"
            }, 13f).apply { typeface = Typeface.MONOSPACE })
        }
    })

    private fun showReferences() {
        val uses = loaded()?.crossReference(search.text.toString()) ?: return
        if (uses.isEmpty()) return show(listOf(ui.muted(tr("Aucune référence.", "No reference."))))
        show(uses.entries.take(200).flatMap { (address, places) ->
            listOf(ui.text(address, 15f, bold = true).apply { setPadding(0, ui.dp(8), 0, 0) }) + places.map {
                ui.muted("${it.block}, ${tr("réseau", "network")} ${it.network}, ${it.mnemonic}, " + if (it.writes) tr("écriture", "write") else tr("lecture", "read"))
            }
        } + if (uses.size > 200) listOf(ui.muted(tr("Précisez la recherche pour voir la suite.", "Refine the search to see more."))) else emptyList())
    }

    private fun exportReferences() {
        val references = loaded()?.crossReference()?.values?.flatten() ?: return
        activity.saveDocument("cross-references.csv", "text/csv") { output ->
            CsvWriter.write(
                output, listOf("address", "block", "network", "line", "instruction", "access"),
                references.asSequence().map { listOf(it.address, it.block, "${it.network}", "${it.line}", it.mnemonic, if (it.writes) "write" else "read") }
            )
        }
    }
}

class ReportsScreen(activity: MainActivity) : Screen(activity, ScreenId.REPORTS) {
    init {
        with(ui) {
            val history = body.card(tr("Historique", "History"))
            history.addView(muted(tr("Tous les événements de l'automate sélectionné. Pour une période précise, utilisez les filtres de l'écran Historique.", "All events of the selected PLC. For a given period, use the filters of the Historical data screen.")))
            history.buttons(button(tr("Créer le PDF", "Create PDF")) { historyPdf(activity, EventFilter(plcId = engine.state.profile.id)) })
            val state = body.card(tr("État et diagnostic", "Status and diagnostics"))
            state.addView(muted(tr("Connexion, statistiques et dernières valeurs lues, avec leur date.", "Connection, statistics and last values read, with their time.")))
            state.buttons(
                button(tr("Créer le PDF", "Create PDF")) { statusPdf(engine.state) },
                button(tr("Exporter le journal", "Export log")) { exportLog(activity) }
            )
        }
    }

    private fun statusPdf(state: EngineState) {
        val plcText = activity.plcText(state.plc)
        activity.saveDocument("s7-200-status.pdf", "application/pdf") { output ->
            val report = PdfReport(tr("État de l'automate", "PLC status"), "Page")
            report.fact(tr("Créé le", "Created"), formatTime(System.currentTimeMillis()))
            report.fact("PLC", listOf(state.profile.name, state.profile.machine, state.profile.unit).filter { it.isNotEmpty() }.joinToString(" / "))
            report.fact(tr("Notes", "Notes"), state.profile.notes)
            report.section(tr("Communication", "Communication"))
            report.fact(tr("Liaison PLC", "PLC link"), plcText)
            report.fact(tr("Station, vitesse", "Station, speed"), "${state.profile.station}, ${state.profile.speed.label}")
            report.fact(tr("Mode CPU", "CPU mode"), if (state.cpuMode.name == "UNKNOWN") tr("non lu", "not read") else state.cpuMode.name)
            report.fact(tr("Identification", "Identification"), state.cpuIdentification)
            report.fact(tr("Requêtes, réponses", "Requests, responses"), "${state.stats.requests}, ${state.stats.responses}")
            report.fact(tr("Timeouts, erreurs", "Timeouts, errors"), "${state.stats.timeouts}, ${state.stats.errors}")
            report.fact(tr("Dernier problème", "Last problem"), state.problem?.let(::layerText).orEmpty())
            report.section(tr("Dernières valeurs lues", "Last values read"))
            if (state.samples.isEmpty()) report.paragraph(tr("Aucune valeur lue.", "No value read."))
            state.samples.forEach { (area, sample) -> report.fact("${area.symbol}B0...", "${formatTime(sample.timestamp)}\n${sample.data.toHex()}") }
            report.write(output)
        }
    }
}
