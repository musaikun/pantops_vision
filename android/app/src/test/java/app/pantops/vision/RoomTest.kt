package app.pantops.vision

import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomTest {
    private val r = Random(2)

    /** 4m×3m、高さ 2.4m の部屋。右の壁に 90cm の出入り口、真ん中に高さ 70cm の机。[turn] だけ向きを回して置く */
    private fun scan(turn: Float, error: Float): RoomGrid {
        val g = RoomGrid(); val c = cos(turn); val s = sin(turn)
        fun out(x: Float, y: Float, z: Float) = Vec3(c * x - s * z, y, s * x + c * z)
        repeat(240) { n ->
            val t = n / 240f
            val ex = -1.2f + 2.4f * t; val ez = 0.9f + 0.2f * sin(9 * t); val yaw = 6.283f * 2 * t
            repeat(400) {
                val a = yaw + (r.nextFloat() - 0.5f) * 0.8f; val p = (r.nextFloat() - 0.6f) * 1.2f
                val dx = cos(p) * sin(a); val dy = sin(p); val dz = -cos(p) * cos(a)
                var d = min(if (dy < 0) -1.3f / dy else 1.1f / dy, 9f)
                d = min(d, if (dx > 0) (2f - ex) / dx else (-2f - ex) / dx); d = min(d, if (dz > 0) (1.5f - ez) / dz else (-1.5f - ez) / dz)
                // 出入り口は、向こうへ抜ける
                if (dx > 0 && abs(ex + dx * d - 2f) < 1e-3f && abs(ez + dz * d) < 0.45f) return@repeat
                if (dy < 0) { val k = -0.6f / dy; if (abs(ex + dx * k) < 0.5f && abs(ez + dz * k + 0.4f) < 0.3f) d = min(d, k) }
                if (d > 4.5f) return@repeat
                val e = d * (1 + r.nextGaussian().toFloat() * error)
                g.add(out(ex, 0f, ez), out(ex + dx * e, dy * e, ez + dz * e))
            }
        }
        return g
    }

    private fun near(w: Wall, x: Float, z: Float): Float {
        val t = (((x - w.x0) * (w.x1 - w.x0) + (z - w.z0) * (w.z1 - w.z0)) / (w.length * w.length)).coerceIn(0f, 1f)
        return hypot(w.x0 + (w.x1 - w.x0) * t - x, w.z0 + (w.z1 - w.z0) * t - z)
    }

    private fun check(turn: Float, error: Float) {
        val g = scan(turn, error)
        val walls = wallsOf(g.columns())
        val note = walls.joinToString { "%.2f,%.2f→%.2f,%.2f 高さ%.1f〜%.1f".format(it.x0, it.z0, it.x1, it.z1, it.bottom, it.top) }
        val c = cos(turn); val s = sin(turn)
        val want = listOf(-2f to 0f, 0f to 1.5f, 0f to -1.5f, 2f to 1f, 2f to -1f, -1.5f to -1.5f, 1.5f to 1.5f)
        for ((x, z) in want) assertTrue("壁が無い $x,$z: $note", walls.any { near(it, c * x - s * z, s * x + c * z) < 0.12f })
        for ((x, z) in listOf(2f to 0f, 0f to -0.4f, 0.4f to -0.4f, 1f to 0.5f)) assertTrue("無いはずの壁 $x,$z: $note", walls.none { near(it, c * x - s * z, s * x + c * z) < 0.25f })
        assertTrue(note, walls.size in 5..7)
        val floor = g.floor()
        assertNotNull(floor)
        assertTrue("床 $floor", abs(floor!! + 1.3f) < 0.12f)
    }

    @Test fun 部屋の四方の壁と出入り口が出て_机は壁にならない() = check(0f, 0.01f)
    @Test fun 斜めに置いた部屋でも同じ() = check(0.5f, 0.01f)
    @Test fun 深度が3パーセントばらついても同じ() = check(0.3f, 0.03f)

    @Test fun 床の広さは部屋の中だけになる() {
        val area = scan(0f, 0.02f).open().sumOf { ((it.x1 - it.x0) * RoomGrid.CELL).toDouble() }
        assertTrue("$area", area in 9.0..13.0)
    }

    @Test fun でこぼこの面は四角にし_四角でない形は残す() {
        val table = Surface(0f, listOf(Vec3(0f, 0f, 0f), Vec3(0.5f, 0f, 0.02f), Vec3(1f, 0f, 0f), Vec3(1f, 0f, 0.6f), Vec3(0f, 0f, 0.58f)))
        assertEquals(4, squared(table).edge.size)
        val triangle = Surface(0f, listOf(Vec3(0f, 0f, 0f), Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f)))
        assertEquals(3, squared(triangle).edge.size)
        assertEquals(0.5f, areaOf(triangle.edge), 1e-4f)
    }
}
