package app.pantops.vision

import android.content.Context
import androidx.core.content.edit

/** 覚え書き。端末では SharedPreferences、テストではただの Map */
interface Memo {
    fun get(key: String): Int?
    fun set(key: String, value: Int?)
}

class PhoneMemo(context: Context) : Memo {
    // 版が変わったら覚え直す。直した版では GPU が使えるかもしれない
    private val prefs = context.getSharedPreferences("how-${BuildConfig.VERSION_CODE}", Context.MODE_PRIVATE)
    override fun get(key: String) = if (prefs.contains(key)) prefs.getInt(key, 0) else null
    override fun set(key: String, value: Int?) {
        // アプリごと落ちても残るように、すぐ書く
        prefs.edit(commit = true) { if (value == null) remove(key) else putInt(key, value) }
    }
}

/**
 * 動かし方を、速い順に試す。うまくいった段は覚えておき、次に開いたときはそこから始める。
 * GPU の部品はアプリごと落ちることがあるので、試す前に印を付け、
 * 印が2回続けて残っていたらその段は飛ばす（1回なら、準備中に人が閉じただけかもしれない）
 */
class Ladder(private val name: String, private val steps: Int, private val memo: Memo) {
    var step: Int
        private set

    init {
        step = (memo.get("$name.step") ?: 0).coerceIn(0, steps - 1)
        if ((memo.get("$name.trying") ?: 0) >= 2) {
            Report.add("$name: 段$step の準備中に2回続けてアプリが終わったので飛ばす")
            failed()
        }
    }

    /** この段は前にうまくいったことがある */
    val proven get() = memo.get("$name.proven") == step

    val isLast get() = step == steps - 1

    fun trying() = memo.set("$name.trying", (memo.get("$name.trying") ?: 0) + 1)

    fun worked() {
        memo.set("$name.trying", null)
        memo.set("$name.step", step)
        memo.set("$name.proven", step)
    }

    fun failed() {
        memo.set("$name.trying", null)
        if (!isLast) step++
        memo.set("$name.step", step)
    }
}

/** 診断に出す記録 */
object Report {
    private val lines = ArrayList<String>()
    @Synchronized fun add(s: String) { lines += s; if (lines.size > 60) lines.removeAt(0) }
    @Synchronized fun text() = lines.joinToString("\n")
}
