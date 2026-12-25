package com.s7monitor.usb

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var reportView: TextView
    private lateinit var usbStateView: TextView
    private lateinit var transportStateView: TextView
    private lateinit var plcStateView: TextView
    private var french = true
    private var lastReport = ""
    private var selectedDevice: UsbDevice? = null
    private var transport: SiemensPpiTransport? = null
    private lateinit var transportButton: Button
    private lateinit var ppiButton: Button
    private lateinit var inputsView: TextView
    private lateinit var outputsView: TextView
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ppiClient: S7PpiReadClient? = null
    private var previousInputs: ByteArray? = null
    private var previousOutputs: ByteArray? = null
    private var pendingCsv = ""
    private lateinit var historyDb: IoHistoryDb
    private val permissionAction = "com.s7monitor.usb.USB_PERMISSION"
    private val siemensVid = 0x0908
    private val siemensPid = 0x0004

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val device = getUsbDeviceExtra(intent)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (device != null && granted) showDevice(device, true)
            else {
                setUsbState(false)
                reportView.text = tr(
                    "Autorisation USB refusée. Débranchez/rebranchez l'adaptateur puis réessayez.",
                    "USB permission denied. Reconnect the adapter and try again."
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getUsbDeviceExtra(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        historyDb = IoHistoryDb(this)
        buildScreen()
        val filter = IntentFilter(permissionAction)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(permissionReceiver, filter)
        scanDevices()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(18))
            setBackgroundColor(0xFF0A1020.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBlock.addView(label("S7-200 MONITOR", 25f, 0xFFF4F7FB.toInt(), true))
        titleBlock.addView(label("INDUSTRIAL PLC · CPU 226", 11f, 0xFF93A4B8.toInt(), true))
        titleBlock.addView(label(tr("Surveillance en lecture seule", "Read-only monitoring"), 11f, 0xFF55D6A0.toInt(), false))
        top.addView(titleBlock, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val language = Button(this).apply {
            text = "FR / EN"
            setOnClickListener {
                french = !french
                buildScreen()
                scanDevices()
            }
        }
        top.addView(language)
        content.addView(top)
        content.addView(space(18))

        content.addView(label(tr("VUE D'ENSEMBLE", "OVERVIEW"), 12f, 0xFF8FA3B8.toInt(), true))
        content.addView(space(8))
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val usbCard = statusCard(tr("ADAPTATEUR USB", "USB ADAPTER"), tr("Non vérifié", "Not checked"))
        val plcCard = statusCard("PLC / PPI", tr("Non connecté", "Not connected"))
        usbStateView = usbCard.second
        plcStateView = plcCard.second
        statusRow.addView(usbCard.first, LinearLayout.LayoutParams(0, dp(100), 1f))
        val gap = View(this); statusRow.addView(gap, LinearLayout.LayoutParams(dp(10), 1))
        statusRow.addView(plcCard.first, LinearLayout.LayoutParams(0, dp(100), 1f))
        content.addView(statusRow)
        content.addView(space(8))
        val transportCard = statusCard(tr("INTERFACE USB", "USB INTERFACE"), tr("Non testée", "Not tested"))
        transportStateView = transportCard.second
        content.addView(transportCard.first)
        content.addView(space(14))

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scan = Button(this).apply {
            text = tr("DÉTECTER USB", "SCAN USB")
            setOnClickListener { scanDevices() }
        }
        val copy = Button(this).apply {
            text = tr("COPIER RAPPORT", "COPY REPORT")
            setOnClickListener { copyReport() }
        }
        buttons.addView(scan, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(buttons)
        transportButton = Button(this).apply {
            text = tr("TESTER INTERFACE USB", "TEST USB INTERFACE")
            isEnabled = false
            setOnClickListener { testUsbInterface() }
        }
        content.addView(transportButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(Button(this).apply {
            text = tr("FERMER INTERFACE USB", "CLOSE USB INTERFACE")
            setOnClickListener { stopPpiMonitoring(); closeTransport(); appendReport(tr("Interface USB fermée.", "USB interface closed.")) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        ppiButton = Button(this).apply {
            text = tr("CONNECTER AU PLC · PPI", "CONNECT PLC · PPI")
            isEnabled = false
            setOnClickListener { connectPpi() }
        }
        content.addView(ppiButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val historyActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        historyActions.addView(Button(this).apply {
            text = tr("VOIR HISTORIQUE", "VIEW HISTORY")
            setOnClickListener { showHistory() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        historyActions.addView(Button(this).apply {
            text = tr("EXPORT CSV", "EXPORT CSV")
            setOnClickListener { exportCsv() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(historyActions)
        content.addView(space(14))

        content.addView(space(8))
        content.addView(label(tr("ÉTAT DU CPU", "CPU STATUS"), 12f, 0xFF8FA3B8.toInt(), true))
        val cpuInfo = panel()
        cpuInfo.addView(label(tr("RUN / STOP : NON LU", "RUN / STOP: NOT READ"), 18f, 0xFFF6C66B.toInt(), true))
        cpuInfo.addView(label(tr("Le statut CPU n'est pas encore implémenté. Aucune valeur n'est simulée.", "CPU mode reading is not implemented yet. No value is simulated."), 12f, 0xFF9AABC0.toInt(), false))
        content.addView(cpuInfo)
        content.addView(space(12))

        content.addView(label(tr("ENTRÉES NUMÉRIQUES · I", "DIGITAL INPUTS · I"), 12f, 0xFF8FA3B8.toInt(), true))
        inputsView = ioPlaceholder("I0.0 … I15.7")
        content.addView(inputsView)
        content.addView(space(12))
        content.addView(label(tr("SORTIES NUMÉRIQUES · Q", "DIGITAL OUTPUTS · Q"), 12f, 0xFF8FA3B8.toInt(), true))
        outputsView = ioPlaceholder("Q0.0 … Q15.7")
        content.addView(outputsView)
        content.addView(space(12))
        content.addView(label(tr("JOURNAL DE CONNEXION", "CONNECTION LOG"), 12f, 0xFF8FA3B8.toInt(), true))
        reportView = TextView(this).apply {
            text = tr("Appuyez sur DÉTECTER USB avec l'adaptateur Siemens branché via OTG.", "Tap SCAN USB with the Siemens adapter connected through OTG.")
            textSize = 12f
            setTextColor(0xFFD8E2EF.toInt())
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rounded(0xFF111D30.toInt(), 0xFF26364F.toInt(), 14)
            typeface = Typeface.MONOSPACE
        }
        content.addView(reportView)
        content.addView(space(12))
        val warning = panel()
        warning.addView(label(tr("IMPORTANT · LECTURE SEULE", "IMPORTANT · READ ONLY"), 12f, 0xFFF6C66B.toInt(), true))
        warning.addView(label(tr(
            "Lecture seule : connexion PPI/S7 expérimentale, lecture des zones I/Q et export CSV. RUN/STOP n'est pas encore pris en charge. Aucun Write/Force ni commande de contrôle PLC.",
            "Read-only: experimental PPI/S7 connection, I/Q area reads and CSV export. RUN/STOP is not yet supported. No PLC Write/Force or control commands."
        ), 12f, 0xFFB9C7D8.toInt(), false))
        content.addView(warning)

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        styleControls(content)
        setContentView(root)
    }

    private fun statusCard(title: String, status: String): Pair<LinearLayout, TextView> {
        val card = panel()
        card.addView(label(title, 11f, 0xFF8FA3B8.toInt(), true))
        val state = label(status, 16f, 0xFFF4F7FB.toInt(), true)
        card.addView(state)
        return Pair(card, state)
    }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(0xFF172338.toInt(), 0xFF26364F.toInt(), 16)
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun styleControls(view: View) {
        if (view is Button) {
            view.isAllCaps = false
            view.textSize = 13f
            view.setTextColor(0xFFEAF1FA.toInt())
            view.backgroundTintList = ColorStateList.valueOf(
                if (view.isEnabled) 0xFF245C86.toInt() else 0xFF26364A.toInt()
            )
            view.minHeight = dp(48)
            view.setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) styleControls(view.getChildAt(index))
        }
    }

    private fun ioPlaceholder(range: String) = TextView(this).apply {
        text = "$range\n${tr("Données indisponibles · PLC non connecté", "Data unavailable · PLC not connected")}"
        textSize = 12f
        setTextColor(0xFFB9C7D8.toInt())
        setPadding(dp(14), dp(13), dp(14), dp(13))
        background = rounded(0xFF172338.toInt(), 0xFF26364F.toInt(), 14)
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun tr(fr: String, en: String) = if (french) fr else en

    private fun setUsbState(connected: Boolean) {
        usbStateView.text = if (connected) tr("USB détecté", "USB detected") else tr("Non connecté", "Not connected")
        usbStateView.setTextColor(if (connected) 0xFF55D6A0.toInt() else 0xFFF4F7FB.toInt())
        plcStateView.text = tr("PPI non validé", "PPI not verified")
        plcStateView.setTextColor(0xFFF6C66B.toInt())
        if (!connected && ::transportButton.isInitialized) transportButton.isEnabled = false
        if (!connected && ::ppiButton.isInitialized) ppiButton.isEnabled = false
    }

    private fun scanDevices() {
        closeTransport()
        stopPpiMonitoring()
        selectedDevice = null
        val devices = usbManager.deviceList.values.toList()
        if (devices.isEmpty()) {
            setUsbState(false)
            lastReport = tr("Aucun périphérique USB détecté. Vérifiez OTG et le câble.", "No USB device detected. Check OTG and cable.")
            reportView.text = lastReport
            return
        }
        val siemens = devices.firstOrNull { it.vendorId == siemensVid && it.productId == siemensPid }
        if (siemens == null) {
            setUsbState(false)
            lastReport = devices.joinToString("\n\n") { describeDevice(it, usbManager.hasPermission(it)) }
            reportView.text = lastReport
            return
        }
        if (usbManager.hasPermission(siemens)) showDevice(siemens, true)
        else {
            val intent = Intent(permissionAction).setPackage(packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(this, 0, intent, flags)
            usbManager.requestPermission(siemens, pending)
            setUsbState(true)
            reportView.text = tr("Adaptateur Siemens détecté. En attente de l'autorisation Android…", "Siemens adapter detected. Waiting for Android permission…")
        }
    }

    private fun showDevice(device: UsbDevice, permission: Boolean) {
        selectedDevice = device
        setUsbState(true)
        transportButton.isEnabled = permission
        ppiButton.isEnabled = permission
        plcStateView.text = tr("PPI non vérifié", "PPI not verified")
        lastReport = describeDevice(device, permission)
        reportView.text = lastReport
    }

    private fun testUsbInterface() {
        val device = selectedDevice ?: return
        closeTransport()
        val candidate = SiemensPpiTransport(usbManager, device)
        candidate.open().onSuccess {
            transport = candidate
            transportStateView.text = tr("Interface USB ouverte", "USB interface open")
            transportStateView.setTextColor(0xFF55D6A0.toInt())
            plcStateView.text = tr("PPI non vérifié", "PPI not verified")
            transportButton.isEnabled = false
            ppiButton.isEnabled = true
            appendReport(tr(
                "SUCCÈS : Android a ouvert et réservé l'interface USB Bulk IN/OUT. La communication PPI avec le CPU n'est pas encore validée.",
                "SUCCESS: Android opened and claimed the USB Bulk IN/OUT interface. PPI communication with the CPU is not yet verified."
            ))
        }.onFailure { error ->
            candidate.close()
            transport = null
            transportStateView.text = tr("Échec ouverture", "Open failed")
            transportStateView.setTextColor(0xFFFF8585.toInt())
            appendReport("USB INTERFACE ERROR: " + (error.message ?: error.javaClass.simpleName))
        }
    }

    private fun connectPpi() {
        val device = selectedDevice ?: return
        closeTransport()
        ppiButton.isEnabled = false
        appendReport(tr("Connexion PPI en lecture seule : station PLC par défaut 2, station PG 0.", "Read-only PPI connection: default PLC station 2, PG station 0."))
        ioExecutor.execute {
            var candidate: SiemensPpiTransport? = null
            try {
                val opened = SiemensPpiTransport(usbManager, device)
                candidate = opened
                opened.open().getOrThrow()
                val client = S7PpiReadClient(opened, station = 2, localStation = 0)
                client.connect()
                val inputs = client.readInputOutput(0x81, 0, 16)
                val outputs = client.readInputOutput(0x82, 0, 16)
                runOnUiThread {
                    transport = opened
                    ppiClient = client
                    transportButton.isEnabled = false
                    transportStateView.text = tr("USB ouvert", "USB open")
                    transportStateView.setTextColor(0xFF55D6A0.toInt())
                    plcStateView.text = tr("PPI connecté · station 2", "PPI connected · station 2")
                    plcStateView.setTextColor(0xFF55D6A0.toInt())
                    ppiButton.text = tr("PPI CONNECTÉ · ACTUALISATION 1 s", "PPI CONNECTED · 1 s REFRESH")
                    renderIo(inputs, outputs)
                    appendReport(tr("SUCCÈS PPI/S7 : Setup Communication et premières lectures I/Q validés.", "PPI/S7 SUCCESS: Setup Communication and first I/Q reads validated."))
                    mainHandler.post(pollRunnable)
                }
            } catch (error: Exception) {
                try { candidate?.close() } catch (_: Exception) { }
                runOnUiThread {
                    ppiClient = null
                    transport = null
                    ppiButton.isEnabled = true
                    ppiButton.text = tr("RÉESSAYER CONNEXION PPI", "RETRY PPI CONNECTION")
                    plcStateView.text = tr("PPI non connecté", "PPI not connected")
                    plcStateView.setTextColor(0xFFFF8585.toInt())
                    appendReport("PPI/S7 ERROR: " + (error.message ?: error.javaClass.simpleName))
                }
            }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            val client = ppiClient ?: return
            if (!client.connected) return
            ioExecutor.execute {
                try {
                    val inputs = client.readInputOutput(0x81, 0, 16)
                    val outputs = client.readInputOutput(0x82, 0, 16)
                    runOnUiThread { renderIo(inputs, outputs) }
                    mainHandler.postDelayed(this, 1000L)
                } catch (error: Exception) {
                    runOnUiThread {
                        stopPpiMonitoring()
                        plcStateView.text = tr("Connexion perdue", "Connection lost")
                        plcStateView.setTextColor(0xFFFF8585.toInt())
                        ppiButton.isEnabled = selectedDevice?.let { usbManager.hasPermission(it) } == true
                        ppiButton.text = tr("RECONNECTER PPI", "RECONNECT PPI")
                        appendReport("PPI READ ERROR: " + (error.message ?: error.javaClass.simpleName))
                    }
                }
            }
        }
    }

    private fun renderIo(inputs: ByteArray, outputs: ByteArray) {
        inputsView.text = formatBits("I", inputs)
        outputsView.text = formatBits("Q", outputs)
        val changed = !inputs.contentEquals(previousInputs ?: ByteArray(0)) ||
            !outputs.contentEquals(previousOutputs ?: ByteArray(0))
        if (changed) {
            try {
                historyDb.add(inputs, outputs)
            } catch (error: Exception) {
                appendReport("HISTORY DATABASE ERROR: " + (error.message ?: error.javaClass.simpleName))
            }
            previousInputs = inputs.copyOf()
            previousOutputs = outputs.copyOf()
        }
    }

    private fun formatBits(prefix: String, bytes: ByteArray): String = buildString {
        append("$prefix · ")
        append(tr("Valeurs lues du PLC", "Values read from PLC"))
        append("\n")
        for (index in bytes.indices) {
            val value = bytes[index].toInt() and 0xFF
            append("$prefix$index  ")
            for (bit in 0..7) append(if ((value and (1 shl bit)) != 0) "1 " else "0 ")
            append("  [0x%02X]".format(value))
            if (index != bytes.lastIndex) append("\n")
        }
    }

    private fun stopPpiMonitoring() {
        mainHandler.removeCallbacks(pollRunnable)
        ppiClient?.disconnect()
        ppiClient = null
        previousInputs = null
        previousOutputs = null
        if (::ppiButton.isInitialized) {
            ppiButton.text = tr("CONNECTER AU PLC · PPI", "CONNECT PLC · PPI")
            ppiButton.isEnabled = selectedDevice?.let { usbManager.hasPermission(it) } == true
        }
    }

    private fun showHistory() {
        ioExecutor.execute {
            try {
                val rows = historyDb.latest(500)
                val total = historyDb.count()
                val text = if (rows.isEmpty()) {
                    tr("Aucun historique enregistré. Connectez-vous au PLC pour commencer l'enregistrement.", "No history recorded. Connect to the PLC to start logging.")
                } else {
                    buildString {
                        append(tr("Total des enregistrements : ", "Total records: "))
                        append(total)
                        append("\n\n")
                        rows.forEach { entry ->
                            val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(entry.timestamp))
                            append(date)
                            append("\nI: ")
                            append(entry.inputsHex.chunked(2).joinToString(" "))
                            append("\nQ: ")
                            append(entry.outputsHex.chunked(2).joinToString(" "))
                            append("\n\n")
                        }
                    }
                }
                runOnUiThread {
                    val body = TextView(this).apply {
                        this.text = text
                        textSize = 12f
                        setTextColor(0xFFE4ECF5.toInt())
                        setPadding(dp(18), dp(14), dp(18), dp(14))
                        typeface = Typeface.MONOSPACE
                    }
                    val scroll = ScrollView(this).apply { addView(body) }
                    AlertDialog.Builder(this)
                        .setTitle(tr("Historique PLC · I/Q", "PLC History · I/Q"))
                        .setView(scroll)
                        .setPositiveButton("OK", null)
                        .show()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "HISTORY ERROR: " + (error.message ?: "unknown"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exportCsv() {
        ioExecutor.execute {
            try {
                val rows = historyDb.latest(5000).asReversed()
                if (rows.isEmpty()) {
                    runOnUiThread {
                        Toast.makeText(this, tr("Aucun historique I/Q enregistré", "No I/Q history recorded"), Toast.LENGTH_SHORT).show()
                    }
                    return@execute
                }
                val csv = buildString {
                    append("timestamp,inputs_I0_to_I15_hex,outputs_Q0_to_Q15_hex\n")
                    rows.forEach { row ->
                        append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(row.timestamp)))
                        append(",")
                        append(row.inputsHex)
                        append(",")
                        append(row.outputsHex)
                        append("\n")
                    }
                }
                runOnUiThread { launchCsvDocument(csv) }
            } catch (error: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "CSV ERROR: " + (error.message ?: "unknown"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun launchCsvDocument(csv: String) {
        pendingCsv = csv
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "S7-200-IO-history.csv")
        }
        startActivityForResult(intent, 4201)
    }

    @Deprecated("Legacy document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 4201 && resultCode == RESULT_OK && data?.data != null) {
            try {
                contentResolver.openOutputStream(data.data!!)?.use { it.write(pendingCsv.toByteArray(Charsets.UTF_8)) }
                Toast.makeText(this, tr("CSV exporté", "CSV exported"), Toast.LENGTH_SHORT).show()
            } catch (error: Exception) {
                Toast.makeText(this, "CSV ERROR: " + (error.message ?: "unknown"), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun appendReport(message: String) {
        lastReport = (lastReport + "\n\n" + message).trim()
        reportView.text = lastReport
    }

    private fun closeTransport() {
        try { transport?.close() } catch (_: Exception) { }
        transport = null
        ppiClient = null
        if (::ppiButton.isInitialized) ppiButton.isEnabled = selectedDevice?.let { usbManager.hasPermission(it) } == true
        if (::transportStateView.isInitialized) {
            transportStateView.text = tr("Fermée / non testée", "Closed / not tested")
            transportStateView.setTextColor(0xFFF4F7FB.toInt())
        }
        if (::transportButton.isInitialized) {
            transportButton.isEnabled = selectedDevice?.let { usbManager.hasPermission(it) } == true
        }
    }

    private fun describeDevice(device: UsbDevice, permission: Boolean): String = buildString {
        appendLine("USB DEVICE")
        appendLine("Manufacturer: ${device.manufacturerName ?: "Not supplied"}")
        appendLine("Product: ${device.productName ?: "Not supplied"}")
        appendLine("VID: 0x${device.vendorId.toString(16).uppercase().padStart(4, '0')} (${device.vendorId})")
        appendLine("PID: 0x${device.productId.toString(16).uppercase().padStart(4, '0')} (${device.productId})")
        appendLine("Device ID: ${device.deviceId}")
        appendLine("Device name: ${device.deviceName}")
        appendLine("USB permission: ${if (permission) "GRANTED" else "NOT GRANTED"}")
        appendLine("Interfaces: ${device.interfaceCount}")
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            appendLine("\nINTERFACE $i · id=${intf.id}")
            appendLine("Class=${intf.interfaceClass}, subclass=${intf.interfaceSubclass}, protocol=${intf.interfaceProtocol}")
            appendLine("Endpoints=${intf.endpointCount}")
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                val direction = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
                val type = when (ep.type) {
                    UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
                    UsbConstants.USB_ENDPOINT_XFER_INT -> "INTERRUPT"
                    UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "CONTROL"
                    UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOCHRONOUS"
                    else -> "UNKNOWN"
                }
                appendLine("  EP$e: $direction / $type / addr=0x${ep.address.toString(16)} / maxPacket=${ep.maxPacketSize}")
            }
        }
        appendLine("\nRESULT: USB enumeration only. PPI communication is NOT verified.")
    }

    private fun copyReport() {
        if (lastReport.isBlank()) {
            Toast.makeText(this, tr("Aucun rapport à copier", "No report to copy"), Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("S7-200 USB report", lastReport))
        Toast.makeText(this, tr("Rapport copié", "Report copied"), Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        stopPpiMonitoring()
        closeTransport()
        ioExecutor.shutdownNow()
        try { unregisterReceiver(permissionReceiver) } catch (_: Exception) { }
        super.onDestroy()
    }
}
