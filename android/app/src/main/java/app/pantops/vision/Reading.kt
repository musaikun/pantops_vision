package app.pantops.vision

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import java.util.concurrent.TimeUnit

/** ラベルの文字を読む（ML Kit の日本語。端末の中だけで動く）。画面以外のスレッドで呼ぶ */
class Reader {
    private var client: TextRecognizer? = null

    fun read(photo: Bitmap): String {
        // これより小さい写真を渡すと例外になる。どのみち文字は読めない
        if (minOf(photo.width, photo.height) < 32) return ""
        val c = client ?: TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()).also { client = it }
        return Tasks.await(c.process(InputImage.fromBitmap(photo, 0)), 15, TimeUnit.SECONDS).text.trim()
    }
}

/** 文字だけを残す。読み取りが間違えやすい、小さい「ゃゅょっ」と大きい字の違いも無くす */
fun bare(s: String): String = plain(s).filter(Char::isLetterOrDigit).map { SMALL.indexOf(it).let { i -> if (i < 0) it else LARGE[i] } }.joinToString("")

private const val SMALL = "ぁぃぅぇぉっゃゅょゎ"
private const val LARGE = "あいうえおつやゆよわ"

/** 読めた文字に近い品目名。近い順に、近さ（0〜1。続く2文字ずつのうち、読めた文字にもある割合）を付けて返す */
fun matchText(text: String, names: List<String>): List<Pair<String, Float>> {
    val seen = bare(text).windowed(2).toHashSet()
    if (seen.isEmpty()) return emptyList()
    return names.mapNotNull { n ->
        val parts = bare(n).windowed(2)
        // 短い名前は、宣伝文句にもたまたま入る
        if (parts.size < 2) null else n to parts.count { it in seen } / parts.size.toFloat()
    }.filter { it.second >= 0.5f }.sortedByDescending { it.second }
}

/** 文字だけで品目を1つに決められるときの名前。似た名前がほかにもあれば決めない */
fun nameFromText(text: String, names: List<String>): String? {
    val found = matchText(text, names)
    val best = found.firstOrNull() ?: return null
    return best.first.takeIf { best.second >= 0.8f && (found.getOrNull(1)?.second ?: 0f) < best.second - 0.15f }
}
