package app.pantops.vision

import android.graphics.Bitmap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 裏側の地図。位置は数え始めの基準から見たもの（m）。測れたものだけを入れる。
 * [surfaces] は ARCore が見つけた水平な面（机・台・棚板など）、[floor] は床の高さ（見つかるまで null）、
 * [walls] と [open] は深度から起こした縦の面と床の広さ、[scenery] は色の付いた周りの風景、[sight] は今見ている範囲、[real] は実写で見せる所、[covered] はそこに写っている物、[seen] は今写っている物、[path] は歩いた跡
 */
class MapState(
    val things: List<Thing>, val surfaces: List<Surface>, val walls: List<Wall>, val open: List<FloorRun>, val floor: Float?, val seen: Set<Int>, val path: List<Vec3>, val eye: Vec3, val forward: Vec3,
    val scenery: Scenery = Scenery.EMPTY, val sight: Sight? = null, val real: List<Patch> = emptyList(), val covered: Set<Int> = emptySet(),
)

/** 水平な面。[edge] はふちの点を順に並べたもの */
class Surface(val y: Float, val edge: List<Vec3>)

/** [tint] は写真のだいたいの色、[outline] は輪郭（枠に対する割合の x, y の並び）。あれば [photo] は切り抜き */
data class Thing(
    val id: Int, val at: Vec3, val width: Float, val height: Float, val facing: Vec3, val name: String?, val ignored: Boolean,
    val photo: Bitmap? = null, val tint: Int = 0, val outline: FloatArray? = null,
) {
    val bottom get() = at.y - height / 2
}

/** 地図を見るカメラ。[pivot] を中心に回る。[yaw] は水平の向き（0 で奥が -z、右回りが正）、[pitch] は見下ろす角度 */
class Orbit(pivot: Vec3, yaw: Float, pitch: Float, distance: Float) {
    private val s = sin(yaw); private val c = cos(yaw); private val sp = sin(pitch); private val cp = cos(pitch)
    val forward = Vec3(s * cp, -sp, -c * cp)
    val right = Vec3(c, 0f, s)
    val up = Vec3(s * sp, cp, -c * sp)
    val eye = Vec3(pivot.x - forward.x * distance, pivot.y - forward.y * distance, pivot.z - forward.z * distance)

    /** 画面の中の位置（真ん中が 0、短い辺の端が ±1、y は下が正）と奥行きを [out] に入れる。後ろなら false */
    fun place(p: Vec3, out: FloatArray) = place(p.x, p.y, p.z, out)

    fun place(px: Float, py: Float, pz: Float, out: FloatArray): Boolean {
        val x = px - eye.x; val y = py - eye.y; val z = pz - eye.z
        val depth = x * forward.x + y * forward.y + z * forward.z
        if (depth < 0.05f) return false
        out[0] = (x * c + z * s) / depth * FOCUS
        out[1] = -(x * s * sp + y * cp - z * c * sp) / depth * FOCUS
        out[2] = depth
        return true
    }

    companion object { const val FOCUS = 2.6f }
}

fun headingOf(forward: Vec3) = level(forward).let { atan2(it.x, -it.z) }

/** 物の箱の角。手前の 左上・右上・右下・左下、奥も同じ順。奥行きは見えないので、幅と高さの小さい方と同じとみなす */
fun cornersOf(t: Thing): List<Vec3> {
    val size = minOf(t.width, t.height); val f = t.facing
    val rx = -f.z * t.width / 2; val rz = f.x * t.width / 2; val up = t.height / 2
    val near = minOf(size / 2, 0.05f)
    return listOf(-near, size - near).flatMap { d ->
        val x = t.at.x + f.x * d; val z = t.at.z + f.z * d
        listOf(Vec3(x - rx, t.at.y + up, z - rz), Vec3(x + rx, t.at.y + up, z + rz), Vec3(x + rx, t.at.y - up, z + rz), Vec3(x - rx, t.at.y - up, z - rz))
    }
}

fun across(p: Vec3, into: Vec3) = -into.z * p.x + into.x * p.z
fun depth(p: Vec3, into: Vec3) = into.x * p.x + into.z * p.z

/** 物の向きは写した向きなので、隣どうしでばらつく。近くの物の平均にそろえる */
fun evened(things: List<Thing>) = things.map { t ->
    val near = things.filter { it.at.distanceTo(t.at) < 0.3f }
    val x = near.sumOf { it.facing.x.toDouble() }.toFloat(); val z = near.sumOf { it.facing.z.toDouble() }.toFloat()
    if (hypot(x, z) < 0.3f * near.size) t else t.copy(facing = level(Vec3(x, 0f, z)))
}

/** 近くにある同じ名前の物をまとめる。名前の無い物は入れない */
fun sameNames(things: List<Thing>): List<List<Thing>> {
    val groups = ArrayList<MutableList<Thing>>()
    for (t in things) if (t.name != null && !t.ignored) {
        val near = groups.filter { g -> g[0].name == t.name && g.any { it.at.distanceTo(t.at) < 0.3f } }
        groups.removeAll(near.toSet())
        groups += near.flatten().toMutableList().also { it += t }
    }
    return groups
}
