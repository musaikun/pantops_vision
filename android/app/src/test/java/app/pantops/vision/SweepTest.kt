package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepTest {
    private val top = Box(0f, 0f, 1f, Sweep.PART)
    private fun at(l: Float, t: Float, r: Float, b: Float, score: Float = 0.8f) = Detection("瓶", score, Box(l, t, r, b))

    @Test fun 全体と半分を順に見て_長い方を分ける() {
        val s = Sweep()
        val tall = List(4) { s.next(720, 1500) }
        assertEquals(Sweep.FULL, tall[0]); assertEquals(top, tall[1]); assertEquals(1f, tall[2].bottom, 1e-6f); assertEquals(Sweep.FULL, tall[3])
        assertEquals(1f, Sweep().run { next(1500, 720); next(1500, 720) }.bottom, 0f)
    }

    @Test fun 切れ目で切れた物は捨て_画面の端の物は残す() {
        val found = Sweep.toScreen(listOf(at(0.2f, 0.5f, 0.3f, 1f), at(0.4f, 0f, 0.5f, 0.5f)), top)
        assertEquals(1, found.size)
        assertEquals(0.5f * Sweep.PART, found[0].box.bottom, 1e-6f)
    }

    @Test fun 拡大した時だけ見つかる物は_全体で見えなくても消えない() {
        val t = Tracker()
        t.update(listOf(at(0.1f, 0.1f, 0.15f, 0.2f)), 0, top)
        for (i in 1..5) assertEquals(1, t.update(emptyList(), i * 400L, Sweep.FULL).size)
        t.update(emptyList(), 2400, top)
        assertTrue(t.update(emptyList(), 2800, top).isEmpty())
    }

    @Test fun 範囲の外にある物は_見失ったことにしない() {
        val t = Tracker()
        t.update(listOf(at(0.1f, 0.8f, 0.2f, 0.95f)), 0, Box(0f, 1 - Sweep.PART, 1f, 1f))
        for (i in 1..5) assertEquals(1, t.update(emptyList(), i * 400L, top).size)
    }

    @Test fun 拡大して見えた物の一部を_もう1つと数えない() {
        val t = Tracker()
        val id = t.update(listOf(at(0.1f, 0.1f, 0.4f, 0.5f)), 0).single().id
        assertEquals(1, t.update(listOf(at(0.2f, 0.2f, 0.3f, 0.3f)), 100, top).size)
        // 一部を先に見つけたときは、全体に置き換える
        val u = Tracker()
        u.update(listOf(at(0.2f, 0.2f, 0.3f, 0.3f)), 0, top)
        assertEquals(0.4f, u.update(listOf(at(0.1f, 0.1f, 0.4f, 0.5f)), 100).single().box.right, 0f)
        assertEquals(id, t.shown.single().id)
    }
}
