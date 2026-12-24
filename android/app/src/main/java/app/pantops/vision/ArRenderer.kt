package app.pantops.vision

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import com.google.ar.core.Anchor
import com.google.ar.core.Camera
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

data class ScreenMark(val number: Int, val x: Float, val y: Float)

/** 1フレームの様子。distance は中央の＋の先までの距離（取れなければ null） */
data class FrameState(val tracking: Boolean, val reason: TrackingFailureReason, val anchorLost: Boolean, val distance: Float?, val marks: List<ScreenMark>)

/**
 * ARCore を1フレームずつ進め、映像を描き、中央の＋の先の位置を採る。
 * 位置は棚の近くに1つだけ置くアンカーから見た座標で返す（ARCore が空間を補正しても、互いの位置が崩れにくい）。
 */
class ArRenderer(
    private val rotation: () -> Int,
    private val onFrame: (FrameState) -> Unit,
    private val onSample: (Measurement?) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var session: Session? = null
    /** 画面に出す印（番号と、アンカーから見た位置） */
    @Volatile var marks: Map<Int, Vec3> = emptyMap()
    @Volatile private var requested = false

    // ここから下は GL のスレッドだけが触る
    private var background: CameraBackground? = null
    private var width = 1
    private var height = 1
    private var anchor: Anchor? = null
    private var anchorIsNew = false
    private var framesLeft = 0
    private val points = mutableListOf<Vec3>()
    private val distances = mutableListOf<Float>()
    private val kinds = mutableListOf<String>()
    private var lastTimestamp = 0L

    fun requestSample() { requested = true }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background = CameraBackground()
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val s = session ?: return
        val bg = background ?: return
        try {
            s.setCameraTextureName(bg.textureId)
            s.setDisplayGeometry(rotation(), width, height)
            val frame = s.update()
            bg.draw(frame)
            if (frame.timestamp == lastTimestamp) return   // 同じ画像を2回数えない
            lastTimestamp = frame.timestamp
            step(s, frame)
        } catch (_: SessionPausedException) {
            // 画面を閉じる途中
        } catch (e: CameraNotAvailableException) {
            Log.w("Vision", "カメラが使えない", e)
        }
    }

    private fun step(s: Session, frame: Frame) {
        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val hit = if (tracking) centerHit(frame) else null
        sample(s, tracking, hit)
        val a = anchor
        onFrame(FrameState(tracking, camera.trackingFailureReason, a?.trackingState == TrackingState.STOPPED,
            hit?.distance, if (tracking && a != null) project(camera, a) else emptyList()))
    }

    /** 深度か特徴点だけを使う。面は缶の後ろの壁や棚板を拾うので使わない */
    private fun centerHit(frame: Frame): HitResult? {
        val hits = frame.hitTest(width / 2f, height / 2f)
        return hits.firstOrNull { it.trackable is DepthPoint } ?: hits.firstOrNull { it.trackable is Point }
    }

    private fun sample(s: Session, tracking: Boolean, hit: HitResult?) {
        if (requested) {
            requested = false
            framesLeft = SAMPLE_FRAMES
            points.clear(); distances.clear(); kinds.clear()
        }
        if (framesLeft == 0) return
        framesLeft--
        if (tracking && hit != null) {
            val a = anchor ?: s.createAnchor(hit.hitPose).also { anchor = it; anchorIsNew = true }
            if (a.trackingState == TrackingState.TRACKING) {
                val p = a.pose.inverse().transformPoint(hit.hitPose.translation)
                points += Vec3(p[0], p[1], p[2])
                distances += hit.distance
                kinds += if (hit.trackable is DepthPoint) "DEPTH" else "POINT"
            }
        }
        if (framesLeft > 0) return
        if (points.size < MIN_POINTS) {
            // 最初の1件が取れなかったら、基準も置き直す
            if (anchorIsNew) { anchor?.detach(); anchor = null; anchorIsNew = false }
            onSample(null)
            return
        }
        anchorIsNew = false
        val (center, spread) = Experiment.combine(points)
        onSample(Measurement(center, distances.average().toFloat(), spread, kinds.distinct().sorted().joinToString("+")))
    }

    private fun project(camera: Camera, a: Anchor): List<ScreenMark> {
        val shown = marks
        if (shown.isEmpty() || a.trackingState != TrackingState.TRACKING) return emptyList()
        val view = FloatArray(16); val proj = FloatArray(16); val vp = FloatArray(16); val clip = FloatArray(4)
        camera.getViewMatrix(view, 0)
        camera.getProjectionMatrix(proj, 0, 0.05f, 20f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        return shown.mapNotNull { (n, p) ->
            val w = a.pose.transformPoint(floatArrayOf(p.x, p.y, p.z))
            Matrix.multiplyMV(clip, 0, vp, 0, floatArrayOf(w[0], w[1], w[2], 1f), 0)
            if (clip[3] <= 0f) null
            else ScreenMark(n, (clip[0] / clip[3] + 1) / 2 * width, (1 - clip[1] / clip[3]) / 2 * height)
        }
    }

    private companion object {
        const val SAMPLE_FRAMES = 10
        const val MIN_POINTS = 5
    }
}
