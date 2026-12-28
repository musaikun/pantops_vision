package app.pantops.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/** カメラの生の映像（明るさと色が別々）。ARCore はこの形で、横向きのまま渡してくる */
class Yuv(
    val width: Int, val height: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray,
    val yStride: Int, val uvStride: Int, val uvStep: Int,
)

/**
 * 画面に見えている範囲だけを、画面の向きの RGBA にする。
 * 短い辺が [maxShort] を超えるときは縮める。[corners] は画面の左上・右上・左下が、元の映像のどこに当たるか（画素。x, y の順）
 */
fun upright(img: Yuv, corners: FloatArray, buffer: ByteArray, maxShort: Int = MAX_SIDE): Frame {
    val ax = corners[2] - corners[0]; val ay = corners[3] - corners[1]
    val bx = corners[4] - corners[0]; val by = corners[5] - corners[1]
    val fullW = hypot(ax, ay); val fullH = hypot(bx, by)
    val shrink = min(1f, maxShort / min(fullW, fullH).coerceAtLeast(1f))
    val w = (fullW * shrink).toInt().coerceIn(1, MAX_SIDE); val h = (fullH * shrink).toInt().coerceIn(1, MAX_SIDE)
    val need = w * h * 4
    val out = if (buffer.size == need) buffer else ByteArray(need)
    val one = 65536f
    val colX = (ax / w * one).toInt(); val colY = (ay / w * one).toInt()
    for (row in 0 until h) {
        val t = (row + 0.5f) / h
        var sx = ((corners[0] + bx * t) * one).toInt() + colX / 2
        var sy = ((corners[1] + by * t) * one).toInt() + colY / 2
        var o = row * w * 4
        for (col in 0 until w) {
            val x = clamp(sx shr 16, img.width - 1); val y = clamp(sy shr 16, img.height - 1)
            val l = img.y[y * img.yStride + x].toInt() and 255
            val c = (y shr 1) * img.uvStride + (x shr 1) * img.uvStep
            val u = (img.u[c].toInt() and 255) - 128; val v = (img.v[c].toInt() and 255) - 128
            out[o] = clamp(l + (91881 * v shr 16), 255).toByte()
            out[o + 1] = clamp(l - (22554 * u + 46802 * v shr 16), 255).toByte()
            out[o + 2] = clamp(l + (116130 * u shr 16), 255).toByte()
            out[o + 3] = -1
            o += 4; sx += colX; sy += colY
        }
    }
    return Frame(out, w * 4, 0, 0, w, h)
}

/** 画面の中の枠が、元の映像のどこに当たるか。まわりも [room] の割合だけ入れる */
fun cornersOf(box: Box, screen: FloatArray, room: Float = MARGIN): FloatArray {
    val (l, t, r, b) = widened(box, room)
    fun at(x: Float, y: Float, k: Int) = screen[k] + (screen[2 + k] - screen[k]) * x + (screen[4 + k] - screen[k]) * y
    return floatArrayOf(at(l, t, 0), at(l, t, 1), at(r, t, 0), at(r, t, 1), at(l, b, 0), at(l, b, 1))
}

/** 枠より少し広い範囲 */
fun widened(b: Box, room: Float = MARGIN): Box {
    val mx = (b.right - b.left) * room; val my = (b.bottom - b.top) * room
    return Box((b.left - mx).coerceAtLeast(0f), (b.top - my).coerceAtLeast(0f), (b.right + mx).coerceAtMost(1f), (b.bottom + my).coerceAtMost(1f))
}

/** [cornersOf] で切り抜いた写真の中で、元の枠がどこにあるか */
fun boxInside(box: Box, room: Float = MARGIN): Box {
    val w = widened(box, room); val sx = w.right - w.left; val sy = w.bottom - w.top
    return Box((box.left - w.left) / sx, (box.top - w.top) / sy, (box.right - w.left) / sx, (box.bottom - w.top) / sy)
}

/** 写真としての良さ。大きく、くっきり写っているほど大きい */
fun quality(f: Frame): Float {
    val step = (min(f.width, f.height) / 64).coerceAtLeast(1)
    var sum = 0L; var n = 0
    fun g(x: Int, y: Int) = f.px[(f.y0 + y) * f.rowStride + (f.x0 + x) * 4 + 1].toInt() and 255
    for (y in 0 until f.height - 1 step step) for (x in 0 until f.width - 1 step step) {
        val c = g(x, y)
        sum += abs(g(x + 1, y) - c) + abs(g(x, y + 1) - c); n++
    }
    return if (n == 0) 0f else sum.toFloat() / n * sqrt(f.width.toFloat() * f.height)
}

private const val MARGIN = 0.06f
private const val MAX_SIDE = 2000
private fun clamp(v: Int, hi: Int) = if (v < 0) 0 else min(v, hi)
