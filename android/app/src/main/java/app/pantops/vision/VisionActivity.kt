package app.pantops.vision

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * 棚卸の画面の土台。認識モデルの取得、品目の一覧、更新、許可を受け持つ。
 * カメラの使い方だけが違う: [CountActivity] は空間の位置で数える。AR を使えない端末では [FlatActivity]
 */
abstract class VisionActivity : ComponentActivity() {
    protected lateinit var counts: TextView
    private lateinit var status: TextView
    protected lateinit var overlay: TrackOverlay
    private lateinit var allow: Button
    private lateinit var update: Button
    private lateinit var fetch: Button
    protected lateinit var vision: Vision
    protected lateinit var models: Models
    protected lateinit var catalog: Catalog
    private lateinit var updater: Updater
    protected val network = Executors.newFixedThreadPool(2)
    private var progress: String? = null   // 取得の進み具合。あるあいだは下の行に出す
    private var failure: String? = null
    private var fetching = false
    private var checkedMs = 0L
    protected var asking = false

    /** 映像を出す部品。画面のいちばん下に敷く */
    protected abstract fun cameraView(): View
    protected abstract fun createVision(onError: (Exception) -> Unit): Vision
    /** カメラの許可があるとき、画面が前に出るたびに呼ぶ */
    protected abstract fun startCamera()
    protected abstract fun askName(item: Shown)
    /** 画面ごとのメニュー。題と、押したときの動き */
    protected abstract fun menu(): List<Pair<Int, () -> Unit>>
    /** 診断に足す、今の速さ */
    protected abstract fun speedText(): String

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) showNeedsCamera()
    }

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmCatalog { readFile(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        counts = findViewById(R.id.counts)
        status = findViewById(R.id.status)
        overlay = findViewById(R.id.overlay)
        allow = findViewById(R.id.allow)
        val bottom = findViewById<View>(R.id.bottom)
        fillScreen { top, end ->
            val dp = resources.displayMetrics.density
            (counts.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (top + 12 * dp).toInt()
            counts.requestLayout()
            overlay.labelTop = top.toFloat()
            bottom.setPadding(bottom.paddingLeft, 0, bottom.paddingRight, (end + 8 * dp).toInt())
        }
        update = findViewById(R.id.update)
        fetch = findViewById(R.id.fetch)
        models = Models(this)
        catalog = Catalog(File(filesDir, "catalog.txt"))
        updater = Updater(this) { message -> updateFailed(message) }
        updater.start()
        vision = createVision { e ->
            runOnUiThread { failure = getString(R.string.detect_failed, e.message ?: e.javaClass.simpleName); tell(null) }
        }
        vision.onLesson = ::showLesson
        findViewById<FrameLayout>(R.id.camera).addView(cameraView())
        overlay.onPick = ::askName
        allow.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        findViewById<View>(R.id.menu).setOnClickListener { showMenu() }
        if (!hasCamera()) askCamera.launch(Manifest.permission.CAMERA)
    }

    override fun onStart() {
        super.onStart()
        fetchModels(askFirst = isMetered(this))
        checkUpdate()
    }

    override fun onResume() {
        super.onResume()
        if (!hasCamera()) return   // 設定の画面で許可して戻ってきたときは、ここから先へ進む
        allow.visibility = View.GONE
        startCamera()
    }

    private fun showMenu() {
        val all = menu() + listOf<Pair<Int, () -> Unit>>(R.string.registered to ::showRegistered, R.string.items to ::askCatalog, R.string.diagnosis to ::showDiagnosis)
        AlertDialog.Builder(this).setItems(all.map { getString(it.first) }.toTypedArray()) { _, i -> all[i].second() }.show()
    }

    private var learning: String? = null

    private fun showLesson(name: String, views: Int, done: Boolean) = runOnUiThread {
        learning = if (done) null else getString(R.string.learning, name, views)
        tell(null)
        if (done) Toast.makeText(this, getString(R.string.learned, name, views), Toast.LENGTH_SHORT).show()
    }

    /** 困ったときだけ下の行に出す。普段は空けておく */
    protected fun tell(message: String?) {
        status.text = failure ?: progress ?: learning ?: message ?: ""
    }

    protected fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    /** 認識モデルを取る（最初の1回だけ）。モバイル回線のときは、押してもらってから始める */
    private fun fetchModels(askFirst: Boolean) {
        if (fetching || models.complete) return
        if (askFirst) {
            say(getString(R.string.needs_models))
            fetch.text = getString(R.string.fetch_models, models.megabytesLeft)
            fetch.visibility = View.VISIBLE
            fetch.setOnClickListener { fetchModels(askFirst = false) }
            return
        }
        fetching = true
        fetch.visibility = View.GONE
        say(getString(R.string.fetching, 0))
        network.execute {
            val failure = try {
                models.fetch({ p -> runOnUiThread { say(getString(R.string.fetching, p)) } }, { isDestroyed })
                null
            } catch (e: Exception) {
                Log.w(TAG, "モデルを取れない", e)
                e
            }
            runOnUiThread {
                fetching = false
                if (failure == null) say(null)
                else {
                    say(getString(R.string.fetch_failed, failure.message ?: failure.javaClass.simpleName))
                    fetch.setText(R.string.retry)
                    fetch.visibility = View.VISIBLE
                    fetch.setOnClickListener { fetchModels(askFirst = false) }
                }
            }
        }
    }

    /** 認識が遅い・動かないときに、理由を見てコピーできるようにする。自動では送らない */
    private fun showDiagnosis() {
        network.execute {
            // アプリから読めるのは自分の記録だけ
            val log = try {
                Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "brief", "-t", "4000")).inputStream.bufferedReader().useLines { lines ->
                    lines.filter { l -> LOG_WORDS.any { l.contains(it, ignoreCase = true) } && !l.contains("\tat ") }.toList().takeLast(60)
                }.joinToString("\n") { it.take(300) }
            } catch (e: Exception) {
                "記録を読めない: ${e.message}"
            }
            val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE
            val text = "v${BuildConfig.VERSION_NAME}\n${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} / $soc\n" +
                "${speedText()}\n${Report.text()}\n---\n$log"
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                AlertDialog.Builder(this).setTitle(R.string.diagnosis).setMessage(text)
                    .setPositiveButton(R.string.copy) { _, _ -> copy(text) }
                    .setNegativeButton(R.string.close, null).show()
            }
        }
    }

    protected fun say(s: String?) {
        progress = s
        tell(null)
    }

    private fun checkUpdate() {
        val now = SystemClock.elapsedRealtime()
        if (checkedMs != 0L && now - checkedMs < 10 * 60_000) return
        checkedMs = now
        network.execute {
            val r = try { updater.newer() } catch (e: Exception) { Log.w(TAG, "新しい版を確かめられない", e); null }
            if (r != null) runOnUiThread {
                update.text = getString(R.string.update_to, r.name)
                update.visibility = View.VISIBLE
                update.setOnClickListener { installUpdate(r) }
            }
        }
    }

    private fun installUpdate(r: Release) {
        update.isEnabled = false
        network.execute {
            try {
                updater.install(r) { n -> runOnUiThread { update.text = getString(R.string.updating, n / 1_000_000) } }
            } catch (e: Exception) {
                Log.w(TAG, "更新できない", e)
                runOnUiThread { updateFailed(e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    private fun updateFailed(message: String) {
        update.isEnabled = true
        update.setText(R.string.update_again)
        if (message.isNotEmpty()) Toast.makeText(this, getString(R.string.update_failed, message), Toast.LENGTH_LONG).show()
    }

    protected fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun showNeedsCamera() {
        status.setText(R.string.needs_camera)
        allow.visibility = View.VISIBLE
    }

    /** 数えた物に付いている名前。覚えた品目と一緒に消せるようにする */
    protected open fun namesInUse(): List<String> = emptyList()
    protected open fun forget(name: String) { vision.forget(name) }

    /** 登録した品目を選んで消す。数えた物は残り、名前だけが外れる */
    private fun showRegistered() = vision.taught { taught ->
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            val names = (taught + namesInUse()).distinct().sorted()
            val on = BooleanArray(names.size)
            val dialog = AlertDialog.Builder(this).setNegativeButton(R.string.close, null)
            if (catalog.names.isNotEmpty()) dialog.setNeutralButton(R.string.clear_items) { _, _ -> askClearCatalog() }
            if (names.isEmpty()) { dialog.setMessage(R.string.nothing_registered).show(); return@runOnUiThread }
            val shown = dialog.setTitle(R.string.choose_to_delete)
                .setMultiChoiceItems(names.toTypedArray(), on) { d, i, checked ->
                    on[i] = checked
                    (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = on.any { it }
                }
                .setPositiveButton(R.string.delete) { _, _ -> names.filterIndexed { i, _ -> on[i] }.forEach(::forget) }
                .show()
            shown.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        }
    }

    private fun askClearCatalog() {
        AlertDialog.Builder(this).setMessage(getString(R.string.clear_items_ask, catalog.names.size))
            .setPositiveButton(R.string.delete) { _, _ ->
                try { catalog.replace(emptyList()) } catch (e: Exception) { Toast.makeText(this, e.message, Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** 品目の一覧を読み込む。pantops の棚卸CSVか、コピーした一覧 */
    protected fun askCatalog() {
        val n = catalog.names.size
        AlertDialog.Builder(this)
            .setTitle(if (n == 0) getString(R.string.no_items) else getString(R.string.items_loaded, n))
            .setMessage(R.string.items_how)
            .setPositiveButton(R.string.open_file) { _, _ -> openFile.launch(arrayOf("*/*")) }
            .setNeutralButton(R.string.paste) { _, _ ->
                val clip = getSystemService(ClipboardManager::class.java).primaryClip
                confirmCatalog { clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty() }
            }
            .setNegativeButton(R.string.close, null).show()
    }

    /** 違うファイルで上書きしないように、中身を見せてから入れ替える */
    private fun confirmCatalog(read: () -> String) = network.execute {
        val result = runCatching { parseItemNames(read()) }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            val names = result.getOrDefault(emptyList())
            val dialog = AlertDialog.Builder(this)
            if (names.isEmpty()) {
                val why = result.exceptionOrNull()?.also { Log.w(TAG, "一覧を読めない", it) }?.message
                dialog.setMessage(why ?: getString(R.string.no_items_found)).setPositiveButton(R.string.close, null).show()
                return@runOnUiThread
            }
            val head = names.take(8).joinToString("\n") + if (names.size > 8) "\n…" else ""
            dialog.setTitle(getString(R.string.use_items, names.size)).setMessage(head)
                .setPositiveButton(R.string.use) { _, _ ->
                    try {
                        catalog.replace(names)
                        Toast.makeText(this, getString(R.string.items_loaded, names.size), Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton(R.string.cancel, null).show()
        }
    }

    private fun readFile(uri: Uri): String {
        val bytes = contentResolver.openInputStream(uri)?.use { s ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = s.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                require(out.size() <= MAX_FILE) { getString(R.string.file_too_big) }
            }
            out.toByteArray()
        }
        return decodeText(bytes ?: ByteArray(0))
    }

    override fun onDestroy() {
        super.onDestroy()
        vision.close()
        updater.stop()
        network.shutdownNow()
    }

    protected companion object {
        const val TAG = "Vision"
        const val MAX_FILE = 5_000_000
        val LOG_WORDS = listOf("litert", "tflite", "ml_drift", "opencl", "OnDevice")
    }
}
