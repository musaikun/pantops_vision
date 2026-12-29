package app.pantops.vision

import java.util.Arrays
import kotlin.math.floor
import kotlin.math.max

/** 風景の升の写し。[at] は真ん中の x, y, z の並び、[colors] は升ごとの色 */
class Scenery(val at: FloatArray, val colors: IntArray) {
    val size get() = colors.size

    companion object { val EMPTY = Scenery(FloatArray(0), IntArray(0)) }
}

/**
 * 周りの風景を、色の付いた 5cm の升で覚える。まだ映していない所は空いたまま残るので、見ていない所が分かる。
 * 何度か当たった所だけを出し、あとで光が素通りした所（通りすぎた人など）は消す
 */
class Scene {
    private class Block { var hits = 0; var through = 0; var r = 0f; var g = 0f; var b = 0f }

    private val blocks = HashMap<Long, Block>()
    private var turn = 0

    fun clear() = blocks.clear()

    /** [eye] から見て [p] に、色 [rgb] の表面があった */
    fun add(eye: Vec3, p: Vec3, rgb: Int) {
        // 素通りを確かめるのは重いので、ときどきだけ
        if (turn++ % 4 == 0) carve(eye, p)
        val k = key(p.x, p.y, p.z)
        val c = blocks[k] ?: if (blocks.size >= MAX) return else Block().also { blocks[k] = it }
        c.hits++
        // 明るさは映すたびに変わるので、新しい色にも重みを残す
        val w = max(1f / c.hits, 0.1f)
        c.r += ((rgb shr 16 and 255) - c.r) * w; c.g += ((rgb shr 8 and 255) - c.g) * w; c.b += ((rgb and 255) - c.b) * w
    }

    private fun carve(eye: Vec3, p: Vec3) {
        val far = eye.distanceTo(p)
        for (n in 1..((far - 0.25f) / CELL).toInt()) {
            val t = n * CELL / far
            blocks[key(eye.x + (p.x - eye.x) * t, eye.y + (p.y - eye.y) * t, eye.z + (p.z - eye.z) * t)]?.let { it.through++ }
        }
    }

    /** 形が決まった所か。風景として出すより、多く当たっていること */
    fun sure(x: Float, y: Float, z: Float) = blocks[key(x, y, z)].let { it != null && it.hits >= 2 * SURE && it.hits >= 2 * it.through }

    /** そこの平均の色（赤・緑・青） */
    fun colorAt(x: Float, y: Float, z: Float) = blocks[key(x, y, z)]?.let { floatArrayOf(it.r, it.g, it.b) }

    fun shown(): Scenery {
        val at = FloatArray(blocks.size * 3); val colors = IntArray(blocks.size)
        var n = 0
        for ((k, c) in blocks) if (c.hits >= SURE && c.hits >= 2 * c.through) {
            at[3 * n] = (part(k, 42) + 0.5f) * CELL; at[3 * n + 1] = (part(k, 21) + 0.5f) * CELL; at[3 * n + 2] = (part(k, 0) + 0.5f) * CELL
            // 緑に塗った品目が目立つように、風景は色を薄くする
            val gray = (c.r + c.g + c.b) / 3
            fun soft(v: Float) = (v + (gray - v) * 0.5f).toInt().coerceIn(0, 255)
            colors[n++] = 0xFF000000.toInt() or (soft(c.r) shl 16) or (soft(c.g) shl 8) or soft(c.b)
        }
        return Scenery(at.copyOf(3 * n), colors.copyOf(n))
    }

    private fun key(x: Float, y: Float, z: Float) = (whole(x) shl 42) or (whole(y) shl 21) or whole(z)
    private fun whole(v: Float) = (floor(v / CELL).toLong() + HALF) and MASK
    private fun part(k: Long, shift: Int) = ((k shr shift and MASK) - HALF).toInt()

    companion object {
        const val CELL = 0.05f
        const val SURE = 3
        /** 約100平方mの表面まで */
        const val MAX = 40_000
        private const val HALF = 1L shl 20
        private const val MASK = (1L shl 21) - 1
    }
}

/** 風景を小さな絵にする。升の数が多いので、1つずつ画面に描かず、ここで手前の色を決める */
class ScenePainter {
    private var depths = FloatArray(0)
    private val out = FloatArray(3)

    /** [pixels] は [w]×[h]。[scale] は模型の画面の ±1 にあたる画素の数。[phone] より見る人の側にある物は、中が見えるように間引く。[sight] で見ている所には色を付ける */
    fun paint(s: Scenery, view: Orbit, phone: Vec3, w: Int, h: Int, scale: Float, pixels: IntArray, sight: Sight? = null) {
        if (depths.size != w * h) depths = FloatArray(w * h)
        Arrays.fill(depths, Float.MAX_VALUE)
        Arrays.fill(pixels, 0)
        val near = level(Vec3(view.eye.x - phone.x, 0f, view.eye.z - phone.z))
        for (i in 0 until s.size) {
            val x = s.at[3 * i]; val y = s.at[3 * i + 1]; val z = s.at[3 * i + 2]
            if (!view.place(x, y, z, out)) continue
            val depth = out[2]
            // 向きにかかわらず隙間が出ないように、升より少し大きく描く
            val half = Scene.CELL * 0.75f / depth * Orbit.FOCUS * scale
            val cx = w / 2f + out[0] * scale; val cy = h / 2f + out[1] * scale
            val left = max(0, floor(cx - half).toInt()); val right = minOf(w - 1, (cx + half).toInt())
            val top = max(0, floor(cy - half).toInt()); val bottom = minOf(h - 1, (cy + half).toInt())
            val sparse = (x - phone.x) * near.x + (z - phone.z) * near.z > 0.3f
            val color = if (sight?.sees(x, y, z) == true) Sight.lit(s.colors[i]) else s.colors[i]
            for (v in top..bottom) for (u in left..right) {
                if (sparse && (u % 2 != 0 || v % 2 != 0)) continue
                val o = v * w + u
                if (depth < depths[o]) { depths[o] = depth; pixels[o] = color }
            }
        }
    }
}

/** 映像の1画素（明るさ [l]、色 [u] [v]。どれも 0〜255）を RGB にする */
fun rgbOf(l: Int, u: Int, v: Int): Int {
    val cu = u - 128; val cv = v - 128
    val r = (l + (91881 * cv shr 16)).coerceIn(0, 255)
    val g = (l - (22554 * cu + 46802 * cv shr 16)).coerceIn(0, 255)
    val b = (l + (116130 * cu shr 16)).coerceIn(0, 255)
    return (r shl 16) or (g shl 8) or b
}
