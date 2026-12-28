package app.pantops.vision

import android.media.Image
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** カメラの映像の写し。大きいので、使い終わった入れ物を回す。別のスレッドへ渡すときは [Shot.keep] し、終わったら [Shot.done] */
class Shots {
    private val free = ConcurrentLinkedQueue<Shot>()

    inner class Shot {
        private var y = ByteArray(0)
        private var u = ByteArray(0)
        private var v = ByteArray(0)
        private val users = AtomicInteger()
        lateinit var yuv: Yuv
            private set
        /** 画面の左上・右上・左下が、映像のどこに当たるか */
        val corners = FloatArray(6)

        internal fun fill(image: Image) {
            val (py, pu, pv) = image.planes
            fun copy(p: Image.Plane, old: ByteArray): ByteArray {
                val n = p.buffer.remaining()
                return (if (old.size == n) old else ByteArray(n)).also { p.buffer.get(it) }
            }
            y = copy(py, y); u = copy(pu, u); v = copy(pv, v)
            yuv = Yuv(image.width, image.height, y, u, v, py.rowStride, pu.rowStride, pu.pixelStride)
            users.set(1)
        }

        fun keep(): Shot { users.incrementAndGet(); return this }
        fun done() { if (users.decrementAndGet() == 0) free.add(this) }
    }

    fun take(image: Image): Shot = (free.poll() ?: Shot()).also { it.fill(image) }
}
