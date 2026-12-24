package app.pantops.vision

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** 画像に対する割合（0〜1）で表した枠 */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val area get() = max(0f, right - left) * max(0f, bottom - top)

    fun iou(o: Box): Float {
        val w = min(right, o.right) - max(left, o.left)
        val h = min(bottom, o.bottom) - max(top, o.top)
        if (w <= 0 || h <= 0) return 0f
        val inter = w * h
        return inter / (area + o.area - inter)
    }
}

data class Detection(val label: String, val score: Float, val box: Box)

/** RF-DETR の入出力の形と、数字の並びから枠への変換（端末に依らない計算だけ） */
object RfDetr {
    const val SIZE = 384
    const val PROPOSALS = 576
    const val QUERIES = 300
    const val CLASSES = 91
    const val MEMORY = 256

    /** 続きの追跡に使う下限。新しく出すかどうかは Tracker が決める */
    const val MIN_SCORE = 0.25f
    private const val NMS_IOU = 0.6f
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** 学習済みの種類のうち、棚や台に置かれる物だけ。人・乗り物・動物・家具は出さない */
    val LABELS = mapOf(
        27 to "かばん", 28 to "傘", 31 to "かばん", 44 to "瓶・ボトル", 46 to "グラス", 47 to "カップ",
        48 to "フォーク", 49 to "ナイフ", 50 to "スプーン", 51 to "ボウル", 52 to "バナナ", 53 to "りんご",
        54 to "サンドイッチ", 55 to "オレンジ", 56 to "ブロッコリー", 57 to "にんじん", 58 to "ホットドッグ",
        59 to "ピザ", 60 to "ドーナツ", 61 to "ケーキ", 73 to "ノートPC", 74 to "マウス", 75 to "リモコン",
        76 to "キーボード", 77 to "スマホ", 84 to "本", 85 to "時計", 86 to "花瓶", 87 to "はさみ",
    )

    fun toInput(f: Frame, out: FloatArray) = toModelInput(f, SIZE, MEAN, STD, out)

    /** 1段目の候補から、いちばん確からしい300件の位置を選ぶ */
    fun topBoxes(classes: FloatArray, boxes: FloatArray): FloatArray {
        val best = FloatArray(PROPOSALS) { i ->
            var m = Float.NEGATIVE_INFINITY
            for (c in 0 until CLASSES) m = max(m, classes[i * CLASSES + c])
            m
        }
        val order = (0 until PROPOSALS).sortedByDescending { best[it] }
        return FloatArray(QUERIES * 4) { boxes[order[it / 4] * 4 + it % 4] }
    }

    fun decode(boxes: FloatArray, logits: FloatArray): List<Detection> {
        val found = ArrayList<Detection>()
        for (q in 0 until QUERIES) {
            var cls = 0
            for (c in 1 until CLASSES) if (logits[q * CLASSES + c] > logits[q * CLASSES + cls]) cls = c
            val label = LABELS[cls] ?: continue
            val score = 1f / (1f + exp(-logits[q * CLASSES + cls]))
            if (!(score >= MIN_SCORE)) continue
            val cx = boxes[q * 4]; val cy = boxes[q * 4 + 1]
            val w = boxes[q * 4 + 2]; val h = boxes[q * 4 + 3]
            found += Detection(
                label, score,
                Box(
                    (cx - w / 2).coerceIn(0f, 1f), (cy - h / 2).coerceIn(0f, 1f),
                    (cx + w / 2).coerceIn(0f, 1f), (cy + h / 2).coerceIn(0f, 1f),
                ),
            )
        }
        // 同じ物に2つの種類が付くことがあるので、種類をまたいで重なりを消す
        val kept = ArrayList<Detection>()
        for (d in found.sortedByDescending { it.score }) if (kept.none { it.box.iou(d.box) > NMS_IOU }) kept += d
        return kept
    }
}

/**
 * 映像を、モデルの大きさ（正方形）と値の幅にそろえる。並びは 赤の面・緑の面・青の面。
 * 縮めるときは間の画素を平均する（飛ばして拾うと細い線が化ける）
 */
fun toModelInput(f: Frame, size: Int, mean: FloatArray, std: FloatArray, out: FloatArray) {
    val n = max(2, (max(f.width, f.height) + size - 1) / size)
    val xs = IntArray(size * n) { f.x0 + ((it + 0.5f) * f.width / (size * n)).toInt().coerceAtMost(f.width - 1) }
    val plane = size * size
    val scale = 1f / (n * n * 255)
    for (y in 0 until size) for (x in 0 until size) {
        var r = 0; var g = 0; var b = 0
        for (j in 0 until n) {
            val sy = f.y0 + ((y * n + j + 0.5f) * f.height / (size * n)).toInt().coerceAtMost(f.height - 1)
            for (i in x * n until x * n + n) {
                val p = sy * f.rowStride + xs[i] * 4
                r += f.px[p].toInt() and 255; g += f.px[p + 1].toInt() and 255; b += f.px[p + 2].toInt() and 255
            }
        }
        val o = y * size + x
        out[o] = (r * scale - mean[0]) / std[0]
        out[plane + o] = (g * scale - mean[1]) / std[1]
        out[2 * plane + o] = (b * scale - mean[2]) / std[2]
    }
}
