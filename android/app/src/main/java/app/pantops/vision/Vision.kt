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

    /** 認識が終わった回数と、最後に見た範囲。[camera] のスレッドで読む */
    var rounds = 0
        private set
    var roundView = Sweep.FULL
        private set

    private var lesson: Lesson? = null
    private var lessonTrack: () -> Int? = { null }
    private var lessonAfter: ((FloatArray) -> String?) -> Unit = {}
    /** 角度の違う見た目を覚えている間と、終わったときに [camera] のスレッドで呼ぶ */
    var onLesson: (name: String, views: Int, done: Boolean) -> Unit = { _, _, _ -> }

    private var lookBroken = false   // worker だけが触る
    private var last: Frame? = null
    private var lastGray: Gray? = null
    private var busy = false
    private var sinceSent = ArrayList<Motion>()   // 認識に出したコマから今までの動き
    private var workBuffer = ByteArray(0)
    private var detectMs = 0L
    private var lookMs = 0L
    private var frameTimes = ArrayDeque<Long>()

    /** [camera] から、毎コマ呼ぶ。[f] の中身は次に呼ばれるまで変えない。[motion] は直前のコマからの動き。分からなければ映像から読む */
    fun onFrame(f: Frame, motion: Motion? = null) {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        frameTimes.addLast(now)
        while (now - frameTimes.first() > 1000) frameTimes.removeFirst()
        val gray = if (motion == null) Gray.of(f) else null
        (motion ?: lastGray?.let { old -> gray?.let { Flow.between(old, it) } })?.let { tracker.move(it); if (busy) sinceSent += it }
        lastGray = gray
        last = f
        publish()
        if (lesson?.over(now) == true) endLesson()
        if (!busy && models.canFind) send(f, now)
    }

    private fun send(f: Frame, now: Long) {
        busy = true
        sinceSent = ArrayList()
        if (workBuffer.size != f.px.size) workBuffer = ByteArray(f.px.size)
        val copy = f.copyInto(workBuffer)
        val view = sweep.next(f.width, f.height)
        val usual = if (models.canTell) identities.next(tracker.shown, now) else null
        // 教わったばかりの物が、端で切れずに写っている間は、そればかり見る
        val lessonNow = lesson
        val student = if (lessonNow == null) null else lessonTrack().let { id -> tracker.shown.firstOrNull { it.id == id && it.missed == 0 && it.box.whole } }
        val target = student ?: usual
        onWorker {
            val t0 = SystemClock.elapsedRealtime()
            val found = Sweep.toScreen(detector.detect(if (view == Sweep.FULL) copy else copy.part(view)), view)
            val t1 = SystemClock.elapsedRealtime()
            onCamera {
                detectMs = t1 - t0
                rounds++
                roundView = view
                // 認識している間にカメラが動いた分を足してから、追っている物と照らす
                tracker.update(found.map { d -> d.copy(box = sinceSent.fold(d.box) { b, m -> m.move(b) }) }, t1, view)
                publish()
            }
            if (target != null) {
                val look = look(copy.part(target.box))
                val t2 = SystemClock.elapsedRealtime()
                if (look != null) onCamera { 
                    lookMs = t2 - t1
                    if (student != null && lessonNow === lesson && lessonNow!!.offer(look, t2)) {
                        identities.rematch()
                        lessonAfter(library::match)
                        onLesson(lessonNow.name, 1 + lessonNow.added, false)
                    }
                    identities.saw(target.id, look, t2)
                }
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
        val items = tracker.shown.map { t -> Shown(t.id, identities.nameOf(t.id), t.box, found = if (t.missed == 0) t.hits else 0) }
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

    /**
     * 名前と見た目を覚え、続けて数秒、角度の違う見た目も足す。[after] には、覚えるたびに新しい見分け方を渡す。
     * [track] はその物を今追っている番号。[camera] のスレッドで呼ぶ
     */
    fun teach(id: Int, name: String, look: FloatArray, track: () -> Int? = { id }, after: ((FloatArray) -> String?) -> Unit = {}) = onCamera {
        library.teach(name, look)
        identities.rematch()
        identities.saw(id, look, SystemClock.elapsedRealtime())
        after(library::match)
        if (lesson != null) endLesson()
        lesson = Lesson(name, library, SystemClock.elapsedRealtime())
        lessonTrack = track
        lessonAfter = after
        onLesson(name, 1, false)
    }

    private fun endLesson() {
        val l = lesson ?: return
        lesson = null
        if (l.added > 0) library.save()
        onLesson(l.name, 1 + l.added, true)
    }

    /** 覚えた品目の名前。[ready] は [camera] のスレッドで呼ぶ */
    fun taught(ready: (List<String>) -> Unit) = onCamera { ready(library.names) }

    fun forget(name: String) = onCamera {
        if (lesson?.name == name) endLesson()
        library.forget(name)
        identities.rematch()
    }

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
