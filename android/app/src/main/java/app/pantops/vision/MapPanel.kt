package app.pantops.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min
import kotlin.math.floor

/** 裏側の地図を立体で見せる。なぞると回り、2本の指で広げると寄る。触れると大きく、もう一度触れると小さくなる */
class MapPanel(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var state: MapState? = null
    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dots = Paint().apply { strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * dp; color = Color.WHITE; textAlign = Paint.Align.CENTER }
    private val matrix = Matrix()
    private val path = Path()
    private val out = FloatArray(3)
    private var points = FloatArray(0)

    private var small: FrameLayout.LayoutParams? = null
    private var turn = 0f
    private var tilt = 0.45f
    private var zoom = 1f
    private var heldHeading: Float? = null   // 大きく見ている間は、スマホを動かしても地図を回さない
    private var pivot: Vec3? = null
    private var radius = 0.5f

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom = (zoom * d.scaleFactor).coerceIn(0.4f, 6f); invalidate(); return true }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean = performClick()
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            if (b.pointerCount > 1) return true
            turn += dx / (120 * dp)
            tilt = (tilt - dy / (160 * dp)).coerceIn(-0.3f, 1.5f)
            invalidate()
            return true
        }
    })

    fun show(s: MapState) { state = s; invalidate() }

    override fun performClick(): Boolean {
        super.performClick()
        val was = small
        if (was == null) {
            small = layoutParams as FrameLayout.LayoutParams
            heldHeading = state?.let { headingOf(it.forward) } ?: 0f
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        } else {
            small = null; heldHeading = null; turn = 0f; tilt = 0.45f; zoom = 1f
            layoutParams = was
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")   // 触れる操作は performClick を通している
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val s = state ?: return
        val big = small != null
        aim(s)
        val at = pivot ?: return
        if (big) canvas.drawColor(0xEB000000.toInt())   // 後ろのカメラの枠と紛れないように
        val view = Orbit(at, (heldHeading ?: headingOf(s.forward)) + turn, tilt, radius * 1.9f / zoom)
        val cx = width / 2f; val cy = height / 2f; val scale = min(width, height) / 2f
        fun put(p: Vec3, to: FloatArray, i: Int): Boolean {
            if (!view.place(p, out)) return false
            to[i] = cx + out[0] * scale; to[i + 1] = cy + out[1] * scale
            return true
        }

        floor(canvas, s, at, ::put)
        if (points.size < s.space.size * 2) points = FloatArray(s.space.size * 2 + 200)
        var n = 0
        for (p in s.space) if (put(p, points, n)) n += 2
        dots.color = 0xB300E676.toInt()
        dots.strokeWidth = (if (big) 2.5f else 1.5f) * dp
        canvas.drawPoints(points, 0, n, dots)

        val c = FloatArray(16)
        for ((thing, _) in s.things.map { it to if (view.place(it.at, out)) out[2] else -1f }.filter { it.second > 0 }.sortedByDescending { it.second }) {
            if (cornersOf(thing).withIndex().all { (i, p) -> put(p, c, 2 * i) }) box(canvas, thing, c, view, big)
        }
        phone(canvas, s, ::put)
        if (big) canvas.drawText(resources.getString(R.string.map_hint), cx, height - 84 * dp, text)
    }

    /** 物が全部入るように、中心と広さを少しずつ合わせる */
    private fun aim(s: MapState) {
        val all = s.things.map { it.at }
        val want = if (all.isEmpty()) Vec3(s.eye.x + s.forward.x * 0.8f, s.eye.y + s.forward.y * 0.8f, s.eye.z + s.forward.z * 0.8f)
        else Vec3((all.minOf { it.x } + all.maxOf { it.x }) / 2, (all.minOf { it.y } + all.maxOf { it.y }) / 2, (all.minOf { it.z } + all.maxOf { it.z }) / 2)
        val old = pivot
        pivot = if (old == null) want else Vec3(old.x + (want.x - old.x) * 0.1f, old.y + (want.y - old.y) * 0.1f, old.z + (want.z - old.z) * 0.1f)
        val far = (all.maxOfOrNull { it.distanceTo(want) } ?: 0.4f) + 0.15f
        val wide = max(far, min(s.eye.distanceTo(want) * 0.7f, 1.2f)).coerceIn(0.3f, 6f)
        radius += (wide - radius) * (if (old == null) 1f else 0.1f)
    }

    /** いちばん低い物の下に、50cm の升目を敷く */
    private fun floor(canvas: Canvas, s: MapState, at: Vec3, put: (Vec3, FloatArray, Int) -> Boolean) {
        val y = s.things.minOfOrNull { it.at.y - it.height / 2 } ?: (at.y - 0.4f)
        val x0 = floor(at.x / STEP) * STEP; val z0 = floor(at.z / STEP) * STEP
        line.color = 0x5900E676
        line.strokeWidth = dp
        val l = FloatArray(4)
        for (k in -4..5) for (m in -4..4) {
            // 短く分けて引く。後ろへ回り込む所だけ省ける
            if (put(Vec3(x0 + k * STEP, y, z0 + m * STEP), l, 0) && put(Vec3(x0 + k * STEP, y, z0 + (m + 1) * STEP), l, 2)) canvas.drawLines(l, line)
            if (put(Vec3(x0 + m * STEP, y, z0 + k * STEP), l, 0) && put(Vec3(x0 + (m + 1) * STEP, y, z0 + k * STEP), l, 2)) canvas.drawLines(l, line)
        }
    }

    private fun box(canvas: Canvas, t: Thing, c: FloatArray, view: Orbit, big: Boolean) {
        val color = if (t.ignored) Color.GRAY else t.name?.let(TrackOverlay::colorOf) ?: Color.WHITE
        line.color = color
        line.strokeWidth = (if (big) 1.5f else 1f) * dp
        val fromFront = t.facing.x * view.forward.x + t.facing.z * view.forward.z > 0
        fun back() { for (k in 0..3) { val m = (k + 1) % 4; canvas.drawLine(c[8 + 2 * k], c[9 + 2 * k], c[8 + 2 * m], c[9 + 2 * m], line); canvas.drawLine(c[2 * k], c[2 * k + 1], c[8 + 2 * k], c[9 + 2 * k], line) } }
        if (fromFront) back()
        path.rewind()
        path.moveTo(c[0], c[1]); for (k in 1..3) path.lineTo(c[2 * k], c[2 * k + 1]); path.close()
        val photo = t.photo
        if (fromFront && photo != null && !t.ignored) {
            val w = photo.width.toFloat(); val h = photo.height.toFloat()
            if (matrix.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, c, 0, 4)) canvas.drawBitmap(photo, matrix, fill)
        } else {
            fill.color = color; fill.alpha = 70
            canvas.drawPath(path, fill)
            fill.alpha = 255
        }
        canvas.drawPath(path, line)
        if (!fromFront) back()
        if (big && t.name != null && c[2] - c[0] > 36 * dp) canvas.drawText(t.name, (c[0] + c[2]) / 2, min(c[1], c[3]) - 4 * dp, text)
    }

    /** スマホの位置と、向いている方向 */
    private fun phone(canvas: Canvas, s: MapState, put: (Vec3, FloatArray, Int) -> Boolean) {
        val l = FloatArray(4); val e = s.eye; val f = s.forward
        if (!put(e, l, 0)) return
        fill.color = PHONE
        canvas.drawCircle(l[0], l[1], 4 * dp, fill)
        line.color = PHONE; line.strokeWidth = 2 * dp
        if (put(Vec3(e.x + f.x * 0.2f, e.y + f.y * 0.2f, e.z + f.z * 0.2f), l, 2)) canvas.drawLines(l, line)
    }

    private companion object {
        const val STEP = 0.5f
        val PHONE = 0xFFFF5252.toInt()
    }
}
