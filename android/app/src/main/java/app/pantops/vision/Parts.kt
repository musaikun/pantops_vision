package app.pantops.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 大きな枠のうち、一部の枠が占める所。[across] は左右に分けた一部、[from]〜[to] は大きな枠に対する割合 */
class Cut(val across: Boolean, val from: Float, val to: Float)

/** [part] が [whole] を左右か上下に切った一部なら、その所。両側のふちがそろっている時だけ */
fun cutOf(whole: Box, part: Box): Cut? {
    fun cut(a0: Float, a1: Float, b0: Float, b1: Float, p0: Float, p1: Float, q0: Float, q1: Float, across: Boolean): Cut? {
        val long = a1 - a0; val side = p1 - p0
        if ((b1 - b0) / long !in 0.2f..0.75f || abs(p0 - q0) > ALIGNED * side || abs(p1 - q1) > ALIGNED * side) return null
        val from = max(a0, b0); val to = min(a1, b1)
        return if (to - from < (b1 - b0) / 2) null else Cut(across, (from - a0) / long, (to - a0) / long)
    }
    return cut(whole.left, whole.right, part.left, part.right, whole.top, whole.bottom, part.top, part.bottom, true)
        ?: cut(whole.top, whole.bottom, part.top, part.bottom, whole.left, whole.right, part.left, part.right, false)
}

/** 重ならない2つで、ほぼ全体が埋まるか。大きな枠は、並んだ物や積んだ物をまとめて囲んだだけ */
fun tiled(cuts: List<Cut>) = cuts.indices.any { i -> (0 until i).any { j ->
    val a = cuts[i]; val b = cuts[j]; val shared = max(0f, min(a.to, b.to) - max(a.from, b.from))
    a.across == b.across && shared < 0.15f * min(a.to - a.from, b.to - b.from) && a.to - a.from + b.to - b.from - shared > 0.75f
} }

private const val ALIGNED = 0.12f

/**
 * 大きな箱の全体と一部を、別々に数えない。
 * 左右に分けた一部は、ほとんどが同じ箱。上下は、積んだ別の箱のことが多いので、まとめない（docs/design.md）
 */
class Parts(private val shelf: Shelf) {
    private val proof = HashMap<Pair<Int, Int>, Int>()
    private val known = HashSet<Int>()   // 前に一部をまとめた箱。次からは待たない
    private val bundles = HashMap<Int, Int>()

    fun clear() { proof.clear(); known.clear(); bundles.clear() }

    /**
     * 並んだ物や積んだ物を、まとめて囲んだだけの枠を外す。認識が1回終わるたびに、[Shelf.tidy] の前に呼ぶ
     * （中の1つと重なりが大きいので、先に1つにまとめられてしまう）。[tracks] は、今追っている枠
     */
    fun unbundle(tracks: List<Pair<Int, Box>>) {
        bundles.keys.retainAll(tracks.mapTo(HashSet()) { it.first })
        for ((id, box) in tracks) {
            val whole = shelf.lastOf(id)?.takeIf { max(it.width, it.height) >= BIG } ?: continue
            if (shelf.spotOf(id)?.decided == true) continue
            val cuts = tracks.mapNotNull { (o, b) -> shelf.lastOf(o)?.takeIf { o != id && abs(it.far - whole.far) < slack(it.far) }?.let { cutOf(box, b) } }
            if (!tiled(cuts)) continue
            val n = (bundles[id] ?: 0) + 1
            bundles[id] = n
            if (n >= ROUNDS) shelf.hush(id)
        }
    }

    /** 左右に分けた一部を、全体にまとめる。[boxes] は画面の中の数えた物と枠、[fresh] は今見つかった物 */
    fun round(boxes: List<Pair<Spot, Box>>, fresh: Set<Int>) {
        for ((whole, box) in boxes) {
            if (whole.id !in fresh || max(whole.width, whole.height) < BIG || whole.decided || shelf.spot(whole.id) == null) continue
            // 並んだ箱に見えたことがあれば、片方がたまたま見つからない時に、もう片方を一部とみなさない
            if (bundles.keys.any { shelf.spotOf(it) === whole }) continue
            for ((part, b) in boxes) {
                if (part.id == whole.id || part.decided || shelf.spot(part.id) == null) continue
                val key = whole.id to part.id
                val along = abs((whole.at.x - part.at.x) * part.ray.x + (whole.at.y - part.at.y) * part.ray.y + (whole.at.z - part.at.z) * part.ray.z)
                // 前に置いた別の物は、手前にある
                if (along > slack(part.far) || cutOf(box, b)?.across != true) { if (part.id in fresh) proof.computeIfPresent(key) { _, n -> n - 1 }; continue }
                val n = (proof[key] ?: 0) + 1
                proof[key] = n
                if (n >= ROUNDS || whole.id in known) { known += whole.id; shelf.absorb(part, whole) }
            }
        }
    }

    private fun slack(far: Float) = Shelf.DEEP * far + 0.08f

    private companion object {
        /** これより小さい物は、並んだ別の物との見分けが付かない（m） */
        const val BIG = 0.35f
        const val ROUNDS = 4
    }
}
