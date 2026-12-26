package com.s7monitor.usb.ui

import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import com.s7monitor.core.backup.BackupInfo
import com.s7monitor.core.backup.BackupKind
import com.s7monitor.core.s7.PlcBlock
import com.s7monitor.core.validation.TestItem
import com.s7monitor.core.validation.TestOutcome
import com.s7monitor.core.validation.TestResult
import com.s7monitor.core.validation.TestStep
import com.s7monitor.usb.MainActivity
import com.s7monitor.usb.link.EngineState
import com.s7monitor.usb.link.UsbStatus

/** One button that tries every read on the real PLC and gathers the proof in one report. */
class TestScreen(activity: MainActivity) : Screen(activity, ScreenId.TEST) {
    private val start: Button = ui.button("") { toggle() }
    private val report: Button = ui.button(tr("Enregistrer le rapport", "Save the report")) { saveReport() }
    private val program = CheckBox(activity).apply {
        text = tr("Copier aussi le programme compilé", "Also copy the compiled program")
        setTextColor(Palette.TEXT)
        isChecked = true
    }
    private val status = ui.text("")
    private val rows = mutableMapOf<TestItem, Pair<TextView, TextView>>()
    private var notes = ""

    init {
        with(ui) {
            val card = body.card(tr("Vérifier tout sur l'automate réel", "Check everything on the real PLC"))
            card.addView(muted(tr(
                "Dure environ deux minutes. L'application essaie les trois vitesses, lit chaque zone de mémoire, observe les entrées et sorties, cherche les dates mémorisées, puis copie le programme. Elle n'écrit rien. Machine arrêtée et sécurisée, Micro/WIN débranché du câble.",
                "Takes about two minutes. The application tries the three speeds, reads each memory area, watches the inputs and outputs, looks for stored dates, then copies the program. It writes nothing. Machine stopped and safe, Micro/WIN off the cable."
            )))
            card.addView(program)
            card.buttons(start, report)
            card.addView(status)
            val list = body.card(tr("Résultats", "Results"))
            TestItem.entries.forEach { item ->
                val value = list.field(title(item))
                val detail = text(size = 12f, color = Palette.MUTED, mono = true).apply { visibility = View.GONE }
                list.addView(detail)
                rows[item] = value to detail
            }
        }
    }

    private fun title(item: TestItem) = when (item) {
        TestItem.CONNECTION -> tr("Connexion à la CPU", "Connection to the CPU")
        TestItem.IDENTIFICATION -> tr("Identification", "Identification")
        TestItem.CPU_MODE -> tr("Mode RUN/STOP", "RUN/STOP mode")
        TestItem.INPUTS -> tr("Entrées I", "Inputs I")
        TestItem.OUTPUTS -> tr("Sorties Q", "Outputs Q")
        TestItem.MARKERS -> tr("Mémentos M", "Markers M")
        TestItem.SPECIAL -> tr("Mémentos spéciaux SM", "Special memory SM")
        TestItem.ANALOG -> tr("Entrées analogiques AI", "Analog inputs AI")
        TestItem.TIMERS -> tr("Temporisateurs T", "Timers T")
        TestItem.COUNTERS -> tr("Compteurs C", "Counters C")
        TestItem.CHANGES -> tr("Changements marche/arrêt", "On/off changes")
        TestItem.VARIABLES -> tr("Mémoire V", "V memory")
        TestItem.STORED_DATES -> tr("Dates mémorisées", "Stored dates")
        TestItem.PROGRAM -> tr("Copie du programme", "Program copy")
    }

    private fun toggle() {
        if (engine.testing) {
            engine.cancelTest()
        } else if (engine.state.usb == UsbStatus.NO_PERMISSION) {
            engine.requestPermission()
        } else if (settings.liveTestAuthorisedAt == 0L) authorise { run() } else ui.confirm(
            tr("Lancer le test ?", "Start the test?"),
            tr("L'application va se connecter à l'automate et le lire. Aucune écriture.", "The application will connect to the PLC and read it. Nothing is written.") +
                if (engine.running) tr("\n\nLa surveillance en cours sera arrêtée.", "\n\nThe current monitoring will be stopped.") else "",
            tr("Lancer", "Start"), tr("La machine est arrêtée et sécurisée.", "The machine is stopped and safe.")
        ) { run() }
    }

    private fun run() {
        notes = ""
        // Monitoring keeps retrying after a failure, which is exactly when the test is needed.
        engine.stop()
        keepScreenOn(true)
        engine.guidedTest(program.isChecked, ::done)
        update(engine.state)
    }

