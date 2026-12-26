package com.s7monitor.usb.ui

import android.app.AlertDialog
import android.widget.Button
import android.widget.LinearLayout
import com.s7monitor.core.adapter.BusConfig
import com.s7monitor.core.adapter.BusSpeed
import com.s7monitor.usb.MainActivity
import com.s7monitor.usb.data.AppSettings
import com.s7monitor.usb.data.PlcProfile
import com.s7monitor.usb.link.EngineState

class CommunicationScreen(activity: MainActivity) : Screen(activity, ScreenId.COMMUNICATION) {
    private val profile = engine.state.profile
    private val station = ui.input("2", profile.station.toString(), number = true)
    private val local = ui.input("0", profile.localStation.toString(), number = true)
    private var speed = profile.speed
    private val save: Button = ui.button(tr("Enregistrer", "Save")) { save() }

    init {
        with(ui) {
            val bus = body.card(tr("Réseau de ", "Network of ") + profile.name)
            bus.labelled(tr("Vitesse du port de la CPU", "CPU port speed"), spinner(BusSpeed.entries.map { it.label }, speed.ordinal) { speed = BusSpeed.entries[it] })
            bus.labelled(tr("Station PLC (2 par défaut)", "PLC station (2 by default)"), station)
            bus.labelled(tr("Station de l'application (0 à 31)", "Application station (0 to 31)"), local)
            bus.buttons(save)
            bus.addView(muted(tr(
                "La vitesse doit être celle réglée dans la CPU (bloc système de Micro/WIN). Réglage d'usine : 9,6 kbit/s. Déconnectez le PLC pour modifier.",
                "The speed must match the CPU setting (system block in Micro/WIN). Factory setting: 9.6 kbit/s. Disconnect the PLC to change it."
            )))

            val timing = body.card(tr("Rythme", "Timing"))
            val refresh = listOf(250, 500, 1000, 2000, 5000, 10000)
            timing.labelled(tr("Intervalle de lecture", "Refresh interval"), spinner(refresh.map { "$it ms" }, refresh.indexOf(settings.refreshMs)) { settings.refreshMs = refresh[it] })
            val timeouts = listOf(500, 1000, 2000, 5000)
            timing.labelled(tr("Délai de réponse (prochaine connexion)", "Answer timeout (next connection)"), spinner(timeouts.map { "$it ms" }, timeouts.indexOf(settings.timeoutMs)) { settings.timeoutMs = timeouts[it] })
            timing.addView(muted(tr(
                "Un changement plus court que l'intervalle de lecture peut échapper à l'historique.",
                "A change shorter than the refresh interval can be missed by the history."
            )))
        }
        showAuthorisation()
    }

    private fun showAuthorisation() = with(ui) {
        val card = body.card(tr("Essais sur automate réel", "Tests on a real PLC"))
        val since = settings.liveTestAuthorisedAt
        card.addView(muted(if (since > 0) tr("Autorisés depuis le ", "Authorised since ") + formatTime(since) else tr("Non autorisés", "Not authorised")))
        card.buttons(
            if (since > 0) button(tr("Retirer l'autorisation", "Withdraw authorisation")) {
                engine.stop()
                settings.liveTestAuthorisedAt = 0
                activity.open(ScreenId.COMMUNICATION)
            } else button(tr("Autoriser", "Authorise")) { authorise { activity.open(ScreenId.COMMUNICATION) } }
        )
    }

    private fun save() {
        val updated = try {
            val bus = BusConfig(speed, station.text.toString().toIntOrNull() ?: -1, local.text.toString().toIntOrNull() ?: -1)
            profile.copy(station = bus.plcStation, localStation = bus.localStation, speed = bus.speed)
        } catch (error: IllegalArgumentException) {
            station.error = tr("PLC : 0 à 126, application : 0 à 31, adresses différentes", "PLC: 0 to 126, application: 0 to 31, different addresses")
            return
        }
        db.save(updated)
        engine.selectProfile(updated)
        activity.toast(tr("Réglages enregistrés", "Settings saved"))
    }

    override fun update(state: EngineState) {
        save.isEnabled = !engine.running && !engine.testing
    }
}

class ProjectsScreen(activity: MainActivity) : Screen(activity, ScreenId.PROJECTS) {
    private val buttons = mutableListOf<Button>()

