package app.pantops.vision

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 画像に対する割合（0〜1）で表した枠 */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val area get() = max(0f, right - left) * max(0f, bottom - top)
    /** 画面の端で切れていない */
    val whole get() = left >= EDGE && top >= EDGE && right <= 1 - EDGE && bottom <= 1 - EDGE

    fun iou(o: Box): Float {
        val w = min(right, o.right) - max(left, o.left)
        val h = min(bottom, o.bottom) - max(top, o.top)
        if (w <= 0 || h <= 0) return 0f
        val inter = w * h
        return inter / (area + o.area - inter)
    }

    private companion object { const val EDGE = 0.01f }
}

data class Detection(val label: String, val score: Float, val box: Box)

/**
 * D-FINE-S（Objects365 の365種類で学習済み）の入出力の形と、数字の並びから枠への変換（端末に依らない計算だけ）。
 * モデルは前半（映像→特徴の地図3枚）と後半（地図→枠と種類）に分かれている。作り方は tools/export_dfine.py
 */
object DFine {
    const val SIZE = 480
    const val QUERIES = 300
    const val CLASSES = 366
    /** 特徴の地図の大きさ（細かい順）。256 は1か所あたりの数字の数 */
    val MAPS = listOf(8, 16, 32).map { 256 * (SIZE / it) * (SIZE / it) }

    /** 続きの追跡に使う下限。新しく出すかどうかは Tracker が決める */
    const val MIN_SCORE = 0.2f
    private const val NMS_IOU = 0.6f
    private val ZERO = floatArrayOf(0f, 0f, 0f)
    private val ONE = floatArrayOf(1f, 1f, 1f)

    /** 学習済みの種類のうち、数える物だけ。人・乗り物・動物・家具・服は出さない */
    val LABELS = mapOf(
        9 to "瓶・ボトル", 11 to "カップ", 16 to "皿", 19 to "本・箱", 21 to "箱", 27 to "ボウル", 31 to "花瓶",
        36 to "グラス", 49 to "バケツ・樽", 53 to "かご", 63 to "パン", 65 to "缶", 72 to "ろうそく",
        83 to "りんご", 94 to "スプーン", 96 to "鍋", 98 to "ケーキ", 105 to "オレンジ", 106 to "洗面用品",
        108 to "トマト", 112 to "葉物野菜", 113 to "バナナ", 118 to "かぼちゃ", 123 to "急須", 129 to "デザート",
        136 to "レモン", 141 to "水差し", 142 to "ブロッコリー", 144 to "ピザ", 151 to "ドーナツ", 153 to "にんじん",
        156 to "いちご", 159 to "ピーマン", 161 to "トイレットペーパー", 162 to "洗剤", 172 to "パイ", 175 to "クッキー",
        180 to "ぶどう", 182 to "じゃがいも", 183 to "ソーセージ", 186 to "卵", 188 to "菓子", 196 to "きゅうり",
        199 to "洋梨", 201 to "ハンバーガー", 210 to "やかん", 217 to "玉ねぎ", 218 to "いんげん", 224 to "すいか",
        226 to "ティッシュ", 228 to "アイス", 231 to "ポテト", 234 to "キャベツ", 235 to "ホットドッグ", 237 to "桃",
        238 to "米", 245 to "化粧品", 247 to "パイナップル", 251 to "マンゴー", 260 to "とうもろこし", 261 to "レタス",
        262 to "にんにく", 265 to "ねぎ", 266 to "サンドイッチ", 267 to "ナッツ", 272 to "すもも", 275 to "キウイ",
        279 to "えび", 280 to "すし", 281 to "チーズ", 283 to "さくらんぼ", 286 to "パスタ", 289 to "アボカド",
        290 to "メロン", 291 to "フラスコ", 292 to "きのこ", 294 to "石けん", 297 to "なす", 299 to "ココナッツ",
        304 to "スナック菓子", 305 to "肉", 310 to "ざくろ", 312 to "かに", 314 to "肉団子", 318 to "パパイヤ",
        330 to "エッグタルト", 334 to "グレープフルーツ", 337 to "大根", 338 to "まんじゅう", 341 to "春巻き",
        346 to "紫キャベツ", 348 to "アスパラガス", 350 to "ほたて", 351 to "麺", 353 to "餃子", 354 to "かき",
        359 to "ロブスター", 360 to "ドリアン", 361 to "オクラ",
    )
    private val GOODS = LABELS.keys.toIntArray()

    fun toInput(f: Frame, out: FloatArray) = toModelInput(f, SIZE, ZERO, ONE, out)

    fun decode(boxes: FloatArray, logits: FloatArray): List<Detection> {
        val found = ArrayList<Detection>()
        for (q in 0 until QUERIES) {
            // 缶は「カップ」や「筆箱」などと迷って点が割れる。数える物の中でいちばん高い種類を採る
            var cls = GOODS[0]
            for (c in GOODS) if (logits[q * CLASSES + c] > logits[q * CLASSES + cls]) cls = c
            val score = 1f / (1f + exp(-logits[q * CLASSES + cls]))
            if (!(score >= MIN_SCORE)) continue
            val cx = boxes[q * 4]; val cy = boxes[q * 4 + 1]
            val w = boxes[q * 4 + 2]; val h = boxes[q * 4 + 3]
            found += Detection(
                LABELS.getValue(cls), score,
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

    /** 2つの数字の並びがどれだけ同じか。1なら同じ */
    fun alike(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { ab += a[i] * b[i].toDouble(); aa += a[i] * a[i].toDouble(); bb += b[i] * b[i].toDouble() }
        return if (aa > 0 && bb > 0) (ab / sqrt(aa * bb)).toFloat() else 0f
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