    private fun show(step: TestStep) {
        val (value, detail) = rows.getValue(step.item)
        when (step.outcome) {
            TestOutcome.PASSED -> value.show(tr("Lu", "Read"), Palette.GREEN)
            TestOutcome.EMPTY -> value.show(tr("Rien trouvé", "Nothing found"), Palette.ORANGE)
            TestOutcome.REFUSED -> value.show(tr("Refusé par la CPU", "Refused by the CPU"), Palette.ORANGE)
            TestOutcome.FAILED -> value.show(tr("Échec", "Failed"), Palette.RED)
            TestOutcome.SKIPPED -> value.show(tr("Non testé", "Not tested"), Palette.MUTED)
        }
        detail.text = step.detail
        detail.visibility = if (step.detail.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun done(result: Result<TestResult>) {
        keepScreenOn(false)
        result.onFailure { note(layerText(it)) }.onSuccess { outcome ->
            outcome.speed?.let(::keepSpeed)
            outcome.program?.let { saveProgram(outcome, it) }
        }
        update(engine.state)
    }

    /** The speed that worked becomes the setting, so the normal connection works too. */
    private fun keepSpeed(speed: com.s7monitor.core.adapter.BusSpeed) {
        val profile = db.profile(settings.selectedPlc)
        if (profile.speed == speed) return
        val updated = profile.copy(speed = speed)
        db.save(updated)
        engine.selectProfile(updated)
        note(tr("Vitesse trouvée et enregistrée : ", "Speed found and saved: ") + speed.label)
    }

    private fun note(text: String) {
        notes += "\n" + text
        update(engine.state)
    }

    private fun saveProgram(outcome: TestResult, data: ByteArray) {
        val profile = engine.state.profile
        val info = BackupInfo(
            BackupKind.PROGRAM_BLOCK_COPY, System.currentTimeMillis(), profile.name, profile.machine, profile.unit,
            cpuIdentification = outcome.identification, appVersion = activity.app.versionName
        )
        activity.background({ activity.app.backups.save(info, mapOf("${PlcBlock.PROGRAM.label}.bin" to data)) }) { result ->
            note(result.exceptionOrNull()?.message ?: tr("Programme compilé enregistré dans Sauvegardes.", "Compiled program saved in Backups."))
        }
    }

    private fun saveReport() {
        val lines = engine.testSteps
        val log = diagnosticLog(activity)
        activity.saveDocument("s7-200-test.txt", "text/plain") { output ->
            output.bufferedWriter().use { writer ->
                writer.write("GUIDED TEST\n")
                lines.forEach { writer.write("${it.item}: ${it.outcome}  ${it.detail.replace("\n", "\n    ")}\n") }
                writer.write("\n")
                log(writer)
            }
        }
    }

    private fun keepScreenOn(on: Boolean) = activity.window.run {
        if (on) addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun update(state: EngineState) {
        val steps = engine.testSteps
        start.text = when {
            engine.testing -> tr("Arrêter le test", "Stop the test")
            state.usb == UsbStatus.NO_PERMISSION -> tr("Autoriser l'USB", "Allow USB")
            else -> tr("Lancer le test", "Start the test")
        }
        start.isEnabled = engine.testing || state.usb != UsbStatus.ABSENT
        program.isEnabled = !engine.testing
        report.isEnabled = !engine.testing && steps.isNotEmpty()
        TestItem.entries.forEach { item ->
            val step = steps.firstOrNull { it.item == item }
            val (value, detail) = rows.getValue(item)
            if (step != null) show(step) else {
                detail.visibility = View.GONE
                if (engine.testCurrent == item) value.show(tr("en cours...", "running..."), Palette.ORANGE) else value.show("-", Palette.MUTED)
            }
        }
        status.text = when {
            engine.testCurrent == TestItem.CHANGES -> tr(
                "Pendant 20 secondes : actionnez à la main un capteur ou un bouton sans danger.",
                "For 20 seconds: operate a harmless sensor or button by hand."
            )
            engine.testing -> tr("Test en cours...", "Test running...")
            steps.any { it.item == TestItem.CONNECTION && it.outcome != TestOutcome.PASSED } ->
                tr("Pas de connexion à la CPU. Enregistrez le rapport et envoyez-le.", "No connection to the CPU. Save the report and send it.")
            steps.isNotEmpty() -> tr(
                "Test terminé. Comparez les valeurs avec les voyants de la CPU, puis enregistrez le rapport.",
                "Test finished. Compare the values with the CPU lights, then save the report."
            )
            state.usb == UsbStatus.ABSENT -> tr("Adaptateur non détecté. Branchez-le au téléphone.", "Adapter not detected. Plug it into the phone.")
            state.usb == UsbStatus.NO_PERMISSION -> tr("Appuyez sur « Autoriser l'USB ».", "Press \"Allow USB\".")
            else -> tr("Prêt. Le test marche même si l'automate n'est pas connecté.", "Ready. The test works even when the PLC is not connected.")
        } + notes
    }
}