    init {
        with(ui) {
            val profiles = db.profiles()
            profiles.forEach { profile ->
                val selected = profile.id == engine.state.profile.id
                val card = body.card(profile.name + if (selected) tr("  (sélectionné)", "  (selected)") else "")
                card.field(tr("Machine", "Machine"), profile.machine.ifEmpty { "-" })
                card.field(tr("Unité", "Unit"), profile.unit.ifEmpty { "-" })
                card.field(tr("Réseau", "Network"), "${tr("station", "station")} ${profile.station}, ${profile.speed.label}")
                if (profile.notes.isNotEmpty()) card.addView(muted(profile.notes))
                val actions = mutableListOf(button(tr("Modifier", "Edit")) { edit(profile) })
                if (!selected) actions += button(tr("Sélectionner", "Select")) { engine.selectProfile(profile); reload() }
                if (!selected && profiles.size > 1) actions += button(tr("Supprimer", "Delete")) { delete(profile) }
                buttons += actions
                card.buttons(*actions.toTypedArray())
            }
            val add = button(tr("Ajouter un automate", "Add a PLC")) { edit(PlcProfile(name = "")) }
            buttons += add
            body.addView(add)
        }
    }

    private fun reload() = activity.open(ScreenId.PROJECTS)

    private fun delete(profile: PlcProfile) = ui.confirm(
        tr("Supprimer ", "Delete ") + profile.name + " ?",
        tr("L'historique et les sauvegardes déjà enregistrés sont conservés.", "Recorded history and backups are kept."),
        tr("Supprimer", "Delete")
    ) { db.deleteProfile(profile.id); reload() }

    private fun edit(profile: PlcProfile) {
        val name = ui.input(tr("Nom", "Name"), profile.name)
        val machine = ui.input("Machine", profile.machine)
        val unit = ui.input(tr("Unité", "Unit"), profile.unit)
        val notes = ui.input("Notes", profile.notes, lines = 3)
        val form = ui.column().apply {
            setPadding(ui.dp(20), 0, ui.dp(20), 0)
            listOf(name, machine, unit, notes).forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        }
        val dialog = AlertDialog.Builder(activity).setTitle(tr("Automate", "PLC")).setView(form)
            .setPositiveButton(tr("Enregistrer", "Save"), null).setNegativeButton(tr("Annuler", "Cancel"), null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (name.text.isBlank()) {
                name.error = tr("Nom requis", "Name required")
                return@setOnClickListener
            }
            val updated = profile.copy(
                name = name.text.toString().trim(), machine = machine.text.toString().trim(),
                unit = unit.text.toString().trim(), notes = notes.text.toString().trim()
            )
            db.save(updated)
            if (updated.id == engine.state.profile.id) engine.selectProfile(updated)
            dialog.dismiss()
            reload()
        }
    }

    override fun update(state: EngineState) = buttons.forEach { it.isEnabled = !engine.running }
}

class SettingsScreen(activity: MainActivity) : Screen(activity, ScreenId.SETTINGS) {
    init {
        with(ui) {
            val general = body.card(tr("Général", "General"))
            general.labelled(tr("Langue", "Language"), spinner(listOf("Français", "English"), if (settings.french) 0 else 1) {
                settings.french = it == 0
                activity.rebuild()
            })
            val counts = AppSettings.MARKER_CHOICES
            general.labelled(
                tr("Octets de mémentos M à lire et enregistrer", "Marker bytes M to read and record"),
                spinner(counts.map { if (it == 0) tr("Aucun", "None") else "MB0 - MB${it - 1}" }, counts.indexOf(settings.markerBytes)) { settings.markerBytes = counts[it] }
            )
            general.addView(muted(tr(
                "Un mémento qui clignote remplit vite l'historique.", "A blinking marker fills the history quickly."
            )))
            val about = body.card(tr("À propos", "About"))
            about.field("Version", activity.app.versionName)
            about.addView(muted(tr(
                "Lecture seule : l'écriture, le forçage, RUN/STOP et le chargement de programme n'existent pas dans cette version. L'application s'est connectée à une vraie CPU 226 CN. Les valeurs lues n'ont pas encore été comparées avec les voyants.",
                "Read only: writing, forcing, RUN/STOP control and program download do not exist in this version. It has connected to a real CPU 226 CN. The values read have not been compared with the lights yet."
            )))
        }
    }
}
