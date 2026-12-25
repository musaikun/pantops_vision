package app.pantops.vision

import java.io.File

/** 名前を教わった物を、続けて少しの間だけ見て、角度の違う見た目も覚える */
class Lesson(val name: String, private val library: ItemLibrary, private val startMs: Long) {
    private var seenMs = 0L
    /** 足した見た目の数 */
    var added = 0
        private set

    /** 覚えたら true */
    fun offer(look: FloatArray, nowMs: Long): Boolean {
        if (over(nowMs)) return false
        if (seenMs == 0L) seenMs = nowMs
        return library.addView(name, look).also { if (it) added++ }
    }

    fun over(nowMs: Long) = added >= MAX_VIEWS || if (seenMs == 0L) nowMs - startMs > WAIT_MS else nowMs - seenMs > LASTS_MS

    companion object {
        const val LASTS_MS = 3000L
        /** 名前を選んでから、その物がまた写るまで待つ長さ */
        const val WAIT_MS = 5000L
        const val MAX_VIEWS = 5
    }
}

/** 品目の大きさ（m）の記録。測る誤差を知るために残すだけで、見分けにはまだ使わない */
class SizeBook(private val file: File) {
    private val all = LinkedHashMap<String, List<Pair<Float, Float>>>()

    init {
        if (file.exists()) file.forEachLine { l ->
            val p = l.split('\t', limit = 3)
            val w = p[0].toFloatOrNull(); val h = p.getOrNull(1)?.toFloatOrNull()
            if (p.size == 3 && w != null && h != null) all[p[2]] = all[p[2]].orEmpty() + (w to h)
        }
    }

    @Synchronized fun add(name: String, width: Float, height: Float) {
        all[name] = (all[name].orEmpty() + (width to height)).takeLast(MAX)
        save()
    }

    @Synchronized fun forget(name: String) { if (all.remove(name) != null) save() }

    /** 真ん中の値。記録が無ければ null */
    @Synchronized fun of(name: String): Pair<Float, Float>? = all[name]?.let { v -> v.map { it.first }.sorted()[v.size / 2] to v.map { it.second }.sorted()[v.size / 2] }

    private fun save() = file.writeText(all.entries.joinToString("") { (n, v) -> v.joinToString("") { "${it.first}\t${it.second}\t$n\n" } })

    private companion object { const val MAX = 10 }
}
