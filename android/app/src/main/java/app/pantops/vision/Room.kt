package app.pantops.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 縦の面。壁のほか、棚や家具の前面も入る。端から端までと、測れた高さの範囲 */
class Wall(val x0: Float, val z0: Float, val x1: Float, val z1: Float, val bottom: Float, val top: Float) {
    val length get() = hypot(x1 - x0, z1 - z0)
}

/** 縦に詰まっている升 */
class Column(val x: Float, val z: Float, val bottom: Float, val top: Float)

/** 床の升の並び。z の列の、x0 から x1 まで */
class FloorRun(val x0: Float, val x1: Float, val z: Float)

/** [floor] は深度から見た床の高さ */
class Plan(val walls: List<Wall>, val open: List<FloorRun>, val floor: Float?)

/**
 * 深度を何度も重ねて間取りを起こす。床を 10cm の升に分け、升ごとに、物に当たった高さと、光が素通りした回数を数える。
 * 1回の深度は粗いので、何度も当たった所だけを使う。素通りの多い所は、動いた人や測りまちがいとして消える
 */
class RoomGrid {
    private class Cell {
        val hits = ShortArray(BINS)
        var total = 0
        var through = 0
        var x = 0f
        var z = 0f
    }

    private val cells = HashMap<Long, Cell>()

    fun clear() = cells.clear()

    /** [eye] から見て [p] に物の表面があった */
    fun add(eye: Vec3, p: Vec3) {
        val dx = p.x - eye.x; val dz = p.z - eye.z
        val far = hypot(dx, dz)
        // 当たった所の手前までは、何も無い
        val steps = ((far - 0.25f) / CELL).toInt()
        for (k in 1..steps) { val t = k * CELL / far; cell(eye.x + dx * t, eye.z + dz * t)?.let { it.through++ } }
        val bin = floor((p.y + BASE) / CELL).toInt()
        if (bin !in 0 until BINS) return
        val c = cell(p.x, p.z) ?: return
        if (c.hits[bin] < Short.MAX_VALUE) c.hits[bin]++
        c.total++
        c.x += (p.x - c.x) / c.total; c.z += (p.z - c.z) / c.total
    }

    private fun cell(x: Float, z: Float): Cell? {
        val k = key(floor(x / CELL).toInt(), floor(z / CELL).toInt())
        return cells[k] ?: if (cells.size >= MAX) null else Cell().also { cells[k] = it }
    }

    /** 高さが 80cm 以上続けて詰まっている升 */
    fun columns(): List<Column> = cells.values.mapNotNull { c ->
        if (c.total < 12 || c.total * 3 < c.through) return@mapNotNull null
        var best = 0; var bestTop = 0; var from = -1; var last = -9
        for (b in 0 until BINS) if (c.hits[b] >= 2) {
            if (b - last > 3) from = b
            last = b
            if (b - from + 1 > best) { best = b - from + 1; bestTop = b }
        }
        if (best * CELL < TALL) null else Column(c.x, c.z, (bestTop - best + 1) * CELL - BASE, (bestTop + 1) * CELL - BASE)
    }

    /** 光が素通りした升。小さな穴は埋め、飛び出しは削る */
    fun open(): List<FloorRun> {
        val free = cells.filterValues { it.through >= 6 && it.through > it.total }.keys
        val near = HashMap<Long, Int>()
        for (k in free) for (i in -1..1) for (j in -1..1) near.merge(key(xOf(k) + i, zOf(k) + j), 1, Int::plus)
        return near.filterValues { it >= 5 }.keys.groupBy(::zOf).flatMap { (z, row) ->
            val xs = row.map(::xOf).sorted()
            val runs = ArrayList<FloorRun>()
            var from = 0
            for (i in xs.indices) if (i == xs.lastIndex || xs[i + 1] != xs[i] + 1) { runs += FloorRun(xs[from] * CELL, (xs[i] + 1) * CELL, z * CELL); from = i + 1 }
            runs
        }
    }

