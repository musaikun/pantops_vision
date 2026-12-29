package app.pantops.vision

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 風景を実写で見せるための1枚。写真と、その時に測った深度の格子を組にして覚える。
 * [at] は格子の点の x, y, z（測れなかった点は NaN）、[uv] は写真の中の位置、[pixels] は RGB565 の写真、[blur] は写した時のカメラの回る速さ（度/秒）
 */
class Page(
    val eye: Vec3, val forward: Vec3, val blur: Float, val columns: Int, val rows: Int, val at: FloatArray, val uv: FloatArray,
    val pixels: ShortArray, val width: Int, val height: Int,
)

/** 1枚の写真のうち、見せる所。[corners] は三角の頂点の番号、[solid] は頂点ごとの濃さ（0〜1）、[gain] は明るさをそろえる倍率 */
class Patch(val page: Page, val corners: ShortArray, val solid: FloatArray, val gain: FloatArray)

/**
 * 形の決まった所を、実写で再現する。写真を深度の形に貼るだけなので、写していない所や測れていない所は作らない。
 * 同じ所を何枚も重ねるとずれて見えるので、場所ごとに、一番近くで正面から写した1枚だけを使う
 */
class Album {
    @Volatile var pages = emptyList<Page>()
        private set

    /** 実写で見せている所。0.2m の升ごと */
    @Volatile private var covered = emptySet<Long>()

    fun clear() { pages = emptyList(); covered = emptySet() }

    /** そこにある物が、実写で見えているか。物の真ん中は、見えている面より少し奥にある */
    fun covers(at: Vec3, facing: Vec3) = covered.let { c -> c.isNotEmpty() && (0..2).any { val k = it * 0.05f; key(at.x - facing.x * k, at.y, at.z - facing.z * k) in c } }

    /** ここから写しておきたいか。まだ写していない場所と向きか、前よりずっとぶれていないとき */
    fun wants(eye: Vec3, forward: Vec3, blur: Float): Boolean {
        if (blur > SHAKY) return false
        val near = pages.filter { near(it, eye, forward) }
        return near.isEmpty() || near.all { it.blur > 2 * blur + 2 }
    }

    private fun near(p: Page, eye: Vec3, f: Vec3) = p.eye.distanceTo(eye) < APART && p.forward.x * f.x + p.forward.y * f.y + p.forward.z * f.z > TURNED

    fun add(page: Page) {
        val rest = pages.filter { !near(it, page.eye, page.forward) }
        // いっぱいなら、ほかの写真に一番近い1枚を外す
        val out = if (rest.size < MAX) null else rest.minBy { p -> rest.minOf { if (it === p) 9f else it.eye.distanceTo(p.eye) + 1 - (it.forward.x * p.forward.x + it.forward.y * p.forward.y + it.forward.z * p.forward.z) } }
        pages = rest.filter { it !== out } + page
    }

    /** 見せる所を選ぶ。[scene] で形が決まった所だけ */
    fun shown(scene: Scene): List<Patch> {
        val all = pages
        val best = HashMap<Long, Int>(); val scores = HashMap<Long, Float>()
        val keys = all.map { LongArray(it.columns * it.rows) }
        val sums = HashMap<Long, Float>()
        for ((n, p) in all.withIndex()) {
            sums.clear()
            for (i in keys[n].indices) {
                val x = p.at[3 * i]; val y = p.at[3 * i + 1]; val z = p.at[3 * i + 2]
                if (x.isNaN() || !scene.sure(x, y, z)) { keys[n][i] = NONE; continue }
                val k = key(x, y, z)
                keys[n][i] = k
                // 斜めから見た所は、点がまばらになる。近くて正面なほど、同じ広さに多くの点が入る
                sums[k] = (sums[k] ?: 0f) + 1
            }
            for ((k, s) in sums) if (s > (scores[k] ?: 0f) * KEEP) { scores[k] = s; best[k] = n }
        }
        covered = best.keys
        return all.mapIndexedNotNull { n, p ->
            val own = BooleanArray(keys[n].size) { keys[n][it] != NONE && best[keys[n][it]] == n }
            val c = ShortArray(own.size * 6); var m = 0
            for (r in 0 until p.rows - 1) for (q in 0 until p.columns - 1) {
                val a = r * p.columns + q; val b = a + 1; val d = a + p.columns; val e = d + 1
                if (joined(p, a, d, b) && (own[a] || own[d] || own[b])) { c[m++] = a.toShort(); c[m++] = d.toShort(); c[m++] = b.toShort() }
                if (joined(p, b, d, e) && (own[b] || own[d] || own[e])) { c[m++] = b.toShort(); c[m++] = d.toShort(); c[m++] = e.toShort() }
            }
            if (m == 0) null else Patch(p, c.copyOf(m), FloatArray(own.size) { if (keys[n][it] == NONE) 0f else 1f }, gain(p, own, scene))
        }
    }

    /** 3点が、ひと続きの面か。物のふちと、その後ろの壁はつながない */
    private fun joined(p: Page, a: Int, b: Int, c: Int): Boolean {
        val x = far(p, a); val y = far(p, b); val z = far(p, c)
        if (x.isNaN() || y.isNaN() || z.isNaN()) return false
        return maxOf(x, y, z) - minOf(x, y, z) < 0.03f + 0.03f * x
    }

    private fun far(p: Page, i: Int): Float {
        val x = p.at[3 * i] - p.eye.x; val y = p.at[3 * i + 1] - p.eye.y; val z = p.at[3 * i + 2] - p.eye.z
        return sqrt(x * x + y * y + z * z)
    }

    /** 写真ごとに明るさが違うと、継ぎ目が目立つ。風景として覚えた平均の色に合わせる */
    private fun gain(p: Page, own: BooleanArray, scene: Scene): FloatArray {
        val mine = FloatArray(3); val all = FloatArray(3)
        for (i in own.indices) if (own[i]) {
            val c = scene.colorAt(p.at[3 * i], p.at[3 * i + 1], p.at[3 * i + 2]) ?: continue
            val x = (p.uv[2 * i] * p.width).toInt().coerceIn(0, p.width - 1); val y = (p.uv[2 * i + 1] * p.height).toInt().coerceIn(0, p.height - 1)
            val v = p.pixels[y * p.width + x].toInt()
            mine[0] += (v shr 11 and 31) * 8f; mine[1] += (v shr 5 and 63) * 4f; mine[2] += (v and 31) * 8f
            for (k in 0..2) all[k] += c[k]
        }
        return FloatArray(3) { (all[it] / max(1f, mine[it])).coerceIn(0.7f, 1.4f) }
    }

    private fun key(x: Float, y: Float, z: Float) = (whole(x) shl 42) or (whole(y) shl 21) or whole(z)
    private fun whole(v: Float) = (floor(v / SPOT).toLong() + (1L shl 20)) and ((1L shl 21) - 1)

    companion object {
        /** 覚える枚数。1枚で約 1MB */
        const val MAX = 36
        /** これより速く回している間は、ぶれるので写さない（度/秒） */
        const val SHAKY = 25f
        const val APART = 0.35f
        /** 25度より向きが違えば、別の眺め */
        const val TURNED = 0.906f
        /** どの写真を使うかを決める升（m） */
        const val SPOT = 0.2f
        /** 前の写真より、これだけ良ければ替える */
        const val KEEP = 1.3f
        const val NONE = -1L
    }
}
