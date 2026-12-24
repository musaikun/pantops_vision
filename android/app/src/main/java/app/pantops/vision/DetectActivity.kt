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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.min

/** カメラに写った物の名前と個数を、その場で出す。確定の操作は無い。物に触れると品目を選べる */
class DetectActivity : ComponentActivity() {
    private lateinit var counts: TextView
    private lateinit var status: TextView
    private lateinit var overlay: TrackOverlay
    private lateinit var allow: Button
    private lateinit var update: Button
    private lateinit var fetch: Button
    private lateinit var vision: Vision
    private lateinit var models: Models
    private lateinit var catalog: Catalog
    private lateinit var updater: Updater
    private val network = Executors.newFixedThreadPool(2)
    private var progress: String? = null   // 取得の進み具合。あるあいだは下の行に出す
    private var fetching = false
    private var checkedMs = 0L
    private var pixels = ByteArray(0)
    private var cameraStarted = false
    private var asking = false

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else showNeedsCamera()
    }

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmCatalog { readFile(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_detect)
        counts = findViewById(R.id.counts)
        status = findViewById(R.id.status)
        overlay = findViewById(R.id.overlay)
        allow = findViewById(R.id.allow)
        fillScreen()
        update = findViewById(R.id.update)
        fetch = findViewById(R.id.fetch)
        models = Models(this)
        catalog = Catalog(File(filesDir, "catalog.txt"))
        updater = Updater(this) { message -> updateFailed(message) }
        updater.start()
        vision = Vision(this, models, ::onItems) { e ->
            runOnUiThread { status.text = getString(R.string.detect_failed, e.message ?: e.javaClass.simpleName) }
        }
        overlay.onPick = ::askName
        allow.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        status.setOnClickListener { showDiagnosis() }
        findViewById<View>(R.id.items).setOnClickListener { askCatalog() }
        findViewById<View>(R.id.measure).setOnClickListener { startActivity(Intent(this, StartActivity::class.java)) }
        if (!hasCamera()) askCamera.launch(Manifest.permission.CAMERA)
    }

    /** 映像は画面の端まで。時計と操作の帯は隠し、端からなぞると出る。文字だけはカメラの穴を避ける */
    private fun fillScreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val bottom = findViewById<View>(R.id.bottom)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val dp = resources.displayMetrics.density
            (counts.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (safe.top + 12 * dp).toInt()
            counts.requestLayout()
            overlay.labelTop = safe.top.toFloat()
            bottom.setPadding(bottom.paddingLeft, 0, bottom.paddingRight, (safe.bottom + 8 * dp).toInt())
            insets
        }
    }

    override fun onStart() {
        super.onStart()
        fetchModels(askFirst = isMetered(this))
        checkUpdate()
        if (hasCamera()) startCamera()   // 設定の画面で許可して戻ってきたときもここで始まる
    }

    /** 認識モデルを取る（最初の1回だけ）。モバイル回線のときは、押してもらってから始める */
    private fun fetchModels(askFirst: Boolean) {
        if (fetching || (models.canFind && models.canTell)) return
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
                "${Report.text()}\n---\n$log"
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                AlertDialog.Builder(this).setTitle(R.string.diagnosis).setMessage(text)
                    .setPositiveButton(R.string.copy) { _, _ ->
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("診断", text))
                        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(R.string.close, null).show()
            }
        }
    }

    private fun say(s: String?) {
        progress = s
        if (s != null) status.text = s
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

    private fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun showNeedsCamera() {
        status.setText(R.string.needs_camera)
        allow.visibility = View.VISIBLE
    }

    private fun startCamera() {
        if (cameraStarted) return
        cameraStarted = true
        allow.visibility = View.GONE
        status.setText(R.string.preparing)
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (isDestroyed) return@addListener
            try {
                bind(future.get())
            } catch (e: Exception) {
                Log.e(TAG, "カメラを開けない", e)
                status.text = getString(R.string.camera_failed, e.message ?: e.javaClass.simpleName)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bind(provider: ProcessCameraProvider) {
        // 映像と認識を同じ 16:9 にそろえる。違うと枠がずれる。4:3 だと縦長の画面で左右が大きく切れる
        val ratio = AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .build()
        preview.surfaceProvider = findViewById<PreviewView>(R.id.preview).surfaceProvider
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setOutputImageRotationEnabled(true)
            .build()
        analysis.setAnalyzer(vision.camera) { image -> image.use { analyze(it) } }
        provider.unbindAll()
        provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
    }

    private fun analyze(image: ImageProxy) {
        val plane = image.planes[0]
        val size = plane.buffer.remaining()
        if (pixels.size != size) pixels = ByteArray(size)
        plane.buffer.get(pixels)
        if (overlay.width == 0 || overlay.height == 0) return
        // 画面に見えている真ん中だけを使う。見えない所の物は数えない
        val w = min(image.width, image.height * overlay.width / overlay.height)
        val h = min(image.height, image.width * overlay.height / overlay.width)
        vision.onFrame(Frame(pixels, plane.rowStride, (image.width - w) / 2, (image.height - h) / 2, w, h))
    }

    private fun onItems(items: List<Shown>, speed: Vision.Speed) = runOnUiThread {
        overlay.show(items)
        val unknown = items.count { it.name == null }
        counts.text = if (items.isEmpty()) getString(R.string.point_at)
        else (
            countByName(items).map { (name, n) -> getString(R.string.count_line, name, n) } +
                if (unknown > 0) listOf(getString(R.string.unknown, unknown)) else emptyList()
            ).joinToString("\n")
        status.text = progress ?: if (speed.detectMs == 0L) getString(R.string.preparing)
        else getString(R.string.speed, speed.framesPerSecond, speed.how, speed.detectMs, speed.lookMs, BuildConfig.VERSION_NAME)
    }

    /** 触れた物の品目を、一覧から選んでもらう。選んだ名前は、似た見た目の物すべてに付く */
    private fun askName(item: Shown) {
        if (asking) return
        if (!models.canTell) {
            Toast.makeText(this, R.string.still_fetching, Toast.LENGTH_LONG).show()
            return
        }
        asking = true
        val look = PendingLook()
        val picker = ItemPicker(this, item.name, catalog.names)
        picker.show(
            onPick = { name -> look.whenReady { vision.teach(item.id, name, it) } },
            onForget = vision::forget, onLoad = ::askCatalog, onClosed = { asking = false },
        )
        vision.pick(item, names = { taught -> runOnUiThread { picker.addTaught(taught) } }) { v, similar ->
            runOnUiThread {
                if (v == null) Toast.makeText(this, R.string.cannot_learn, Toast.LENGTH_LONG).show()
                else { look.set(v); picker.setSimilar(similar) }
            }
        }
    }

    /** 品目の一覧を読み込む。pantops の棚卸CSVか、コピーした一覧 */
    private fun askCatalog() {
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

    /** 名前を入れ終わるのと、見た目を読み終わるのと、どちらが先でもよいようにする（画面のスレッドだけで使う） */
    private class PendingLook {
        private var value: FloatArray? = null
        private var waiting: ((FloatArray) -> Unit)? = null
        fun set(v: FloatArray) { value = v; waiting?.invoke(v) }
        fun whenReady(f: (FloatArray) -> Unit) { value?.let(f) ?: run { waiting = f } }
    }

    override fun onDestroy() {
        super.onDestroy()
        vision.close()
        updater.stop()
        network.shutdownNow()
    }

    private companion object {
        const val TAG = "DetectActivity"
        const val MAX_FILE = 5_000_000
        val LOG_WORDS = listOf("litert", "tflite", "ml_drift", "opencl", "OnDevice")
    }
}
