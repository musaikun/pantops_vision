package app.pantops.vision

import android.app.AlertDialog
import android.content.Intent
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableException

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
            vision = { vision }, outliner = Outliner(models, PhoneMemo(this)), canTrace = { models.canTrace }, onState = { s -> runOnUiThread { show(s) } },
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

    override fun menu() = listOf<Pair<Int, () -> Unit>>(
        R.string.total to ::showTotal, R.string.start_over to ::askStartOver,
        (if (renderer.withMap) R.string.hide_map else R.string.show_map) to ::toggleMap, R.string.open_measure to ::openMeasure,
    )

    private fun toggleMap() {
        renderer.withMap = !renderer.withMap
        if (!renderer.withMap) map.clear()   // 出すときは、次のコマで出てくる
    }

    override fun speedText() = speed?.let {
        "枠 ${it.framesPerSecond}コマ/秒、認識 ${it.how}・${it.detectMs}ミリ秒、見分け ${it.lookMs}ミリ秒、数えた物 ${last?.let { s -> s.totals.sumOf { t -> t.second } + s.unknown } ?: 0}"
    }.orEmpty()

    private fun showTotal() {
        val s = last ?: return
        val lines = lines(s)
        if (lines.isEmpty()) return
        AlertDialog.Builder(this).setTitle(R.string.total).setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.copy) { _, _ -> copy(s.totals.joinToString("\n") { (name, n) -> "$name\t$n" }) }
            .setNegativeButton(R.string.start_over) { _, _ -> askStartOver() }.show()
    }

    override fun namesInUse() = last?.totals.orEmpty().map { it.first }

    override fun forget(name: String) {
        super.forget(name)
        gl.queueEvent { renderer.shelf.forget(name) }
    }

    private fun askStartOver() = confirmClear { gl.queueEvent { renderer.startOver(); runOnUiThread { map.clear() } } }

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
        val picker = ItemPicker(this, item.name, catalog.names)
        val spot = item.takeIf { it.state != State.MEASURING }
        picker.show(
            onPick = { name ->
                gl.queueEvent {
                    val chosen = spot?.let(renderer::spotFor)
                    if (chosen != null) renderer.shelf.choose(chosen, name)
                    // 認識が途切れている物は、数えたときの見た目で覚える
                    if (item.id < 0) chosen?.look?.let { v -> vision.teach(item.id, name, v) { match -> renderer.shelf.rematch(match) } }
                }
                if (item.id > 0) look.whenReady { v -> vision.teach(item.id, name, v) { match -> renderer.shelf.rematch(match) } }
            },
            onForget = ::forget,
            onSkip = if (spot == null || item.state == State.IGNORED) null else {
                { gl.queueEvent { renderer.spotFor(spot)?.ignored = true } }
            },
            onLoad = ::askCatalog, onClosed = { asking = false },
        )
        if (spot != null) gl.queueEvent { renderer.spotFor(spot)?.photo?.let { p -> runOnUiThread { picker.setPhoto(p) } } }
        vision.pick(item, names = { taught -> runOnUiThread { picker.addTaught(taught) } }) { v, similar ->
            // 認識が途切れている物は、今そこに写っている物と限らないので、今の見た目は使わない
            if (item.id > 0) runOnUiThread { if (v != null) { look.set(v); picker.setSimilar(similar) } }
        }
    }
}
