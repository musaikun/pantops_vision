package app.pantops.vision

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** とらえている物の枠と、その上の名前。カメラの映像は縦横比を保って中央に収まっている前提 */
class TrackOverlay(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var tracks = listOf<Track>()
    private var frameAspect = 3f / 4f   // 幅 ÷ 高さ
    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * dp }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 14 * dp
        isFakeBoldText = true
    }
    private val rect = RectF()

    fun show(tracks: List<Track>, frameAspect: Float) {
        this.tracks = tracks
        this.frameAspect = frameAspect
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = min(height.toFloat(), width / frameAspect)
        val w = h * frameAspect
        val x0 = (width - w) / 2; val y0 = (height - h) / 2
        for (t in tracks) {
            val color = colorOf(t.label)
            line.color = color; fill.color = color
            rect.set(x0 + t.box.left * w, y0 + t.box.top * h, x0 + t.box.right * w, y0 + t.box.bottom * h)
            canvas.drawRoundRect(rect, 6 * dp, 6 * dp, line)
        }
        // 名前は最後に描く。隣の枠に隠れないように
        for (t in tracks) {
            fill.color = colorOf(t.label)
            val tagH = text.textSize + 8 * dp
            val tagW = text.measureText(t.label) + 12 * dp
            val left = (x0 + t.box.left * w).coerceIn(x0, (x0 + w - tagW).coerceAtLeast(x0))
            val top = (y0 + t.box.top * h - tagH).coerceAtLeast(y0)
            rect.set(left, top, left + tagW, top + tagH)
            canvas.drawRoundRect(rect, 4 * dp, 4 * dp, fill)
            canvas.drawText(t.label, left + 6 * dp, top + tagH - 7 * dp, text)
        }
    }

    private fun colorOf(label: String) = COLORS[Math.floorMod(label.hashCode(), COLORS.size)]

    private companion object {
        val COLORS = intArrayOf(0xFF4DD0E1.toInt(), 0xFFFFD54F.toInt(), 0xFFAED581.toInt(), 0xFFFF8A65.toInt(), 0xFFCE93D8.toInt(), 0xFF90CAF9.toInt())
    }
}
