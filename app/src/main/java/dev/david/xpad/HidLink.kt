package dev.david.xpad

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * The Bluetooth side: the phone registers as a HID gamepad and talks to one PC.
 * Android only allows this while the app is in the foreground, so start() and stop()
 * follow the activity. Callers hold BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
class HidLink(private val context: Context, private val onChange: () -> Unit) {
    enum class State { OFF, STARTING, IDLE, CONNECTING, CONNECTED, UNSUPPORTED }

    var state = State.OFF; private set
    var hostName: String? = null; private set

    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    private val prefs = context.getSharedPreferences("link", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val io = Handler(HandlerThread("hid", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }.looper)

    private var hid: BluetoothHidDevice? = null
    @Volatile private var host: BluetoothDevice? = null
    private var running = false
    /** false after the user presses Disconnect, until they press Connect. */
    private var wanted = true

    // --- sending: owned by the io thread ---
    private var latest = Gamepad().report()
    private var sentAt = 0L
    private val flush = Runnable { transmit() }

    /** Button changes go out at once; stick movement is capped at one report per 5 ms. */
    fun send(report: ByteArray) = io.post {
        val urgent = (0..2).any { report[it] != latest[it] }
        if (report.contentEquals(latest)) return@post
        latest = report
        io.removeCallbacks(flush)
        val wait = sentAt + MIN_GAP_MS - SystemClock.uptimeMillis()
        if (urgent || wait <= 0) transmit() else io.postDelayed(flush, wait)
    }

    private var keys = ByteArray(7)
    fun sendKeys(report: ByteArray) = io.post {
        if (report.contentEquals(keys)) return@post
        keys = report
        host?.let { hid?.sendReport(it, Gamepad.KEYS_ID, report) }
    }

    private var mouseButtons = 0
    private var moveX = 0
    private var moveY = 0
    private var scroll = 0
    private var mouseAt = 0L
    private val flushMouse = Runnable { transmitMouse() }

    /** Movement adds up between reports, so capping the rate loses nothing. */
    fun sendMouse(buttons: Int, dx: Int, dy: Int, wheel: Int) = io.post {
        if (buttons == mouseButtons && dx == 0 && dy == 0 && wheel == 0) return@post
        val urgent = buttons != mouseButtons
        mouseButtons = buttons
        moveX += dx
        moveY += dy
        scroll += wheel
        io.removeCallbacks(flushMouse)
        val wait = mouseAt + MIN_GAP_MS - SystemClock.uptimeMillis()
        if (urgent || wait <= 0) transmitMouse() else io.postDelayed(flushMouse, wait)
    }

    private fun transmitMouse() {
        val x = moveX.coerceIn(-32767, 32767)
        val y = moveY.coerceIn(-32767, 32767)
        moveX = 0
        moveY = 0
        val turn = scroll.coerceIn(-127, 127)
        scroll = 0
        val to = host ?: return
        hid?.sendReport(
            to, Gamepad.MOUSE_ID,
            byteArrayOf(mouseButtons.toByte(), x.toByte(), (x shr 8).toByte(), y.toByte(), (y shr 8).toByte(), turn.toByte()),
        )
        mouseAt = SystemClock.uptimeMillis()
    }

    private fun transmit() {
        val to = host ?: return
        hid?.sendReport(to, Gamepad.REPORT_ID, latest)
        sentAt = SystemClock.uptimeMillis()
    }

    fun start() {
        if (running) return
        if (adapter == null || !adapter.isEnabled) return set(State.OFF)
        running = true
        set(State.STARTING)
        val ok = adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (!running) return adapter.closeProfileProxy(profile, proxy)
                hid = proxy as BluetoothHidDevice
                register()
            }
            override fun onServiceDisconnected(profile: Int) { hid = null; host = null; set(State.OFF) }
        }, BluetoothProfile.HID_DEVICE)
        if (!ok) set(State.UNSUPPORTED)
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(retry)
        hid?.let { proxy ->
            host?.let { proxy.disconnect(it) }
            proxy.unregisterApp()
            adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
        }
        hid = null; host = null
        set(State.OFF)
    }

    private fun register() {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "XPad", "Phone gamepad", "XPad",
            (BluetoothHidDevice.SUBCLASS1_COMBO.toInt() or BluetoothHidDevice.SUBCLASS2_GAMEPAD.toInt()).toByte(),
            Gamepad.DESCRIPTOR,
        )
        val qos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT, 800, 14, 0, 11250, 11250,
        )
        if (hid?.registerApp(sdp, null, qos, context.mainExecutor, callback) != true) set(State.UNSUPPORTED)
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(plugged: BluetoothDevice?, registered: Boolean) {
            Log.i(TAG, "registered=$registered")
            if (!running) return
            if (!registered) { host = null; return set(State.OFF) }
            set(State.IDLE)
            connect()
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, newState: Int) {
            Log.i(TAG, "connection state=$newState")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    host = device
                    wanted = true
                    hostName = device.name
                    prefs.edit().putString("host", device.address).apply()
                    main.removeCallbacks(retry)
                    set(State.CONNECTED)
                    io.post { transmit() }
                }
                BluetoothProfile.STATE_CONNECTING -> set(State.CONNECTING)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    host = null
                    if (running) { set(State.IDLE); scheduleRetry() }
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            hid?.replyReport(device, type, id, latest)
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            prefs.edit().remove("host").apply()
        }
    }

    /** The PC we used last, or else any paired computer. */
    private fun target(): BluetoothDevice? {
        val bonded = adapter.bondedDevices ?: return null
        val saved = prefs.getString("host", null)
        return bonded.firstOrNull { it.address == saved }
            ?: bonded.firstOrNull { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER }
    }

    val hasTarget get() = target() != null

    fun connect() {
        wanted = true
        val proxy = hid ?: return
        if (host != null) return
        val device = target() ?: return onChange()
        hostName = device.name
        if (proxy.connect(device)) set(State.CONNECTING) else scheduleRetry()
    }

    fun disconnect() {
        wanted = false
        main.removeCallbacks(retry)
        host?.let { hid?.disconnect(it) }
        set(State.IDLE)
    }

    /** A computer just paired while we were visible: connect without another tap. */
    fun onBonded(device: BluetoothDevice) {
        if (device.bluetoothClass?.majorDeviceClass != BluetoothClass.Device.Major.COMPUTER) return
        prefs.edit().putString("host", device.address).apply()
        wanted = true
        main.postDelayed(retry, 1500)
    }

    private val retry = Runnable { if (running && wanted && host == null) connect() }
    private fun scheduleRetry() {
        main.removeCallbacks(retry)
        if (wanted) main.postDelayed(retry, 3000)
    }

    private fun set(new: State) {
        state = new
        main.post(onChange)
    }

    private companion object {
        const val TAG = "XPad"
        const val MIN_GAP_MS = 5L
    }
}
