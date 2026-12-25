package app.pantops.vision

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    private val proj = FloatArray(16).also { it[0] = 2f; it[5] = 1f; it[8] = 0.05f; it[9] = -0.03f }
    private val box = Box(0.4f, 0.4f, 0.6f, 0.5f)

    /** 右へ [yaw] 回り、[ahead] だけ前へ進んだカメラ */
    private fun turn(yaw: Float, ahead: Float = 0f) = floatArrayOf(
        cos(yaw), 0f, -sin(yaw), 0f, 0f, 1f, 0f, 0f, sin(yaw), 0f, cos(yaw), 0f, 0f, 0f, ahead, 1f)

    @Test fun 動かなければ_枠もそのまま() {
        val m = CameraMotion(turn(0f), proj, 1.5f).move(box)
        assertEquals(box.left, m.left, 1e-5f); assertEquals(box.bottom, m.bottom, 1e-5f)
    }

    @Test fun 右を向くと枠は左へ動き_距離を間違えていても同じ() {
        val a = CameraMotion(turn(0.1f), proj, 1f).move(box); val b = CameraMotion(turn(0.1f), proj, 3f).move(box)
        assertTrue(a.left < box.left)
        assertEquals(a.left, b.left, 1e-4f)
        // 真ん中の物は、焦点距離 × tan（回った角度）だけ動く
        val mid = Box(0.475f - 0.05f, 0.4f, 0.475f + 0.05f, 0.5f)
        val c = CameraMotion(turn(0.1f), proj, 1f).move(mid)
        assertEquals(0.475f - tan(0.1f) * 2f / 2, (c.left + c.right) / 2, 1e-3f)
    }

    @Test fun 近づくと大きくなり_通り過ぎると画面の外() {
        val near = CameraMotion(turn(0f, 0.5f), proj, 1f).move(box)
        assertEquals(0.4f, near.right - near.left, 1e-4f)
        assertTrue(CameraMotion(turn(0f, 1.2f), proj, 1f).move(box).right < 0)
    }
}
