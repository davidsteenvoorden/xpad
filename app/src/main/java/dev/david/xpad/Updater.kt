package dev.david.xpad

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Looks at the latest GitHub release and installs its APK over this one. Android only accepts it
 * if it is signed with the same key, and asks you before installing.
 */
class Updater(private val activity: Activity, private val show: (status: String, action: String?) -> Unit) {
    private val app = activity.applicationContext
    private val version: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    private var url: String? = null
    private var busy = false

    init {
        val filter = IntentFilter(DONE)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = result(intent)
        }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
        show("Version $version", "Check for Update")
    }

    fun tap() {
        if (busy) return
        busy = true
        val found = url
        if (found != null && !app.packageManager.canRequestPackageInstalls()) {
            // ask first, so the download is not thrown away
            busy = false
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
            return
        }
        if (found == null) check() else install(found)
    }

    private fun check() {
        show("Checking…", null)
        thread {
            try {
                val release = JSONObject(open(LATEST).inputStream.bufferedReader().use { it.readText() })
                val latest = release.getString("tag_name").removePrefix("v")
                val assets = release.getJSONArray("assets")
                val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.getString("name").endsWith(".apk") }?.getString("browser_download_url")
                if (apk != null && newer(latest, version)) {
                    url = apk
                    done("Version $latest is out", "Install")
                } else done("Version $version is the latest", "Check for Update")
            } catch (e: Exception) {
                Log.w(TAG, "update: $e")
                done("Can't reach GitHub", "Try Again")
            }
        }
    }

    private fun install(from: String) {
        show("Downloading…", null)
        thread {
            val installer = app.packageManager.packageInstaller
            var id = -1
            try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("xpad.apk", 0, -1).use { out ->
                        open(from).inputStream.use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val answer = PendingIntent.getBroadcast(
                        app, id, Intent(DONE).setPackage(app.packageName), PendingIntent.FLAG_UPDATE_CURRENT or mutable,
                    )
                    session.commit(answer.intentSender)
                }
                done("Installing…", "Install")
            } catch (e: Exception) {
                Log.w(TAG, "update: $e")
                if (id >= 0) runCatching { installer.abandonSession(id) }
                done("Download failed", "Install")
            }
        }
    }

    private fun result(intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                activity.startActivity(ask)
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                Log.w(TAG, "update: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                show("Not installed", "Install")
            }
        }
    }

    private fun done(status: String, action: String) = activity.runOnUiThread {
        busy = false
        show(status, action)
    }

    private fun open(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 15000
        setRequestProperty("User-Agent", "XPad")
        if (responseCode != 200) throw java.io.IOException("HTTP $responseCode")
    }

    private fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    private companion object {
        const val TAG = "XPad"
        const val DONE = "dev.david.xpad.INSTALL"
        const val LATEST = "https://api.github.com/repos/davidsteenvoorden/xpad/releases/latest"
    }
}
