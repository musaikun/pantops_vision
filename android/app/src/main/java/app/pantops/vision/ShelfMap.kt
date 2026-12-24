package app.pantops.vision

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** 裏側の地図。[specks] は画面の上の点、それ以外は棚の基準から見た位置（m） */
class MapState(val specks: FloatArray, val things: List<Thing>, val space: List<Vec3>, val eye: Vec3, val forward: Vec3)

class Thing(val at: Vec3, val name: String?, val ignored: Boolean)

/** ARCore が見つけた目印の点をためる。5cm の升ごとに1つだけ残し、増えすぎないようにする */
class SpaceMap {
    private val cells = HashMap<Triple<Int, Int, Int>, Vec3>()
    var points = listOf<Vec3>()
        private set

    fun add(p: Vec3) {
        val cell = Triple(floor(p.x / CELL).toInt(), floor(p.y / CELL).toInt(), floor(p.z / CELL).toInt())
        if (cells.size >= MAX || cells.putIfNew(cell, p)) return
        points = points + p
    }

    fun clear() { cells.clear(); points = emptyList() }

    private fun HashMap<Triple<Int, Int, Int>, Vec3>.putIfNew(k: Triple<Int, Int, Int>, v: Vec3): Boolean {
        if (k in this) return true
        this[k] = v
        return false
    }

    companion object {
        const val CELL = 0.05f
        const val MAX = 3000
    }
}

/** スマホの向きに合わせた地図の上の位置。真ん中がスマホ、x は右、y は上（正面）か前（上から）。範囲の外は null */
class MapSight(private val eye: Vec3, forward: Vec3, private val front: Boolean) {
    private val fx: Float
    private val fz: Float

    init {
        // 傾きは無視して、水平の向きだけを使う
        val n = hypot(forward.x, forward.z)
        fx = if (n < 0.01f) 0f else forward.x / n
        fz = if (n < 0.01f) -1f else forward.z / n
    }

    fun place(p: Vec3): Pair<Float, Float>? {
        val dx = p.x - eye.x; val dz = p.z - eye.z
        val right = -dx * fz + dz * fx; val ahead = dx * fx + dz * fz
        if (!front) return right to ahead
        // 後ろの棚を重ねない
        return if (ahead in 0f..4f) right to p.y - eye.y else null
    }
}

/** 全部が入る広さ（真ん中から端まで。m） */
fun reachOf(places: List<Pair<Float, Float>>) = max(0.5f, places.maxOfOrNull { max(abs(it.first), abs(it.second)) } ?: 0f).coerceAtMost(5f) * 1.1f
