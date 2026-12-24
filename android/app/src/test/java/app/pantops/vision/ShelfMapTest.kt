package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShelfMapTest {
    private val eye = Vec3(1f, 1f, 0f)
    private fun near(x: Float, y: Float, p: Pair<Float, Float>?) { assertEquals(x, p!!.first, 1e-4f); assertEquals(y, p.second, 1e-4f) }

    @Test fun 正面の図は_右と高さで置き_後ろの物は出さない() {
        val s = MapSight(eye, Vec3(0f, -0.5f, -1f), front = true)
        near(0.5f, 0.3f, s.place(Vec3(1.5f, 1.3f, -1f)))
        assertNull(s.place(Vec3(1f, 1f, 1f)))
    }

    @Test fun 上からの図は_スマホの向きが上になる() {
        near(0f, 2f, MapSight(eye, Vec3(0f, 0f, -1f), front = false).place(Vec3(1f, 0f, -2f)))
        // 右を向いたら、右にあった物が前に来る
        val right = MapSight(eye, Vec3(1f, 0f, 0f), front = false)
        near(0f, 2f, right.place(Vec3(3f, 0f, 0f)))
        near(1f, 0f, right.place(Vec3(1f, 0f, 1f)))
    }

    @Test fun 同じ升の点は1つだけ残す() {
        val m = SpaceMap()
        m.add(Vec3(0.01f, 0f, 0f)); m.add(Vec3(0.02f, 0f, 0f)); m.add(Vec3(-0.01f, 0f, 0f))
        assertEquals(2, m.points.size)
        m.clear()
        assertEquals(0, m.points.size)
    }
}
