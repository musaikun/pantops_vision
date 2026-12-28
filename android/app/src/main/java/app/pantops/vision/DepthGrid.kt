package app.pantops.vision

import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame as ArFrame
import java.nio.ByteOrder

/** 1コマの深度の写し。画面の中の枠から、物までの奥行きを引く */
class DepthGrid private constructor(private val w: Int, private val h: Int, private val mm: ShortArray, private val m: FloatArray) : (Box) -> Float? {
    override fun invoke(b: Box): Float? {
        val seen = ArrayList<Int>(SIDE * SIDE)
        for (i in 0 until SIDE * SIDE) {
            // ふちは後ろの壁を拾うので、真ん中だけを見る
            val x = b.left + (b.right - b.left) * (0.3f + 0.4f * (i % SIDE) / (SIDE - 1)); val y = b.top + (b.bottom - b.top) * (0.3f + 0.4f * (i / SIDE) / (SIDE - 1))
            val u = ((m[0] + (m[2] - m[0]) * x + (m[4] - m[0]) * y) * w).toInt(); val v = ((m[1] + (m[3] - m[1]) * x + (m[5] - m[1]) * y) * h).toInt()
            if (u in 0 until w && v in 0 until h) (mm[v * w + u].toInt() and 0xffff).let { if (it > 0) seen += it }
        }
        if (seen.size < SIDE) return null
        seen.sort()
        return (seen[seen.size / 2] / 1000f).takeIf { it in 0.1f..8f }
    }

    companion object {
        private const val SIDE = 5

        /** GL のスレッドで呼ぶ。深度がまだ無ければ null */
        fun of(frame: ArFrame): DepthGrid? = ifReady { frame.acquireDepthImage16Bits() }?.use { d ->
            val plane = d.planes[0]; val from = plane.buffer.order(ByteOrder.nativeOrder()); val w = d.width; val h = d.height
            val m = FloatArray(6)
            frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f), Coordinates2d.TEXTURE_NORMALIZED, m)
            DepthGrid(w, h, ShortArray(w * h) { from.getShort(it / w * plane.rowStride + it % w * plane.pixelStride) }, m)
        }
    }
}
