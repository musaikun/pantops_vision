package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExperimentTest {
    private fun m(x: Float) = Measurement(Vec3(x, 0f, 0f), 1f, 0.001f, "DEPTH")
    private val pitch = 0.066f   // 350ml缶を隙間なく並べた間隔

    /** n 本を並べ、離れて戻った周で shift だけずらす */
    private fun run(n: Int, shift: (Int) -> Float) = Experiment().apply {
        repeat(n) { record(m(it * pitch)) }
        startRound(RoundKind.AWAY)
        repeat(n) { record(m(it * pitch + shift(it))) }
    }

    @Test fun `ずれが3cm以内なら通過し、同じ缶と対応する`() {
        val e = run(24) { 0.02f }
        assertTrue(e.roundDone)
        val r = e.report(RoundKind.AWAY)!!
        assertEquals(0.02f, r.p95M, 1e-4f)
        assertEquals(24, r.matched)
        assertTrue(e.verdict().contains("通過"))
    }

    @Test fun `缶の半分より大きくずれると、隣の缶と取り違える`() {
        val e = run(24) { 0.04f }
        assertEquals(1, e.report(RoundKind.AWAY)!!.matched)   // 右端だけは、その先に缶が無い
        assertTrue(e.verdict().contains("届かず"))
    }

    @Test fun `95パーセントの位置で判定する`() {
        assertTrue(run(20) { if (it == 0) 0.5f else 0.01f }.verdict().contains("通過"))
        assertTrue(run(20) { if (it < 2) 0.5f else 0.01f }.verdict().contains("届かず"))
    }

    @Test fun `20回より少なければ判定しない`() {
        assertTrue(run(19) { 0f }.verdict().contains("20回以上"))
    }

    @Test fun `その場の周は判定に混ぜない`() {
        val e = Experiment()
        repeat(24) { e.record(m(it * pitch)) }
        e.startRound(RoundKind.STAY)
        repeat(24) { e.record(m(it * pitch)) }
        assertNull(e.report(RoundKind.AWAY))
        assertTrue(e.verdict().contains("離れて戻る"))
    }

    @Test fun `戻すのは今の周だけで、終わらない周から次へは進めない`() {
        val e = Experiment()
        assertFalse(e.canStartRound())
        e.record(m(0f)); e.record(m(pitch))
        e.startRound(RoundKind.AWAY)
        assertFalse(e.undo())
        e.record(m(0f))
        assertFalse(e.canStartRound())
        assertTrue(e.undo())
        assertEquals(1, e.nextTarget)
    }

    @Test fun `とばした缶は番号を進め、集計に入れない`() {
        val e = Experiment()
        e.record(m(0f)); e.record(m(pitch))
        e.startRound(RoundKind.AWAY)
        e.skip(); e.record(m(pitch))
        assertTrue(e.roundDone)
        assertEquals(1, e.report(RoundKind.AWAY)!!.count)
        assertTrue(e.csv(emptyMap()).contains("2,AWAY,1,,,,,,SKIPPED,,"))
    }

    @Test fun `標本は中央値でまとめ、1つの外れ値に引かれない`() {
        val (c, spread) = Experiment.combine(listOf(0f, 0f, 0.001f, 0.001f, 1f).map { Vec3(it, 0f, 0f) })
        assertEquals(0.001f, c.x, 1e-6f)
        assertEquals(0.999f, spread, 1e-4f)
    }

    @Test fun `CSVの条件に改行があっても行が崩れない`() {
        assertEquals("# condition: a b", Experiment().csv(mapOf("condition" to "a\nb")).lines().first())
    }
}
