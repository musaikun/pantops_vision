package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class FlowTest {
    /** 模様のある 432x960 の映像を (sx, sy) 画素ずらしたもの。右半分だけ別に動かせる */
    private fun frame(sx: Int, sy: Int, rightSx: Int = sx): Gray {
        val w = 432; val h = 960
        val px = ByteArray(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            val u = x - if (x >= w / 2) rightSx else sx; val v = y - sy
            val c = 128 + 60 * sin(u * 0.071 + v * 0.013) + 60 * sin(v * 0.057 - u * 0.029)
            px[(y * w + x) * 4 + 1] = c.toInt().coerceIn(0, 255).toByte()
        }
        return Gray.of(Frame(px, w * 4, 0, 0, w, h))
    }

    @Test fun カメラが動いた分だけ枠も動く() {
        val b = Flow.between(frame(0, 0), frame(10, -14)).move(Box(0.3f, 0.3f, 0.6f, 0.6f))
        assertEquals(0.3f + 10 / 432f, b.left, 0.004f)
        assertEquals(0.3f - 14 / 960f, b.top, 0.004f)
    }

    @Test fun 物だけが動いたらその枠だけ動く() {
        val f = Flow.between(frame(0, 0), frame(0, 0, 12))
        assertEquals(0.1f, f.move(Box(0.1f, 0.3f, 0.4f, 0.6f)).left, 0.004f)
        assertEquals(0.6f + 12 / 432f, f.move(Box(0.6f, 0.3f, 0.9f, 0.6f)).left, 0.004f)
    }

    @Test fun 無地なら動かさない() {
        val g = Gray(144, 320, IntArray(144 * 320) { 90 })
        val b = Box(0.3f, 0.3f, 0.6f, 0.6f)
        assertEquals(b, Flow.between(g, g).move(b))
    }

    @Test fun 毎コマ計算できる速さ() {
        val a = frame(0, 0); val b = frame(5, 5)
        repeat(20) { Flow.between(a, b) }
        val t = System.nanoTime()
        repeat(20) { Flow.between(a, b) }
        val ms = (System.nanoTime() - t) / 20e6
        println("動きの計算 ${ms}ミリ秒")
        assertTrue("$ms", ms < 100)
    }
}
