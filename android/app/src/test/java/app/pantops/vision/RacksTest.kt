package app.pantops.vision

import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RacksTest {
    private val r = Random(1)
    private var id = 0
    private fun noise(m: Float) = (r.nextGaussian() * m).toFloat()

    /** 奥への向き [yaw] の棚に並んだ缶。見た向きは棚の正面からばらつく */
    private fun row(yaw: Float, far: Float, y: Float, us: List<Float>, height: Float = 0.12f) = us.map { u ->
        val into = Vec3(sin(yaw), 0f, -cos(yaw)); val d = far + noise(0.02f)
        val look = yaw + noise(0.4f).coerceIn(-0.8f, 0.8f)
        Thing(++id, Vec3(-into.z * u + into.x * d, y + height / 2 + noise(0.004f), into.x * u + into.z * d), 0.066f, height, Vec3(sin(look), 0f, -cos(look)), null, false)
    }
    private fun line(n: Int, from: Float = 0f) = List(n) { from + it * 0.08f }

    @Test fun 斜めの棚を_向きと段ごとに起こす() {
        val (racks, loose) = racksOf(row(0.6f, 1f, 0.2f, line(20)) + row(0.6f, 1f, 0.6f, line(20)) + row(0.6f, 1f, 1f, line(20)))
        assertEquals(1, racks.size)
        assertEquals(0, loose.size)
        assertTrue(racks[0].into.distanceTo(Vec3(sin(0.6f), 0f, -cos(0.6f))) < 0.05f)
        assertEquals(3, racks[0].boards.size)
        listOf(0.2f, 0.6f, 1f).zip(racks[0].boards).forEach { (want, got) -> assertTrue(abs(want - got) < 0.02f) }
    }

    @Test fun 通路をはさんだ棚は別の棚にする() {
        val (racks, _) = racksOf(row(0f, 0.8f, 0.5f, line(8)) + row(3.1416f, 0.8f, 0.5f, line(8)))
        assertEquals(2, racks.size)
        assertTrue(racks[0].into.distanceTo(racks[1].into) > 1.9f)
    }

    @Test fun 角で曲がった棚は別の棚にする() {
        val (racks, _) = racksOf(row(0f, 1f, 0.5f, line(10, -0.5f)) + row(1.5708f, 1f, 0.5f, line(10, -0.5f)))
        assertEquals(2, racks.size)
        assertEquals(20, racks.sumOf { it.things.size })
    }

    @Test fun 積んだ物の間には板を描かない() {
        val (racks, _) = racksOf(row(0f, 1f, 0.5f, line(6)) + row(0f, 1f, 0.62f, line(6)))
        assertEquals(1, racks[0].boards.size)
        assertEquals(12, racks[0].things.size)
    }

    @Test fun 物が少なければ棚にしない() {
        val (racks, loose) = racksOf(row(0f, 1f, 0.5f, line(2)))
        assertEquals(0, racks.size)
        assertEquals(2, loose.size)
    }

    @Test fun 物が多くても待たせない() {
        val many = (0 until 4).flatMap { k -> (0 until 5).flatMap { row(k * 1.5708f, 1.5f, 0.3f * it, line(20, -0.8f)) } }
        val t = System.nanoTime()
        val (racks, _) = racksOf(many)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals(4, racks.size)
        assertTrue("$ms ミリ秒", ms < 1000)
    }
}