    /** 広く当たっている一番低い高さ */
    fun floor(): Float? {
        val wide = IntArray(BINS)
        for (c in cells.values) for (b in 0 until BINS) if (c.hits[b] >= 2) wide[b]++
        val b = wide.indices.firstOrNull { wide[it] >= 40 } ?: return null
        return (b + 0.5f) * CELL - BASE
    }

    private fun key(x: Int, z: Int) = (x.toLong() shl 32) or (z.toLong() and 0xffffffffL)
    private fun xOf(k: Long) = (k shr 32).toInt()
    private fun zOf(k: Long) = k.toInt()

    companion object {
        const val CELL = 0.1f
        const val BINS = 60
        /** 数え始めの高さから下へ、どこまで見るか */
        const val BASE = 3f
        const val TALL = 0.8f
        const val MAX = 30000
    }
}

/** 縦に詰まった升を、まっすぐな線にまとめる */
fun wallsOf(columns: List<Column>): List<Wall> {
    val rest = columns.toMutableList()
    val walls = ArrayList<Wall>()
    while (rest.size >= MIN_CELLS && walls.size < 60) {
        val (a, run) = bestLine(rest) ?: break
        val line = fit(run, a)
        walls += line
        // 測る誤差で厚みが出るので、線のまわりもまとめて片付ける
        val nx = -(line.z1 - line.z0) / line.length; val nz = (line.x1 - line.x0) / line.length
        val before = rest.size
        rest.removeAll {
            val along = (it.x - line.x0) * nz - (it.z - line.z0) * nx
            abs((it.x - line.x0) * nx + (it.z - line.z0) * nz) < 0.25f && along > -0.15f && along < line.length + 0.15f
        }
        if (rest.size == before) rest.removeAll(run.toSet())
    }
    return join(square(walls))
}

/** 一番多くの升が並ぶ向き */
private fun bestLine(all: List<Column>): Pair<Float, List<Column>>? {
    var best: Pair<Float, List<Column>>? = null
    for (k in 0 until 60) {
        val a = (PI * k / 60).toFloat(); val c = cos(a); val s = sin(a)
        val sorted = all.map { -s * it.x + c * it.z to it }.sortedBy { it.first }
        var from = 0
        for (to in sorted.indices) {
            while (sorted[to].first - sorted[from].first > 0.16f) from++
            val most = max(MIN_CELLS - 1, best?.second?.size ?: 0)
            if (to - from + 1 <= most) continue
            val part = sorted.subList(from, to + 1).map { it.second }.sortedBy { c * it.x + s * it.z }
            var start = 0
            for (i in part.indices) {
                val here = c * part[i].x + s * part[i].z
                if (i < part.lastIndex && c * part[i + 1].x + s * part[i + 1].z - here < 0.45f) continue
                val long = here - (c * part[start].x + s * part[start].z)
                if (i + 1 - start > max(most, best?.second?.size ?: 0) && long >= 0.5f) best = a to part.subList(start, i + 1).toList()
                start = i + 1
            }
        }
    }
    return best
}

private fun fit(run: List<Column>, angle: Float): Wall {
    val c = cos(angle); val s = sin(angle)
    val u = run.map { c * it.x + s * it.z }; val d = run.map { -s * it.x + c * it.z }
    val mu = u.average().toFloat(); val md = d.average().toFloat()
    val slope = u.indices.sumOf { ((u[it] - mu) * (d[it] - md)).toDouble() }.toFloat() / u.sumOf { ((it - mu) * (it - mu)).toDouble() }.toFloat()
    fun at(v: Float): Pair<Float, Float> { val e = md + slope * (v - mu); return c * v - s * e to s * v + c * e }
    val (x0, z0) = at(u.min()); val (x1, z1) = at(u.max())
    return Wall(x0, z0, x1, z1, run.map { it.bottom }.sorted()[run.size / 5], run.map { it.top }.sorted()[run.size * 4 / 5])
}

