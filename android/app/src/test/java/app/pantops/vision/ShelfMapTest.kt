package app.pantops.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfMapTest {
    private val out = FloatArray(3)
    private fun Orbit.at(x: Float, y: Float, z: Float): FloatArray? = if (place(Vec3(x, y, z), out)) out else null

    @Test fun 見る中心は真ん中に_右の物は右に_上の物は上に出る() {
        val o = Orbit(Vec3(1f, 1f, 0f), 0f, 0.4f, 2f)
        assertArrayEquals(floatArrayOf(0f, 0f, 2f), o.at(1f, 1f, 0f)!!, 1e-4f)
        assertTrue(o.at(1.5f, 1f, 0f)!![0] > 0.1f)
        assertTrue(o.at(1f, 1.5f, 0f)!![1] < -0.1f)
        assertNull(o.at(1f, 1f, 5f))
    }

    @Test fun スマホが右を向いたら_右にあった物が奥になる() {
        val yaw = headingOf(Vec3(1f, -0.3f, 0f))
        val o = Orbit(Vec3(0f, 0f, 0f), yaw, 0f, 2f)
        assertArrayEquals(floatArrayOf(0f, 0f, 3f), o.at(1f, 0f, 0f)!!, 1e-4f)
        assertTrue(o.at(0f, 0f, 1f)!![0] > 0.1f)
    }

    @Test fun 箱は測った幅と高さで_撮った側が手前になる() {
        val c = cornersOf(Thing(1, Vec3(0f, 0f, -1f), 0.06f, 0.12f, Vec3(0f, 0f, -1f), null, false))
        assertEquals(Vec3(-0.03f, 0.06f, -0.97f), c[0])
        assertEquals(Vec3(0.03f, -0.06f, -0.97f), c[2])
        assertEquals(-1.03f, c[4].z, 1e-5f)
    }

    private fun can(id: Int, x: Float, name: String?, turn: Float = 0f) = Thing(id, Vec3(x, 0f, -1f), 0.066f, 0.12f, level(Vec3(turn, 0f, -1f)), name, false)

    @Test fun 隣どうしの向きのばらつきをならす() {
        val f = evened(listOf(can(1, 0f, null, 0.3f), can(2, 0.1f, null, -0.3f), can(3, 3f, null, 1f)))
        assertEquals(0f, f[0].facing.x, 1e-4f)
        assertEquals(0f, f[1].facing.x, 1e-4f)
        assertTrue(f[2].facing.x > 0.5f)   // 離れた物には引かれない
    }

    @Test fun 近くの同じ名前だけをまとめる() {
        val g = sameNames(listOf(can(1, 0f, "茶"), can(2, 0.4f, "茶"), can(3, 0.2f, "茶"), can(4, 0.1f, "水"), can(5, 2f, "茶"), can(6, 0.3f, null)))
        assertEquals(listOf(1, 1, 3), g.map { it.size }.sorted())
    }
}
