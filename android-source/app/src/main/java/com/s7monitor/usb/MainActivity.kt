package com.s7monitor.usb

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.s7monitor.usb.link.EngineState
import com.s7monitor.usb.link.PlcStatus
import com.s7monitor.usb.link.UsbStatus
import com.s7monitor.usb.ui.Palette
import com.s7monitor.usb.ui.Screen
import com.s7monitor.usb.ui.ScreenId
import com.s7monitor.usb.ui.Ui
import java.io.OutputStream
import java.util.concurrent.Executors

/** Hosts the navigation menu, the connection bar and the current screen. */
class MainActivity : Activity() {
    val app: MonitorApp get() = application as MonitorApp
    lateinit var ui: Ui
        private set

    private val files = Executors.newSingleThreadExecutor()
    private var current = ScreenId.DASHBOARD
    private var screen: Screen? = null
    private lateinit var content: FrameLayout
    private lateinit var menu: View
    private lateinit var status: TextView
    private var pendingWrite: ((OutputStream) -> Unit)? = null
    private var pendingRead: ((Uri) -> Unit)? = null
    private val listener: (EngineState) -> Unit = { showState(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("screen")?.let { current = ScreenId.valueOf(it) }
        rebuild()
    }

    override fun onStart() {
        super.onStart()
        app.engine.refreshUsb()
        app.engine.addListener(listener)
    }

    override fun onStop() {
        app.engine.removeListener(listener)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        app.engine.refreshUsb()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("screen", current.name)
    }

    override fun onDestroy() {
        files.shutdown()
        super.onDestroy()
    }

    /** Rebuilds everything, for example after a language change. */
    fun rebuild() {
        ui = Ui(this, app.settings.french)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BAR)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    WindowInsets.CONSUMED
                } else view.onApplyWindowInsets(insets)
            }
        }
        status = ui.text("", 12f, Palette.MUTED)
        content = FrameLayout(this).apply { setBackgroundColor(Palette.BACKGROUND) }
        val wide = resources.configuration.smallestScreenWidthDp >= 600
        menu = buildMenu()
        root.addView(ui.row().apply {
            setPadding(ui.dp(8), ui.dp(4), ui.dp(12), ui.dp(4))
            if (!wide) addView(ui.button("☰") { toggleMenu() }.apply {
                contentDescription = ui.tr("Menu", "Menu")
                minWidth = ui.dp(48); minimumWidth = ui.dp(48)
                background = null
                textSize = 20f
            })
            addView(ui.column().apply {
                addView(ui.text("S7-200 Monitor", 17f, bold = true))
                addView(status)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        if (wide) {
            root.addView(LinearLayout(this).apply {
                addView(menu, LinearLayout.LayoutParams(ui.dp(250), ViewGroup.LayoutParams.MATCH_PARENT))
                addView(content, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        } else {
            menu.visibility = View.GONE
            root.addView(FrameLayout(this).apply {
                addView(content)
                addView(menu, FrameLayout.LayoutParams(ui.dp(290), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        open(current)
    }

    private fun buildMenu(): View {
        val list = ui.column()
        ScreenId.entries.forEach { id ->
            list.addView(ui.text(id.title(ui), 15f).apply {
                setPadding(ui.dp(18), 0, ui.dp(18), 0)
                minHeight = ui.dp(48)
                gravity = Gravity.CENTER_VERTICAL
                tag = id
                setOnClickListener { open(id) }
            })
        }
        return ScrollView(this).apply {
            setBackgroundColor(Palette.BAR)
            elevation = ui.dp(8).toFloat()
            addView(list)
        }
    }

    private fun toggleMenu() {
        menu.visibility = if (menu.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    fun open(id: ScreenId) {
        current = id
        val next = id.create(this)
        screen = next
        content.removeAllViews()
        content.addView(next.view)
        ScreenId.entries.forEach { item ->
            menu.findViewWithTag<TextView>(item).setBackgroundColor(if (item == id) Palette.ACTION else 0)
        }
        if (resources.configuration.smallestScreenWidthDp < 600) menu.visibility = View.GONE
        showState(app.engine.state)
    }

    @Deprecated("Needed below Android 13 without AndroidX")
    override fun onBackPressed() {
        when {
            resources.configuration.smallestScreenWidthDp < 600 && menu.visibility == View.VISIBLE -> toggleMenu()
            current != ScreenId.DASHBOARD -> open(ScreenId.DASHBOARD)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun showState(state: EngineState) {
        val usb = when (state.usb) {
            UsbStatus.ABSENT -> ui.tr("USB absent", "USB absent")
            UsbStatus.NO_PERMISSION -> ui.tr("USB sans autorisation", "USB not authorised")
            UsbStatus.READY -> "USB OK"
        }
        status.text = "$usb  |  PLC ${plcText(state.plc)}  |  ${state.profile.name}"
        screen?.update(state)
    }

    fun plcText(status: PlcStatus): String = when (status) {
        PlcStatus.OFFLINE -> ui.tr("hors ligne", "offline")
        PlcStatus.CONNECTING -> ui.tr("connexion...", "connecting...")
        PlcStatus.ONLINE -> ui.tr("en ligne", "online")
        PlcStatus.RETRYING -> ui.tr("nouvel essai...", "retrying...")
    }

    fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    /** Runs [work] off the main thread, then [done] on it. */
    fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        files.execute {
            val result = runCatching(work)
            runOnUiThread { if (!isDestroyed) done(result) }
        }
    }

    /** Asks where to save a file, then writes it in the background. */
    fun saveDocument(name: String, type: String, write: (OutputStream) -> Unit) {
        pendingWrite = write
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
                .putExtra(Intent.EXTRA_TITLE, name), SAVE
        )
    }

    fun openDocument(read: (Uri) -> Unit) {
        pendingRead = read
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)
    }

    /** Recording works without the notification, so the answer does not matter. */
    fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    @Deprecated("Needed without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val write = pendingWrite.takeIf { requestCode == SAVE }
        val read = pendingRead.takeIf { requestCode == OPEN }
        pendingWrite = null
        pendingRead = null
        if (resultCode != RESULT_OK) return
        val uri = data?.data
        if (uri == null || (write == null && read == null)) {
            // Android closed the application while the file picker was open.
            toast(ui.tr("Opération interrompue, recommencez.", "Operation interrupted, please try again."))
            return
        }
        read?.invoke(uri)
        if (write != null) background({
            (contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open the file")).use(write)
        }) { result ->
            result.onSuccess { toast(ui.tr("Fichier enregistré", "File saved")) }
                .onFailure { toast(ui.tr("Échec : ", "Failed: ") + it.message) }
        }
    }

    private companion object {
        const val SAVE = 1
        const val OPEN = 2
    }
}
