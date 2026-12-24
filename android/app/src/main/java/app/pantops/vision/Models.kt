package app.pantops.vision

import android.content.Context
import java.io.File

/**
 * 認識モデル。大きいのでアプリには入れず、最初に1回だけ取ってくる。アプリの更新では取り直さない。
 * どちらも Apache 2.0（場所: RF-DETR Nano、品目: SigLIP 2）
 */
class Models(context: Context) {
    class Spec(val path: String, val bytes: Long, val sha256: String) { val name = path.substringAfterLast('/') }

    private val dir = File(context.filesDir, "models")

    fun file(s: Spec) = File(dir, s.name)
    private fun has(s: Spec) = file(s).length() == s.bytes

    /** 物の場所を見つけられる */
    val canFind get() = has(FIND_1) && has(FIND_2)
    /** 品目を見分けられる */
    val canTell get() = has(TELL)

    /** そろっていない分を取る。割合（0〜100）を知らせる */
    fun fetch(onPercent: (Int) -> Unit, cancelled: () -> Boolean) {
        dir.listFiles()?.filter { f -> ALL.none { f.name.startsWith(it.name) } }?.forEach { it.delete() }   // 使わなくなった古いモデル
        val total = ALL.sumOf { it.bytes }
        var done = 0L
        var last = -1
        for (s in ALL) {
            if (!has(s)) download("https://huggingface.co/litert-community/${s.path}", file(s), s.sha256, { n ->
                val percent = ((done + n) * 100 / total).toInt()
                if (percent != last) { last = percent; onPercent(percent) }
            }, cancelled)
            done += s.bytes
        }
    }

    companion object {
        private const val RF = "RF-DETR-Nano-LiteRT/resolve/de052d53117ab26ccae6718713628ab6fe1683c5"
        val FIND_1 = Spec("$RF/rfdetr_graphA_fp16.tflite", 48_634_176, "de71a9c0c3fb2e1c617f3a79b2ce3541ea33b7ceb9bd5e7edd752b067efe33a1")
        val FIND_2 = Spec("$RF/rfdetr_graphB_fp16.tflite", 7_594_960, "ced9a6b29f8196c6d66c9864a11f4fd2d7e23bb5ab2d0d83f49101f85321fc86")
        val TELL = Spec(
            "SigLIP2-base-patch16-224/resolve/509b5cbcf1a849f37696be08f8297c6cd3050bf4/siglip2_base_224_fp16.tflite",
            185_437_744, "a30ebb7b3ee15eaa68a18f9ab6a2ed740c15c343d25d898dc482317473320854",
        )
        val ALL = listOf(FIND_1, FIND_2, TELL)
        val MEGABYTES = ALL.sumOf { it.bytes } / 1_000_000
    }
}
