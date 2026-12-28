package app.pantops.vision

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 教わった品目。写真は残さず、見た目を表す数字の並びだけを端末の中に置く */
class ItemLibrary(private val file: File) {
    private val samples = ArrayList<Pair<String, FloatArray>>()
    val names get() = samples.map { it.first }.distinct().sorted()
    val isEmpty get() = samples.isEmpty()

    init {
        if (file.exists()) DataInputStream(file.inputStream().buffered()).use { s ->
            repeat(s.readInt()) { samples += s.readUTF() to FloatArray(s.readInt()) { s.readFloat() } }
        }
    }

    fun teach(name: String, look: FloatArray) {
        samples += name to look
        val own = samples.filter { it.first == name }
        if (own.size > MAX_SAMPLES) samples.remove(own.first())
        save()
    }

    fun forget(name: String) {
        samples.removeAll { it.first == name }
        save()
    }

    /** 十分に似ていて、2番目の品目とも差があるときだけ名前を返す。迷ったら言わない */
    fun match(look: FloatArray): String? {
        val best = ranked(look)
        val top = best.firstOrNull() ?: return null
        val second = best.getOrNull(1)?.second ?: 0f
        return top.first.takeIf { top.second >= SIMILAR && top.second - second >= MARGIN }
    }

    /** 見た目が近い品目。近い順に少しだけ */
    fun similar(look: FloatArray) = ranked(look).filter { it.second >= MAYBE }.take(3).map { it.first }

    private fun ranked(look: FloatArray) =
        samples.groupBy({ it.first }, { dot(it.second, look) }).mapValues { it.value.max() }.toList().sortedByDescending { it.second }

    private fun save() {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { s ->
            s.writeInt(samples.size)
            for ((name, look) in samples) { s.writeUTF(name); s.writeInt(look.size); look.forEach(s::writeFloat) }
        }
        check(tmp.renameTo(file)) { "品目を保存できない" }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in 0 until min(a.size, b.size)) s += a[i] * b[i]
        return s
    }

    companion object {
        // 上げるほど、教えていない物に名前が付く誤りは減り、名前の付かない物が増える（docs/design.md）
        const val SIMILAR = 0.84f
        const val MARGIN = 0.02f
        /** 候補として見せるだけの下限 */
        const val MAYBE = 0.7f
        const val MAX_SAMPLES = 12
    }
}

/** 追っている物が、どの品目に見えるか。何度か見た平均で決める */
class Identities(private val library: ItemLibrary) {
    private class Look(var mean: FloatArray, var times: Int, var lastMs: Long, var name: String?)

    private val looks = HashMap<Int, Look>()

    fun nameOf(id: Int) = looks[id]?.name
    fun lookOf(id: Int) = looks[id]?.mean

    /** 次に見る物。まだ見ていない物が先。決まった後もときどき見直す */
    fun next(tracks: List<Track>, nowMs: Long): Track? {
        looks.keys.retainAll(tracks.mapTo(HashSet()) { it.id })
        if (library.isEmpty) return null
        return tracks.filter { t -> looks[t.id].let { it == null || it.times < 3 || nowMs - it.lastMs > AGAIN_MS } }
            .minWithOrNull(compareBy({ min(3, looks[it.id]?.times ?: 0) }, { looks[it.id]?.lastMs ?: 0 }))
    }

    /** 今すぐ見る物。まだ決まっていない物があれば、[most] 個まで続けて見る */
    fun nextFew(tracks: List<Track>, nowMs: Long, most: Int): List<Track> {
        val first = next(tracks, nowMs) ?: return emptyList()
        return listOf(first) + tracks.filter { it.id != first.id && undecided(it) }.sortedBy { looks[it.id]?.times ?: 0 }.take(most - 1)
    }

    fun waiting(tracks: List<Track>) = !library.isEmpty && tracks.any(::undecided)

    private fun undecided(t: Track) = looks[t.id].let { it == null || it.times < 3 }

    fun saw(id: Int, look: FloatArray, nowMs: Long) {
        val l = looks[id]
        if (l == null) looks[id] = Look(look, 1, nowMs, library.match(look))
        else {
            val w = 1f / min(l.times + 1, 4)
            l.mean = unit(FloatArray(look.size) { l.mean[it] * (1 - w) + look[it] * w })
            l.times++; l.lastMs = nowMs; l.name = library.match(l.mean)
        }
    }

    fun rematch() = looks.values.forEach { it.name = library.match(it.mean) }

    companion object {
        /** 決まった物を見直す間隔。見分けは重いので、物が多いときに休みなく回らないようにする */
        const val AGAIN_MS = 10_000L
    }
}

fun unit(v: FloatArray): FloatArray {
    var s = 0f
    for (x in v) s += x * x
    val n = max(sqrt(s), 1e-6f)
    return FloatArray(v.size) { v[it] / n }
}

/** 画面に出す1つの物。found は認識で見つけた回数（最後の認識で見えなければ 0）。outline は輪郭（枠に対する割合の x, y の並び）。name は品目名。まだ分からなければ null */
data class Shown(val id: Int, val name: String?, val box: Box, val state: State = State.COUNTED, val outline: FloatArray? = null, val found: Int = 0)

/** 数えた／位置を測っている途中／数えたが、今は認識が途切れている／数えない */
enum class State { COUNTED, MEASURING, REMEMBERED, IGNORED;

    val counted get() = this == COUNTED || this == REMEMBERED
}

data class Group(val name: String, val members: List<Shown>) {
    val box = Box(members.minOf { it.box.left }, members.minOf { it.box.top }, members.maxOf { it.box.right }, members.maxOf { it.box.bottom })
}

/** 同じ名前で隣り合う物を、1つのまとまりにする。名前の分からない物は入れない */
fun groupNeighbours(items: List<Shown>): List<Group> {
    val left = items.filter { it.name != null && it.state.counted }.toMutableList()
    val out = ArrayList<Group>()
    while (left.isNotEmpty()) {
        val group = arrayListOf(left.removeAt(0))
        var i = 0
        while (i < group.size) {
            val near = left.filter { it.name == group[i].name && neighbours(it.box, group[i].box) }
            left.removeAll(near.toSet()); group += near; i++
        }
        out += Group(group[0].name!!, group)
    }
    return out
}

private fun neighbours(a: Box, b: Box): Boolean {
    fun along(a0: Float, a1: Float, b0: Float, b1: Float, c0: Float, c1: Float, d0: Float, d1: Float): Boolean {
        val gap = max(a0, b0) - min(a1, b1)
        val side = min(c1, d1) - max(c0, d0)
        return gap < 0.7f * min(a1 - a0, b1 - b0) && side > 0.5f * min(c1 - c0, d1 - d0)
    }
    return along(a.left, a.right, b.left, b.right, a.top, a.bottom, b.top, b.bottom) ||
        along(a.top, a.bottom, b.top, b.bottom, a.left, a.right, b.left, b.right)
}

/** 品目ごとの個数。多い順。名前の分からない物は入れない */
fun countByName(items: List<Shown>): List<Pair<String, Int>> =
    items.mapNotNull { it.name }.groupingBy { it }.eachCount().toList()
        .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
