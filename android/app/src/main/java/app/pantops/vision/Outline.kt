package app.pantops.vision

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 物らしさの値（0 より上が物。[side]×[side] を左上から）を、ふちをたどった1本の線にする。
 * 一番大きなかたまりだけを使い、穴は無視する。[w]×[h] は、値のうち写真が入っている範囲。
 * 返すのは x, y の並びで、写真に対する割合。物が無ければ null
 */
fun outlineOf(v: FloatArray, side: Int, w: Float, h: Float): FloatArray? {
    val cols = minOf(side, kotlin.math.ceil(w).toInt()); val rows = minOf(side, kotlin.math.ceil(h).toInt())
    // かたまりに分ける
    val part = IntArray(side * side)
    var best = 0; var most = 0; var count = 0
    val stack = IntArray(side * side)
    for (s in 0 until rows * side) {
        if (s % side >= cols || v[s] <= 0 || part[s] != 0) continue
        count++
        var n = 0; var top = 0
        stack[top++] = s; part[s] = count
        while (top > 0) {
            val i = stack[--top]; n++
            val x = i % side; val y = i / side
            for (d in 0..3) {
                val a = x + DX[d]; val b = y + DY[d]; val j = b * side + a
                if (a in 0 until cols && b in 0 until rows && v[j] > 0 && part[j] == 0) { part[j] = count; stack[top++] = j }
            }
        }
        if (n > most) { most = n; best = count }
    }
    if (most < 30) return null
    fun inside(x: Int, y: Int) = x in 0 until cols && y in 0 until rows && part[y * side + x] == best
    // 一番上の点から右回りに、外との境目を1つずつたどる。d は外の向き
    val first = part.indices.first { part[it] == best }
    var x = first % side; var y = first / side; var d = 0
    val points = ArrayList<FloatArray>()
    do {
        val a = v[y * side + x]
        val ox = x + DX[d]; val oy = y + DY[d]
        val b = if (ox in 0 until cols && oy in 0 until rows) v[oy * side + ox] else -a
        // 値が 0 になる所まで寄せて、升目のがたつきを消す
        val t = if (b < 0) (a / (a - b)).coerceIn(0.05f, 0.95f) else 0.5f
        points += floatArrayOf((x + 0.5f + DX[d] * t) / w, (y + 0.5f + DY[d] * t) / h)
        val r = (d + 1) % 4
        if (!inside(x + DX[r], y + DY[r])) d = r
        else {
            x += DX[r]; y += DY[r]
            if (inside(x + DX[d], y + DY[d])) { x += DX[d]; y += DY[d]; d = (d + 3) % 4 }
        }
    } while ((x != first % side || y != first / side || d != 0) && points.size < 4 * side * side)
    val even = points.indices.map { i -> val p = points[(i + points.size - 1) % points.size]; val q = points[i]; val n = points[(i + 1) % points.size]
        floatArrayOf((p[0] + 2 * q[0] + n[0]) / 4, (p[1] + 2 * q[1] + n[1]) / 4) }
    val half = even.indices.maxBy { hypot(even[it][0] - even[0][0], even[it][1] - even[0][1]) }
    val kept = thin(even.subList(0, half + 1)).dropLast(1) + thin(even.subList(half, even.size) + listOf(even[0])).dropLast(1)
    return FloatArray(kept.size * 2) { kept[it / 2][it % 2] }
}

/** まっすぐな所の点を間引く */
private fun thin(p: List<FloatArray>): List<FloatArray> {
    if (p.size < 3) return p
    val a = p.first(); val b = p.last(); val n = hypot(b[0] - a[0], b[1] - a[1]).coerceAtLeast(1e-6f)
    val far = (1 until p.size - 1).maxBy { abs((b[0] - a[0]) * (p[it][1] - a[1]) - (b[1] - a[1]) * (p[it][0] - a[0])) }
    val gap = abs((b[0] - a[0]) * (p[far][1] - a[1]) - (b[1] - a[1]) * (p[far][0] - a[0])) / n
    return if (gap < 0.004f) listOf(a, b) else thin(p.subList(0, far + 1)).dropLast(1) + thin(p.subList(far, p.size))
}

/** 線のがたつき。ぴんと張った外周と比べた長さで、でこぼこが無ければ 1。[w]×[h] は、割合を長さに戻す大きさ */
fun raggedness(line: FloatArray, w: Float, h: Float): Float {
    val p = List(line.size / 2) { floatArrayOf(line[2 * it] * w, line[2 * it + 1] * h) }
    fun around(q: List<FloatArray>) = q.indices.sumOf { i -> val n = q[(i + 1) % q.size]; hypot(n[0] - q[i][0], n[1] - q[i][1]).toDouble() }.toFloat()
    fun side(q: List<FloatArray>): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (c in q) {
            while (out.size > 1) {
                val a = out[out.size - 2]; val b = out.last()
                if ((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]) > 0) break
                out.removeAt(out.size - 1)
            }
            out += c
        }
        return out.dropLast(1)
    }
    val order = p.sortedWith(compareBy({ it[0] }, { it[1] }))
    val tight = around(side(order) + side(order.reversed()))
    return if (tight > 0) around(p) / tight else 1f
}

/** 囲んだ広さ。枠いっぱいで 1 */
fun areaOf(line: FloatArray): Float {
    var s = 0f
    for (i in line.indices step 2) { val j = (i + 2) % line.size; s += line[i] * line[j + 1] - line[i + 1] * line[j] }
    return abs(s / 2)
}

/** 写真のうち、物の枠と、そのまわりを少しだけ */
fun around(full: Bitmap, box: Box): Bitmap {
    val b = widened(box)
    val x = (b.left * full.width).toInt(); val y = (b.top * full.height).toInt()
    return Bitmap.createBitmap(full, x, y, max(1, min(full.width - x, ((b.right - b.left) * full.width).toInt())), max(1, min(full.height - y, ((b.bottom - b.top) * full.height).toInt())))
}

/** 写真の中の枠を、輪郭で切り抜く。[line] は枠に対する割合 */
fun cutOut(full: Bitmap, b: Box, line: FloatArray, longest: Float): Bitmap {
    val w = (b.right - b.left) * full.width; val h = (b.bottom - b.top) * full.height
    val k = min(1f, longest / max(w, h))
    val out = createBitmap(max(1, (w * k).toInt()), max(1, (h * k).toInt()))
    val path = Path()
    for (i in line.indices step 2) { val x = line[i] * out.width; val y = line[i + 1] * out.height; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
    path.close()
    val shader = BitmapShader(full, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    shader.setLocalMatrix(Matrix().apply { setTranslate(-b.left * full.width, -b.top * full.height); postScale(k, k) })
    Canvas(out).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader })
    return out
}

private val DX = intArrayOf(0, 1, 0, -1)
private val DY = intArrayOf(-1, 0, 1, 0)
