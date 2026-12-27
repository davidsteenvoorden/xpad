package dev.david.xpad

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * The Wi-Fi side. Phone and PC are on the same Wi-Fi; the PC runs `xpad-cable.py --wifi`, and the
 * app finds it by itself. The PC asks once before it lets a new phone in. Reports go in UDP packets:
 *
 *   XPH1 nonce id name tag            phone: anyone there?
 *   XPW1 nonce session tag            PC: start
 *   XPI1 session seq type report tag  phone: input; type 0 is a ping
 *   XPA1 session seq tag              PC: answer to a ping
 *
 * The tag only keeps stray packets out; nothing is encrypted.
 * A lost packet is never waited for. The whole state is sent again every 100 ms.
 */
class WifiLink(context: Context, private val onChange: () -> Unit) {
    @Volatile var connected = false; private set

    private val wifi = context.getSystemService(WifiManager::class.java)
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val io = Handler(HandlerThread("wifi", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }.looper)
    private var lock: WifiManager.WifiLock? = null    // main thread
    /** Tells this phone apart from others, so the PC only has to be asked once. */
    private val id: ByteArray = context.getSharedPreferences("app", Context.MODE_PRIVATE).let { prefs ->
        val kept = prefs.getLong("phoneId", 0L).takeIf { it != 0L }
            ?: SecureRandom().nextLong().also { prefs.edit().putLong("phoneId", it).apply() }
        ByteBuffer.allocate(8).putLong(kept).array()
    }

    // --- everything below belongs to the io thread ---
    private val sockets = HashMap<Network, DatagramSocket>()
    private var socket: DatagramSocket? = null    // the one the PC answered on
    private var mac: Mac? = null
    private var nonce = ByteArray(8)
    private var session: ByteArray? = null
    private var peer: SocketAddress? = null
    private var seq = 0
    private var heardAt = 0L
    private var searches = 0
    private var lastPc: Int? = null
    private var running = false
    private val pings = HashMap<Int, Long>()
    private val trips = ArrayList<Long>()
    private var pad = Gamepad().report()
    private var keys = ByteArray(7)
    private var buttons: Byte = 0

    fun start() {
        if (lock == null) {
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            // without this the radio dozes between packets and adds tens of milliseconds
            lock = wifi.createWifiLock(mode, "xpad").apply { acquire() }
        }
        io.post {
            if (running) return@post
            running = true
            mac = signer()
            forget()
            io.post(tick)
        }
    }

    fun stop() {
        lock?.release()
        lock = null
        io.post {
            running = false
            io.removeCallbacks(tick)
            sockets.values.forEach { it.close() }
            sockets.clear()
            forget()
        }
    }

    fun send(id: Int, report: ByteArray) {
        io.post {
            // a change of buttons goes twice: same number, so the PC takes it once
            val twice = when (id) {
                Gamepad.REPORT_ID -> (0..2).any { report[it] != pad[it] }.also { pad = report }
                Gamepad.KEYS_ID -> (!report.contentEquals(keys)).also { keys = report }
                else -> (report[0] != buttons).also { buttons = report[0] }
            }
            input(id, report, twice)
        }
    }

    private fun input(type: Int, report: ByteArray, twice: Boolean = false) {
        val id = session ?: return
        val body = ByteBuffer.allocate(17 + report.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("XPI1".toByteArray()).put(id).putInt(++seq).put(type.toByte()).put(report).array()
        val packet = sign(body) ?: return
        repeat(if (twice) 2 else 1) { post(socket ?: return, packet, peer ?: return) }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (session != null && SystemClock.uptimeMillis() - heardAt > LOST_MS) forget()
            if (session == null) {
                search()
                io.postDelayed(this, 500)
                return
            }
            pings[seq + 1] = SystemClock.elapsedRealtimeNanos()
            if (pings.size > 50) pings.clear()
            input(0, ByteArray(0))
            input(Gamepad.REPORT_ID, pad)
            input(Gamepad.KEYS_ID, keys)
            input(Gamepad.MOUSE_ID, byteArrayOf(buttons, 0, 0, 0, 0, 0))
            io.postDelayed(this, 100)
        }
    }

