package app.pantops.vision

import android.media.Image
import com.google.ar.core.Camera
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame as ArFrame
import com.google.ar.core.Pose
import com.google.ar.core.exceptions.DeadlineExceededException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/** 今の映像。まだ来ていなければ null */
fun cameraImage(frame: ArFrame): Image? = ifReady { frame.acquireCameraImage() }

private fun ifReady(get: () -> Image): Image? = try {
    get()
} catch (_: NotYetAvailableException) { null
} catch (_: ResourceExhaustedException) { null
} catch (_: DeadlineExceededException) { null }

/**
 * 深度から間取りと風景を起こす。GL のスレッドでは画素を写し取るだけにし、計算は裏で順番に進める。
 * 映像と枠を滑らかに動かすため。[room] と [scene] は裏のスレッドだけが触る
 */
class Mapper {
    private val worker = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val room = RoomGrid()
    private val scene = Scene()
    @Volatile private var busy = false
    @Volatile private var turn = 0   // 数え直す前に始めた計算を捨てるため
    private var plannedMs = 0L
    private var shownMs = 0L

    @Volatile var plan = EMPTY
        private set
    @Volatile var scenery = Scenery.EMPTY
        private set
    @Volatile var sight: Sight? = null
        private set

    fun clear() {
        turn++
        empty()
        worker.execute { room.clear(); scene.clear(); empty() }
    }

    private fun empty() { plan = EMPTY; scenery = Scenery.EMPTY; sight = null }

    /** 今の深度を足す。GL のスレッドで呼ぶ。前の計算が終わっていなければ何もしない */
    fun scan(frame: ArFrame, camera: Camera, toShelf: Pose, eye: Vec3, nowMs: Long) {
        if (busy) return
        val image = ifReady { frame.acquireDepthImage16Bits() } ?: return
        val lens = camera.textureIntrinsics
        val (fx, fy) = lens.focalLength; val (cx, cy) = lens.principalPoint; val (lw, lh) = lens.imageDimensions
        val pose = toShelf.compose(camera.pose)
        val shot = image.use { d ->
            val photo = cameraImage(frame)
            try { copy(frame, d, photo) } finally { photo?.close() }
        }
        val sx = shot.width / lw.toFloat(); val sy = shot.height / lh.toFloat()
        val mine = turn
        busy = true
        worker.execute {
            try {
                val seen = add(shot, pose, eye, fx * sx, fy * sy, cx * sx, cy * sy)
                if (mine != turn) return@execute
                sight = seen
                if (nowMs - shownMs > SHOW_EVERY_MS) { shownMs = nowMs; scenery = scene.shown() }
                if (nowMs - plannedMs > PLAN_EVERY_MS) { plannedMs = nowMs; plan = Plan(wallsOf(room.columns()), room.open(), room.floor()) }
            } finally { busy = false }
        }
    }

    /** 深度の画像（1画素が mm の数）と、測る点ごとの色 */
    private class Shot(val width: Int, val height: Int, val mm: ShortArray, val step: Int, val colors: IntArray?)

    private fun copy(frame: ArFrame, depth: Image, photo: Image?): Shot {
        val w = depth.width; val h = depth.height; val step = max(2, w / 40)
        val plane = depth.planes[0]; val from = plane.buffer.order(ByteOrder.nativeOrder())
        val mm = ShortArray(w * h) { from.getShort(it / w * plane.rowStride + it % w * plane.pixelStride) }
        if (photo == null) return Shot(w, h, mm, step, null)
        // 深度の画素が、映像のどこにあたるか
        val m = FloatArray(6)
        frame.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f), Coordinates2d.IMAGE_PIXELS, m)
        fun value(p: Image.Plane, x: Int, y: Int) = p.buffer.get(y * p.rowStride + x * p.pixelStride).toInt() and 255
        val (py, pu, pv) = photo.planes
        val columns = w / step
        return Shot(w, h, mm, step, IntArray(columns * (h / step)) {
            val a = (it % columns * step + step / 2 + 0.5f) / w; val b = (it / columns * step + step / 2 + 0.5f) / h
            val x = (m[0] + (m[2] - m[0]) * a + (m[4] - m[0]) * b).toInt().coerceIn(0, photo.width - 1)
            val y = (m[1] + (m[3] - m[1]) * a + (m[5] - m[1]) * b).toInt().coerceIn(0, photo.height - 1)
            rgbOf(value(py, x, y), value(pu, x / 2, y / 2), value(pv, x / 2, y / 2))
        })
    }

    private fun add(s: Shot, pose: Pose, eye: Vec3, fx: Float, fy: Float, cx: Float, cy: Float): Sight {
        fun at(u: Int, v: Int) = (s.mm[v * s.width + u].toInt() and 0xffff) / 1000f
        val columns = s.width / s.step; val rows = s.height / s.step
        val depths = FloatArray(columns * rows)
        for (r in 0 until rows) for (c in 0 until columns) {
            val u = c * s.step + s.step / 2; val v = r * s.step + s.step / 2
            val d = at(u, v)
            depths[r * columns + c] = d
            if (d !in 0.4f..FAR || u + 2 >= s.width || v + 2 >= s.height) continue
            // 物のふちは、手前と奥の間の、何も無い所の値になる
            if (abs(at(u + 2, v) - d) > 0.04f * d || abs(at(u, v + 2) - d) > 0.04f * d) continue
            val p = vec(pose.transformPoint(floatArrayOf((u - cx) / fx * d, (cy - v) / fy * d, -d)))
            room.add(eye, p)
            s.colors?.let { scene.add(eye, p, it[r * columns + c]) }
        }
        return Sight(eye, vec(pose.xAxis), vec(pose.yAxis), vec(pose.zAxis), fx, fy, cx, cy, s.step, columns, rows, depths, FAR)
    }

    private fun vec(p: FloatArray) = Vec3(p[0], p[1], p[2])

    private companion object {
        /** 壁の計算。部屋が広がるほど重い */
        const val PLAN_EVERY_MS = 3000L
        const val SHOW_EVERY_MS = 700L
        /** 深度を使う距離。遠いほど粗くなる */
        const val FAR = 4.5f
        val EMPTY = Plan(emptyList(), emptyList(), null)
    }
}
