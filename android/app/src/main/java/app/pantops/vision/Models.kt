package app.pantops.vision

import android.content.Context
import java.io.File

/**
 * 認識モデル。大きいのでアプリには入れず、最初に1回だけ取ってくる。アプリの更新では取り直さない。
 * どちらも Apache 2.0（場所: D-FINE-S、品目: SigLIP 2、輪郭: SlimSAM）
 */
class Models(context: Context) {
    class Spec(val url: String, val bytes: Long, val sha256: String) { val name = url.substringAfterLast('/') }

    private val dir = File(context.filesDir, "models")

    fun file(s: Spec) = File(dir, s.name)
    private fun has(s: Spec) = file(s).length() == s.bytes

    /** 物の場所を見つけられる */
    val canFind get() = has(FIND_1) && has(FIND_2)
    /** 品目を見分けられる */
    val canTell get() = has(TELL)

    /** 物の輪郭を取れる */
    val canTrace get() = has(TRACE)
    val complete get() = ALL.all(::has)

    /** これから取る量 */
    val megabytesLeft get() = ALL.filterNot(::has).sumOf { it.bytes } / 1_000_000

    /** そろっていない分を取る。割合（0〜100）を知らせる */
    fun fetch(onPercent: (Int) -> Unit, cancelled: () -> Boolean) {
        dir.listFiles()?.filter { f -> ALL.none { f.name.startsWith(it.name) } }?.forEach { it.delete() }   // 使わなくなった古いモデル
        val total = ALL.sumOf { it.bytes }
        var done = 0L
        var last = -1
        for (s in ALL) {
            if (!has(s)) download(s.url, file(s), s.sha256, { n ->
                val percent = ((done + n) * 100 / total).toInt()
                if (percent != last) { last = percent; onPercent(percent) }
            }, cancelled)
            done += s.bytes
        }
    }

    companion object {
        private const val HF = "https://huggingface.co/litert-community"
        private const val OURS = "https://raw.githubusercontent.com/musaikun/pantops_vision/a175f2a726b45cdad1a367f14df6b9fb9fdb9c65/models"
        val FIND_1 = Spec("$OURS/dfine_s_obj365_480_a.tflite", 24_165_728, "07c1cce2eaff2f238f990cf05147a0e501d338356304cc2b7e7c371c7036981a")
        val FIND_2 = Spec("$OURS/dfine_s_obj365_480_b.tflite", 18_820_400, "a2062f88ce6d988d6741c9bc9716fd2b2370cdc480c621c6787f13a2510c416e")
        val TELL = Spec(
            "$HF/SigLIP2-base-patch16-224/resolve/509b5cbcf1a849f37696be08f8297c6cd3050bf4/siglip2_base_224_fp16.tflite",
            185_437_744, "a30ebb7b3ee15eaa68a18f9ab6a2ed740c15c343d25d898dc482317473320854",
        )
        val TRACE = Spec(
            "https://raw.githubusercontent.com/musaikun/pantops_vision/80c5362883a104db80f3fe25340d9d6e946be6cd/models/slimsam77_512_fp16.tflite",
            20_628_736, "68ee798327440d6fda2d7cc011530ad552dcdc9ee0960833b0a7de090c4878b8",
        )
        val ALL = listOf(FIND_1, FIND_2, TELL, TRACE)
    }
}
