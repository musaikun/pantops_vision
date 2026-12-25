package app.pantops.vision

import android.graphics.Bitmap
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 追っている物を1回測った結果。[at] は物の中心、[ray] はカメラから物への向き（長さ1）、単位はm */
class Sighting(
    val track: Int, val at: Vec3, val ray: Vec3, val width: Float, val height: Float, val name: String?, val look: FloatArray?,
) {
    /** 幅と高さの小さい方 */
    val size get() = minOf(width, height)
}

/** 物の写真。[jpeg] は元の細かさ、[thumb] は地図に貼る小さい物、[facing] は撮った向き（水平）、[tint] はだいたいの色、[box] は写真の中の枠 */
class Photo(val jpeg: ByteArray, val thumb: Bitmap, val width: Int, val height: Int, val quality: Float, val facing: Vec3, val tint: Int, val box: Box) {
    /** 物の輪郭（枠に対する割合の x, y の並び）と、それで切り抜いた写真。まだなら前の写真の物を引き継ぐ */
    @Volatile var outline: FloatArray? = null
    @Volatile var cut: Bitmap? = null
    var traced = false
}

/** 棚の上の1つの物。同じ場所に戻ってきたら、同じ物として扱う */
class Spot(val id: Int, var at: Vec3, var width: Float, var height: Float) {
    val size get() = minOf(width, height)
    var name: String? = null
    /** 人が選んだ名前は、見分けの結果で変えない */
    var chosen = false
    var ignored = false
    /** 写真から読めた文字 */
    @Volatile var read: String? = null
    /** 文字や AI から推した名前。人が認めるまでは [name] にしない */
    @Volatile var guess: String? = null
    var asked = false
    /** 画面に出す名前。推した名前には印を付ける */
    val label get() = name ?: guess?.let { it + Shelf.GUESSED }
    var look: FloatArray? = null
    /** 今までで一番きれいに写った1枚 */
    var photo: Photo? = null
    var photoTriedMs = 0L
    /** 最初に見た向き */
    var facing = Vec3(0f, 0f, -1f)
    internal var times = 0
    /** 見えるはずなのに、続けて見つからなかった回数 */
    internal var absent = 0
    internal val votes = HashMap<String, Int>()
}

/**
 * 数えた物を空間の位置で覚える。カメラを動かしても、戻っても、1つの物は1回だけ数える。
 * 位置の基準（棚に置いたアンカー）は呼ぶ側が決める。
 */
class Shelf {
    private class Pending(val seen: ArrayList<Sighting> = ArrayList())

    private val all = LinkedHashMap<Int, Spot>()
    private val bound = HashMap<Int, Int>()        // 追っている物 → 場所
    private val pending = HashMap<Int, Pending>()
    private var nextId = 1

    val spots: Collection<Spot> get() = all.values
    fun spotOf(track: Int): Spot? = bound[track]?.let(all::get)
    fun spot(id: Int): Spot? = all[id]
    /** その場所の物を、今追っている番号。写っていなければ null */
    fun trackOf(spot: Int): Int? = bound.entries.firstOrNull { it.value == spot }?.key

    /** 今写っている物。いなくなった物の結び付きは外すが、数えた場所は残す */
    fun visible(tracks: Set<Int>) {
        bound.keys.retainAll(tracks)
        pending.keys.retainAll(tracks)
    }

    fun add(s: Sighting) {
        val own = spotOf(s.track)
        if (own != null) {
            if (matches(own, s)) { refresh(own, s); return }
            // 追跡の枠が隣の物へ移った。少し待ってから、場所を決め直す
            val p = pending.getOrPut(s.track) { Pending() }
            p.seen += s
            if (p.seen.size < SAMPLES) return
            bound.remove(s.track)
            settle(s.track, p.seen)
            return
        }
        val p = pending.getOrPut(s.track) { Pending() }
        p.seen += s
        if (p.seen.size >= SAMPLES) settle(s.track, p.seen)
    }

    /** 何回か測った真ん中の値で場所を決める。1回だけ外れた値に引かれない */
    private fun settle(track: Int, seen: List<Sighting>) {
        val (center, spread) = Experiment.combine(seen.map { it.at })
        val last = seen.last()
        // 測った位置がばらばらなら、まだ決めない
        if (spread > max(0.1f, 2 * last.size)) { pending[track] = Pending(ArrayList(seen.drop(1))); return }
        pending.remove(track)
        val s = Sighting(track, center, last.ray, middle(seen.map { it.width }), middle(seen.map { it.height }), last.name, last.look)
        val taken = bound.values.toSet()
        val free = all.values.filter { it.id !in taken && matches(it, s) }.minByOrNull { it.at.distanceTo(s.at) }
        if (free != null) { bound[track] = free.id; refresh(free, s); return }
        // 1つの物に枠が2つ付いた。もう数えてあるので足さない
        if (all.values.any { it.id in taken && it.at.distanceTo(s.at) < reach(it, s) }) return
        val spot = Spot(nextId++, s.at, s.width, s.height)
        spot.facing = level(s.ray)
        all[spot.id] = spot
        bound[track] = spot.id
        refresh(spot, s)
    }

