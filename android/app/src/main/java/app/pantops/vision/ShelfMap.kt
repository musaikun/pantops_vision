package app.pantops.vision

import android.graphics.Bitmap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** 裏側の地図。位置は棚の基準から見たもの（m）。[seen] は今写っている物、[path] は歩いた跡、[floor] は床の高さ */
class MapState(
    val racks: List<Rack>, val loose: List<Thing>, val seen: Set<Int>, val path: List<Vec3>, val floor: Float, val eye: Vec3, val forward: Vec3,
)

/** [tint] は写真のだいたいの色 */
data class Thing(
    val id: Int, val at: Vec3, val width: Float, val height: Float, val facing: Vec3, val name: String?, val ignored: Boolean,
    val photo: Bitmap? = null, val tint: Int = 0,
) {
    val bottom get() = at.y - height / 2
}

/** 地図を見るカメラ。[pivot] を中心に回る。[yaw] は水平の向き（0 で奥が -z、右回りが正）、[pitch] は見下ろす角度 */
class Orbit(pivot: Vec3, yaw: Float, pitch: Float, distance: Float) {
    private val s = sin(yaw); private val c = cos(yaw); private val sp = sin(pitch); private val cp = cos(pitch)
    val forward = Vec3(s * cp, -sp, -c * cp)
    val eye = Vec3(pivot.x - forward.x * distance, pivot.y - forward.y * distance, pivot.z - forward.z * distance)

    /** 画面の中の位置（真ん中が 0、短い辺の端が ±1、y は下が正）と奥行きを [out] に入れる。後ろなら false */
    fun place(p: Vec3, out: FloatArray): Boolean {
        val x = p.x - eye.x; val y = p.y - eye.y; val z = p.z - eye.z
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
