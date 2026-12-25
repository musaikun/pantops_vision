package app.pantops.vision

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log

/** 端末の熱さ。診断で前後を比べられるように、30秒ごとの移り変わりも残す */
class Heat(context: Context) {
    private val app = context.applicationContext
    private val power = app.getSystemService(PowerManager::class.java)

    /** Android が決めた段階。0 は平熱、1 は少し、2 は熱い、3 以上は危ない。Android 9 までは分からないので 0 */
    @Volatile var level = 0
        private set
    private var readMs: Long? = null
    private var firstMs = 0L
    private var notedMs = 0L
    private var notedRounds = 0
    private val notes = ArrayDeque<String>()

    /** 認識のたびに呼ぶ。[rounds] は今までに認識した回数。実際に測るのは5秒に1回まで */
    @Synchronized fun read(nowMs: Long, rounds: Int) {
        if (readMs.let { it != null && nowMs - it < READ_EVERY_MS }) return
        val first = readMs == null
        readMs = nowMs
        try {
            if (Build.VERSION.SDK_INT >= 29) level = power.currentThermalStatus
            if (first) { firstMs = nowMs; note(nowMs, null) }
            else if (nowMs - notedMs >= NOTE_EVERY_MS) note(nowMs, (rounds - notedRounds) * 1000f / (nowMs - notedMs))
            else return
            notedMs = nowMs; notedRounds = rounds
        } catch (e: RuntimeException) {
            Log.w("Vision", "熱さを測れない", e)
            Report.add("熱さ: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun note(nowMs: Long, perSecond: Float?) {
        val tenths = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        // 1.0 で、性能を強く落とすほど熱い
        val room = if (Build.VERSION.SDK_INT >= 30) power.getThermalHeadroom(0) else Float.NaN
        notes += "%d秒 電池%s 熱さ%s 段階%d 認識%s".format(
            (nowMs - firstMs) / 1000, if (tenths < 0) "—" else "%.1f℃".format(tenths / 10f), if (room.isNaN()) "—" else "%.2f".format(room), level,
            if (perSecond == null) "—" else "%.1f回/秒".format(perSecond),
        )
        // 始めの1件は、比べるために残す
        if (notes.size > MAX_NOTES) notes.removeAt(1)
    }

    @Synchronized fun text() = notes.joinToString("\n")

    companion object {
        const val HOT = 2
        private const val READ_EVERY_MS = 5_000L
        private const val NOTE_EVERY_MS = 30_000L
        private const val MAX_NOTES = 21
    }
}
