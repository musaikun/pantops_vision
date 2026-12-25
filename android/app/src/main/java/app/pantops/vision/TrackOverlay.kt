package app.pantops.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/** とらえている物の枠と品目名。在庫の品目と分かった物は、全体を透ける緑で塗る。名前の分からない物は点だけにする。棚を数える画面では、位置を測っている途中の物を薄い点で出し、数えた物は認識が途切れても枠を残す。同じ物が並んでいたら1つに囲んで個数を付ける。枠の位置はこの画面に対する割合 */
class TrackOverlay(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var items = listOf<Shown>()
    private var groups = listOf<Group>()
    var onPick: (Shown) -> Unit = {}
    var inStock: (String?) -> Boolean = { false }
    /** 上の一覧に名前が隠れない高さ */
    var labelTop = 0f

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 15 * dp
        isFakeBoldText = true
    }
    private val rect = RectF()
    private val path = Path()

    fun show(items: List<Shown>) {
        this.items = items
        groups = groupNeighbours(items)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        for (i in items) if (i.name == null || !i.state.counted) {
            val x = (i.box.left + i.box.right) / 2 * width; val y = (i.box.top + i.box.bottom) / 2 * height
            val r = 6 * dp
            // 数えた物の枠の中に出る途中の点は、同じ物を測り直しているだけなので見せない
            if (i.state == State.MEASURING && items.any { it.state.counted && x / width in it.box.left..it.box.right && y / height in it.box.top..it.box.bottom }) continue
            if (i.state.counted) {
                line.color = Color.WHITE
                line.strokeWidth = 1.5f * dp
                shape(canvas, i, 6 * dp)
            }
            if (i.state != State.MEASURING) {
                fill.color = 0x66000000
                canvas.drawCircle(x, y, r + 3 * dp, fill)
            }
            fill.color = when (i.state) {
                State.MEASURING -> 0x80FFFFFF.toInt()
                State.IGNORED -> Color.GRAY
                else -> i.name?.let(::colorOf) ?: Color.WHITE
            }
            canvas.drawCircle(x, y, r, fill)
        }
        for (g in groups) {
            if (inStock(g.name)) {
                line.color = GREEN; line.strokeWidth = 2 * dp
                fill.color = GREEN_GLASS
                for (m in g.members) { shape(canvas, m, 8 * dp, fill); shape(canvas, m, 8 * dp) }
                continue
            }
            line.color = colorOf(g.name)
            if (g.members.size > 1) {
                line.strokeWidth = 1.5f * dp
                line.alpha = 150
                for (m in g.members) shape(canvas, m, 5 * dp)
                line.alpha = 255
            }
            line.strokeWidth = 3 * dp
            if (g.members.size > 1) canvas.drawRoundRect(place(g.box, 4 * dp), 8 * dp, 8 * dp, line) else shape(canvas, g.members[0], 8 * dp)
        }
        // 名前は最後に描く。隣の枠に隠れないように
        for (g in groups) {
            val s = if (g.members.size > 1) "${g.name}　${g.members.size}" else g.name
            fill.color = if (inStock(g.name)) GREEN else colorOf(g.name)
            val h = text.textSize + 9 * dp; val w = text.measureText(s) + 14 * dp
            val left = (g.box.left * width).coerceIn(0f, (width - w).coerceAtLeast(0f))
            val top = (g.box.top * height - h - 2 * dp).coerceAtLeast(labelTop)
            rect.set(left, top, left + w, top + h)
            canvas.drawRoundRect(rect, 5 * dp, 5 * dp, fill)
            canvas.drawText(s, left + 7 * dp, top + h - 8 * dp, text)
        }
    }

    /** 輪郭が取れていれば輪郭を、まだなら四角を描く */
    private fun shape(canvas: Canvas, i: Shown, round: Float, paint: Paint = line) {
        val o = i.outline ?: run { canvas.drawRoundRect(place(i.box, 0f), round, round, paint); return }
        val b = i.box
        path.rewind()
        for (k in o.indices step 2) {
            val x = (b.left + (b.right - b.left) * o[k]) * width; val y = (b.top + (b.bottom - b.top) * o[k + 1]) * height
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun place(b: Box, out: Float): RectF {
        rect.set(b.left * width - out, b.top * height - out, b.right * width + out, b.bottom * height + out)
        return rect
    }

    @SuppressLint("ClickableViewAccessibility")   // 動く物を選ぶ操作なので、押した位置が要る
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x / width; val y = e.y / height
        fun away(b: Box) = hypot((x - (b.left + b.right) / 2) * width, (y - (b.top + b.bottom) / 2) * height)
        val hit = items.filter { x in it.box.left..it.box.right && y in it.box.top..it.box.bottom }.minByOrNull { it.box.area }
            // 小さな物は指で押しにくいので、点の近くでもよい
            ?: items.minByOrNull { away(it.box) }?.takeIf { away(it.box) < 28 * dp }
        // 枠は動くので、指を離したときではなく触れたときの物を選ぶ
        if (e.actionMasked == MotionEvent.ACTION_DOWN && hit != null) onPick(hit)
        return true
    }

    companion object {
        /** 在庫の品目と分かった印。ほかの物には使わない */
        val GREEN = 0xFF00E676.toInt()
        const val GREEN_GLASS = 0x6600E676

        fun colorOf(name: String) = COLORS[Math.floorMod(name.hashCode(), COLORS.size)]

        private val COLORS = intArrayOf(0xFF4DD0E1.toInt(), 0xFFFFD54F.toInt(), 0xFFF48FB1.toInt(), 0xFFFF8A65.toInt(), 0xFFCE93D8.toInt(), 0xFF90CAF9.toInt())
    }
}
