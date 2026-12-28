package app.pantops.vision

import kotlin.math.abs
import kotlin.math.max

/**
 * 認識を始める間隔を決める。休みなく回すと、スマホがすぐ熱くなる。
 * 新しい物が写ったか、カメラが動いた後の数秒だけ速く見る。枠は、間のコマでも AR か映像の動きで移る
 */
class Pace {
    private var startedMs: Long? = null
    private var costMs = 0L
    private var newsMs: Long? = null
    private var newest = 0
    private var mark = CENTER

    /** 毎コマ呼ぶ。手ぶれは数えず、画面の真ん中に写っていた所が離れたら、動いたとみなす */
    fun moved(m: Motion, nowMs: Long) {
        mark = m.move(mark)
        if (abs(mark.left - 0.5f) > MOVED || abs(mark.top - 0.5f) > MOVED) { mark = CENTER; newsMs = nowMs }
    }

    /** 認識が終わるたびに呼ぶ。[waiting] は、名前を決めている途中の物があるか */
    fun saw(tracks: List<Track>, nowMs: Long, waiting: Boolean = false) {
        if (waiting) newsMs = nowMs
        val id = tracks.maxOfOrNull { it.id } ?: return
        if (id > newest) { newest = id; newsMs = nowMs }
    }

    fun started(nowMs: Long) { startedMs = nowMs; if (newsMs == null) newsMs = nowMs }
    fun finished(nowMs: Long) { startedMs?.let { costMs = nowMs - it } }

    /** 次の認識を始めてよいか。[heat] は端末の熱さ（Android の段階。0 は平熱、2 は熱い、3 以上は危ない） */
    fun due(nowMs: Long, heat: Int): Boolean = startedMs.let { it == null || nowMs - it >= gap(nowMs, heat) }

    fun gap(nowMs: Long, heat: Int): Long {
        val busy = newsMs.let { it == null || nowMs - it < SETTLE_MS }
        val slower = when { heat <= 0 -> 1f; heat == 1 -> 1.5f; heat == 2 -> 2.5f; else -> 4f }
        // 遅い端末でも、働いた時間の半分は休む
        return max(((if (busy) BUSY_MS else CALM_MS) * slower).toLong(), costMs * 3 / 2)
    }

    companion object {
        /** 1秒に約5回。全体・前半・後半を順に見るので、小さな物に当たるのはこの3分の1 */
        const val BUSY_MS = 200L
        const val CALM_MS = 600L
        /** 最後に動きがあってから、落ち着いたとみなすまで。物の位置は3回見つけて決まる */
        const val SETTLE_MS = 4000L
        private const val MOVED = 0.08f
        private val CENTER = Box(0.5f, 0.5f, 0.5f, 0.5f)
    }
}
