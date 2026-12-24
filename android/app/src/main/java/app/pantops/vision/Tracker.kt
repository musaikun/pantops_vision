package app.pantops.vision

import kotlin.math.abs
import kotlin.math.max

data class Track(val id: Int, val label: String, val box: Box, val hits: Int, val lastSeenMs: Long, val shown: Boolean)

/**
 * 画面の中で同じ物を追い続ける。1コマごとの見落としで表示がちらつかないようにする。
 * 画面から外れた物は忘れる（戻ってきたら新しい物として扱う）。空間の位置での照合はまだしない。
 */
class Tracker {
    private var tracks = listOf<Track>()
    private var nextId = 1

    fun update(detections: List<Detection>, nowMs: Long): List<Track> {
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
                box = det.box, hits = hits, lastSeenMs = nowMs,
                shown = old.shown || det.score >= SURE || (hits >= 2 && det.score >= LIKELY),
            )
        }
        tracks.forEachIndexed { t, track ->
            if (t !in usedT && nowMs - track.lastSeenMs <= KEEP_MS) next += track
        }
        detections.forEachIndexed { d, det ->
            if (d !in usedD && det.score >= LIKELY) {
                next += Track(nextId++, det.label, det.box, 1, nowMs, det.score >= SURE)
            }
        }
        tracks = next.sortedBy { it.id }
        return tracks.filter { it.shown }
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
        const val LIKELY = 0.35f
        /** 見失ってから消すまで */
        const val KEEP_MS = 500L
    }
}

/** 名前ごとの個数。多い順 */
fun countByLabel(tracks: List<Track>): List<Pair<String, Int>> =
    tracks.groupingBy { it.label }.eachCount().toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
