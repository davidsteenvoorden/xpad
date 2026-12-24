package dev.david.xpad

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * The USB side. The app listens on a local (Unix) socket, so it needs no network permission;
 * pc/xpad-cable.py reaches it through `adb forward` and turns the same reports we send over Bluetooth into a PC gamepad.
 * Each frame is: report id, length, report.
 */
class CableLink(private val onChange: () -> Unit) {
    @Volatile var connected = false; private set

    private val main = Handler(Looper.getMainLooper())
    private val io = Handler(HandlerThread("cable", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }.looper)
    @Volatile private var server: LocalServerSocket? = null
    @Volatile private var client: LocalSocket? = null
    private var out: OutputStream? = null            // io thread
    private var pad = Gamepad().report()             // io thread

    fun start() {
        if (server != null) return
        val listening = try {
            LocalServerSocket(NAME)
        } catch (e: Exception) {
            Log.w(TAG, "cable: $e")
            return
        }
        server = listening
        thread(name = "cable-accept") {
            while (server === listening) {
                try {
                    val socket = listening.accept()
                    // only adb (shell or root) may listen in, never another app
                    if (server !== listening || socket.peerCredentials.uid !in listOf(0, 2000)) {
                        socket.close()
                        continue
                    }
                    client = socket
                    io.post {
                        out = socket.getOutputStream()
                        write("XPAD1".toByteArray())
                        frame(Gamepad.REPORT_ID, pad)
                    }
                    set(true)
                    // the PC never talks; this returns when it goes away
                    while (socket.getInputStream().read() >= 0) Unit
                } catch (e: Exception) {
                    Log.i(TAG, "cable: $e")
                }
                drop()
            }
        }
    }

    fun stop() {
        val listening = server ?: return
        server = null
        // closing does not wake accept() on Android, a knock does
        runCatching { LocalSocket().use { it.connect(LocalSocketAddress(NAME)) } }
        runCatching { listening.close() }
        io.post { drop() }
    }

    private fun drop() {
        client?.let { socket ->
            // close() alone does not end a blocked read on Android, so the PC would never notice
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            runCatching { socket.close() }
        }
        client = null
        io.post { out = null }
        set(false)
    }

    fun send(id: Int, report: ByteArray) {
        io.post {
            if (id == Gamepad.REPORT_ID) pad = report
            frame(id, report)
        }
    }

    private fun frame(id: Int, report: ByteArray) =
        write(byteArrayOf(id.toByte(), report.size.toByte()) + report)

    private fun write(bytes: ByteArray) {
        try {
            out?.write(bytes)
        } catch (e: Exception) {
            out = null
            runCatching { client?.close() }
        }
    }

    private fun set(now: Boolean) {
        if (connected == now) return
        connected = now
        main.post(onChange)
    }

    private companion object {
        const val TAG = "XPad"
        const val NAME = "xpad"
    }
}
