package app.pantops.vision

import kotlin.math.hypot
import kotlin.math.min

/** カメラの生の映像（明るさと色が別々）。ARCore はこの形で、横向きのまま渡してくる */
class Yuv(
    val width: Int, val height: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray,
    val yStride: Int, val uvStride: Int, val uvStep: Int,
)

/**
 * 画面に見えている範囲だけを、画面の向きの RGBA にする。
 * [corners] は画面の左上・右上・左下が、元の映像のどこに当たるか（画素。x, y の順）
 */
fun upright(img: Yuv, corners: FloatArray, buffer: ByteArray): Frame {
    val ax = corners[2] - corners[0]; val ay = corners[3] - corners[1]
    val bx = corners[4] - corners[0]; val by = corners[5] - corners[1]
    val w = hypot(ax, ay).toInt().coerceIn(1, MAX_SIDE); val h = hypot(bx, by).toInt().coerceIn(1, MAX_SIDE)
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

private const val MAX_SIDE = 2000
private fun clamp(v: Int, hi: Int) = if (v < 0) 0 else min(v, hi)