/** 部屋はたいてい直角なので、主な向きから 8 度までのずれは測る誤差とみて直す。大きく斜めの壁はそのまま */
private fun square(walls: List<Wall>): List<Wall> {
    if (walls.isEmpty()) return walls
    val quarter = (PI / 2).toFloat()
    // 90度ごとに同じ向きとみなした平均
    val main = kotlin.math.atan2(walls.sumOf { (it.length * sin(4 * angleOf(it))).toDouble() }, walls.sumOf { (it.length * cos(4 * angleOf(it))).toDouble() }).toFloat() / 4
    return walls.map { w ->
        val a = angleOf(w); val to = main + ((a - main) / quarter).roundToInt() * quarter
        if (abs(a - to) > 0.14f) return@map w
        val mx = (w.x0 + w.x1) / 2; val mz = (w.z0 + w.z1) / 2; val h = w.length / 2
        Wall(mx - cos(to) * h, mz - sin(to) * h, mx + cos(to) * h, mz + sin(to) * h, w.bottom, w.top)
    }
}

private fun angleOf(w: Wall) = kotlin.math.atan2(w.z1 - w.z0, w.x1 - w.x0)

/** 角のすき間が 35cm までなら、2本の線が交わる所まで延ばしてつなぐ */
private fun join(walls: List<Wall>): List<Wall> {
    val ends = walls.map { floatArrayOf(it.x0, it.z0, it.x1, it.z1) }
    for (i in walls.indices) for (j in i + 1 until walls.size) {
        val a = walls[i]; val b = walls[j]
        val ax = a.x1 - a.x0; val az = a.z1 - a.z0; val bx = b.x1 - b.x0; val bz = b.z1 - b.z0
        val cross = ax * bz - az * bx
        if (abs(cross) < 0.5f * a.length * b.length) continue
        val t = ((b.x0 - a.x0) * bz - (b.z0 - a.z0) * bx) / cross
        val x = a.x0 + ax * t; val z = a.z0 + az * t
        val p = if (hypot(x - a.x0, z - a.z0) < hypot(x - a.x1, z - a.z1)) 0 else 2
        val q = if (hypot(x - b.x0, z - b.z0) < hypot(x - b.x1, z - b.z1)) 0 else 2
        if (hypot(x - ends[i][p], z - ends[i][p + 1]) > 0.35f || hypot(x - ends[j][q], z - ends[j][q + 1]) > 0.35f) continue
        ends[i][p] = x; ends[i][p + 1] = z; ends[j][q] = x; ends[j][q + 1] = z
    }
    return walls.mapIndexed { i, w -> Wall(ends[i][0], ends[i][1], ends[i][2], ends[i][3], w.bottom, w.top) }
}

/** 水平な面のでこぼこなふちを、ぴったり囲む四角にする。四角から遠い形はそのまま */
fun squared(f: Surface): Surface {
    var best: List<Vec3>? = null; var least = Float.MAX_VALUE
    for (k in 0 until 18) {
        val a = (PI / 2 * k / 18).toFloat(); val c = cos(a); val s = sin(a)
        val u = f.edge.map { c * it.x + s * it.z }; val d = f.edge.map { -s * it.x + c * it.z }
        val area = (u.max() - u.min()) * (d.max() - d.min())
        if (area >= least) continue
        least = area
        best = listOf(u.min() to d.min(), u.max() to d.min(), u.max() to d.max(), u.min() to d.max()).map { (p, q) -> Vec3(c * p - s * q, f.y, s * p + c * q) }
    }
    return if (best != null && areaOf(f.edge) > 0.7f * least) Surface(f.y, best) else f
}

fun areaOf(edge: List<Vec3>): Float = abs(edge.indices.sumOf { i -> val a = edge[i]; val b = edge[(i + 1) % edge.size]; (a.x * b.z - a.z * b.x).toDouble() } / 2).toFloat()

private const val MIN_CELLS = 5
