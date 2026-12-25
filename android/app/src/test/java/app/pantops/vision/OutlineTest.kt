package app.pantops.vision

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlineTest {
    private fun field(f: (Float, Float) -> Float) = FloatArray(64 * 64) { f(it % 64 + 0.5f, it / 64 + 0.5f) }

    @Test fun 丸い物のふちを_升目より細かくたどる() {
        val o = outlineOf(field { x, y -> 20f - hypot(x - 30f, y - 32f) }, 64, 64f, 64f)!!
        for (i in o.indices step 2) assertEquals(20f, hypot(o[i] * 64 - 30f, o[i + 1] * 64 - 32f), 0.4f)
        assertEquals(3.1416f * 400 / 4096, areaOf(o), 0.01f)
        assertTrue("${o.size / 2}点", o.size / 2 in 12..80)
    }

    @Test fun 一番大きなかたまりだけを使い_穴は無視する() {
        val o = outlineOf(field { x, y ->
            if (hypot(x - 30f, y - 30f) < 5f) -1f else maxOf(15f - maxOf(abs(x - 30f), abs(y - 30f)), 3f - hypot(x - 58f, y - 58f))
        }, 64, 64f, 64f)!!
        assertEquals(900f / 4096, areaOf(o), 0.02f)
    }

    @Test fun 写真の端で切れた物は_端をふちにする() {
        val o = outlineOf(field { x, _ -> 25f - x }, 64, 40f, 64f)!!
        assertEquals(25f / 40, areaOf(o), 0.03f)
    }

    @Test fun 細い所や角で止まらない() {
        val o = outlineOf(field { x, y -> if ((x.toInt() + y.toInt()) % 7 == 0 || y > 40) 1f else -1f }, 64, 64f, 64f)
        assertTrue(o != null && o.size > 6)
    }

    @Test fun 物が無ければ何も返さない() = assertNull(outlineOf(field { _, _ -> -1f }, 64, 64f, 64f))
}
