package app.pantops.vision

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(val code: Int, val name: String) {
    val apk get() = "${Updater.RELEASES}/download/v$name/pantops-vision.apk"

    companion object {
        /** 1行目が版の番号、2行目が版の名前 */
        fun parse(s: String): Release? {
            val (code, name) = s.trim().lines().takeIf { it.size >= 2 } ?: return null
            if (!name.trim().matches(Regex("""\d+\.\d+\.\d+"""))) return null
            return Release(code.trim().toIntOrNull() ?: return null, name.trim())
        }
    }
}

/** GitHub の Releases から新しい版を取って入れる。署名の鍵が違う物は Android が入れさせない */
class Updater(private val context: Context, private val onFailed: (String) -> Unit) {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION ->
                    IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)?.let(context::startActivity)
                PackageInstaller.STATUS_SUCCESS -> Unit
                PackageInstaller.STATUS_FAILURE_ABORTED -> onFailed("")   // 本人がやめた
                else -> onFailed(i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "?")
            }
        }
    }

    fun start() {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun stop() = context.unregisterReceiver(receiver)

    /** 今より新しい版があれば返す。通信する */
    fun newer(): Release? {
        val http = URL("$RELEASES/latest/download/latest.txt").openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 10_000
            http.readTimeout = 10_000
            http.useCaches = false
            if (http.responseCode != 200) return null
            return Release.parse(http.inputStream.bufferedReader().readText())?.takeIf { it.code > BuildConfig.VERSION_CODE }
        } finally {
            http.disconnect()
        }
    }

    fun install(r: Release, onBytes: (Long) -> Unit) {
        val apk = File(context.cacheDir, "update.apk")
        download(r.apk, apk, null, onBytes)
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        // 1回目の更新だけ確認が出る。2回目からは、対応する端末なら確認も省かれる
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            s.commit(PendingIntent.getBroadcast(context, id, Intent(ACTION).setPackage(context.packageName), flags).intentSender)
        }
        apk.delete()
    }

    companion object {
        const val RELEASES = "https://github.com/musaikun/pantops_vision/releases"
        private const val ACTION = "app.pantops.vision.INSTALL_STATUS"
    }
}
