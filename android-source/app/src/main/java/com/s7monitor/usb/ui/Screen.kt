package com.s7monitor.usb.ui

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.s7monitor.core.LinkException
import com.s7monitor.core.LinkLayer
import com.s7monitor.usb.MainActivity
import com.s7monitor.usb.data.AppSettings
import com.s7monitor.usb.data.MonitorDb
import com.s7monitor.usb.link.EngineState
import com.s7monitor.usb.link.MonitorEngine

enum class ScreenId(private val fr: String, private val en: String, val create: (MainActivity) -> Screen) {
    DASHBOARD("Tableau de bord", "Dashboard", ::DashboardScreen),
    TEST("Test guidé", "Guided test", ::TestScreen),
    ONLINE("Surveillance en ligne", "Online monitoring", ::OnlineScreen),
    IO("Entrées / Sorties", "Inputs / Outputs", ::IoScreen),
    DIAGNOSTICS("Diagnostic", "Diagnostics", ::DiagnosticsScreen),
    MACHINE("Historique machine", "Machine history", ::MachineScreen),
    HISTORY("Historique", "Historical data", ::HistoryScreen),
    BACKUP("Sauvegardes", "Backup & restore", ::BackupScreen),
    PROGRAM("Programme automate", "Program explorer", ::ProgramScreen),
    MEMORY("Mémoire", "Memory explorer", ::MemoryScreen),
    COMMUNICATION("Communication", "Communication settings", ::CommunicationScreen),
    REPORTS("Rapports", "Reports", ::ReportsScreen),
    PROJECTS("Projets et automates", "Projects & PLCs", ::ProjectsScreen),
    SETTINGS("Paramètres", "Application settings", ::SettingsScreen);

    fun title(ui: Ui) = ui.tr(fr, en)
}

/** One page of the application. [update] runs on each engine state change and must stay cheap. */
abstract class Screen(protected val activity: MainActivity, title: ScreenId) {
    protected val ui: Ui = activity.ui
    protected val db: MonitorDb = activity.app.db
    protected val settings: AppSettings = activity.app.settings
    protected val engine: MonitorEngine = activity.app.engine
    protected val body: LinearLayout = ui.column().apply {
        setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(24))
        addView(ui.text(title.title(ui), 21f, bold = true).apply { setPadding(0, 0, 0, ui.dp(12)) })
    }
    open val view: View = ScrollView(activity).apply {
        addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    open fun update(state: EngineState) = Unit

    protected fun tr(fr: String, en: String) = ui.tr(fr, en)

    protected fun layerText(error: Throwable): String {
        val layer = when ((error as? LinkException)?.layer) {
            LinkLayer.USB -> "USB"
            LinkLayer.ADAPTER -> tr("Adaptateur", "Adapter")
            LinkLayer.PLC -> tr("Liaison PLC", "PLC link")
            LinkLayer.S7 -> tr("Réponse PLC", "PLC answer")
            LinkLayer.APP, null -> "Application"
        }
        return "$layer : ${error.message}"
    }

    /** Asks for the one-time authorisation, then connects. */
    protected fun connect() {
        if (settings.liveTestAuthorisedAt == 0L) authorise { connect() } else {
            activity.askNotificationPermission()
            engine.start()
        }
    }

    protected fun authorise(done: () -> Unit) = ui.confirm(
        tr("Autoriser un essai sur automate réel ?", "Authorise a test on a real PLC?"),
        tr(
            "Le protocole de l'adaptateur Siemens n'est pas documenté par Siemens. L'application utilise la description publiée par les projets libres mpi-s7 et libnodave. Un premier essai a réussi sur une CPU 226 CN le 26/12/2026. Les valeurs lues n'ont pas encore été comparées avec les voyants.\n\nSeules des lectures sont envoyées à l'automate. L'application rejoint toutefois le réseau comme une console : une autre console ou un pupitre peut être perturbé.\n\nPremier essai : machine à l'arrêt et sécurisée, personne dans la zone, aucun autre maître sur le câble.",
            "Siemens does not document the adapter protocol. The application uses the description published by the open source projects mpi-s7 and libnodave. A first test worked on a CPU 226 CN on 2026-12-26. The values read have not been compared with the lights yet.\n\nOnly read requests are sent to the PLC. The application still joins the network like a programming device, so another programming device or panel could be disturbed.\n\nFirst test: machine stopped and made safe, nobody in the area, no other master on the cable."
        ),
        tr("Autoriser", "Authorise"),
        tr("La machine est arrêtée et sécurisée, et je suis habilité à faire cet essai.", "The machine is stopped and safe, and I am authorised to run this test.")
    ) {
        settings.liveTestAuthorisedAt = System.currentTimeMillis()
        done()
    }

    protected fun choose(title: String, options: List<String>, chosen: (Int) -> Unit) {
        AlertDialog.Builder(activity).setTitle(title).setItems(options.toTypedArray()) { _, i -> chosen(i) }.show()
    }
}
