package app.pantops.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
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
import androidx.core.graphics.createBitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 測れたものだけの模型。間取り・物・水平な面・スマホの位置を立体で見せる。なぞると回り、2本の指で広げると寄る。触れると大きく、もう一度触れると小さくなる */
class MapPanel(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var state: MapState? = null
    var inStock: (String?) -> Boolean = { false }
    /** 画面いっぱいに開いたか、戻ったか */
    var onBig: (Boolean) -> Unit = {}
    /** 風景を後ろのカメラの画面に描いてもらう。null なら描かない */
    var onCloud: (CloudView?) -> Unit = {}
    private val painter = ScenePainter()
    private var dots = IntArray(0)
    private var backdrop: Bitmap? = null
    private val whole = RectF()
    private val coarse = Paint()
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

    init { clipToOutline = true; background?.mutate() }

    fun show(s: MapState) {
        state = s
        // 描き直しは控えめに。カメラと認識の速さを優先する
        val now = SystemClock.uptimeMillis()
        if (now - shownMs < if (small == null) 200 else 66) return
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
            onCloud(null)
        }
        // 風景は後ろの画面に描くので、透かしておく
        background?.alpha = if (was == null) 0 else 255
        onBig(was == null)
        return true
    }

    @SuppressLint("ClickableViewAccessibility")   // 触れる操作は performClick を通している
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    /** スマホと近くの物が入るように、中心と広さを少しずつ合わせる */
    private fun aim(s: MapState) {
        val all = (s.things.map { it.at } + s.walls.flatMap { listOf(Vec3(it.x0, it.bottom, it.z0), Vec3(it.x1, it.top, it.z1)) }).filter { it.distanceTo(s.eye) < 6f } + s.eye
        val want = Vec3((all.minOf { it.x } + all.maxOf { it.x }) / 2, (all.minOf { it.y } + all.maxOf { it.y }) / 2, (all.minOf { it.z } + all.maxOf { it.z }) / 2)
        val old = pivot
        fun ease(a: Float, b: Float) = a + (b - a) * if (small == null) 0.22f else 0.08f
        pivot = if (old == null) want else Vec3(ease(old.x, want.x), ease(old.y, want.y), ease(old.z, want.z))
        val wide = (all.maxOf { it.distanceTo(want) } + 0.25f).coerceIn(0.5f, 6f)
        radius = if (old == null) wide else ease(radius, wide)
        // スマホの斜め後ろから見る。少し向きを変えただけでは回さない。大きく見ている間は止める
        val now = headingOf(s.forward) + SIDE
        val was = heading
        if (was == null) heading = now else if (small == null) {
            val off = ((now - was + 3 * PI) % (2 * PI) - PI).toFloat()
            if (abs(off) > 0.8f) heading = was + (off - 0.8f * (if (off > 0) 1 else -1)) * 0.17f
        }
    }

    override fun onDraw(canvas: Canvas) {
        val s = state; val at = pivot; val big = small != null
        val soft = big && s != null && at != null && s.scenery.size > 0
        if (!soft) { canvas.drawColor(BACK); onCloud(null) }
        if (s == null || at == null) return
        view = Orbit(at, (heading ?: 0f) + turn, tilt, radius * 2.7f / zoom)
        scale = min(width, height) / 2f
        if (soft) { onCloud(CloudView(s.scenery, s.sight, view, s.eye, s.real)); onScenery(canvas, s, if (s.real.isEmpty()) emptySet() else s.covered); finish(canvas, s, big); return }
        s.floor?.let { ground(canvas, s, it) }
        if (s.scenery.size > 0) { inScenery(canvas, s); finish(canvas, s, big); return }
        trail(canvas, s)
        val (front, behind) = s.walls.sortedByDescending { far(Vec3((it.x0 + it.x1) / 2, 0f, (it.z0 + it.z1) / 2)) }.partition { between(it, s.eye) }
        behind.forEach { wall(canvas, it, s.floor, false) }
        // 上から見下ろすので、低い面から順に重ね、その間に載っている物を遠い順に描けば前後が合う
        val rest = s.things.sortedByDescending { far(it.at) }.toMutableList()
        for (f in s.surfaces.sortedBy { it.y }) {
            val under = rest.filter { it.at.y < f.y }
            under.forEach { box(canvas, it) }
            rest.removeAll(under.toSet())
            surface(canvas, f)
        }
        rest.forEach { box(canvas, it) }
        front.forEach { wall(canvas, it, s.floor, true) }
        finish(canvas, s, big)
    }

    /** 周りの風景の上に、数えた物を重ねる。風景の陰になっても見えるように、物はいつも上に描く */
    private fun inScenery(canvas: Canvas, s: MapState) {
        val w = (width / DOT).coerceAtLeast(1); val h = (height / DOT).coerceAtLeast(1)
        val b = backdrop?.takeIf { it.width == w && it.height == h } ?: createBitmap(w, h).also { backdrop = it; dots = IntArray(w * h) }
        painter.paint(s.scenery, view, s.eye, w, h, scale / DOT, dots, s.sight)
        b.setPixels(dots, 0, w, 0, 0, w, h)
        whole.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawBitmap(b, null, whole, coarse)
        onScenery(canvas, s)
    }

    /** [covered] は、後ろに実写で見えている物。点だけを付ける */
    private fun onScenery(canvas: Canvas, s: MapState, covered: Set<Int> = emptySet()) {
        trail(canvas, s)
        s.things.sortedByDescending { far(it.at) }.forEach { if (it.id in covered) dot(canvas, it) else box(canvas, it) }
    }

    private fun dot(canvas: Canvas, t: Thing) {
        if (!put(t.at, quad, 0)) return
        fill.color = 0x99000000.toInt()
        canvas.drawCircle(quad[0], quad[1], 6 * dp, fill)
        fill.color = when { t.ignored -> Color.GRAY; inStock(t.name) -> TrackOverlay.GREEN; else -> t.name?.let(TrackOverlay::colorOf) ?: Color.WHITE }
        canvas.drawCircle(quad[0], quad[1], 4 * dp, fill)
    }

    private fun finish(canvas: Canvas, s: MapState, big: Boolean) {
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

    /** 深度で見えた床。部屋の形がそのまま出る */
    private fun ground(canvas: Canvas, s: MapState, y: Float) {
        val h = RoomGrid.CELL + 0.01f
        for (r in s.open) face(canvas, FLOOR, Vec3(r.x0, y, r.z), Vec3(r.x1, y, r.z), Vec3(r.x1, y, r.z + h), Vec3(r.x0, y, r.z + h))
    }

    /** 縦の面。手前にある物は、部屋の中が見えるように透かす */
    private fun wall(canvas: Canvas, w: Wall, floor: Float?, near: Boolean) {
        // 床の近くまで測れていれば、床まで下ろす
        val low = if (floor != null && w.bottom - floor < 0.6f) floor else w.bottom
        val a = Vec3(w.x0, w.top, w.z0); val b = Vec3(w.x1, w.top, w.z1)
        val light = 0.80f + 0.14f * abs(w.x1 - w.x0) / w.length   // 向きで明るさを変え、角を見分けやすくする
        val g = (255 * light).toInt()
        if (!face(canvas, if (near) 0x38FFFFFF else Color.rgb(g, g, g), a, b, Vec3(b.x, low, b.z), Vec3(a.x, low, a.z))) return
        line.color = if (near) 0x99FFFFFF.toInt() else Color.WHITE; line.strokeWidth = (if (small != null) 3f else 2f) * dp
        canvas.drawLine(quad[0], quad[1], quad[2], quad[3], line)
        if (near) canvas.drawLine(quad[4], quad[5], quad[6], quad[7], line)
    }

    /** 見る人とスマホの間をさえぎる側か */
    private fun between(w: Wall, eye: Vec3): Boolean {
        fun side(p: Vec3) = (w.x1 - w.x0) * (p.z - w.z0) - (w.z1 - w.z0) * (p.x - w.x0)
        return side(view.eye) * side(eye) < 0
    }

    /** 歩いた跡。床が分かれば床に、まだならスマホの高さに描く */
    private fun trail(canvas: Canvas, s: MapState) {
        line.color = Color.GRAY; line.strokeWidth = 1.5f * dp; line.pathEffect = dash
        path.rewind()
        var on = false
        for (p in s.path) {
            on = if (!put(Vec3(p.x, s.floor ?: p.y, p.z), quad, 0)) false else { if (on) path.lineTo(quad[0], quad[1]) else path.moveTo(quad[0], quad[1]); true }
        }
        canvas.drawPath(path, line)
        line.pathEffect = null
    }

    private fun surface(canvas: Canvas, f: Surface) {
        for ((down, color) in listOf(0.02f to 0xE6B4B6B9.toInt(), 0f to 0xE6FFFFFF.toInt())) {
            path.rewind()
            f.edge.forEachIndexed { i, p ->
                if (!put(Vec3(p.x, p.y - down, p.z), quad, 0)) return
                if (i == 0) path.moveTo(quad[0], quad[1]) else path.lineTo(quad[0], quad[1])
            }
            path.close()
            fill.color = color
            canvas.drawPath(path, fill)
        }
    }

    private fun box(canvas: Canvas, t: Thing) {
        val c = cornersOf(t); val f = t.facing
        val stocked = !t.ignored && inStock(t.name)
        val base = when {
            t.ignored -> Color.LTGRAY
            stocked -> TrackOverlay.GREEN
            t.photo != null -> t.tint
            else -> t.name?.let(TrackOverlay::colorOf) ?: 0xFFB8C4D0.toInt()
        }
        fun dark(k: Float) = ColorUtils.blendARGB(base, Color.BLACK, k)
        // 輪郭が四角に近い物は、箱のまま描く
        t.outline?.takeIf { areaOf(it) < 0.92f }?.let { solid(canvas, t, c, it, base, stocked); return }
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
        // path には、今描いた手前の面が残っている
        if (stocked) glass(canvas)
    }

    /** 写真の上から、透ける緑で塗る */
    private fun glass(canvas: Canvas) { fill.color = TrackOverlay.GREEN_GLASS; canvas.drawPath(path, fill) }

    /** 輪郭の形を、奥へ行くほど細くしながら重ねて、丸みを出す。裏側は見えないので見当。一番手前に切り抜いた写真を貼る */
    private fun solid(canvas: Canvas, t: Thing, c: List<Vec3>, line: FloatArray, base: Int, stocked: Boolean) {
        val front = depth(view.eye, t.facing) < depth(c[0], t.facing)
        val ring = FloatArray(line.size); val old = FloatArray(line.size)
        for (n in 0..SLICES) {
            val turn = if (front) 1 - n / SLICES.toFloat() else n / SLICES.toFloat()
            val k = 0.55f * sin(1.4f * turn); val thin = cos(1.4f * turn)
            for (i in 0..3) {
                val a = c[i]; val b = c[i + 4]
                // 丸い物とみなし、写した面より奥は半分の厚みまで
                if (!put(Vec3(a.x + (b.x - a.x) * k, a.y + (b.y - a.y) * k, a.z + (b.z - a.z) * k), quad, 2 * i)) return
            }
            if (!matrix.setPolyToPoly(UNIT, 0, quad, 0, 4)) return
            for (i in line.indices) ring[i] = if (i % 2 == 0) 0.5f + (line[i] - 0.5f) * thin else line[i]
            matrix.mapPoints(ring)
            val last = n == SLICES
            // 前の形との間を面でつなぐ。大きな物でも、縁が段にならない
            if (n > 0) {
                path.rewind()
                for (i in line.indices step 2) {
                    val j = (i + 2) % line.size
                    // 向きの違う四角が重なると穴になるので、向きをそろえる
                    val a = (ring[i] - old[i]) * (ring[j + 1] - old[i + 1]) - (ring[i + 1] - old[i + 1]) * (ring[j] - old[i])
                    path.moveTo(old[i], old[i + 1])
                    if (a >= 0) { path.lineTo(ring[i], ring[i + 1]); path.lineTo(ring[j], ring[j + 1]); path.lineTo(old[j], old[j + 1]) }
                    else { path.lineTo(old[j], old[j + 1]); path.lineTo(ring[j], ring[j + 1]); path.lineTo(ring[i], ring[i + 1]) }
                    path.close()
                }
                fill.color = ColorUtils.blendARGB(base, Color.BLACK, 0.15f + 0.3f * turn)
                canvas.drawPath(path, fill)
            }
            ring.copyInto(old)
            path.rewind()
            for (i in ring.indices step 2) if (i == 0) path.moveTo(ring[0], ring[1]) else path.lineTo(ring[i], ring[i + 1])
            path.close()
            fill.color = ColorUtils.blendARGB(base, Color.BLACK, if (last) 0.1f else 0.15f + 0.3f * turn)
            canvas.drawPath(path, fill)
            val photo = t.photo
            if (last && front && photo != null && !t.ignored) {
                val w = photo.width.toFloat(); val h = photo.height.toFloat()
                if (matrix.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, quad, 0, 4)) canvas.drawBitmap(photo, matrix, picture)
                if (stocked) glass(canvas)
            }
        }
    }

    /** スマホの位置と向き、今写っている物への線 */
    private fun sight(canvas: Canvas, s: MapState) {
        val l = FloatArray(4); val e = s.eye; val f = s.forward
        if (!put(e, l, 0)) return
        line.color = 0x992962FF.toInt(); line.strokeWidth = dp
        for (t in s.things) if (t.id in s.seen && put(t.at, l, 2)) canvas.drawLines(l, line)
        line.color = PHONE; line.strokeWidth = 3 * dp
        if (put(Vec3(e.x + f.x * 0.12f, e.y + f.y * 0.12f, e.z + f.z * 0.12f), l, 2)) canvas.drawLines(l, line)
        fill.color = Color.WHITE
        canvas.drawCircle(l[0], l[1], 6.5f * dp, fill)
        fill.color = PHONE
        canvas.drawCircle(l[0], l[1], 5 * dp, fill)
    }

    /** 近くの同じ品目に、まとめて名前と数を付ける。重なるときは手前の1つだけ */
    private fun labels(canvas: Canvas, s: MapState) {
        val groups = sameNames(s.things)
        val taken = ArrayList<RectF>()
        for (g in groups.sortedBy { far(it[0].at) }) {
            val mid = g.minBy { t -> g.sumOf { it.at.distanceTo(t.at).toDouble() } }
            if (!put(Vec3(mid.at.x, mid.at.y + mid.height / 2, mid.at.z), quad, 0)) continue
            val words = if (g.size > 1) resources.getString(R.string.map_count, mid.name, g.size) else mid.name!!
            val half = text.measureText(words) / 2 + 5 * dp
            val r = RectF(quad[0] - half, quad[1] - 20 * dp, quad[0] + half, quad[1] - 3 * dp)
            if (taken.any { RectF.intersects(it, r) }) continue
            taken += r
            fill.color = if (inStock(mid.name)) TrackOverlay.GREEN else TrackOverlay.colorOf(mid.name!!)
            canvas.drawRoundRect(r, 4 * dp, 4 * dp, fill)
            text.color = Color.BLACK
            canvas.drawText(words, quad[0], quad[1] - 8 * dp, text)
        }
    }

    private companion object {
        const val SLICES = 5
        /** 風景の1画素を、画面の何画素で描くか */
        const val DOT = 3
        val UNIT = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        const val TILT = 0.85f
        const val SIDE = 0.55f
        val PHONE = 0xFF2962FF.toInt()
        val BACK = 0xFFC3C6CA.toInt()
        val FLOOR = 0xFFF4F4F5.toInt()
    }
}
