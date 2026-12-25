package app.pantops.vision

import kotlin.math.abs

/** 画面に見えている範囲の映像。画素は RGBA */
class Frame(val px: ByteArray, val rowStride: Int, val x0: Int, val y0: Int, val width: Int, val height: Int) {
    fun copyInto(buffer: ByteArray) = Frame(px.copyInto(buffer), rowStride, x0, y0, width, height)

    /** 枠の中だけ。枠が小さすぎるときも1画素は残す */
    fun part(box: Box): Frame {
        val l = (box.left * width).toInt().coerceIn(0, width - 1)
        val t = (box.top * height).toInt().coerceIn(0, height - 1)
        val r = (box.right * width).toInt().coerceIn(l + 1, width)
        val b = (box.bottom * height).toInt().coerceIn(t + 1, height)
        return Frame(px, rowStride, x0 + l, y0 + t, r - l, b - t)
    }
}

/** 動きを見るための、小さくした白黒の映像 */
class Gray(val width: Int, val height: Int, val v: IntArray) {
    companion object {
        const val WIDTH = 144

        fun of(f: Frame): Gray {
            val w = WIDTH
            val h = (WIDTH * f.height / f.width).coerceIn(48, 400)
            val out = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var sum = 0
                for (k in 0..3) {   // 1点を4か所の緑の平均で表す
                    val sx = f.x0 + (4 * x + 1 + 2 * (k and 1)) * f.width / (4 * w)
                    val sy = f.y0 + (4 * y + 1 + (k and 2)) * f.height / (4 * h)
                    sum += f.px[sy * f.rowStride + sx * 4 + 1].toInt() and 255
                }
                out[y * w + x] = sum / 4
            }
            return Gray(w, h, out)
        }
    }
}

/** 直前のコマからの動き。値は画面に対する割合 */
class Flow(private val x: FloatArray, private val y: FloatArray, private val dx: FloatArray, private val dy: FloatArray) : Motion {
    private val all = x.indices.toList()

    /** 枠の中の動きに合わせてずらす。手がかりが足りなければ画面全体の動きを使う */
    override fun move(b: Box): Box {
        val inside = all.filter { x[it] in b.left..b.right && y[it] in b.top..b.bottom }
        val use = if (inside.size >= 3) inside else all
        if (use.isEmpty()) return b
        val mx = median(use, dx); val my = median(use, dy)
        return Box(b.left + mx, b.top + my, b.right + mx, b.bottom + my)
    }

    private fun median(idx: List<Int>, v: FloatArray) = idx.map { v[it] }.sorted()[idx.size / 2]

    companion object {
        private const val STEP = 12
        private const val PATCH = 4
        private const val REACH = 8
        private const val TEXTURE = 24

        fun between(a: Gray, b: Gray): Flow {
            if (a.width != b.width || a.height != b.height) return Flow(FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0))
            val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
            val dxs = ArrayList<Float>(); val dys = ArrayList<Float>()
            val edge = PATCH + REACH
            val cost = Array(2 * REACH + 1) { IntArray(2 * REACH + 1) }
            for (cy in edge until a.height - edge step STEP) for (cx in edge until a.width - edge step STEP) {
                if (!textured(a, cx, cy)) continue   // 無地の所は動きが分からない
                var best = Int.MAX_VALUE; var bx = 0; var by = 0
                for (oy in -REACH..REACH) for (ox in -REACH..REACH) {
                    val c = diff(a, b, cx, cy, ox, oy)
                    cost[oy + REACH][ox + REACH] = c
                    if (c < best || (c == best && abs(ox) + abs(oy) < abs(bx) + abs(by))) { best = c; bx = ox; by = oy }
                }
                if (abs(bx) == REACH || abs(by) == REACH) continue   // 探す範囲の外へ動いた
                if (best > (2 * PATCH + 1) * (2 * PATCH + 1) * 20) continue   // 似た所が無い（隠れた・ぶれた）
                val row = cost[by + REACH]
                xs += (cx + 0.5f) / a.width; ys += (cy + 0.5f) / a.height
                dxs += (bx + between(row[bx + REACH - 1], best, row[bx + REACH + 1])) / a.width
                dys += (by + between(cost[by + REACH - 1][bx + REACH], best, cost[by + REACH + 1][bx + REACH])) / a.height
            }
            return Flow(xs.toFloatArray(), ys.toFloatArray(), dxs.toFloatArray(), dys.toFloatArray())
        }

        /** 1画素より細かい位置 */
        private fun between(l: Int, m: Int, r: Int): Float {
            val d = l - 2 * m + r
            return if (d <= 0) 0f else ((l - r) / (2f * d)).coerceIn(-0.5f, 0.5f)
        }

        private fun textured(g: Gray, cx: Int, cy: Int): Boolean {
            var lo = 255; var hi = 0
            for (y in cy - PATCH..cy + PATCH) for (x in cx - PATCH..cx + PATCH) {
                val v = g.v[y * g.width + x]
                if (v < lo) lo = v
                if (v > hi) hi = v
            }
            return hi - lo >= TEXTURE
        }

        private fun diff(a: Gray, b: Gray, cx: Int, cy: Int, ox: Int, oy: Int): Int {
            var s = 0
            for (y in -PATCH..PATCH) {
                val p = (cy + y) * a.width + cx; val q = (cy + y + oy) * b.width + cx + ox
                for (x in -PATCH..PATCH) s += abs(a.v[p + x] - b.v[q + x])
            }
            return s
        }
    }
}
