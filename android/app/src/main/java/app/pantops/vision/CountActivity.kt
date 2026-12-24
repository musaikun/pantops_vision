package app.pantops.vision

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import java.io.File

/** 棚を動かしながら数える画面。空間の位置で覚えるので、通り過ぎても戻っても1つの物は1回だけ数える */
class CountActivity : ComponentActivity() {
    private lateinit var gl: GLSurfaceView
    private lateinit var renderer: CountRenderer
    private lateinit var vision: Vision
    private lateinit var overlay: TrackOverlay
    private lateinit var counts: TextView
    private lateinit var status: TextView
    private lateinit var catalog: Catalog
    private var session: Session? = null
    private var running = false
    private var installAsked = false
    private var asking = false
    private var lost = false
    @Volatile private var speed: Vision.Speed? = null
    private var failure: String? = null
    private var last: CountState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_count)
        overlay = findViewById(R.id.overlay)
        counts = findViewById(R.id.counts)
        status = findViewById(R.id.status)
        val bottom = findViewById<View>(R.id.bottom)
        fillScreen { top, end ->
            val dp = resources.displayMetrics.density
            (counts.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (top + 12 * dp).toInt()
            counts.requestLayout()
            overlay.labelTop = top.toFloat()
            bottom.setPadding(bottom.paddingLeft, 0, bottom.paddingRight, (end + 8 * dp).toInt())
        }
        catalog = Catalog(File(filesDir, "catalog.txt"))
        gl = findViewById(R.id.gl)
        renderer = CountRenderer(
            rotation = { @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation },
            vision = { vision }, onState = { s -> runOnUiThread { show(s) } },
        )
        vision = Vision(this, Models(this), { gl.queueEvent(it) }, { items, sp -> renderer.onItems(items); speed = sp }) { e ->
            runOnUiThread { failure = getString(R.string.detect_failed, e.message ?: e.javaClass.simpleName) }
        }
        gl.preserveEGLContextOnPause = true
        gl.setEGLContextClientVersion(2)
        gl.setRenderer(renderer)
        overlay.onPick = ::askName
        findViewById<View>(R.id.finish).setOnClickListener { showResult() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = showResult()
        })
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { leave(); return }
        val s = session ?: open() ?: return
        try {
            s.resume()
        } catch (e: CameraNotAvailableException) {
            fail("カメラが使えません。ほかのアプリを閉じてください", e)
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
        } catch (e: UnavailableUserDeclinedInstallationException) {
            fail("棚を数えるには Google Play Services for AR が要ります", e)
        } catch (e: UnavailableException) {
            fail("この端末では棚を数える機能を使えません", e)
        }
        return null
    }

    override fun onPause() {
        super.onPause()
        if (!running) return
        running = false
        // 描画を止めてから AR を止める
        gl.onPause()
        session?.pause()
    }

    override fun onDestroy() {
        renderer.session = null
        vision.close()
        session?.close()
        session = null
        super.onDestroy()
    }

    private fun fail(message: String, e: Exception) {
        Log.e("Vision", message, e)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        leave()
    }

    /** 認識モデルを2つの画面で同時に持たないように、前の画面は閉じてある。戻るときは開き直す */
    private fun leave() {
        startActivity(Intent(this, DetectActivity::class.java))
        finish()
    }

    private fun show(s: CountState) {
        last = s
        overlay.show(s.items)
        val lines = lines(s)
        counts.text = if (lines.isEmpty()) getString(R.string.count_how) else lines.joinToString("\n")
        if (s.lost && !lost) {
            lost = true
            Toast.makeText(this, R.string.place_lost, Toast.LENGTH_LONG).show()
        }
        val sp = speed
        status.text = failure ?: when {
            s.lost -> getString(R.string.place_lost)
            !s.tracking -> reasonText(s.reason)
            sp == null || sp.detectMs == 0L -> getString(R.string.preparing)
            else -> getString(R.string.speed, sp.framesPerSecond, sp.how, sp.detectMs, sp.lookMs, BuildConfig.VERSION_NAME)
        }
    }

    private fun lines(s: CountState) = s.totals.map { (name, n) -> getString(R.string.count_line, name, n) } +
        if (s.unknown > 0) listOf(getString(R.string.unknown, s.unknown)) else emptyList()

    /** 続きからは数えられないので、終える前に結果を見せる */
    private fun showResult() {
        val s = last
        val lines = s?.let(::lines).orEmpty()
        if (lines.isEmpty()) { leave(); return }
        AlertDialog.Builder(this).setTitle(R.string.total).setMessage(lines.joinToString("\n") + "\n\n" + getString(R.string.result_note))
            .setPositiveButton(R.string.go_on, null)
            .setNeutralButton(R.string.copy) { _, _ ->
                val text = s!!.totals.joinToString("\n") { (name, n) -> "$name\t$n" }
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("個数", text))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.end) { _, _ -> leave() }.show()
    }

    /** 触れた物の名前を選ぶ。数えたくない物は外せる */
    private fun askName(item: Shown) {
        if (asking) return
        asking = true
        val look = PendingLook()
        val picker = ItemPicker(this, item.name, catalog.names)
        val spot = item.takeIf { it.state != State.MEASURING }
        picker.show(
            onPick = { name ->
                gl.queueEvent { spot?.let(renderer::spotFor)?.let { renderer.shelf.choose(it, name) } }
                if (item.id > 0) look.whenReady { v -> vision.teach(item.id, name, v) { match -> renderer.shelf.rematch(match) } }
            },
            onForget = { name -> vision.forget(name); gl.queueEvent { renderer.shelf.forget(name) } },
            onSkip = if (spot == null || item.state == State.IGNORED) null else {
                { gl.queueEvent { renderer.spotFor(spot)?.ignored = true } }
            },
            onLoad = null, onClosed = { asking = false },
        )
        vision.pick(item, names = { taught -> runOnUiThread { picker.addTaught(taught) } }) { v, similar ->
            // 枠の無い物は、今そこに写っている物と限らないので、見た目は覚えない
            if (item.id > 0) runOnUiThread { if (v != null) { look.set(v); picker.setSimilar(similar) } }
        }
    }
}
