package app.pantops.vision

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Build
import android.text.InputType
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableException
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.max

/** 開くとすぐ数え始める画面。空間の位置で覚えるので、通り過ぎても戻っても1つの物は1回だけ数える */
class CountActivity : VisionActivity() {
    private lateinit var gl: GLSurfaceView
    private lateinit var renderer: CountRenderer
    private lateinit var map: MapPanel
    private var session: Session? = null
    private var running = false
    private var installAsked = false
    private var lost = false
    private var measuring = false
    @Volatile private var speed: Vision.Speed? = null
    private var last: CountState? = null

    override fun cameraView() = gl

    override fun createVision(onError: (Exception) -> Unit): Vision {
        gl = GLSurfaceView(this)
        renderer = CountRenderer(
            rotation = { @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation },
            vision = { vision }, outliner = Outliner(models, PhoneMemo(this)), canTrace = { models.canTrace }, names = { catalog.names }, onState = { s -> runOnUiThread { show(s) } },
        )
        gl.preserveEGLContextOnPause = true
        gl.setEGLContextClientVersion(2)
        gl.setRenderer(renderer)
        return Vision(this, models, { gl.queueEvent(it) }, { items, sp -> renderer.onItems(items); speed = sp }, onError)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        map = findViewById(R.id.map)
        counts.setOnClickListener { showTotal() }
        // 戻る操作で画面を捨てると、数えた物が消える。後ろへ回すだけにする
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
    }

    override fun startCamera() {
        val s = session ?: open() ?: return
        try {
            s.resume()
        } catch (e: CameraNotAvailableException) {
            Log.w(TAG, "カメラを開けない", e)
            tell(getString(R.string.camera_busy))
            return
        }
        running = true
        renderer.session = s
        gl.onResume()
    }

