package app.pantops.vision

import android.graphics.Bitmap
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 追っている物を1回測った結果。[at] は物の中心、[ray] はカメラから物への向き（長さ1）、単位はm */
class Sighting(
    val track: Int, val at: Vec3, val ray: Vec3, val width: Float, val height: Float, val name: String?, val look: FloatArray?,
    /** カメラからの距離（m） */
    val far: Float = 0f,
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
    /** 輪郭を取った写真の良さ */
    var tracedQuality = 0f
    /** 写っている形（横÷縦） */
    val aspect get() = (box.right - box.left) * width / ((box.bottom - box.top) * height)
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
    /** 並んで見えたことがある物。別の物だと分かっている */
    internal val apart = HashSet<Int>()
    /** 近くの物と同時に見つかった回数と、相手だけが見つかった回数 */
    internal val together = HashMap<Int, Int>()
    internal val alone = HashMap<Int, Int>()
    /** 最後に見た向きと、カメラからの距離 */
    internal var ray = Vec3(0f, 0f, -1f)
    internal var far = 0f
    /** 人が名前を選んだか、数えないと決めた */
    val decided get() = chosen || ignored
    /** 見えるはずなのに、続けて見つからなかった回数 */
    internal var absent = 0
    internal val votes = HashMap<String, Int>()
    /** 見た目を調べても、どの品目とも言えなかった回数 */
    internal var blanks = 0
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
    private val hushed = HashMap<Int, Int>()       // 数えない枠 → 代わりに数えている場所（無ければ 0）
    private val last = HashMap<Int, Sighting>()
    private var nextId = 1
    /** 画面の中にはっきり入っているはずなのに、今は見つかっていない物 */
    var missing: Set<Int> = emptySet()

    val spots: Collection<Spot> get() = all.values
    fun spotOf(track: Int): Spot? = bound[track]?.let(all::get)
    fun spot(id: Int): Spot? = all[id]

    /** 今写っている物。いなくなった物の結び付きは外すが、数えた場所は残す */
    fun visible(tracks: Set<Int>) {
        bound.keys.retainAll(tracks)
        pending.keys.retainAll(tracks)
        last.keys.retainAll(tracks)
        hushed.entries.removeAll { it.key !in tracks || it.value != 0 && it.value !in all }
    }

    fun add(s: Sighting) {
        // 一部だけでも見えていれば、全体はまだそこにある
        hushed[s.track]?.let { all[it]?.absent = 0; return }
        last[s.track] = s
        val own = spotOf(s.track)
        if (own != null) {
            // 追い続けている物は、奥行きが大きくずれても同じ物
            if (matches(own, s, DEEP * s.far)) { refresh(own, s); return }
            // 追跡の枠が隣の物へ移った。少し待ってから、場所を決め直す
            val p = pending.getOrPut(s.track) { Pending() }
            p.seen += s
            if (p.seen.size < SAMPLES) return
            bound.remove(s.track)
            settle(s.track, p.seen, own)
            return
        }
        val p = pending.getOrPut(s.track) { Pending() }
        p.seen += s
        if (p.seen.size >= SAMPLES) settle(s.track, p.seen)
    }

    /** 何回か測った真ん中の値で場所を決める。1回だけ外れた値に引かれない */
    private fun settle(track: Int, seen: List<Sighting>, left: Spot? = null) {
        val (center, spread) = Experiment.combine(seen.map { it.at })
        val last = seen.last()
        // 測った位置がばらばらなら、まだ決めない
        if (spread > max(0.1f, 2 * last.size)) { pending[track] = Pending(ArrayList(seen.drop(1))); return }
        pending.remove(track)
        val s = Sighting(track, center, last.ray, middle(seen.map { it.width }), middle(seen.map { it.height }), last.name, last.look, last.far)
        val taken = bound.values.toSet()
        val free = all.values.filter { it.id !in taken && matches(it, s) }.minByOrNull { it.at.distanceTo(s.at) }
        if (free != null) { bound[track] = free.id; refresh(free, s); return }
        // 1つの物に枠が2つ付いた。もう数えてあるので足さない
        if (all.values.any { it.id in taken && it.at.distanceTo(s.at) < reach(it, s) }) return
        // 奥行きの誤差で、同じ物が離れた所に見つかることがある。元の場所で見つからなくなっていれば、場所を移す
        val moved = all.values.filter { it !== left && it.id in missing && it.id !in taken }
            .map { it to offset(it.at, it.ray, it.far, it.width, it.height, s.at, s.ray, s.far, s.width, s.height) }.filter { it.second < 1f }.minByOrNull { it.second }?.first
        if (moved != null) {
            moved.at = s.at
            moved.times = min(moved.times, SAMPLES)
            missing = missing - moved.id
            bound[track] = moved.id
            refresh(moved, s)
            return
        }
        val spot = Spot(nextId++, s.at, s.width, s.height)
        spot.facing = level(s.ray)
        all[spot.id] = spot
        bound[track] = spot.id
        refresh(spot, s)
    }

    private fun refresh(spot: Spot, s: Sighting) {
        pending.remove(s.track)
        spot.times++
        spot.ray = s.ray; spot.far = s.far
        spot.absent = 0
        // 空間の補正に付いていけるように、新しい値にも重みを残す
        val w = 1f / minOf(spot.times, 20)
        spot.at = Vec3(mix(spot.at.x, s.at.x, w), mix(spot.at.y, s.at.y, w), mix(spot.at.z, s.at.z, w))
        spot.width = mix(spot.width, s.width, w)
        spot.height = mix(spot.height, s.height, w)
        if (s.look != null) spot.look = s.look
        if (spot.chosen) return
        if (s.name != null) spot.votes[s.name] = (spot.votes[s.name] ?: 0) + 1 else if (s.look != null) spot.blanks++ else return
        // たまたま一度似て見えただけの名前を残さない
        spot.name = spot.votes.maxByOrNull { it.value }?.takeIf { it.value > spot.blanks }?.key
    }

    /** 横は物の半分まで、奥行きは1つ分まで同じ物とみなす。奥行きの方が測る誤差が大きい */
    private fun matches(spot: Spot, s: Sighting, deep: Float = 0f): Boolean {
        val dx = spot.at.x - s.at.x; val dy = spot.at.y - s.at.y; val dz = spot.at.z - s.at.z
        val along = dx * s.ray.x + dy * s.ray.y + dz * s.ray.z
        val side = sqrt(max(0f, dx * dx + dy * dy + dz * dz - along * along))
        val r = reach(spot, s)
        return side < r && kotlin.math.abs(along) < max(2 * r, 0.08f) + deep
    }

    /** 形がほぼ同じで、物2つ分より近い */
    private fun shifted(spot: Spot, s: Sighting) = spot.width / s.width in 0.6f..1.6f && spot.height / s.height in 0.6f..1.6f &&
        spot.at.distanceTo(s.at) < (2 * max(spot.size, s.size)).coerceIn(0.08f, 0.4f)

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

    /** 大きな物の一部だけを囲んでいるらしい物が、続けて見つからなかった。別の物なら、また見つかる */
    fun absentPart(spot: Spot) {
        if (spot.decided) return
        if (++spot.absent > PART_GONE) all.remove(spot.id)
    }

    /**
     * 2つの測った位置が、同じ物の誤差に収まるか。1 未満なら収まり、0 に近いほど近い。
     * 奥行きの誤差は大きいので、それぞれの見た向きには多めに、横には少しだけずれを許す
     */
    private fun offset(p: Vec3, r: Vec3, f: Float, w: Float, h: Float, q: Vec3, t: Vec3, g: Float, w2: Float, h2: Float): Float {
        if (sqrt(w * h / (w2 * h2)) !in 0.5f..2f) return 9f
        val d = floatArrayOf(p.x - q.x, p.y - q.y, p.z - q.z); val u = floatArrayOf(r.x, r.y, r.z); val v = floatArrayOf(t.x, t.y, t.z)
        val deep = min(min(w, h), min(w2, h2)) / 2
        val a = DEEP * f + deep; val b = DEEP * g + deep
        var i = 0f; var j = 0f
        fun along(k: FloatArray, x: Float, o: FloatArray) = (0..2).sumOf { (k[it] * (d[it] - x * o[it])).toDouble() }.toFloat()
        repeat(8) { i = along(u, j, v).coerceIn(-a, a); j = along(v, i, u).coerceIn(-b, b) }
        val rest = sqrt((0..2).sumOf { val e = d[it] - i * u[it] - j * v[it]; (e * e).toDouble() }).toFloat()
        val side = (0.5f * max(sqrt(w * h), sqrt(w2 * h2))).coerceIn(SIDE, 0.3f)
        return rest / side * 0.8f + (if (a + b > 0) (kotlin.math.abs(i) + kotlin.math.abs(j)) / (a + b) else 0f) * 0.2f
    }

    /**
     * 認識が1回終わるたびに呼ぶ。[found] は今見つかった物、[inView] は今見た範囲にあるはずなのに見つからない物。
     * 近くの2つが、何度見ても片方しか見つからないなら、1つの物を場所を変えて2回数えたとみなす。離れているほど、多くの回数を求める。
     * 回り込んで見た物は正面から見た物とずれて見えるが、正面に戻ると片方だけが見つかるので、ここでまとまる。
     * 同時に見つかったことがある2つは、別の物なので、まとめにくくする
     */
    fun round(found: Set<Int>, inView: Set<Int>) {
        val here = all.values.filter { it.id in found || it.id in inView }
        for (a in here) for (b in here) {
            if (a === b || all[a.id] == null || all[b.id] == null || a.id !in found) continue
            if (b.id in found) { if (a.id < b.id) { a.together[b.id] = (a.together[b.id] ?: 0) + 1; b.together[a.id] = a.together[b.id]!! }; continue }
            val gap = offset(a.at, a.ray, a.far, a.width, a.height, b.at, b.ray, b.far, b.width, b.height)
            if (gap >= WIDE || a.decided && b.decided) continue
            val n = (b.alone[a.id] ?: 0) + if (gap < 1f) 2 else 1; b.alone[a.id] = n
            if (n < ALONE * (1 + 2 * (a.together[b.id] ?: 0))) continue
            if (b.decided || b.name != null && a.name == null) merge(b, a) else merge(a, b)
        }
    }

    /** [spot] は [by] の一部なので、数えるのをやめる。追っている枠も、[by] がある間は数えない */
    fun absorb(spot: Spot, by: Spot) {
        for ((track, id) in bound) if (id == spot.id) hushed[track] = by.id
        bound.values.removeAll { it == spot.id }
        all.remove(spot.id)
    }

    /** いくつかの物をまとめて囲んだだけの枠を、数えない */
    fun hush(track: Int) {
        val spot = spotOf(track)
        hushed[track] = 0
        bound.remove(track); pending.remove(track); last.remove(track)
        // 中の物が同じ場所に付いていれば、その大きさで測り直す
        if (spot != null) if (spot.id in bound.values) spot.times = 0 else all.remove(spot.id)
    }

    /** その枠を最後に測った値 */
    fun lastOf(track: Int): Sighting? = last[track]

    fun hushed(track: Int) = track in hushed

    /** 今、別々の枠で並んで見えている2つ */
    fun apart(a: Spot, b: Spot) { if (a !== b) { a.apart += b.id; b.apart += a.id } }

    /** 同じ物を2つに数えていたら、1つにまとめる */
    fun tidy() {
        // 人が決めた物、名前のある物、何度も見た物を残す
        val order = all.values.sortedWith(compareByDescending<Spot> { it.decided }.thenByDescending { it.name != null }.thenByDescending { it.times })
        val kept = ArrayList<Spot>()
        for (s in order) {
            val same = kept.firstOrNull { !(it.decided && s.decided) && same(it, s) }
            if (same == null) kept += s else merge(same, s)
        }
    }

    /**
     * 写した向きから見た四角が大きく重なり、奥行きもほぼ同じなら、同じ物。固い物が2つ、同じ所にあることはない。
     * 小さな物が大きな物の前に載っているだけなら、四角の大きさが違うのでまとめない
     */
    private fun same(a: Spot, b: Spot): Boolean {
        val dx = b.at.x - a.at.x; val dy = b.at.y - a.at.y; val dz = b.at.z - a.at.z
        val f = a.facing
        val side = kotlin.math.abs(-f.z * dx + f.x * dz); val along = kotlin.math.abs(f.x * dx + f.z * dz)
        // 違う側から写した物は、幅が同じ向きの長さではない
        if (f.x * b.facing.x + f.z * b.facing.z < 0.7f) return false
        fun shared(gap: Float, p: Float, q: Float) = min(min(p, q), (p + q) / 2 - gap)
        val w = shared(side, a.width, b.width); val h = shared(kotlin.math.abs(dy), a.height, b.height)
        if (w <= 0 || h <= 0) return false
        if (w * h / (a.width * a.height + b.width * b.height - w * h) < OVERLAP) return false
        // 奥行きは測る誤差が大きい。並んで見えたことが無ければ、少し離れていても同じ物とみなす
        val small = min(a.size, b.size)
        return along < if (b.id in a.apart) (0.6f * small).coerceIn(0.03f, 0.15f) else (1.2f * small).coerceIn(0.05f, 0.25f)
    }

    private fun merge(to: Spot, from: Spot) {
        for ((track, id) in bound.entries.map { it.key to it.value }) if (id == from.id) bound[track] = to.id
        all.remove(from.id)
        to.times += from.times
        to.absent = 0
        to.apart += from.apart
        for (s in all.values) if (from.id in s.apart) s.apart += to.id
        for ((name, n) in from.votes) to.votes[name] = (to.votes[name] ?: 0) + n
        to.blanks += from.blanks
        if (to.name == null && !to.decided) to.name = from.name
        if (to.guess == null) to.guess = from.guess
        if (to.read == null) to.read = from.read
        if (to.look == null) to.look = from.look
        val p = from.photo
        if (p != null && p.quality > (to.photo?.quality ?: 0f)) to.photo = p
    }

    fun clear() { missing = emptySet(); all.clear(); bound.clear(); hushed.clear(); last.clear(); pending.clear() }

    fun choose(spot: Spot, name: String) {
        // 推した名前を認めたら、同じ名前と推したほかの物にも付ける
        if (spot.name == null && spot.guess == name) for (s in all.values) if (s.name == null && s.guess == name) s.name = name
        spot.name = name; spot.chosen = true; spot.ignored = false
    }

    /** AI に聞く物。名前がまだで、写真があり、まだ聞いていない物 */
    fun toAsk() = all.values.filter { it.name == null && !it.ignored && !it.asked && it.photo != null }

    /** 新しく教わった後、まだ名前の無い物を見直す。もう写っていない物にも名前が付く */
    fun rematch(match: (FloatArray) -> String?) {
        for (s in all.values) { s.blanks = 0; if (s.name == null) s.name = s.look?.let(match)?.also { s.votes[it] = 1 } }
    }

    fun forget(name: String) {
        for (s in all.values) { s.votes.remove(name); if (s.guess == name) s.guess = null; if (s.name == name) { s.name = null; s.chosen = false } }
    }

    /** 品目ごとの個数。多い順 */
    fun totals(): List<Pair<String, Int>> = all.values.filter { !it.ignored }.mapNotNull { it.label }.groupingBy { it }.eachCount()
        .toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    val unknown get() = all.values.count { !it.ignored && it.label == null }

    private fun middle(v: List<Float>) = v.sorted()[v.size / 2]
    private fun mix(a: Float, b: Float, w: Float) = a * (1 - w) + b * w

    companion object {
        const val GUESSED = "？"
        /** 四角がこれだけ重なれば（重なり÷合わせた広さ）、同じ物とみなす */
        const val OVERLAP = 0.42f
        /** 場所を決めるまでに測る回数 */
        const val SAMPLES = 3
        /** 続けて何回見つからなければ消すか */
        const val GONE = 10
        const val PART_GONE = 3
        /** 片方しか見つからなかった証拠が、これだけ貯まればまとめる。誤差に収まる近さなら1回で 2、離れていれば 1 */
        const val ALONE = 6
        /** 誤差の何倍まで離れた物を、同じ物かと疑うか */
        const val WIDE = 2.2f
        /** 奥行きの誤差（カメラからの距離に対する割合）と、横のずれ（m）。模擬実験で決めた（docs/design.md） */
        const val DEEP = 0.1f
        const val SIDE = 0.09f
    }
}

/** 傾きを除いた水平の向き */
fun level(v: Vec3): Vec3 {
    val n = hypot(v.x, v.z)
    return if (n < 0.01f) Vec3(0f, 0f, -1f) else Vec3(v.x / n, 0f, v.z / n)
}
