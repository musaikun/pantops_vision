package app.pantops.vision

import android.content.Context
import android.net.ConnectivityManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 途中で切れたら続きから取る。全部そろって中身が合ったときだけ [to] に置く */
fun download(url: String, to: File, sha256: String?, onBytes: (Long) -> Unit, cancelled: () -> Boolean = { false }) {
    val part = File(to.path + ".part")
    to.parentFile?.mkdirs()
    if (sha256 == null) part.delete()   // 確かめる手段が無い物は、別の版の続きをつないでしまわないよう最初から取る
    val http = URL(url).openConnection() as HttpURLConnection
    try {
        http.connectTimeout = 15_000
        http.readTimeout = 30_000
        if (part.length() > 0) http.setRequestProperty("Range", "bytes=${part.length()}-")
        val code = http.responseCode
        when (code) {
            200, 206 -> http.inputStream.use { input ->
                FileOutputStream(part, code == 206).use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var total = if (code == 206) part.length() else 0L
                    while (true) {
                        if (cancelled()) throw IOException("中止")
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        total += n
                        onBytes(total)
                    }
                }
            }
            416 -> Unit   // もう全部ある
            else -> throw IOException("サーバーの返事 $code")
        }
    } finally {
        http.disconnect()
    }
    if (sha256 != null && hashOf(part) != sha256) {
        part.delete()
        throw IOException("${to.name} の中身が違う")
    }
    to.delete()
    if (!part.renameTo(to)) throw IOException("${to.name} を保存できない")
}

fun hashOf(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { s ->
        val buffer = ByteArray(1 shl 16)
        while (true) { val n = s.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/** 従量制の通信（モバイル回線など）か */
fun isMetered(context: Context) = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