    /**
     * Calls out on Wi-Fi; the helper answers. A phone can be on two at once, its own hotspot being
     * one, so they take turns. Each has its own socket: Android can't move one to another network
     * while a thread is receiving on it.
     */
    private fun search() {
        val hello = sign("XPH1".toByteArray() + nonce + id + Build.MODEL.take(24).toByteArray()) ?: return
        @Suppress("DEPRECATION")
        val found = networks.allNetworks.mapNotNull { network ->
            if (networks.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return@mapNotNull null
            networks.getLinkProperties(network)?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.let { network to it }
        }
        val gone = sockets.keys - found.map { it.first }.toSet()
        gone.forEach { sockets.remove(it)?.close() }
        if (found.isEmpty()) return
        val turn = searches++
        val (network, own) = found[turn % found.size]
        val open = sockets[network] ?: try {
            DatagramSocket().also { network.bindSocket(it) }
        } catch (e: Exception) {
            Log.w(TAG, "wifi: $e")
            return
        }.also {
            sockets[network] = it
            thread(name = "wifi-receive") { receive(it) }
        }
        val address = ByteBuffer.wrap(own.address.address).int
        val host = if (own.prefixLength >= 32) 0 else -1 ushr own.prefixLength
        val targets = mutableListOf(address or host)          // broadcast
        lastPc?.let { targets.add(it) }
        // some networks drop broadcasts, so also ask the neighbours, a few at a time:
        // asking all of them at once chokes the Wi-Fi
        for (n in 0..3) targets.add((address and 0xFF.inv()) or ((turn / found.size * 4 + n) % 254 + 1))
        targets.forEach {
            post(open, hello, InetSocketAddress(InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(it).array()), PORT))
        }
    }

    private fun post(socket: DatagramSocket, packet: ByteArray, to: SocketAddress) {
        try {
            socket.send(DatagramPacket(packet, packet.size, to))
        } catch (e: Exception) {
            Log.d(TAG, "wifi: $e")
        }
    }

    private fun receive(open: DatagramSocket) {
        val buffer = ByteArray(64)
        while (!open.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                open.receive(packet)
            } catch (e: Exception) {
                if (open.isClosed) return
                Log.d(TAG, "wifi: $e")
                SystemClock.sleep(200)
                continue
            }
            val data = buffer.copyOf(packet.length)
            val from = packet.socketAddress
            val at = SystemClock.elapsedRealtimeNanos()
            io.post { if (running) read(open, data, from, at) }
        }
    }

    private fun read(on: DatagramSocket, data: ByteArray, from: SocketAddress, at: Long) {
        if (data.size < 8) return
        val body = data.copyOf(data.size - 8)
        if (!MessageDigest.isEqual(sign(body) ?: return, data)) return
        val kind = String(body, 0, 4)
        if (kind == "XPW1" && session == null && body.size == 20 && body.copyOfRange(4, 12).contentEquals(nonce)) {
            session = body.copyOfRange(12, 20)
            peer = from
            lastPc = ((from as? InetSocketAddress)?.address as? Inet4Address)?.let { ByteBuffer.wrap(it.address).int }
            socket = on
            Log.i(TAG, "wifi: connected")
            seq = 0
            heardAt = SystemClock.uptimeMillis()
            set(true)
        } else if (kind == "XPA1" && body.size == 16 && session?.contentEquals(body.copyOfRange(4, 12)) == true) {
            val number = ByteBuffer.wrap(body, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val sent = pings.remove(number) ?: return
            heardAt = SystemClock.uptimeMillis()
            trips.add((at - sent) / 1_000_000)
            if (trips.size >= 50) {
                trips.sort()
                Log.i(TAG, "wifi round trip ms: median ${trips[25]}, worst ${trips.last()}")
                trips.clear()
            }
        }
    }

    private fun forget() {
        if (session != null) Log.i(TAG, "wifi: lost")
        socket = null
        session = null
        peer = null
        pings.clear()
        trips.clear()
        SecureRandom().nextBytes(nonce)
        set(false)
    }

    private fun sign(body: ByteArray): ByteArray? = mac?.let { body + it.doFinal(body).copyOf(8) }

    private fun signer(): Mac {
        val key = MessageDigest.getInstance("SHA-256").digest("XPad Wi-Fi".toByteArray())
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
    }

    private fun set(now: Boolean) {
        if (connected == now) return
        connected = now
        main.post(onChange)
    }

    companion object {
        private const val TAG = "XPad"
        private const val PORT = 27346
        private const val LOST_MS = 1500L
    }
}
