package dev.david.xpad

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedDispatcher

@SuppressLint("MissingPermission")   // every Bluetooth call sits behind allowed()
class MainActivity : Activity() {
    private lateinit var link: HidLink
    private lateinit var store: Store
    private lateinit var screen: FrameLayout
    private lateinit var sheet: PairSheet
    private lateinit var picker: PickSheet
    private lateinit var colours: ColourSheet
    private lateinit var settings: SettingsSheet
    private lateinit var wire: CableLink
    private var cable = false
    private var started = false
    // exactly one of these is the current screen
    private var home: StartView? = null
    private var library: LibraryView? = null
    private var pad: PadView? = null
    private var editor: EditorView? = null
    private var visibleUntil = 0L
    private var backAt = 0L
    private var asked = false

    private val needed =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        else emptyArray()

    private fun allowed() = needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_ON) begin()
                    else link.stop()
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    if (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) != BluetoothDevice.BOND_BONDED) return
                    intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)?.let(link::onBonded)
                }
            }
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        link = HidLink(applicationContext) { render() }
        wire = CableLink { render() }
        store = Store(this)
        Colours.load(this)
        cable = prefs.getBoolean("cable", false)
        colours = ColourSheet(this)
        settings = SettingsSheet(this)
        screen = FrameLayout(this)
        sheet = PairSheet(this)
        picker = PickSheet(this)
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(screen); addView(picker); addView(colours); addView(settings); addView(sheet)
        })
        sheet.onPrimary = ::primaryAction
        sheet.onMode = ::useCable
        sheet.setMode(cable)
        showHome()

        // A stray edge swipe must not quit mid-game.
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        }
    }

    @Deprecated("Used below Android 13")
    override fun onBackPressed() = back()

    private fun back() {
        if (sheet.isOpen) return sheet.close()
        if (picker.isOpen) return picker.close()
        if (colours.isOpen) return colours.close()
        if (settings.isOpen) return settings.close()
        if (editor != null) return leaveEditor()
        if (home != null) return finish()
        if (library != null) return showHome()
        // playing: a stray swipe must not drop you out mid-game
        if (SystemClock.uptimeMillis() - backAt < 2000) return showHome()
        backAt = SystemClock.uptimeMillis()
        Toast.makeText(this, "Swipe back again for Home", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------ screens

    private fun show(view: View) {
        pad?.releaseAll()
        home = view as? StartView
        library = view as? LibraryView
        pad = view as? PadView
        editor = view as? EditorView
        screen.removeAllViews()
        screen.addView(view)
        view.alpha = 0f
        view.scaleX = 0.97f
        view.scaleY = 0.97f
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(DecelerateInterpolator(1.6f))
        view.requestApplyInsets()
        render()
    }

    private val prefs get() = getSharedPreferences("app", Context.MODE_PRIVATE)

    private fun showHome() {
        val all = store.all()
        val last = prefs.getString("last", null)
        show(StartView(this, all, all.firstOrNull { it.id == last } ?: all.first(), startActions))
    }

    private fun showLibrary() = show(LibraryView(this, store.all(), prefs.getString("last", null), libraryActions))

    private val startActions: StartView.Callbacks = object : StartView.Callbacks {
        override fun play(layout: Layout) = this@MainActivity.play(layout)
        override fun select(layout: Layout) { prefs.edit().putString("last", layout.id).apply() }
        override fun library() = showLibrary()
        override fun create() = libraryActions.create()
        override fun settings() = settings.open()
        override fun colour(layout: Layout) = colours.open(layout) { showHome() }
        override fun connection() { sheet.open(); render() }
    }

    private fun play(layout: Layout) {
        prefs.edit().putString("last", layout.id).apply()
        val view = PadView(this, layout, PadView.Mode.PLAY)
        view.output = object : Output {
            override fun gamepad(report: ByteArray) {
                if (cable) wire.send(Gamepad.REPORT_ID, report) else link.send(report)
            }
            override fun keys(report: ByteArray) {
                if (cable) wire.send(Gamepad.KEYS_ID, report) else link.sendKeys(report)
            }
            override fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int) {
                if (!cable) return link.sendMouse(buttons, dx, dy, wheel).let {}
                val x = dx.coerceIn(-32767, 32767)
                val y = dy.coerceIn(-32767, 32767)
                wire.send(Gamepad.MOUSE_ID, byteArrayOf(
                    buttons.toByte(), x.toByte(), (x shr 8).toByte(), y.toByte(), (y shr 8).toByte(),
                    wheel.coerceIn(-127, 127).toByte(),
                ))
            }
        }
        view.onStatusTap = { sheet.open(); render() }
        view.onHomeTap = { view.post { showHome() } }
        show(view)
    }

    private fun edit(layout: Layout) =
        show(EditorView(this, layout, picker, onCancel = ::leaveEditor, onDone = ::saveEditor))

    private fun saveEditor() {
        val made = editor?.layout ?: return
        store.save(made)
        prefs.edit().putString("last", made.id).apply()
        showLibrary()
    }

    private fun leaveEditor() {
        val open = editor ?: return
        if (!open.pad.dirty) return showLibrary()
        AlertDialog.Builder(this)
            .setTitle("Discard changes?")
            .setPositiveButton("Discard") { _, _ -> showLibrary() }
            .setNegativeButton("Keep Editing", null)
            .show()
    }

    private val libraryActions: LibraryView.Callbacks = object : LibraryView.Callbacks {
        override fun back() = showHome()
        override fun colour(layout: Layout) = colours.open(layout) { showLibrary() }
        override fun play(layout: Layout) = this@MainActivity.play(layout)
        override fun connection() { sheet.open(); render() }
        override fun create() {
            val number = store.all().count { !it.builtIn } + 1
            edit(Layout(store.newId(), "My Controller $number", false, mutableListOf()))
        }
        override fun edit(layout: Layout) =
            this@MainActivity.edit(if (layout.builtIn) layout.copy(store.newId(), "My ${layout.name}") else layout)
        override fun duplicate(layout: Layout) {
            store.save(layout.copy(store.newId(), "${layout.name} Copy"))
            showLibrary()
        }
        override fun rename(layout: Layout) {
            val field = EditText(this@MainActivity).apply {
                setText(layout.name)
                setSingleLine()
                imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
                selectAll()
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Rename controller")
                .setView(field)
                .setPositiveButton("Rename") { _, _ ->
                    val name = field.text.toString().trim()
                    if (name.isNotEmpty()) { layout.name = name; store.save(layout); showLibrary() }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        override fun delete(layout: Layout) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Delete ${layout.name}?")
                .setMessage("This can't be undone.")
                .setPositiveButton("Delete") { _, _ -> store.delete(layout.id); showLibrary() }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        registerReceiver(events, filter)
        if (cable || allowed()) begin()
        else if (!asked) { asked = true; requestPermissions(needed, 1) }
        started = true
        render()
    }

    override fun onStop() {
        pad?.releaseAll()
        started = false
        link.stop()
        wire.stop()
        unregisterReceiver(events)
        super.onStop()
    }

    override fun onPause() {
        pad?.releaseAll()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) { pad?.releaseAll(); return }
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.run {
            hide(WindowInsets.Type.systemBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = 0x1706   // immersive sticky, full screen
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        if (allowed()) begin()
        render()
    }

    /** One way to the PC at a time, so games never see two pads. */
    private fun begin() {
        if (cable) wire.start() else if (allowed()) link.start()
    }

    private fun useCable(on: Boolean) {
        if (on == cable) return
        pad?.releaseAll()
        cable = on
        prefs.edit().putBoolean("cable", on).apply()
        sheet.setMode(on)
        if (on) link.stop() else wire.stop()
        if (started) begin()
        render()
    }

    private fun primaryAction() {
        when {
            !allowed() -> requestPermissions(needed, 1)
            link.state == HidLink.State.OFF -> startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            link.state == HidLink.State.CONNECTED || link.state == HidLink.State.CONNECTING -> link.disconnect()
            link.hasTarget -> link.connect()
            else -> {
                startActivityForResult(
                    Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                        .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120), 2,
                )
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // for the discoverable dialog the result code is the number of seconds granted
        if (requestCode == 2 && resultCode > 0) visibleUntil = SystemClock.uptimeMillis() + resultCode * 1000L
        render()
    }

    private fun render() {
        if (isDestroyed) return
        if (cable) {
            val short = if (wire.connected) "Connected by cable" else "Waiting for cable"
            status(wire.connected, short)
            if (wire.connected) sheet.show(short, "Close this and play.", null)
            else sheet.show(short, "Plug in, then start the helper on your PC.", null)
            return
        }
        val name = link.hostName ?: "PC"
        val state = link.state
        val connected = state == HidLink.State.CONNECTED
        val short = when (state) {
            HidLink.State.CONNECTED -> "Connected to $name"
            HidLink.State.CONNECTING -> "Connecting…"
            else -> "Not Connected"
        }
        status(connected, short)
        val bluetooth = getSystemService(BluetoothManager::class.java).adapter
        when {
            !allowed() -> sheet.show("Bluetooth not allowed", "XPad needs the Nearby devices permission.", "Allow Bluetooth")
            bluetooth?.isEnabled != true -> sheet.show("Bluetooth is off", "Turn it on to reach your PC.", "Turn On Bluetooth")
            state == HidLink.State.UNSUPPORTED -> sheet.show("Not supported", "This phone can't act as a Bluetooth controller.", null)
            state == HidLink.State.CONNECTED -> sheet.show("Connected to $name", "Close this and play.", "Disconnect", quiet = true)
            state == HidLink.State.CONNECTING -> sheet.show("Connecting…", "Looking for $name.", "Cancel", quiet = true)
            state != HidLink.State.IDLE -> sheet.show("Starting…", "Setting up the controller.", null)
            link.hasTarget -> sheet.show("Not Connected", "Make sure $name is on. It reconnects by itself.", "Connect")
            SystemClock.uptimeMillis() < visibleUntil -> sheet.show("Waiting for PC…", "Search for this phone from your PC now.", "Make Phone Visible")
            else -> sheet.show("Not Connected", "Pair once. After that your PC is remembered.", "Make Phone Visible")
        }
    }

    private fun status(connected: Boolean, short: String) {
        pad?.connected = connected
        pad?.statusText = short
        home?.setStatus(short, connected)
        library?.setStatus(short, connected)
    }
}
