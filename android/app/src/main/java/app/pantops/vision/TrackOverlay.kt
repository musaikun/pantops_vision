package app.pantops.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/** とらえている物の枠と名前。同じ物が並んでいたら1つに囲んで個数を付ける。枠の位置はこの画面に対する割合 */
class TrackOverlay(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var items = listOf<Shown>()
    private var groups = listOf<Group>()
    var onPick: (Shown) -> Unit = {}
    /** 上の一覧に名前が隠れない高さ */
    var labelTop = 0f

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 15 * dp
        isFakeBoldText = true
    }
    private val rect = RectF()

    fun show(items: List<Shown>) {
        this.items = items
        groups = groupNeighbours(items)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        for (g in groups) {
            line.color = colorOf(g)
            if (g.members.size > 1) {
                line.strokeWidth = 1.5f * dp
                line.alpha = 150
                for (m in g.members) canvas.drawRoundRect(place(m, 0f), 5 * dp, 5 * dp, line)
                line.alpha = 255
            }
            line.strokeWidth = 3 * dp
            canvas.drawRoundRect(place(g.box, if (g.members.size > 1) 4 * dp else 0f), 8 * dp, 8 * dp, line)
        }
        // 名前は最後に描く。隣の枠に隠れないように
        for (g in groups) {
            val s = if (g.members.size > 1) "${g.name}　${g.members.size}" else g.name
            fill.color = colorOf(g)
            val h = text.textSize + 9 * dp; val w = text.measureText(s) + 14 * dp
            val left = (g.box.left * width).coerceIn(0f, (width - w).coerceAtLeast(0f))
            val top = (g.box.top * height - h - 2 * dp).coerceAtLeast(labelTop)
            rect.set(left, top, left + w, top + h)
            canvas.drawRoundRect(rect, 5 * dp, 5 * dp, fill)
            canvas.drawText(s, left + 7 * dp, top + h - 8 * dp, text)
        }
    }

    private fun place(b: Box, out: Float): RectF {
        rect.set(b.left * width - out, b.top * height - out, b.right * width + out, b.bottom * height + out)
        return rect
    }

    @SuppressLint("ClickableViewAccessibility")   // 動く物を選ぶ操作なので、押した位置が要る
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x / width; val y = e.y / height
        val hit = items.filter { x in it.box.left..it.box.right && y in it.box.top..it.box.bottom }.minByOrNull { it.box.area }
        // 枠は動くので、指を離したときではなく触れたときの物を選ぶ
        if (e.actionMasked == MotionEvent.ACTION_DOWN && hit != null) onPick(hit)
        return true
    }

    /** 教わった品目は色つき、まだの物は白 */
    private fun colorOf(g: Group) = if (g.known) COLORS[Math.floorMod(g.name.hashCode(), COLORS.size)] else Color.WHITE

    private companion object {
        val COLORS = intArrayOf(0xFF4DD0E1.toInt(), 0xFFFFD54F.toInt(), 0xFFAED581.toInt(), 0xFFFF8A65.toInt(), 0xFFCE93D8.toInt(), 0xFF90CAF9.toInt())
    }
}
