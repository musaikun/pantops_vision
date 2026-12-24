package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UprightTest {
    /** 横4×縦2 の映像。明るさは左上から 0, 10, 20, … */
    private val img = Yuv(4, 2, ByteArray(8) { (it * 10).toByte() }, ByteArray(2) { -128 }, ByteArray(2) { -128 }, 4, 2, 1)
    private fun lights(f: Frame) = (0 until f.height).map { r -> (0 until f.width).map { f.px[(r * f.width + it) * 4 + 1].toInt() } }

    @Test fun 横向きの映像を_縦の画面の向きにする() {
        // 画面の左上は映像の左下、画面の右へ行くと映像の上へ、画面の下へ行くと映像の右へ
        val f = upright(img, floatArrayOf(0f, 2f, 0f, 0f, 4f, 2f), ByteArray(0))
        assertEquals(2 to 4, f.width to f.height)
        assertEquals(listOf(listOf(40, 0), listOf(50, 10), listOf(60, 20), listOf(70, 30)), lights(f))
    }

    @Test fun 画面に見えていない端は切る() {
        val f = upright(img, floatArrayOf(1f, 0f, 3f, 0f, 1f, 2f), ByteArray(0))
        assertEquals(listOf(listOf(10, 20), listOf(50, 60)), lights(f))
    }

    @Test fun 大きすぎる映像は縮める() {
        val f = upright(img, floatArrayOf(0f, 0f, 4f, 0f, 0f, 2f), ByteArray(0), maxShort = 1)
        assertEquals(2 to 1, f.width to f.height)
    }

    @Test fun 枠の場所を元の映像の位置に直す() {
        // 画面の右が映像の上、画面の下が映像の右
        val c = cornersOf(Box(0.25f, 0.5f, 0.75f, 0.75f), floatArrayOf(0f, 100f, 0f, 0f, 200f, 100f))
        listOf(97f, 78f, 97f, 22f, 153f, 78f).forEachIndexed { i, want -> assertEquals(want, c[i], 0.01f) }
    }

    @Test fun くっきりした写真と大きい写真を選ぶ() {
        fun photo(side: Int, low: Int, high: Int) = Frame(ByteArray(side * side * 4) { i -> (if (i / 4 % side / 2 % 2 == 0) low else high).toByte() }, side * 4, 0, 0, side, side)
        assertTrue(quality(photo(40, 0, 120)) > quality(photo(40, 50, 70)))
        assertTrue(quality(photo(60, 0, 120)) > quality(photo(40, 0, 120)))
    }

    @Test fun 色を戻す() {
        val red = Yuv(2, 2, ByteArray(4) { 76 }, byteArrayOf(85), byteArrayOf(-1), 2, 1, 1)
        val f = upright(red, floatArrayOf(0f, 0f, 2f, 0f, 0f, 2f), ByteArray(0))
        // 丸めで1段ずれるのは構わない
        listOf(254, 0, 0, 255).forEachIndexed { i, want -> assertEquals(want.toFloat(), (f.px[i].toInt() and 255).toFloat(), 1f) }
    }
}