    private fun refresh(spot: Spot, s: Sighting) {
        pending.remove(s.track)
        spot.times++
        spot.absent = 0
        // 空間の補正に付いていけるように、新しい値にも重みを残す
        val w = 1f / minOf(spot.times, 20)
        spot.at = Vec3(mix(spot.at.x, s.at.x, w), mix(spot.at.y, s.at.y, w), mix(spot.at.z, s.at.z, w))
        spot.width = mix(spot.width, s.width, w)
        spot.height = mix(spot.height, s.height, w)
        if (s.look != null) spot.look = s.look
        if (s.name != null && !spot.chosen) {
            spot.votes[s.name] = (spot.votes[s.name] ?: 0) + 1
            spot.name = spot.votes.maxByOrNull { it.value }!!.key
        }
    }

    /** 横は物の半分まで、奥行きは1つ分まで同じ物とみなす。奥行きの方が測る誤差が大きい */
    private fun matches(spot: Spot, s: Sighting): Boolean {
        val dx = spot.at.x - s.at.x; val dy = spot.at.y - s.at.y; val dz = spot.at.z - s.at.z
        val along = dx * s.ray.x + dy * s.ray.y + dz * s.ray.z
        val side = sqrt(max(0f, dx * dx + dy * dy + dz * dz - along * along))
        val r = reach(spot, s)
        return side < r && kotlin.math.abs(along) < max(2 * r, 0.08f)
    }

    private fun reach(spot: Spot, s: Sighting) = max(spot.size, s.size).let { big ->
        // 大きな箱は測るたびに真ん中がずれる。大きさがまるで違うときは、箱の前の小物かもしれないので広げない
        (big / 2).coerceIn(0.02f, if (big > 2.5f * min(spot.size, s.size)) 0.15f else 0.35f)
    }

    /**
     * 画面に大きく写っているのに、認識で見つからなかった。続いたら、間違って数えたか、もう無いとみなして消す。
     * 何度も見つけた物ほど長く待つ。人が決めた物は消さない
     */
    fun absent(spot: Spot) {
        if (spot.chosen || spot.ignored) return
        if (++spot.absent > spot.times.coerceIn(GONE, 3 * GONE)) all.remove(spot.id)
    }

    fun clear() { all.clear(); bound.clear(); pending.clear() }

    fun choose(spot: Spot, name: String) {
        // 推した名前を認めたら、同じ名前と推したほかの物にも付ける
        if (spot.name == null && spot.guess == name) for (s in all.values) if (s.name == null && s.guess == name) s.name = name
        spot.name = name; spot.chosen = true; spot.ignored = false
    }

    /** AI に聞く物。名前がまだで、写真があり、まだ聞いていない物 */
    fun toAsk() = all.values.filter { it.name == null && !it.ignored && !it.asked && it.photo != null }

    /** 新しく教わった後、まだ名前の無い物を見直す。もう写っていない物にも名前が付く */
    fun rematch(match: (FloatArray) -> String?) {
        for (s in all.values) if (s.name == null) s.name = s.look?.let(match)
    }

    fun forget(name: String) {
        for (s in all.values) { s.votes.remove(name); if (s.guess == name) s.guess = null; if (s.name == name) { s.name = null; s.chosen = false } }
    }

    /** 品目ごとの個数。多い順 */
    fun totals(): List<Pair<String, Int>> = all.values.filter { !it.ignored }.mapNotNull { it.label }.groupingBy { it }.eachCount()
        .toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    /** 名前の付いた物の、測った大きさ */
    fun sizes(): Map<String, List<Pair<Float, Float>>> = all.values.filter { !it.ignored && it.name != null }.groupBy({ it.name!! }, { it.width to it.height })

    val unknown get() = all.values.count { !it.ignored && it.label == null }

    private fun middle(v: List<Float>) = v.sorted()[v.size / 2]
    private fun mix(a: Float, b: Float, w: Float) = a * (1 - w) + b * w

    companion object {
        const val GUESSED = "？"
        /** 場所を決めるまでに測る回数 */
        const val SAMPLES = 3
        /** 続けて何回見つからなければ消すか */
        const val GONE = 10
    }
}

/** 傾きを除いた水平の向き */
fun level(v: Vec3): Vec3 {
    val n = hypot(v.x, v.z)
    return if (n < 0.01f) Vec3(0f, 0f, -1f) else Vec3(v.x / n, 0f, v.z / n)
}
