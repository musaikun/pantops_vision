package app.pantops.vision

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * 映像から「何がどこにいくつあるか」を作る。
 * [camera] は毎コマ枠を動かす速い仕事、[worker] はモデルを動かす遅い仕事。状態は [camera] だけが触る。
 * [onCameraThread] を渡すと、[camera] の仕事をそのスレッドで行う
 */
class Vision(
    context: Context, private val models: Models, onCameraThread: Executor? = null,
    private val onItems: (List<Shown>, Speed) -> Unit, private val onError: (Exception) -> Unit,
) {
    data class Speed(val framesPerSecond: Int, val detectMs: Long, val lookMs: Long, val how: String)

    private val ownThread = if (onCameraThread == null) Executors.newSingleThreadExecutor() else null
    private val worker = Executors.newSingleThreadExecutor()
    val camera: Executor = onCameraThread ?: ownThread!!

    @Volatile private var closed = false
    private val memo = object : Memo {
        // 版が変わったら覚え直す。直した版では GPU が使えるかもしれない
        private val prefs = context.getSharedPreferences("how-${BuildConfig.VERSION_CODE}", Context.MODE_PRIVATE)
        override fun get(key: String) = if (prefs.contains(key)) prefs.getInt(key, 0) else null
        override fun set(key: String, value: Int?) {
            // アプリごと落ちても残るように、すぐ書く
            prefs.edit(commit = true) { if (value == null) remove(key) else putInt(key, value) }
        }
    }
    private val detector = Detector(models, memo)
    private val embedder = Embedder(models, memo)
    private val library = ItemLibrary(File(context.filesDir, "items.bin"))
    private val identities = Identities(library)
    private val tracker = Tracker()

    private var lookBroken = false   // worker だけが触る
    private var last: Frame? = null
    private var lastGray: Gray? = null
    private var busy = false
    private var sinceSent = ArrayList<Flow>()   // 認識に出したコマから今までの動き
    private var workBuffer = ByteArray(0)
    private var detectMs = 0L
    private var lookMs = 0L
    private var frameTimes = ArrayDeque<Long>()

    /** [camera] から、毎コマ呼ぶ。[f] の中身は次に呼ばれるまで変えない */
    fun onFrame(f: Frame) {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        frameTimes.addLast(now)
        while (now - frameTimes.first() > 1000) frameTimes.removeFirst()
        val gray = Gray.of(f)
        lastGray?.let { val flow = Flow.between(it, gray); tracker.move(flow); if (busy) sinceSent += flow }
        lastGray = gray
        last = f
        publish()
        if (!busy && models.canFind) send(f, now)
    }

    private fun send(f: Frame, now: Long) {
        busy = true
        sinceSent = ArrayList()
        if (workBuffer.size != f.px.size) workBuffer = ByteArray(f.px.size)
        val copy = f.copyInto(workBuffer)
        val target = if (models.canTell) identities.next(tracker.shown, now) else null
        onWorker {
            val t0 = SystemClock.elapsedRealtime()
            val found = detector.detect(copy)
            val t1 = SystemClock.elapsedRealtime()
            onCamera {
                detectMs = t1 - t0
                // 認識している間にカメラが動いた分を足してから、追っている物と照らす
                tracker.update(found.map { d -> d.copy(box = sinceSent.fold(d.box) { b, flow -> flow.move(b) }) }, t1)
                publish()
            }
            if (target != null) {
                val look = look(copy.part(target.box))
                val t2 = SystemClock.elapsedRealtime()
                if (look != null) onCamera { lookMs = t2 - t1; identities.saw(target.id, look, t2) }
            }
            onCamera { busy = false }
        }
    }

    /** 見分けのモデルが動かない機種でも、場所と種類の認識は続ける */
    private fun look(f: Frame): FloatArray? {
        if (lookBroken) return null
        return try {
            embedder.look(f)
        } catch (e: Exception) {
            Log.e("Vision", "見分けのモデルを使えない", e)
            lookBroken = true
            null
        }
    }

    private fun publish() {
        val items = tracker.shown.map { t -> Shown(t.id, identities.nameOf(t.id), t.box) }
        onItems(items, Speed(frameTimes.size, detectMs, lookMs, detector.how.label))
    }

    /** 触れた瞬間の見た目を取っておく。名前を入れている間にカメラが動いてもよい */
    fun pick(item: Shown, names: (List<String>) -> Unit, ready: (look: FloatArray?, similar: List<String>) -> Unit) = onCamera {
        names(library.names)
        val f = last ?: return@onCamera
        val box = tracker.shown.firstOrNull { it.id == item.id }?.box ?: item.box
        val copy = f.copyInto(ByteArray(f.px.size)).part(box)
        onWorker {
            val look = look(copy)
            onCamera { ready(look, look?.let(library::similar).orEmpty()) }
        }
    }

    /** [id] の見た目の平均。まだ見ていなければ null。[camera] のスレッドで呼ぶ */
    fun lookOf(id: Int) = identities.lookOf(id)

    /** [after] には、覚えた後の見分け方を渡す */
    fun teach(id: Int, name: String, look: FloatArray, after: ((FloatArray) -> String?) -> Unit = {}) = onCamera {
        library.teach(name, look)
        identities.rematch()
        identities.saw(id, look, SystemClock.elapsedRealtime())
        after(library::match)
    }

    fun forget(name: String) = onCamera { library.forget(name); identities.rematch() }

    fun close() {
        closed = true
        worker.execute { detector.close(); embedder.close() }
        worker.shutdown()
        ownThread?.shutdown()
    }

    private fun onWorker(body: () -> Unit) = run(worker, body)
    private fun onCamera(body: () -> Unit) = run(camera, body)

    private fun run(on: Executor, body: () -> Unit) {
        try {
            on.execute {
                if (!closed) try {
                    body()
                } catch (e: Exception) {
                    Log.e("Vision", "認識に失敗", e)
                    closed = true
                    onError(e)
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // 画面を閉じた後
        }
    }
}
