package app.pantops.vision

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.sqrt

/** 棚の基準点から見た位置（メートル） */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    fun distanceTo(o: Vec3): Float {
        val dx = x - o.x; val dy = y - o.y; val dz = z - o.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}

/** 周の種類。STAY は端末と人の手ぶれの下限を知るため、AWAY が本番 */
enum class RoundKind(val label: String) { REFERENCE("1周目"), STAY("その場で"), AWAY("離れて戻る") }

/** 1回の記録。spread は採った標本の、中央値からのいちばん大きなずれ */
data class Measurement(val point: Vec3, val cameraDistance: Float, val spread: Float, val hitKind: String)

data class Entry(val round: Int, val kind: RoundKind, val target: Int, val measurement: Measurement?)

data class KindReport(val count: Int, val medianM: Float, val p95M: Float, val maxM: Float, val matched: Int)

/**
 * 段階A の測定。1周目の位置を基準に、2周目からの同じ番号の位置のずれを出す。
 * 番号は 1 から。1周目は何本でも、2周目からは1周目と同じ本数だけ記録する。
 */
class Experiment {
    private val list = mutableListOf<Entry>()
    val entries: List<Entry> get() = list
    var round = 1; private set
    var kind = RoundKind.REFERENCE; private set

    val targetCount: Int get() = list.count { it.round == 1 }
    val nextTarget: Int get() = list.count { it.round == round } + 1
    val roundDone: Boolean get() = round > 1 && nextTarget > targetCount
    val references: Map<Int, Vec3>
        get() = list.filter { it.round == 1 }.mapNotNull { e -> e.measurement?.let { e.target to it.point } }.toMap()

    fun record(m: Measurement) {
        check(!roundDone)
        list += Entry(round, kind, nextTarget, m)
    }

    /** 目印が見えない・位置が取れない。2周目からだけ使う */
    fun skip() {
        check(round > 1 && !roundDone)
        list += Entry(round, kind, nextTarget, null)
    }

    /** 今の周の最後の1件を消す */
    fun undo(): Boolean {
        if (list.lastOrNull()?.round != round) return false
        list.removeAt(list.lastIndex)
        return true
    }

    fun canStartRound(): Boolean = if (round == 1) targetCount > 0 else roundDone

    fun startRound(next: RoundKind) {
        check(canStartRound() && next != RoundKind.REFERENCE)
        round++
        kind = next
    }

    fun error(e: Entry): Float? {
        if (e.round == 1) return null
        return references[e.target]?.let { ref -> e.measurement?.point?.distanceTo(ref) }
    }

    /** この位置にいちばん近い1周目の番号。隣の缶と取り違えないかを見る */
    fun nearest(p: Vec3): Int? = references.minByOrNull { it.value.distanceTo(p) }?.key

    fun report(k: RoundKind): KindReport? {
        val rows = list.filter { it.kind == k && error(it) != null }
        if (rows.isEmpty()) return null
        val errs = rows.map { error(it)!! }.sorted()
        return KindReport(errs.size, percentile(errs, 0.5), percentile(errs, 0.95), errs.last(),
            rows.count { nearest(it.measurement!!.point) == it.target })
    }

    fun summary(): String = buildString {
        for (k in listOf(RoundKind.STAY, RoundKind.AWAY)) {
            val r = report(k) ?: continue
            val skipped = list.count { it.kind == k && it.measurement == null }
            append("【${k.label}】${r.count}回（とばした $skipped）\n")
            append("ずれ 中央 ${cm(r.medianM)}・95% ${cm(r.p95M)}・最大 ${cm(r.maxM)}\n")
            append("正しい缶と対応 ${r.matched}/${r.count}\n\n")
        }
        append(verdict())
    }

    fun verdict(): String {
        val r = report(RoundKind.AWAY) ?: return "判定には「離れて戻る」の周が要ります"
        if (r.count < MIN_SAMPLES) return "判定には${MIN_SAMPLES}回以上の記録が要ります（今 ${r.count}回）"
        return if (r.p95M <= PASS_M) "判定: 通過（95%が3cm以内）" else "判定: 届かず（95%が3cmを超える）"
    }

    fun csv(header: Map<String, String>): String = buildString {
        for ((k, v) in header) append("# $k: ${v.replace(Regex("[\\r\\n]+"), " ")}\n")
        append("round,kind,target,x_m,y_m,z_m,camera_distance_m,spread_m,hit,error_m,nearest_target\n")
        for (e in list) {
            val m = e.measurement
            val cells = listOf(e.round.toString(), e.kind.name, e.target.toString(), num(m?.point?.x), num(m?.point?.y),
                num(m?.point?.z), num(m?.cameraDistance), num(m?.spread), m?.hitKind ?: "SKIPPED", num(error(e)),
                if (e.round > 1 && m != null) nearest(m.point)?.toString().orEmpty() else "")
            append(cells.joinToString(",")).append('\n')
        }
    }

    companion object {
        const val PASS_M = 0.03f
        const val MIN_SAMPLES = 20

        /** 小さい順に並んだ値の、割合 p の位置の値（nearest-rank） */
        fun percentile(sorted: List<Float>, p: Double): Float =
            sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]

        /** 数フレーム分の位置を軸ごとの中央値で1つにまとめる */
        fun combine(points: List<Vec3>): Pair<Vec3, Float> {
            fun mid(v: List<Float>) = v.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
            val c = Vec3(mid(points.map { it.x }), mid(points.map { it.y }), mid(points.map { it.z }))
            return c to points.maxOf { it.distanceTo(c) }
        }

        fun cm(m: Float): String = String.format(Locale.US, "%.1fcm", m * 100)
        private fun num(v: Float?): String = if (v == null) "" else String.format(Locale.US, "%.4f", v)
    }
}
