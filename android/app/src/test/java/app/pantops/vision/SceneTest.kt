package app.pantops.vision

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneTest {
    private val eye = Vec3(0f, 0f, 0f)
    private val red = 0xFF0000

    @Test fun showsOnlyWhatWasSeenSeveralTimes() {
        val s = Scene()
        repeat(2) { s.add(eye, Vec3(0.02f, -0.52f, -1.02f), red) }
        assertEquals(0, s.shown().size)
        s.add(eye, Vec3(0.02f, -0.52f, -1.02f), red)
        val v = s.shown()
        assertEquals(1, v.size)
        listOf(0.025f, -0.525f, -1.025f).forEachIndexed { i, x -> assertEquals(x, v.at[i], 1e-3f) }
        assertTrue((v.colors[0] shr 16 and 255) > (v.colors[0] and 255) + 80)
        s.clear()
        assertEquals(0, s.shown().size)
    }

    @Test fun forgetsWhatLightPassesThrough() {
        val s = Scene()
        // 通りすぎた人の後に、奥の壁が見えた
        repeat(4) { s.add(eye, Vec3(0.02f, 0.02f, -1.02f), red) }
        repeat(40) { s.add(eye, Vec3(0.04f, 0.04f, -2.04f), 0x00FF00) }
        val v = s.shown()
        assertEquals(1, v.size)
        assertEquals(-2.025f, v.at[2], 1e-3f)
    }

    @Test fun paintsNearestAndLeavesUnseenEmpty() {
        val view = Orbit(Vec3(0f, 0f, 0f), 0f, 0f, 2f)   // z=+2 から -z を見る
        val far = -1f; val near = -0.5f
        val s = Scenery(floatArrayOf(0f, 0f, near, 0f, 0f, far), intArrayOf(1, 2))
        val px = IntArray(100 * 100)
        ScenePainter().paint(s, view, Vec3(0f, 0f, 0f), 100, 100, 50f, px)
        assertEquals(1, px[50 * 100 + 50])
        assertEquals(0, px[0])
        // スマホより見る人の側にある物は間引くので、奥が見える
        val front = Scenery(floatArrayOf(0f, 0f, 1f, 0f, 0f, far), intArrayOf(1, 2))
        ScenePainter().paint(front, view, Vec3(0f, 0f, 0f), 100, 100, 50f, px)
        assertEquals(1, px[50 * 100 + 50])
        assertEquals(2, px[51 * 100 + 51])
    }

    @Test fun readsColors() {
        assertEquals(0x808080, rgbOf(128, 128, 128))
        assertEquals(0xFFFFFF, rgbOf(255, 128, 128))
        val r = rgbOf(76, 85, 255)
        assertTrue((r shr 16) > 240 && (r and 255) < 20)
    }

    @Test fun greenIsOnlyForItemsInStock() {
        val f = File.createTempFile("catalog", ".txt").also { it.delete() }
        val c = Catalog(f)
        assertTrue(c.covers("醤油"))          // 一覧がまだ無い
        c.replace(listOf("醤油", "みりん"))
        try {
            for (k in listOf(c, Catalog(f))) {
                assertTrue(k.covers("醤油"))
                assertFalse(k.covers("酢"))
                assertFalse(k.covers("醤油" + Shelf.GUESSED))
                assertFalse(k.covers(null))
            }
        } finally { f.delete() }
    }
}
