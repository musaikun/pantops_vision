package app.pantops.vision

/**
 * 認識に渡す範囲を、全体 → 前半 → 後半 と順に変える（分けるのは長い方の辺）。
 * 小さく写った物は、半分ずつ拡大した方が見つかる。1回に計算する量は変わらない
 */
class Sweep {
    private var turn = 0

    fun next(width: Int, height: Int): Box {
        val n = turn++ % 3
        if (n == 0) return FULL
        val from = if (n == 1) 0f else 1 - PART
        return if (height >= width) Box(0f, from, 1f, from + PART) else Box(from, 0f, from + PART, 1f)
    }

    companion object {
        val FULL = Box(0f, 0f, 1f, 1f)
        /** 境目の物がどちらかには丸ごと入るように、重ねて分ける */
        const val PART = 4 / 7f
        private const val CUT = 0.01f

        /** [view] の中で見つけた物を、画面全体の位置に直す。範囲の切れ目で切れた物は捨てる */
        fun toScreen(found: List<Detection>, view: Box): List<Detection> {
            val w = view.right - view.left; val h = view.bottom - view.top
            return found.filter { (_, _, b) ->
                (b.left > CUT || view.left <= 0f) && (b.top > CUT || view.top <= 0f) &&
                    (b.right < 1 - CUT || view.right >= 0.999f) && (b.bottom < 1 - CUT || view.bottom >= 0.999f)
            }.map { d ->
                d.copy(box = Box(view.left + d.box.left * w, view.top + d.box.top * h, view.left + d.box.right * w, view.top + d.box.bottom * h))
            }
        }
    }
}
