package app.pantops.vision

import android.content.Context
import android.os.SystemClock
import android.util.Log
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
    private val memo = PhoneMemo(context)
    private val detector = Detector(models, memo)
    private val embedder = Embedder(models, memo)
    private val library = ItemLibrary(File(context.filesDir, "items.bin"))
    private val identities = Identities(library)
    private val tracker = Tracker()
    private val sweep = Sweep()
    private val pace = Pace()
    private val heat = Heat(context)

    /** 認識が終わった回数と、最後に見た範囲。[camera] のスレッドで読む */
    var rounds = 0
        private set
    var roundView = Sweep.FULL
        private set

    @Volatile private var lookBroken = false
    private var picking: ((Frame) -> Unit)? = null   // 次のコマで取る見た目
    private var lastGray: Gray? = null
    private var busy = false
    private var toNow: (() -> Motion?)? = null    // 認識に出したコマから今までの動きを、一度に計算する方法
    private var depthOf: ((Box) -> Float?)? = null   // 認識に出したコマでの、枠の中の物までの奥行き
    private var sinceSent = ArrayList<Motion>()   // 認識に出したコマから今までの動き
    private var workBuffer = ByteArray(0)
    private var detectMs = 0L
    private var lookMs = 0L
    private var frameTimes = ArrayDeque<Long>()

    val hot get() = heat.level >= Heat.HOT
    fun heatText() = heat.text()

    /** このコマの映像が要るか。要らないコマでは映像を変換しない（変換は重い）。[camera] のスレッドで呼ぶ */
    fun wantsImage() = due(SystemClock.elapsedRealtime())

    /** 名前を付ける物の見た目を取るために、変換した映像がすぐ要るか */
    val wantsPick get() = picking != null

    private fun due(now: Long) = !busy && pace.due(now, heat.level) && models.canFind

    /**
     * [camera] から、毎コマ呼ぶ。[f] の中身は次に呼ばれるまで変えない。[motion] は直前のコマからの動き。
     * 分からなければ映像から読むので、[f] が要る。[motion] が分かり、[wantsImage] でなければ [f] は無くてよい。
     * [later] は、認識のスレッドで映像を変換する方法を返す。使うときだけ呼ぶ
     */
    fun onFrame(f: Frame?, motion: Motion? = null, later: (() -> Later)? = null) {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        frameTimes.addLast(now)
        while (now - frameTimes.first() > 1000) frameTimes.removeFirst()
        val gray = if (motion == null) f?.let(Gray::of) else null
        (motion ?: lastGray?.let { old -> gray?.let { Flow.between(old, it) } })?.let { tracker.move(it); pace.moved(it, now); if (busy) sinceSent += it }
        lastGray = gray
        publish()
        if (f == null) {
            if (later != null && due(now)) later().let { send(now, it.toNow, it.depthOf, it.frame) }
            return
        }
        picking?.let { picking = null; it(f) }
        if (due(now)) {
            if (workBuffer.size != f.px.size) workBuffer = ByteArray(f.px.size)
            val copy = f.copyInto(workBuffer)
            send(now) { copy }
        }
    }

    /** 後で変換する映像。[toNow] は、そのコマから今までの動き。[depthOf] は、そのコマでの枠の中の物までの奥行き */
    class Later(val toNow: () -> Motion?, val depthOf: (Box) -> Float?, val frame: () -> Frame)

    private fun send(now: Long, toNow: (() -> Motion?)? = null, depthOf: ((Box) -> Float?)? = null, frame: () -> Frame) {
        busy = true
        pace.started(now)
        val done = rounds
        sinceSent = ArrayList()
        this.toNow = toNow; this.depthOf = depthOf
        val targets = if (models.canTell) identities.nextFew(tracker.shown, now, LOOKS) else emptyList()
        onWorker {
            val copy = frame()
            val view = sweep.next(copy.width, copy.height)
            val t0 = SystemClock.elapsedRealtime()
            heat.read(t0, done)
            val found = Sweep.toScreen(detector.detect(if (view == Sweep.FULL) copy else copy.part(view)), view)
            val t1 = SystemClock.elapsedRealtime()
            onCamera {
                detectMs = t1 - t0
                rounds++
                roundView = view
                // 認識している間にカメラが動いた分を足してから、追っている物と照らす
                val whole = this.toNow?.invoke()
                tracker.update(found.map { d ->
                    val depth = this.depthOf?.invoke(d.box)
                    val (box, far) = if (whole != null) whole.carry(d.box, depth) else sinceSent.fold(d.box to depth) { (b, z), m -> m.carry(b, z) }
                    d.copy(box = box, depth = far)
                }, t1, view)
                pace.saw(tracker.shown, t1, models.canTell && !lookBroken && identities.waiting(tracker.shown))
                publish()
            }
            for (target in targets) {
                val from = SystemClock.elapsedRealtime()
                val look = look(copy.part(target.box))
                val to = SystemClock.elapsedRealtime()
                if (look != null) onCamera { lookMs = to - from; identities.saw(target.id, look, to) }
            }
            onCamera { busy = false; pace.finished(SystemClock.elapsedRealtime()) }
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
        val items = tracker.shown.map { t -> Shown(t.id, identities.nameOf(t.id), t.box, found = if (t.missed == 0) t.hits else 0) }
        onItems(items, Speed(frameTimes.size, detectMs, lookMs, detector.how.label + detector.split))
    }

    /** 触れた直後のコマの見た目を取っておく。名前を入れている間にカメラが動いてもよい */
    fun pick(item: Shown, names: (List<String>) -> Unit, ready: (look: FloatArray?, similar: List<String>) -> Unit) = onCamera {
        names(library.names)
        picking = { f ->
            val box = tracker.shown.firstOrNull { it.id == item.id }?.box ?: item.box
            val copy = f.copyInto(ByteArray(f.px.size)).part(box)
            onWorker {
                val look = look(copy)
                onCamera { ready(look, look?.let(library::similar).orEmpty()) }
            }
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

    /** 覚えた品目の名前。[ready] は [camera] のスレッドで呼ぶ */
    fun taught(ready: (List<String>) -> Unit) = onCamera { ready(library.names) }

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

    private companion object {
        /** 1回の認識で、名前を決める物の数 */
        const val LOOKS = 2
    }
}
