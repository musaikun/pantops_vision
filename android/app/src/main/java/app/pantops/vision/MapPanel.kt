package app.pantops.vision

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** 裏側の地図の小窓。触れると、正面から見た図と上から見た図を切り替える */
class MapPanel(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var state: MapState? = null
    private var front = true
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * dp }

    init { setOnClickListener { front = !front; invalidate() } }

    fun show(s: MapState) { state = s; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val s = state ?: return
        val sight = MapSight(s.eye, s.forward, front)
        val things = s.things.mapNotNull { t -> sight.place(t.at)?.let { t to it } }
        val reach = reachOf(things.map { it.second })
        val mid = width / 2f; val scale = mid / reach
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        paint.color = 0x99FFFF00.toInt()
        for (p in s.space) sight.place(p)?.let { (x, y) -> canvas.drawCircle(mid + x * scale, mid - y * scale, dp, paint) }
        for ((t, at) in things) {
            paint.color = if (t.ignored) Color.GRAY else t.name?.let(TrackOverlay::colorOf) ?: Color.WHITE
            canvas.drawCircle(mid + at.first * scale, mid - at.second * scale, 4 * dp, paint)
        }
        paint.color = Color.RED
        canvas.drawCircle(mid, mid, 3 * dp, paint)
        canvas.restore()
        paint.color = Color.WHITE
        canvas.drawText(resources.getString(if (front) R.string.map_front else R.string.map_top, reach * 2), 8 * dp, height - 8 * dp, paint)
    }
}
