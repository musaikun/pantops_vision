package app.pantops.vision

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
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
import java.util.concurrent.Executors

/** カメラに写った物の名前と個数を、その場で出す。確定の操作は無い */
class DetectActivity : ComponentActivity() {
    private lateinit var counts: TextView
    private lateinit var status: TextView
    private lateinit var overlay: TrackOverlay
    private lateinit var allow: Button

    /** 認識は必ずこの1本のスレッドで行う */
    private val worker = Executors.newSingleThreadExecutor()
    private var detector: Detector? = null
    private var failed = false
    private val tracker = Tracker()
    private var pixels = ByteArray(0)
    private var cameraStarted = false

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else showNeedsCamera()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_detect)
        padForSystemBars(findViewById(R.id.root)) { v, top, bottom -> v.setPadding(0, top, 0, bottom) }
        counts = findViewById(R.id.counts)
        status = findViewById(R.id.status)
        overlay = findViewById(R.id.overlay)
        allow = findViewById(R.id.allow)
        allow.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        findViewById<View>(R.id.measure).setOnClickListener { startActivity(Intent(this, StartActivity::class.java)) }
        if (!hasCamera()) askCamera.launch(Manifest.permission.CAMERA)
    }

    override fun onStart() {
        super.onStart()
        if (hasCamera()) startCamera()   // 設定の画面で許可して戻ってきたときもここで始まる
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
        // 映像と認識を同じ 4:3 にそろえる。違うと枠がずれる
        val ratio = AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .build()
        preview.surfaceProvider = findViewById<PreviewView>(R.id.preview).surfaceProvider
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setOutputImageRotationEnabled(true)
            .build()
        analysis.setAnalyzer(worker) { image -> image.use { analyze(it) } }
        provider.unbindAll()
        provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
    }

    private fun analyze(image: ImageProxy) {
        if (failed) return
        try {
            val d = detector ?: Detector(assets).also { detector = it }
            val start = SystemClock.elapsedRealtime()
            val plane = image.planes[0]
            val size = plane.buffer.remaining()
            if (pixels.size != size) pixels = ByteArray(size)
            plane.buffer.get(pixels)
            val found = d.detect(pixels, image.width, image.height, plane.rowStride)
            val now = SystemClock.elapsedRealtime()
            val tracks = tracker.update(found, now)
            val aspect = image.width.toFloat() / image.height
            val info = getString(R.string.speed, if (d.onGpu) "GPU" else "CPU", now - start)
            runOnUiThread { show(tracks, aspect, info) }
        } catch (e: Exception) {
            failed = true
            Log.e(TAG, "認識に失敗", e)
            runOnUiThread { status.text = getString(R.string.detect_failed, e.message ?: e.javaClass.simpleName) }
        }
    }

    private fun show(tracks: List<Track>, aspect: Float, info: String) {
        if (isDestroyed) return
        overlay.show(tracks, aspect)
        counts.text = if (tracks.isEmpty()) getString(R.string.point_at)
        else countByLabel(tracks).joinToString("\n") { (name, n) -> getString(R.string.count_line, name, n) }
        status.text = info
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.execute { detector?.close(); detector = null; failed = true }
        worker.shutdown()
    }

    private companion object { const val TAG = "DetectActivity" }
}
