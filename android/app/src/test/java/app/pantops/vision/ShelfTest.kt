package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

class ShelfTest {
    private val front = Vec3(0f, 0f, -1f)
    private fun Shelf.see(track: Int, x: Float, z: Float = 0f, name: String? = "缶", times: Int = Shelf.SAMPLES, look: FloatArray? = null) =
        repeat(times) { add(Sighting(track, Vec3(x, 0f, z), front, CAN, 0.12f, name, look)) }

    @Test fun 通り過ぎて戻っても_1つの物は1回だけ数える() {
        val s = Shelf()
        s.visible(setOf(1, 2)); s.see(1, 0f); s.see(2, CAN)
        s.visible(setOf(3)); s.see(3, 1f, name = "箱")
        s.visible(setOf(4, 5)); s.see(4, CAN + 0.01f); s.see(5, 0.01f)
        assertEquals(listOf("缶" to 2, "箱" to 1), s.totals())
    }

    @Test fun 位置が決まるまでは数えない() {
        val s = Shelf()
        s.visible(setOf(1)); s.see(1, 0f, times = Shelf.SAMPLES - 1)
        assertEquals(0, s.spots.size)
        s.see(1, 0f, times = 1)
        assertEquals(1, s.spots.size)
        assertEquals(CAN to 0.12f, s.spots.first().let { it.width to it.height })
    }

    @Test fun 奥行きの誤差は同じ物_同時に見える奥の物は別の物() {
        val s = Shelf()
        s.visible(setOf(1)); s.see(1, 0f)
        s.visible(setOf(2)); s.see(2, 0f, z = 0.05f)
        assertEquals(1, s.spots.size)
        s.visible(setOf(2, 3)); s.see(3, 0f, z = -CAN)
        assertEquals(2, s.spots.size)
    }

    @Test fun 一つの物に枠が2つ付いても足さない() {
        val s = Shelf()
        s.visible(setOf(1, 2)); s.see(1, 0f); s.see(2, 0.01f)
        assertEquals(1, s.spots.size)
    }

    @Test fun 枠が隣の物へ移ったら_隣の物として数える() {
        val s = Shelf()
        s.visible(setOf(1)); s.see(1, 0f); s.see(1, CAN)
        assertEquals(2, s.spots.size)
        assertEquals(CAN, s.spotOf(1)!!.at.x, 0.001f)
    }

    @Test fun 後から教えた名前は_写っていない物にも付き_数えない物は除く() {
        val s = Shelf()
        val look = floatArrayOf(1f)
        s.visible(setOf(1, 2)); s.see(1, 0f, name = null, look = look); s.see(2, 1f, name = null, look = look)
        s.visible(emptySet())
        assertEquals(2, s.unknown)
        s.rematch { "醤油" }
        assertEquals(listOf("醤油" to 2), s.totals())
        s.spots.first().ignored = true
        assertEquals(listOf("醤油" to 1), s.totals())
        s.forget("醤油")
        assertEquals(1, s.unknown)
        assertNull(s.spots.last().name)
    }

    @Test fun 測った位置がばらばらなら_数えない() {
        val s = Shelf()
        s.visible(setOf(1))
        for (x in listOf(0f, 0.6f, 1.2f, 1.8f)) s.see(1, x, times = 1)
        assertEquals(0, s.spots.size)
        s.see(1, 2f)
        assertEquals(1, s.spots.size)
    }

    @Test fun 続けて見つからない物は消す_人が選んだ物は残す() {
        val s = Shelf()
        s.visible(setOf(1, 2)); s.see(1, 0f); s.see(2, 1f)
        s.choose(s.spotOf(2)!!, "米")
        s.visible(emptySet())
        val (a, b) = s.spots.toList()
        repeat(Shelf.GONE) { s.absent(a); s.absent(b) }
        assertEquals(2, s.spots.size)
        repeat(5) { s.absent(a); s.absent(b) }
        assertEquals(listOf("米" to 1), s.totals())
        assertEquals(1, s.spots.size)
    }

    @Test fun 大きな箱の真ん中が少しずれても_2つにしない() {
        val s = Shelf()
        fun box(track: Int, x: Float, size: Float) = repeat(Shelf.SAMPLES) { s.add(Sighting(track, Vec3(x, 0f, 0f), front, size, size, null, null)) }
        s.visible(setOf(1, 2, 3)); box(1, 0f, 0.5f); box(2, 0.2f, 0.4f)
        assertEquals(1, s.spots.size)
        box(3, 0.2f, 0.07f)
        assertEquals(2, s.spots.size)
    }

    @Test fun 選んだ名前は_見分けの結果で変わらない() {
        val s = Shelf()
        s.visible(setOf(1)); s.see(1, 0f)
        s.choose(s.spotOf(1)!!, "ビール")
        s.see(1, 0f, name = "コーラ", times = 50)
        assertEquals(listOf("ビール" to 1), s.totals())
    }

    /** 缶30本の棚を、斜めから往復して見る。[drift] は戻ったときの空間のずれ、[noise] は1回ごとの誤差 */
    private fun scan(drift: Float, noise: Float, seed: Long): Int {
        val r = Random(seed); val s = Shelf(); var track = 0
        for (pass in 0..1) {
            val angle = if (pass == 0) -0.5f else 0.5f
            val ray = Vec3(sin(angle), 0f, -cos(angle))
            val order = if (pass == 0) 0..25 else (25 downTo 0)
            val ids = HashMap<Int, Int>()
            for (from in order) {
                val seen = from until from + 5
                ids.keys.retainAll(seen.toSet()); seen.forEach { ids.getOrPut(it) { ++track } }
                s.visible(ids.values.toSet())
                repeat(6) { for ((can, id) in ids) {
                    val along = (r.nextGaussian() * noise * 2).toFloat(); val x = (r.nextGaussian() * noise).toFloat()
                    val at = Vec3(can * CAN + pass * drift + x + ray.x * along, 0f, ray.z * along)
                    s.add(Sighting(id, at, ray, CAN, 0.12f, "缶", null))
                } }
            }
        }
        return s.spots.size
    }

    @Test fun 往復しても_ずれが缶の半分より小さければ数が合う() {
        for (d in listOf(0f, 0.01f, 0.015f, 0.02f, 0.025f, 0.03f, 0.04f)) for (n in listOf(0.005f, 0.01f, 0.015f)) {
            val c = (1L..20).map { scan(d, n, it) }
            println("SIM ずれ${(d * 1000).toInt()}mm 誤差${(n * 1000).toInt()}mm: 30本が ${c.min()}〜${c.max()}本、一致 ${c.count { it == 30 }}/20")
        }
        for (seed in 1L..20) assertEquals(30, scan(0.015f, 0.005f, seed))
    }

    private companion object { const val CAN = 0.066f }
}
