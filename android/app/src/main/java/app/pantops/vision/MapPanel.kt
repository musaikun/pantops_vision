package app.pantops.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 店の模型。棚と物、スマホを持った人を立体で見せる。なぞると回り、2本の指で広げると寄る。触れると大きく、もう一度触れると小さくなる */
class MapPanel(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var state: MapState? = null
    private var shownMs = 0L
    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val dash = DashPathEffect(floatArrayOf(6 * dp, 5 * dp), 0f)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * dp; textAlign = Paint.Align.CENTER }
    private val matrix = Matrix()
    private val path = Path()
    private val out = FloatArray(3)
    private val quad = FloatArray(8)

    private var small: FrameLayout.LayoutParams? = null
    private var turn = 0f
    private var tilt = TILT
    private var zoom = 1f
    private var heading: Float? = null
    private var pivot: Vec3? = null
    private var radius = 1f
    private var view = Orbit(Vec3(0f, 0f, 0f), 0f, TILT, 1f)
    private var scale = 1f

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom = (zoom * d.scaleFactor).coerceIn(0.4f, 6f); invalidate(); return true }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean = performClick()
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            if (b.pointerCount > 1) return true
            turn += dx / (120 * dp)
            tilt = (tilt - dy / (160 * dp)).coerceIn(0.1f, 1.5f)
            invalidate()
            return true
        }
    })

    init { clipToOutline = true }

    fun show(s: MapState) {
        state = s
        // 描き直しは控えめに。カメラと認識の速さを優先する
        val now = SystemClock.uptimeMillis()
        if (now - shownMs < 66) return
        shownMs = now
        aim(s)
        invalidate()
    }

    /** 数え直すとき。次に場所が決まるまで隠しておく */
    fun clear() {
        if (small != null) performClick()
        state = null; pivot = null; heading = null
        visibility = GONE
    }

    override fun performClick(): Boolean {
        super.performClick()
        val was = small
        if (was == null) {
            small = layoutParams as FrameLayout.LayoutParams
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        } else {
            small = null; turn = 0f; tilt = TILT; zoom = 1f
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

    /** 人と近くの棚が入るように、中心と広さを少しずつ合わせる */
    private fun aim(s: MapState) {
        val body = Vec3(s.eye.x, s.floor + 0.8f, s.eye.z)
        val all = (s.racks.flatMap { it.things } + s.loose).map { it.at }.filter { it.distanceTo(s.eye) < 5f } + body
        val want = Vec3((all.minOf { it.x } + all.maxOf { it.x }) / 2, s.floor + 0.75f, (all.minOf { it.z } + all.maxOf { it.z }) / 2)
        val old = pivot
        fun ease(a: Float, b: Float) = a + (b - a) * 0.08f
        pivot = if (old == null) want else Vec3(ease(old.x, want.x), ease(old.y, want.y), ease(old.z, want.z))
        val wide = (all.maxOf { it.distanceTo(want) } + 0.4f).coerceIn(1.2f, 5f)
        radius = if (old == null) wide else ease(radius, wide)
        // 人の斜め後ろから見る。少し向きを変えただけでは回さない。大きく見ている間は止める
        val now = headingOf(s.forward) + SIDE
        val was = heading
        if (was == null) heading = now else if (small == null) {
            val off = ((now - was + 3 * PI) % (2 * PI) - PI).toFloat()
            if (abs(off) > 0.8f) heading = was + (off - 0.8f * (if (off > 0) 1 else -1)) * 0.06f
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(BACK)
        val s = state ?: return
        val at = pivot ?: return
        val big = small != null
        view = Orbit(at, (heading ?: 0f) + turn, tilt, radius * 2.7f / zoom)
        scale = min(width, height) / 2f
        ground(canvas, s)
        val parts = ArrayList<Pair<Float, () -> Unit>>()
        for (r in s.racks) parts += far(r.point((r.left + r.right) / 2, at.y, r.front + DEEP / 2)) to { rack(canvas, r, s.floor) }
        for (t in s.loose) parts += far(t.at) to { box(canvas, t) }
        parts += far(Vec3(s.eye.x, at.y, s.eye.z)) to { person(canvas, s) }
        parts.sortByDescending { it.first }
        parts.forEach { it.second() }
        sight(canvas, s)
        if (big) {
            labels(canvas, s)
            text.color = Color.DKGRAY
            canvas.drawText(resources.getString(R.string.map_hint), width / 2f, height - 84 * dp, text)
        }
    }

    /** 高さをそろえて比べる、見る人からの遠さ */
    private fun far(p: Vec3): Float { val dx = p.x - view.eye.x; val dz = p.z - view.eye.z; return dx * dx + dz * dz }

    private fun put(p: Vec3, to: FloatArray, i: Int): Boolean {
        if (!view.place(p, out)) return false
        to[i] = width / 2f + out[0] * scale; to[i + 1] = height / 2f + out[1] * scale
        return true
    }

    private fun face(canvas: Canvas, color: Int, a: Vec3, b: Vec3, c: Vec3, d: Vec3): Boolean {
        if (!(put(a, quad, 0) && put(b, quad, 2) && put(c, quad, 4) && put(d, quad, 6))) return false
        path.rewind()
        path.moveTo(quad[0], quad[1]); for (k in 1..3) path.lineTo(quad[2 * k], quad[2 * k + 1]); path.close()
        fill.color = color
        canvas.drawPath(path, fill)
        return true
    }

    private fun ground(canvas: Canvas, s: MapState) {
        val y = s.floor
        val all = s.racks.flatMap { r -> listOf(r.point(r.left, y, r.front), r.point(r.right, y, r.front), r.point(r.left, y, r.front + DEEP), r.point(r.right, y, r.front + DEEP)) } +
            s.loose.map { it.at } + s.path + s.eye
        val x0 = all.minOf { it.x } - 0.7f; val x1 = all.maxOf { it.x } + 0.7f; val z0 = all.minOf { it.z } - 0.7f; val z1 = all.maxOf { it.z } + 0.7f
        // カメラの後ろへ回る所だけ省けるように、分けて塗る
        val n = 8
        for (i in 0 until n) for (j in 0 until n) {
            val a = x0 + (x1 - x0) * i / n; val b = x0 + (x1 - x0) * (i + 1) / n + 0.01f; val c = z0 + (z1 - z0) * j / n; val d = z0 + (z1 - z0) * (j + 1) / n + 0.01f
            face(canvas, FLOOR, Vec3(a, y, c), Vec3(b, y, c), Vec3(b, y, d), Vec3(a, y, d))
        }
        for (r in s.racks) for (k in 1..3) {
            val m = 0.05f * k
            face(canvas, 0x0F000000, r.point(r.left - m, y, r.front - m), r.point(r.right + m, y, r.front - m), r.point(r.right + m, y, r.front + DEEP + m), r.point(r.left - m, y, r.front + DEEP + m))
        }
        line.color = Color.GRAY; line.strokeWidth = 1.5f * dp; line.pathEffect = dash
        path.rewind()
        var on = false
        for (p in s.path) {
            on = if (!put(Vec3(p.x, y, p.z), quad, 0)) false else { if (on) path.lineTo(quad[0], quad[1]) else path.moveTo(quad[0], quad[1]); true }
        }
        canvas.drawPath(path, line)
        line.pathEffect = null
    }

    /** 奥の物から順に重ねる。前から見るときは背板が先、後ろから見るときは背板が後 */
    private fun rack(canvas: Canvas, r: Rack, floor: Float) {
        val u = across(view.eye, r.into); val d = depth(view.eye, r.into)
        val back = r.front + DEEP
        val inFront = d < back
        val shelves = r.boards.size > 1
        // 下の段が床に近いときだけ、床まで伸ばす。壁の棚は浮かせておく
        val low = (r.boards.minOrNull() ?: floor).let { if (it - floor < 0.7f) floor else it - THICK }
        fun panel() {
            // 手前にある棚は透かして、中と向こう側を見せる
            face(canvas, if (inFront) shade(0.93f) else 0x66EDEDED, r.point(r.left, r.top, back), r.point(r.right, r.top, back), r.point(r.right, low, back), r.point(r.left, low, back))
        }
        fun side(at: Float) = face(canvas, shade(0.86f), r.point(at, r.top, r.front), r.point(at, r.top, back), r.point(at, low, back), r.point(at, low, r.front))
        if (shelves) {
            if (inFront) panel()
            if (u > r.left) side(r.left)
            if (u < r.right) side(r.right)
        }
        val boards = r.boards.sorted()
        val rest = r.things.sortedByDescending { far(it.at) }
        fun things(from: Float, to: Float) = rest.filter { it.bottom >= from - 0.001f && it.bottom < to - 0.001f }.sortedBy { (it.bottom * 50).toInt() }.forEach { box(canvas, it) }
        things(-1e6f, boards.firstOrNull() ?: 1e6f)
        boards.forEachIndexed { i, y ->
            face(canvas, shade(1f), r.point(r.left, y, r.front), r.point(r.right, y, r.front), r.point(r.right, y, back), r.point(r.left, y, back))
            val edge = if (inFront) r.front else back
            face(canvas, shade(0.8f), r.point(r.left, y, edge), r.point(r.right, y, edge), r.point(r.right, y - THICK, edge), r.point(r.left, y - THICK, edge))
            things(y, boards.getOrElse(i + 1) { 1e6f })
        }
        if (!shelves) return
        if (u <= r.left) side(r.left)
        if (u >= r.right) side(r.right)
        if (!inFront) panel()
    }

    private fun shade(k: Float) = (255 * k).toInt().let { Color.rgb(it, it, it) }

    private fun box(canvas: Canvas, t: Thing) {
        val c = cornersOf(t); val f = t.facing
        val base = when {
            t.ignored -> Color.LTGRAY
            t.photo != null -> t.tint
            else -> t.name?.let(TrackOverlay::colorOf) ?: 0xFFB8C4D0.toInt()
        }
        fun dark(k: Float) = ColorUtils.blendARGB(base, Color.BLACK, k)
        val u = across(view.eye, f); val d = depth(view.eye, f)
        if (view.eye.y > c[0].y) face(canvas, ColorUtils.blendARGB(base, Color.WHITE, 0.25f), c[0], c[1], c[5], c[4])
        if (u < across(c[0], f)) face(canvas, dark(0.2f), c[0], c[4], c[7], c[3])
        if (u > across(c[1], f)) face(canvas, dark(0.2f), c[1], c[5], c[6], c[2])
        if (d > depth(c[4], f)) face(canvas, dark(0.3f), c[4], c[5], c[6], c[7])
        if (d >= depth(c[0], f) || !face(canvas, base, c[0], c[1], c[2], c[3])) return
        val photo = t.photo ?: return
        if (t.ignored) return
        val w = photo.width.toFloat(); val h = photo.height.toFloat()
        if (matrix.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, quad, 0, 4)) canvas.drawBitmap(photo, matrix, picture)
    }

    /** スマホを持った人。スマホの位置と向きは測った値、体は飾り */
    private fun person(canvas: Canvas, s: MapState) {
        val f = level(s.forward); val y = s.floor
        val rx = -f.z; val rz = f.x
        fun p(side: Float, up: Float, ahead: Float) = Vec3(s.eye.x + f.x * (ahead - 0.4f) + rx * side, y + up, s.eye.z + f.z * (ahead - 0.4f) + rz * side)
        for (k in 1..4) {
            path.rewind()
            var ok = true
            for (a in 0 until 16) {
                val t = 2 * PI.toFloat() * a / 16
                ok = ok && put(p(0.09f * k * cos(t), 0f, 0.09f * k * sin(t)), quad, 0)
                if (a == 0) path.moveTo(quad[0], quad[1]) else path.lineTo(quad[0], quad[1])
            }
            fill.color = 0x16000000
            if (ok) canvas.drawPath(path, fill)
        }
        // 太さのある線を、だんだん細く明るくして重ね、丸みを出す
        fun body(limbs: List<Triple<Vec3, Vec3, Float>>) {
            for (k in 0..3) for ((a, b, wide) in limbs) {
                if (!put(a, quad, 0) || !put(b, quad, 2)) continue
                val px = wide / out[2] * Orbit.FOCUS * scale
                line.color = shade(0.58f + 0.04f * k); line.strokeWidth = px * (1 - 0.22f * k)
                canvas.drawLine(quad[0] - px * 0.05f * k, quad[1], quad[2] - px * 0.05f * k, quad[3], line)
            }
        }
        val hand = s.eye
        val arms = listOf(
            Triple(p(0.19f, 1.34f, 0f), p(0.23f, 1.12f, 0.12f), 0.09f), Triple(p(0.23f, 1.12f, 0.12f), hand, 0.07f),
            Triple(p(-0.19f, 1.34f, 0f), p(-0.22f, 1.08f, 0f), 0.09f), Triple(p(-0.22f, 1.08f, 0f), p(-0.21f, 0.85f, 0.04f), 0.07f),
        )
        val trunk = listOf(
            Triple(p(0.09f, 0.88f, 0f), p(0.1f, 0.05f, 0.03f), 0.15f), Triple(p(-0.09f, 0.88f, 0f), p(-0.1f, 0.05f, -0.03f), 0.15f),
            Triple(p(-0.07f, 1.3f, 0f), p(-0.056f, 0.9f, 0f), 0.24f), Triple(p(0.07f, 1.3f, 0f), p(0.056f, 0.9f, 0f), 0.24f),
            Triple(p(0f, 1.45f, 0f), p(0f, 1.35f, 0f), 0.1f), Triple(p(0f, 1.6f, 0.01f), p(0f, 1.56f, 0.02f), 0.2f),
        )
        val fromBack = view.forward.x * f.x + view.forward.z * f.z > 0
        if (fromBack) phone(canvas, s)
        body(if (fromBack) arms + trunk else trunk + arms)
        if (!fromBack) phone(canvas, s)
    }

    private fun phone(canvas: Canvas, s: MapState) {
        val f = level(s.forward); val e = s.eye; val x = -f.z * 0.04f; val z = f.x * 0.04f
        face(canvas, 0xFF202124.toInt(), Vec3(e.x - x, e.y + 0.08f, e.z - z), Vec3(e.x + x, e.y + 0.08f, e.z + z), Vec3(e.x + x, e.y - 0.08f, e.z + z), Vec3(e.x - x, e.y - 0.08f, e.z - z))
    }

    /** スマホから、今写っている物への線 */
    private fun sight(canvas: Canvas, s: MapState) {
        val l = FloatArray(4)
        if (!put(s.eye, l, 0)) return
        line.color = 0x992962FF.toInt(); line.strokeWidth = dp
        for (t in s.racks.flatMap { it.things } + s.loose) if (t.id in s.seen && put(t.at, l, 2)) canvas.drawLines(l, line)
    }

    /** 同じ段に並ぶ同じ品目に、まとめて名前と数を付ける。重なるときは手前の1つだけ */
    private fun labels(canvas: Canvas, s: MapState) {
        val groups = s.racks.filter { depth(view.eye, it.into) < it.front }.flatMap { r -> r.things.filter { it.name != null && !it.ignored }.groupBy { it.name to (it.bottom * 100).toInt() }.values } +
            s.loose.filter { it.name != null && !it.ignored }.map { listOf(it) }
        val taken = ArrayList<RectF>()
        for (g in groups.sortedBy { far(it[0].at) }) {
            val mid = g.minBy { t -> g.sumOf { it.at.distanceTo(t.at).toDouble() } }
            if (!put(Vec3(mid.at.x, mid.at.y + mid.height / 2, mid.at.z), quad, 0)) continue
            val words = if (g.size > 1) resources.getString(R.string.map_count, mid.name, g.size) else mid.name!!
            val half = text.measureText(words) / 2 + 5 * dp
            val r = RectF(quad[0] - half, quad[1] - 20 * dp, quad[0] + half, quad[1] - 3 * dp)
            if (taken.any { RectF.intersects(it, r) }) continue
            taken += r
            fill.color = TrackOverlay.colorOf(mid.name!!)
            canvas.drawRoundRect(r, 4 * dp, 4 * dp, fill)
            text.color = Color.BLACK
            canvas.drawText(words, quad[0], quad[1] - 8 * dp, text)
        }
    }

    private companion object {
        const val TILT = 0.55f
        const val SIDE = 0.55f
        /** 棚の奥行きは見えないので、よくある大きさにしておく */
        const val DEEP = 0.4f
        const val THICK = 0.03f
        val BACK = 0xFFD5D6D8.toInt()
        val FLOOR = 0xFFF4F4F5.toInt()
    }
}
