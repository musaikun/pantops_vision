package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaceTest {
    private fun slide(dx: Float) = Motion { b -> Box(b.left + dx, b.top, b.right + dx, b.bottom) }
    private fun track(id: Int) = Track(id, "瓶", Box(0.4f, 0.4f, 0.6f, 0.6f), 1, 0, true)

    /** 30コマ/秒で動かし、認識を始めた回数を数える */
    private fun rounds(p: Pace, fromMs: Long, toMs: Long, costMs: Long = 100, heat: Int = 0, motion: (Long) -> Motion = { slide(0f) }): Int {
        var n = 0; var endMs: Long? = null
        for (t in fromMs until toMs step 33) {
            p.moved(motion(t), t)
            endMs?.let { if (t >= it) { p.finished(it); p.saw(listOf(track(1)), it); endMs = null } }
            if (endMs == null && p.due(t, heat)) { p.started(t); endMs = t + costMs; n++ }
        }
        return n
    }

    @Test fun startsAtOnceAndNeverRunsNonStop() {
        val p = Pace()
        assertTrue(p.due(0, 0))
        // 休みなく回すと 10 秒で約 100 回
        val n = rounds(p, 0, 10_000, motion = { slide(0.01f) })
        assertTrue("$n", n in 25..31)
    }

    @Test fun slowsDownWhenNothingChanges() {
        val p = Pace()
        rounds(p, 0, 10_000)
        assertTrue(rounds(p, 10_000, 20_000) <= 11)
    }

    @Test fun handShakeIsNotMovement() {
        val p = Pace()
        rounds(p, 0, 10_000)
        assertTrue(rounds(p, 10_000, 20_000) { t -> slide(if (t / 33 % 2 == 0L) 0.02f else -0.02f) } <= 11)
    }

    @Test fun speedsUpWhenCameraMovesOrNewThingAppears() {
        val p = Pace()
        rounds(p, 0, 10_000)
        assertEquals(Pace.CALM_MS, p.gap(10_000, 0))
        repeat(10) { p.moved(slide(0.01f), 10_000) }
        assertEquals(Pace.BUSY_MS, p.gap(10_000, 0))
        assertEquals(Pace.CALM_MS, p.gap(10_000 + Pace.SETTLE_MS, 0))
        p.saw(listOf(track(1), track(2)), 20_000)
        assertEquals(Pace.BUSY_MS, p.gap(20_000, 0))
        // 前からある物だけなら、速めない
        p.saw(listOf(track(1), track(2)), 30_000)
        assertEquals(Pace.CALM_MS, p.gap(30_000, 0))
    }

    @Test fun restsLongerWhenHotOrSlow() {
        val p = Pace()
        p.started(0)
        val gaps = (0..4).map { p.gap(0, it) }
        assertEquals(gaps.sorted(), gaps)
        assertTrue(gaps[2] > 2 * gaps[0])
        p.finished(600)
        assertFalse(p.due(1100, 0))
        assertTrue(p.due(1200, 0))
    }
}
