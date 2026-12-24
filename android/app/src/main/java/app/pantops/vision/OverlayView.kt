package app.pantops.vision

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** 中央の＋と、記録した位置の印 */
class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    var marks: List<ScreenMark> = emptyList()
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = Color.WHITE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0, 200, 120) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 14 * d; textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    override fun onDraw(canvas: Canvas) {
        for (m in marks) {
            canvas.drawCircle(m.x, m.y, 4 * d, dot)
            canvas.drawText(m.number.toString(), m.x, m.y - 8 * d, text)
        }
        // 目印が隠れないよう、中央は空けておく
        val cx = width / 2f; val cy = height / 2f; val near = 4 * d; val far = 20 * d
        canvas.drawLine(cx - far, cy, cx - near, cy, line)
        canvas.drawLine(cx + near, cy, cx + far, cy, line)
        canvas.drawLine(cx, cy - far, cx, cy - near, line)
        canvas.drawLine(cx, cy + near, cx, cy + far, line)
    }
}
