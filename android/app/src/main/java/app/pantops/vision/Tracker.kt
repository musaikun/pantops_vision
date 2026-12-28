package app.pantops.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class Track(
    val id: Int, val label: String, val box: Box, val hits: Int, val lastSeenMs: Long, val shown: Boolean, val missed: Int = 0,
    /** 最後に見つけたのが、画面の一部を拡大した時か */
    val zoomed: Boolean = false,
    /** 物までの奥行き（m）。分からなければ null */
    val depth: Float? = null,
)

/**
 * 画面の中で同じ物を追い続ける。1コマごとの見落としで表示がちらつかないようにする。
 * 画面から外れた物は忘れる（戻ってきたら新しい物として扱う）。空間の位置での照合はまだしない。
 */
class Tracker {
    private var tracks = listOf<Track>()
    private var nextId = 1

    val shown get() = tracks.filter { it.shown }

    /** 認識を待たずに、カメラの動きに合わせて枠をずらす。画面から出た物は忘れる */
    fun move(motion: Motion) {
        tracks = tracks.map { val (box, depth) = motion.carry(it.box, it.depth); it.copy(box = box, depth = depth) }
            .filter { (it.box.left + it.box.right) / 2 in 0f..1f && (it.box.top + it.box.bottom) / 2 in 0f..1f }
    }

    /** [view] は、認識に渡した範囲。その範囲で見つかるはずの物だけを、見失ったと数える */
    fun update(detections: List<Detection>, nowMs: Long, view: Box = Sweep.FULL): List<Track> {
        val zoomed = view != Sweep.FULL
        data class Pair3(val track: Int, val det: Int, val closeness: Float)

        val pairs = ArrayList<Pair3>()
        tracks.forEachIndexed { t, track ->
            detections.forEachIndexed { d, det ->
                val c = closeness(track.box, det.box)
                // 種類の判定はコマごとに揺れるので、枠が重なっていれば同じ物とみなす。同じ種類を優先する
                val same = track.label == det.label
                if (c > 0 && (same || track.box.iou(det.box) > 0.5f)) pairs += Pair3(t, d, c + if (same) 1f else 0f)
            }
        }
        val usedT = HashSet<Int>(); val usedD = HashSet<Int>()
        val next = ArrayList<Track>()
        for (p in pairs.sortedByDescending { it.closeness }) {
            if (p.track in usedT || p.det in usedD) continue
            usedT += p.track; usedD += p.det
            val old = tracks[p.track]; val det = detections[p.det]
            val hits = old.hits + 1
            next += old.copy(
                box = blend(old.box, det.box), hits = hits, lastSeenMs = nowMs, missed = 0, zoomed = zoomed, depth = det.depth ?: old.depth,
                shown = old.shown || det.score >= SURE || (hits >= 2 && det.score >= LIKELY),
            )
        }
        tracks.forEachIndexed { t, track ->
            if (t in usedT) return@forEachIndexed
            val expected = track.zoomed == zoomed && (!zoomed || track.box.top >= view.top && track.box.bottom <= view.bottom &&
                track.box.left >= view.left && track.box.right <= view.right)
            if (expected) {
                if (track.missed < 1 || nowMs - track.lastSeenMs <= KEEP_MS) next += track.copy(missed = track.missed + 1)
            } else next += track
        }
        detections.forEachIndexed { d, det ->
            if (d !in usedD && det.score >= LIKELY) {
                // 拡大すると、1つの物の一部を別の物として拾うことがある。重なっていれば1つとみなし、大きい方を採る
                val part = zoomed && next.any { nested(it.box, det.box) }
                val inner = if (zoomed) emptyList() else next.filter { it.zoomed && nested(it.box, det.box) }
                if (part || inner.size > 1) return@forEachIndexed
                next -= inner.toSet()
                next += Track(inner.firstOrNull()?.id ?: nextId++, det.label, det.box, 1, nowMs, det.score >= SURE || inner.any { it.shown }, zoomed = zoomed, depth = det.depth)
            }
        }
        // 全体と拡大で別々に見つけた同じ物や、動いて重なった枠は、先に見つけた方だけを残す
        val kept = ArrayList<Track>()
        for (t in next.sortedBy { it.id }) {
            val i = kept.indexOfFirst { it.box.iou(t.box) > ONE }
            if (i < 0) kept += t else if (t.shown && !kept[i].shown) kept[i] = kept[i].copy(shown = true)
        }
        tracks = kept
        return shown
    }

    /** 小さい方のほとんどが、大きい方に入っている */
    private fun nested(a: Box, b: Box): Boolean {
        val w = min(a.right, b.right) - max(a.left, b.left); val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        return w > 0 && h > 0 && w * h > 0.7f * min(a.area, b.area)
    }

    /** 認識のたびに枠が細かく震えないように、前の枠と混ぜる */
    private fun blend(a: Box, b: Box): Box {
        fun mix(x: Float, y: Float) = x * 0.35f + y * 0.65f
        return Box(mix(a.left, b.left), mix(a.top, b.top), mix(a.right, b.right), mix(a.bottom, b.bottom))
    }

    /** 0なら別の物。枠の重なりか、中心の近さ（物の大きさに対する割合）で見る */
    private fun closeness(a: Box, b: Box): Float {
        val iou = a.iou(b)
        if (iou >= 0.2f) return iou
        val ratio = a.area / max(b.area, 1e-6f)
        if (ratio !in 0.5f..2f) return 0f
        val dx = abs(a.left + a.right - b.left - b.right) / 2 / max(a.right - a.left, 1e-6f)
        val dy = abs(a.top + a.bottom - b.top - b.bottom) / 2 / max(a.bottom - a.top, 1e-6f)
        val d = max(dx, dy)
        return if (d < 0.6f) 0.2f * (1 - d) else 0f
    }

    companion object {
        /** これ以上なら、見えた瞬間に出す */
        const val SURE = 0.5f
        /** これ以上なら、2コマ続けて見えたら出す */
        const val LIKELY = 0.3f
        /** これより重なる枠は、同じ物とみなす */
        const val ONE = 0.6f
        /** 見失ってから消すまで */
        const val KEEP_MS = 500L
    }
}
