package app.pantops.vision

/**
 * スマホが今見ている範囲。最後に測った深度を [depths]（[columns]×[rows]、m。測れない所は 0）として持ち、
 * 手前の物の陰になって見えない所は「見ている」に入れない。
 * [right]・[up]・[back] はカメラの向き、[fx]〜[cy] は深度の画像での焦点距離と中心、[step] は深度を取った画素の間隔
 */
class Sight(
    private val eye: Vec3, private val right: Vec3, private val up: Vec3, private val back: Vec3,
    private val fx: Float, private val fy: Float, private val cx: Float, private val cy: Float,
    private val step: Int, private val columns: Int, private val rows: Int, private val depths: FloatArray, private val far: Float,
) {
    fun sees(px: Float, py: Float, pz: Float): Boolean {
        val x = px - eye.x; val y = py - eye.y; val z = pz - eye.z
        val d = -(x * back.x + y * back.y + z * back.z)
        if (d < 0.2f || d > far) return false
        val u = cx + (x * right.x + y * right.y + z * right.z) / d * fx
        val v = cy - (x * up.x + y * up.y + z * up.z) / d * fy
        if (u < 0 || v < 0) return false
        val c = (u / step).toInt(); val r = (v / step).toInt()
        if (c >= columns || r >= rows) return false
        val measured = depths[r * columns + c]
        // 深度は遠いほど粗い
        return measured <= 0f || d < measured + 0.12f + 0.08f * d
    }

    companion object {
        /** 今見ている所の色。在庫の緑と混ざらない青 */
        fun lit(color: Int): Int {
            fun mix(shift: Int, to: Int) = (((color shr shift and 255) * 45 + to * 55) / 100) shl shift
            return 0xFF000000.toInt() or mix(16, 0x18) or mix(8, 0x9C) or mix(0, 0xFF)
        }
    }
}