    private fun open(): Session? {
        try {
            val s = openArSession(this, !installAsked)
            installAsked = true
            s?.useSharperImages()
            if (s != null && !s.hasDepth) Toast.makeText(this, R.string.no_depth, Toast.LENGTH_LONG).show()
            session = s
            return s
        } catch (e: UnavailableException) {
            // 対応していない、または導入を断った。位置なしで続ける
            Log.w(TAG, "AR を使えない", e)
            Toast.makeText(this, R.string.no_ar, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, FlatActivity::class.java))
            finish()
            return null
        }
    }

    override fun onPause() {
        super.onPause()
        if (running) {
            running = false
            // 描画を止めてから AR を止める
            gl.onPause()
            session?.pause()
        }
        if (measuring) {
            // 測定の画面も AR を使う。取り合わないように閉じておく。描画は止まっているので、ここで触ってよい
            measuring = false
            renderer.session = null
            renderer.clear()
            session?.close()
            session = null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        renderer.session = null
        session?.close()
        session = null
    }

    private fun show(s: CountState) {
        last = s
        overlay.show(s.items)
        s.map?.let { map.show(it); map.visibility = View.VISIBLE }
        val lines = lines(s)
        counts.text = if (lines.isEmpty()) getString(R.string.point_at) else lines.joinToString("\n")
        if (s.lost && !lost) Toast.makeText(this, R.string.place_lost, Toast.LENGTH_LONG).show()
        lost = s.lost
        val sp = speed
        tell(when {
            s.lost -> getString(R.string.place_lost)
            !s.tracking -> reasonText(s.reason)
            sp == null || sp.detectMs == 0L -> getString(R.string.preparing)
            else -> null
        })
    }

    private fun lines(s: CountState) = s.totals.map { (name, n) -> getString(R.string.count_line, name, n) } +
        if (s.unknown > 0) listOf(getString(R.string.unknown, s.unknown)) else emptyList()

    override fun menu() = (if (Build.VERSION.SDK_INT >= 26) listOf<Pair<Int, () -> Unit>>(R.string.ask_ai to ::askAi) else emptyList()) + listOf<Pair<Int, () -> Unit>>(
        R.string.total to ::showTotal, R.string.start_over to ::askStartOver,
        (if (renderer.withMap) R.string.hide_map else R.string.show_map) to ::toggleMap, R.string.open_measure to ::openMeasure,
    )

    private val sizes by lazy { SizeBook(File(filesDir, "sizes.tsv")) }
    private val keys by lazy { KeyBox(this) }
    private var sending = false

    private fun toggleMap() {
        renderer.withMap = !renderer.withMap
        if (!renderer.withMap) map.clear()   // 出すときは、次のコマで出てくる
    }

    override fun speedText() = speed?.let {
        "枠 ${it.framesPerSecond}コマ/秒、認識 ${it.how}・${it.detectMs}ミリ秒、見分け ${it.lookMs}ミリ秒、数えた物 ${last?.let { s -> s.totals.sumOf { t -> t.second } + s.unknown } ?: 0}"
    }.orEmpty() + renderer.sizes.entries.joinToString("") { (name, now) ->
        "\n大きさcm（幅×高さ） $name: 覚えた ${sizes.of(name)?.let(::sizeText) ?: "なし"}、数えた物 ${now.take(20).joinToString(" ") { sizeText(it) }}"
    }

    private fun showTotal() {
        val s = last ?: return
        val lines = lines(s)
        if (lines.isEmpty()) return
        AlertDialog.Builder(this).setTitle(R.string.total).setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.copy) { _, _ -> copy(s.totals.joinToString("\n") { (name, n) -> "$name\t$n" }) }
            .setNegativeButton(R.string.start_over) { _, _ -> askStartOver() }.show()
    }

    override fun namesInUse() = last?.totals.orEmpty().map { it.first }.filter { !it.endsWith(Shelf.GUESSED) }

    override fun forget(name: String) {
        super.forget(name)
        sizes.forget(name)
        gl.queueEvent { renderer.shelf.forget(name) }
    }

    private fun askStartOver() = confirmClear { gl.queueEvent { renderer.startOver(); runOnUiThread { map.clear() } } }

    /** 名前がまだの物を、まとめて AI に聞く */
    @RequiresApi(26)
    private fun askAi() {
        val key = keys.load()
        if (key == null) { askKey(); return }
        gl.queueEvent {
            val photos = renderer.shelf.toAsk().map { it.id to it.photo!!.jpeg }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val dialog = AlertDialog.Builder(this).setNeutralButton(R.string.change_key) { _, _ -> askKey() }.setNegativeButton(R.string.cancel, null)
                if (photos.isEmpty()) dialog.setMessage(R.string.nothing_to_ask)
                else dialog.setMessage(getString(R.string.ask_ai_confirm, photos.size, money(CloudNamer.estimate(photos.size, catalog.names))))
                    .setPositiveButton(R.string.send) { _, _ -> sendToAi(key, photos) }
                dialog.show()
            }
        }
    }

    @RequiresApi(26)
    private fun askKey() {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setHint(R.string.key_hint)
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.ai_key).setMessage(R.string.ai_key_how).setView(field)
            .setPositiveButton(R.string.use) { _, _ ->
                val key = field.text.toString().trim()
                if (key.isNotEmpty()) try {
                    keys.save(key)
                    askAi()
                } catch (e: Exception) {
                    Toast.makeText(this, e.message ?: e.javaClass.simpleName, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
        if (keys.load() != null) dialog.setNeutralButton(R.string.delete_key) { _, _ -> keys.save(null) }
        dialog.show()
    }

    @RequiresApi(26)
    private fun sendToAi(key: String, photos: List<Pair<Int, ByteArray>>) {
        if (sending) return
        sending = true
        say(getString(R.string.asking_ai, 0, photos.size))
        network.execute {
            var yen = 0.0; var done = 0; var named = 0; var failure: String? = null
            val names = catalog.names; val answers = HashMap<Int, String?>()
            try {
                val ai = CloudNamer(key)
                ai.use {
                    for (part in photos.chunked(CloudNamer.BATCH)) {
                        val a = ai.ask(part.map { shrink(it.second) }, if (names.size <= CloudNamer.MAX_NAMES) names else emptyList())
                        yen += a.yen; done += part.size; named += a.names.size
                        val found = a.names.mapValues { (_, n) -> if (n in names) n else nameFromText(n, names) ?: n }
                        part.forEachIndexed { i, (id, _) -> answers[id] = found[i] }
                        gl.queueEvent { part.forEachIndexed { i, (id, _) -> renderer.shelf.spot(id)?.let { it.asked = true; found[i]?.let { n -> it.guess = n } } } }
                        runOnUiThread { say(getString(R.string.asking_ai, done, photos.size)) }
                    }
                }
            } catch (e: Throwable) {
                // 部品がこの機種で動かないときは Error で来る
                Log.w(TAG, "AI に聞けない", e)
                failure = e.message ?: e.javaClass.simpleName
                Report.add("AI: ${e.javaClass.simpleName} ${e.message}")
            }
            gl.queueEvent {
                val rows = answers.keys.mapNotNull { renderer.shelf.spot(it) }
                    .joinToString("\n") { "・${answers[it.id] ?: getString(R.string.no_answer)}　←　${it.read?.replace('\n', ' ')?.take(40) ?: getString(R.string.no_text)}" }
                runOnUiThread {
                    sending = false
                    if (isDestroyed) return@runOnUiThread
                    say(null)
                    val head = getString(R.string.ai_result, done, named, money(yen))
                    AlertDialog.Builder(this).setTitle(R.string.ask_ai).setMessage(listOfNotNull(failure, head, rows).joinToString("\n\n"))
                        .setPositiveButton(R.string.close, null).show()
                }
            }
        }
    }

    /** 送る写真は、文字が読める範囲で小さくする。費用は写真の広さで決まる */
    private fun shrink(jpeg: ByteArray): ByteArray {
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val k = SEND / max(b.width, b.height).toFloat()
        if (k >= 1) return jpeg
        return ByteArrayOutputStream().also { b.scale((b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1)).compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    private fun money(yen: Double) = String.format(Locale.JAPAN, if (yen < 1) "%.2f" else "%.1f", yen)

    private fun openMeasure() = confirmClear {
        measuring = true
        map.clear()
        startActivity(Intent(this, StartActivity::class.java))
    }

    /** 数えた物が消える操作の前に確かめる。まだ無ければそのまま進む */
    private fun confirmClear(go: () -> Unit) {
        if (last?.let(::lines).isNullOrEmpty()) { go(); return }
        AlertDialog.Builder(this).setMessage(R.string.clear_counts)
            .setPositiveButton(R.string.clear) { _, _ -> go() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** 触れた物の名前を選ぶ。数えたくない物は外せる */
    override fun askName(item: Shown) {
        if (asking) return
        if (!models.canTell) {
            Toast.makeText(this, R.string.still_fetching, Toast.LENGTH_LONG).show()
            return
        }
        asking = true
        val look = PendingLook()
        val picker = ItemPicker(this, item.name?.takeIf { !it.endsWith(Shelf.GUESSED) }, catalog.names)
        val spot = item.takeIf { it.state != State.MEASURING }
        picker.show(
            onPick = { name ->
                // 追う番号は途中で変わるので、場所の決まった物は場所からたどる
                fun learn(place: Int?, v: FloatArray) = vision.teach(
                    item.id, name, v, track = { if (place == null) item.id else renderer.shelf.trackOf(place) },
                ) { match -> renderer.shelf.rematch(match) }
                gl.queueEvent {
                    val chosen = spot?.let(renderer::spotFor)
                    if (chosen != null) {
                        renderer.shelf.choose(chosen, name)
                        sizes.add(name, chosen.width, chosen.height)
                    }
                    // 認識が途切れている物は、数えたときの見た目で覚える
                    if (item.id < 0) chosen?.look?.let { v -> learn(chosen.id, v) }
                }
                if (item.id > 0) look.whenReady { v -> gl.queueEvent { learn(spot?.let(renderer::spotFor)?.id, v) } }
            },
            onForget = ::forget,
            onSkip = if (spot == null || item.state == State.IGNORED) null else {
                { gl.queueEvent { renderer.spotFor(spot)?.ignored = true } }
            },
            onLoad = ::askCatalog, onClosed = { asking = false },
        )
        if (spot != null) gl.queueEvent {
            val s = renderer.spotFor(spot) ?: return@queueEvent
            val p = s.photo; val guess = s.guess; val read = s.read
            val size = listOfNotNull(
                getString(R.string.size_now, sizeText(s.width to s.height)),
                (s.name ?: guess)?.let { n -> sizes.of(n)?.let { getString(R.string.size_learned, n, sizeText(it)) } },
            ).joinToString("\n")
            runOnUiThread { p?.let(picker::setPhoto); picker.setHints(guess, read, size) }
        }
        vision.pick(item, names = { taught -> runOnUiThread { picker.addTaught(taught) } }) { v, similar ->
            // 認識が途切れている物は、今そこに写っている物と限らないので、今の見た目は使わない
            if (item.id > 0) runOnUiThread { if (v != null) { look.set(v); picker.setSimilar(similar) } }
        }
    }

    private fun sizeText(s: Pair<Float, Float>) = String.format(Locale.JAPAN, "%.1f×%.1f", s.first * 100, s.second * 100)

    private companion object {
        /** AI に送る写真の長い辺 */
        const val SEND = 640
    }
}
