package app.pantops.vision

import kotlin.math.abs

/** 直前のコマからカメラが動いた分だけ、枠をずらす方法 */
fun interface Motion {
    fun move(b: Box): Box
}

/**
 * AR が測ったカメラの動きから計算する。映像の模様に頼らないので、無地の壁の前や速く振った時も枠が置いていかれない。
 * [turn] は前のカメラから見た位置を今のカメラから見た位置に直す行列、[proj] は画面への写し方（どちらも縦に並んだ 4×4）。
 * [distance] は物までのだいたいの距離（m）。向きを変えただけなら、外れていても結果は変わらない
 */
class CameraMotion(private val turn: FloatArray, private val proj: FloatArray, private val distance: Float) : Motion {
    override fun move(b: Box): Box {
        val cx = b.left + b.right - 1; val cy = 1 - b.top - b.bottom
        val x = (cx + proj[8]) / proj[0] * distance; val y = (cy + proj[9]) / proj[5] * distance; val z = -distance
        fun row(i: Int) = turn[i] * x + turn[4 + i] * y + turn[8 + i] * z + turn[12 + i]
        val far = -row(2)
        if (far < 0.05f) return AWAY
        val nx = (row(0) * proj[0] / far - proj[8] + 1) / 2; val ny = (1 - row(1) * proj[5] / far + proj[9]) / 2
        val w = abs(b.right - b.left) * distance / far / 2; val h = abs(b.bottom - b.top) * distance / far / 2
        return Box(nx - w, ny - h, nx + w, ny + h)
    }

    private companion object {
        /** 後ろに回った。画面の外として扱う */
        val AWAY = Box(-9f, -9f, -8f, -8f)
    }
}
