package app.pantops.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 物の並びから推し量った棚。棚そのものは測っていない。
 * [into] は手前から奥への向き（水平）。棚の中の位置は、[into] を向いた人から見た横 u・高さ y・奥行き d で表す
 */
class Rack(val into: Vec3, val left: Float, val right: Float, val front: Float, val top: Float, val boards: List<Float>, val things: List<Thing>) {
    fun point(u: Float, y: Float, d: Float) = Vec3(-into.z * u + into.x * d, y, into.x * u + into.z * d)
}

fun across(p: Vec3, into: Vec3) = -into.z * p.x + into.x * p.z
fun depth(p: Vec3, into: Vec3) = into.x * p.x + into.z * p.z

/** 縦の面に並んだ物を1つの棚にまとめる。どの棚にも入らなかった物も返す */
fun racksOf(things: List<Thing>): Pair<List<Rack>, List<Thing>> {
    val rest = things.toMutableList()
    val racks = ArrayList<Rack>()
    while (rest.size >= MIN_THINGS) {
        val first = bestFace(rest) ?: break
        // 見つけた面に線を合わせ直してから、もう一度拾う。長い棚の端まで入るように
        val into = straighten(first.second, first.first)
        val middle = first.second.map { depth(it.at, into) }.sorted().let { it[it.size / 2] }
        val again = longestRun(rest.filter { faces(it, into) && abs(depth(it.at, into) - middle) < WINDOW / 2 }, into)
        val (dir, mine) = if (again.size >= first.second.size) into to again else first
        racks += build(mine, dir)
        rest.removeAll(mine.toSet())
    }
    return racks to rest
}

private fun faces(t: Thing, into: Vec3) = t.facing.x * into.x + t.facing.z * into.z > 0.4f

/** 奥行きのそろった物が一番多い向き */
private fun bestFace(all: List<Thing>): Pair<Vec3, List<Thing>>? {
    var best: Pair<Vec3, List<Thing>>? = null
    var bestScore = 0f
    for (k in 0 until TURNS) {
        val a = (2 * PI * k / TURNS).toFloat()
        val into = Vec3(sin(a), 0f, -cos(a))
        val sorted = all.filter { faces(it, into) }.map { depth(it.at, into) to it }.sortedBy { it.first }
        var from = 0
        for (to in sorted.indices) {
            while (sorted[to].first - sorted[from].first > WINDOW) from++
            // 端まで広げきった所だけ調べる
            if (to - from + 1 < MIN_THINGS || to + 1 < sorted.size && sorted[to + 1].first - sorted[from].first <= WINDOW) continue
            if (to - from + 2 < bestScore) continue
            val part = sorted.subList(from, to + 1)
            val run = longestRun(part.map { it.second }, into)
            if (run.size < MIN_THINGS) continue
            // 数が同じなら、面がそろっていて、見た向きに近い方
            val mean = run.sumOf { depth(it.at, into).toDouble() } / run.size
            val spread = run.sumOf { abs(depth(it.at, into) - mean) } / run.size
            val toward = run.sumOf { (it.facing.x * into.x + it.facing.z * into.z).toDouble() } / run.size
            val score = run.size + (0.5 * toward - 4 * spread).toFloat()
            if (score > bestScore) { bestScore = score; best = into to run }
        }
    }
    return best
}

/** 横に大きく離れた所で切り、物が一番多いひと続きを残す */
private fun longestRun(part: List<Thing>, into: Vec3): List<Thing> {
    val sorted = part.sortedBy { across(it.at, into) }
    var best = emptyList<Thing>()
    var from = 0
    for (i in sorted.indices) {
        val end = i == sorted.lastIndex || across(sorted[i + 1].at, into) - across(sorted[i].at, into) > GAP
        if (!end) continue
        if (i + 1 - from > best.size) best = sorted.subList(from, i + 1).toList()
        from = i + 1
    }
    return best
}

private fun straighten(mine: List<Thing>, into: Vec3): Vec3 {
    val u = mine.map { across(it.at, into) }; val d = mine.map { depth(it.at, into) }
    // 狭い範囲だけでは、測る誤差で傾いてしまう
    if (u.max() - u.min() < 0.3f) return into
    val mu = u.average(); val md = d.average()
    val slope = (u.indices.sumOf { (u[it] - mu) * (d[it] - md) } / u.sumOf { (it - mu) * (it - mu) }).toFloat()
    val x = into.x + slope * into.z; val z = into.z - slope * into.x
    val n = hypot(x, z)
    return Vec3(x / n, 0f, z / n)
}

private fun build(mine: List<Thing>, into: Vec3): Rack {
    // 底の高さがそろう物を1段とみなす
    val levels = ArrayList<MutableList<Thing>>()
    for (t in mine.sortedBy { it.bottom }) {
        val now = levels.lastOrNull()
        if (now != null && t.bottom - now.last().bottom < 0.05f && t.bottom - now.first().bottom < 0.1f) now += t else levels += mutableListOf(t)
    }
    val boards = ArrayList<Float>()
    val placed = ArrayList<Thing>()
    for (level in levels) {
        val y = level[level.size / 2].bottom
        val stacked = level.count { t -> mine.any { it !== t && abs(it.at.y + it.height / 2 - t.bottom) < 0.03f && abs(across(it.at, into) - across(t.at, into)) < (it.width + t.width) / 3 } }
        // 下の物の上に積んである段には、板を描かない
        if (stacked * 2 <= level.size) boards += y
        level.mapTo(placed) { it.copy(at = Vec3(it.at.x, y + it.height / 2, it.at.z), facing = into) }
    }
    return Rack(
        into, mine.minOf { across(it.at, into) - it.width / 2 } - 0.04f, mine.maxOf { across(it.at, into) + it.width / 2 } + 0.04f,
        mine.map { depth(it.at, into) - it.width / 2 }.sorted()[mine.size / 4] - 0.03f, placed.maxOf { it.at.y + it.height / 2 } + 0.05f, boards, placed,
    )
}

private const val MIN_THINGS = 3
private const val TURNS = 36
private const val WINDOW = 0.26f
private const val GAP = 0.8f
