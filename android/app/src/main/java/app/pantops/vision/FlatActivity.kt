package app.pantops.vision

import android.util.Log
import android.util.Size
import android.widget.Toast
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
import kotlin.math.min

/** AR を使えない端末用。位置は分からないので、今写っている物だけを数える */
class FlatActivity : VisionActivity() {
    private val view by lazy { PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    private var pixels = ByteArray(0)
    private var cameraStarted = false
    private var speed: Vision.Speed? = null

    override fun cameraView() = view
    override fun createVision(onError: (Exception) -> Unit) = Vision(this, models, onItems = ::onItems, onError = onError)
    override fun menu() = emptyList<Pair<Int, () -> Unit>>()
    override fun speedText() = speed?.toString().orEmpty()

    override fun startCamera() {
        if (cameraStarted) return
        cameraStarted = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (isDestroyed) return@addListener
            try {
                bind(future.get())
            } catch (e: Exception) {
                Log.e(TAG, "カメラを開けない", e)
                tell(getString(R.string.camera_failed, e.message ?: e.javaClass.simpleName))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bind(provider: ProcessCameraProvider) {
        // 映像と認識を同じ 16:9 にそろえる。違うと枠がずれる。4:3 だと縦長の画面で左右が大きく切れる
        val ratio = AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .build()
        preview.surfaceProvider = view.surfaceProvider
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

    /** 触れた物の品目を、一覧から選んでもらう。選んだ名前は、似た見た目の物すべてに付く */
    override fun askName(item: Shown) {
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
            onForget = ::forget, onLoad = ::askCatalog, onClosed = { asking = false },
        )
        vision.pick(item, names = { taught -> runOnUiThread { picker.addTaught(taught) } }) { v, similar ->
            runOnUiThread {
                if (v == null) Toast.makeText(this, R.string.cannot_learn, Toast.LENGTH_LONG).show()
                else { look.set(v); picker.setSimilar(similar) }
            }
        }
    }

    private fun onItems(items: List<Shown>, speed: Vision.Speed) = runOnUiThread {
        overlay.show(items)
        val unknown = items.count { it.name == null }
        counts.text = if (items.isEmpty()) getString(R.string.point_at)
        else (
            countByName(items).map { (name, n) -> getString(R.string.count_line, name, n) } +
                if (unknown > 0) listOf(getString(R.string.unknown, unknown)) else emptyList()
            ).joinToString("\n")
        this.speed = speed
        tell(if (speed.detectMs == 0L) getString(R.string.preparing) else if (vision.hot) getString(R.string.hot) else null)
    }
}
