package app.pantops.vision

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 測定の画面。測定の中身（Experiment）は画面のスレッドだけが触る */
class MeasureActivity : Activity() {
    private val experiment = Experiment()
    private lateinit var gl: GLSurfaceView
    private lateinit var renderer: ArRenderer
    private lateinit var overlay: OverlayView
    private lateinit var status: TextView
    private lateinit var live: TextView
    private lateinit var recordButton: Button
    private lateinit var marksBox: CheckBox

    private var session: Session? = null
    private var running = false
    private var installRequested = false
    private var depth = false
    private var tracking = false
    private var sampling = false
    private var anchorLost = false
    private var trackingLosses = 0
    private val startedAt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_measure)
        val top = findViewById<View>(R.id.top)
        val bottom = findViewById<View>(R.id.bottom)
        padForSystemBars(findViewById(R.id.root)) { _, t, b -> top.setPadding(0, t, 0, 0); bottom.setPadding(0, 0, 0, b) }

        overlay = findViewById(R.id.overlay)
        status = findViewById(R.id.status)
        live = findViewById(R.id.live)
        recordButton = findViewById(R.id.record)
        marksBox = findViewById(R.id.marks)
        renderer = ArRenderer(
            rotation = { @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation },
            onFrame = { f -> runOnUiThread { showFrame(f) } },
            onSample = { m -> runOnUiThread { onSample(m) } },
        )
        gl = findViewById(R.id.gl)
        gl.preserveEGLContextOnPause = true
        gl.setEGLContextClientVersion(2)
        gl.setRenderer(renderer)

        recordButton.setOnClickListener { sampling = true; renderer.requestSample(); refresh() }
        findViewById<Button>(R.id.undo).setOnClickListener { if (!sampling && experiment.undo()) changed() }
        findViewById<Button>(R.id.skip).setOnClickListener {
            if (!sampling && experiment.round > 1 && !experiment.roundDone) { experiment.skip(); changed() }
        }
        findViewById<Button>(R.id.next).setOnClickListener { if (!sampling) askNextRound() }
        findViewById<Button>(R.id.result).setOnClickListener { showResult() }
        marksBox.isChecked = true
        marksBox.setOnCheckedChangeListener { _, _ -> refresh() }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            return
        }
        val s = session ?: createSession() ?: return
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

    override fun onPause() {
        super.onPause()
        if (!running) return
        running = false
        // 描画を止めてから AR を止める（逆だと、止まった AR を進めようとする）
        gl.onPause()
        session?.pause()
    }

    override fun onDestroy() {
        renderer.session = null
        session?.close()
        session = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        // 中断されたときは空で届く。その場合は onResume がもう一度たずねる
        if (grantResults.isEmpty() || grantResults[0] == PackageManager.PERMISSION_GRANTED) return
        if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        Toast.makeText(this, "測定にはカメラの許可が要ります", Toast.LENGTH_LONG).show()
        finish()
    }

    @SuppressLint("GestureBackNavigation")   // manifest で新しい戻る操作を切ってある
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        AlertDialog.Builder(this).setMessage("測定を終えますか？続きからは測れません")
            .setPositiveButton("終える") { _, _ -> finish() }
            .setNegativeButton("続ける", null).show()
    }

    /** ARCore の導入が要るときは null を返す（導入の画面から戻ると onResume がもう一度呼ぶ） */
    private fun createSession(): Session? {
        try {
            if (ArCoreApk.getInstance().requestInstall(this, !installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                installRequested = true
                return null
            }
            val s = Session(this)
            depth = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
            s.configure(Config(s).apply {
                depthMode = if (depth) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
                focusMode = Config.FocusMode.AUTO
                planeFindingMode = Config.PlaneFindingMode.DISABLED
                lightEstimationMode = Config.LightEstimationMode.DISABLED
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            })
            session = s
            if (!depth) Toast.makeText(this, "この機種は深度に非対応です。位置が取れにくくなります", Toast.LENGTH_LONG).show()
            return s
        } catch (e: UnavailableUserDeclinedInstallationException) {
            fail("測定には Google Play Services for AR が要ります", e)
        } catch (e: UnavailableException) {
            fail("この端末では AR を使えません", e)
        }
        return null
    }

    private fun fail(message: String, e: Exception) {
        Log.e("Vision", message, e)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun onSample(m: Measurement?) {
        sampling = false
        if (m == null) {
            Toast.makeText(this, "位置が取れません。端末をゆっくり左右に動かしてから、もう一度", Toast.LENGTH_SHORT).show()
            refresh()
            return
        }
        experiment.record(m)
        changed()
        if (experiment.roundDone) askNextRound()
    }

    private fun showFrame(f: FrameState) {
        if (tracking && !f.tracking) trackingLosses++
        if (f.anchorLost && !anchorLost) {
            Toast.makeText(this, "空間の基準を失いました。結果を保存して、最初からやり直してください", Toast.LENGTH_LONG).show()
        }
        val changed = tracking != f.tracking || anchorLost != f.anchorLost
        tracking = f.tracking
        anchorLost = f.anchorLost
        overlay.marks = f.marks
        live.text = when {
            f.anchorLost -> "空間の基準を失いました"
            !f.tracking -> reasonText(f.reason)
            f.distance == null -> "＋の先の位置が取れません"
            else -> "＋の先まで ${Experiment.cm(f.distance)}"
        }
        if (changed) refresh()
    }

    private fun reasonText(r: TrackingFailureReason): String = when (r) {
        TrackingFailureReason.INSUFFICIENT_LIGHT -> "暗すぎます"
        TrackingFailureReason.EXCESSIVE_MOTION -> "動きが速すぎます"
        TrackingFailureReason.INSUFFICIENT_FEATURES -> "模様のある所を映してください"
        TrackingFailureReason.CAMERA_UNAVAILABLE -> "カメラが使えません"
        else -> "端末をゆっくり動かして、まわりを映してください"
    }

    private fun changed() { save(); refresh() }

    private fun refresh() {
        val e = experiment
        status.text = when {
            sampling -> "${e.nextTarget}番を記録中。動かさないで"
            e.round == 1 -> "1周目: ${e.nextTarget}番の目印に＋を合わせて記録"
            e.roundDone -> "${e.round}周目（${e.kind.label}）が終わりました"
            else -> "${e.round}周目（${e.kind.label}）: ${e.nextTarget} / ${e.targetCount}番"
        }
        recordButton.isEnabled = tracking && !sampling && !anchorLost && !e.roundDone
        renderer.marks = if (marksBox.isChecked) e.references else emptyMap()
    }

    private fun askNextRound() {
        if (!experiment.canStartRound()) {
            Toast.makeText(this, "この周を終えてから進んでください", Toast.LENGTH_SHORT).show()
            return
        }
        val kinds = listOf(RoundKind.AWAY, RoundKind.STAY)
        AlertDialog.Builder(this).setTitle("次の周の測り方")
            .setItems(arrayOf("離れて戻る（3m以上歩いて、別の角度から）", "その場で（動かずに、もう一度）")) { _, i ->
                experiment.startRound(kinds[i])
                marksBox.isChecked = false   // 前の印が見えると、そこへ合わせてしまう
                refresh()
            }
            .setNegativeButton("まだ", null).show()
    }

    private fun showResult() {
        AlertDialog.Builder(this).setTitle("結果").setMessage(experiment.summary())
            .setPositiveButton("CSVを送る") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "vision-a-$startedAt.csv")
                    .putExtra(Intent.EXTRA_TEXT, csv())
                startActivity(Intent.createChooser(send, null))
            }
            .setNegativeButton("閉じる", null).show()
    }

    private fun csv(): String = experiment.csv(linkedMapOf(
        "started" to startedAt,
        "app" to "0.1.0",
        "device" to "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}",
        "depth_api" to depth.toString(),
        "tracking_losses" to trackingLosses.toString(),
        "condition" to intent.getStringExtra(EXTRA_CONDITION).orEmpty(),
    ))

    /** 途中で落ちても残るよう、1件ごとに端末へ書く */
    private fun save() {
        try {
            File(getExternalFilesDir(null) ?: filesDir, "vision-a-$startedAt.csv").writeText(csv())
        } catch (e: IOException) {
            Log.e("Vision", "保存できない", e)
            Toast.makeText(this, "端末に保存できません。「結果」から送ってください", Toast.LENGTH_LONG).show()
        }
    }

    companion object { const val EXTRA_CONDITION = "condition" }
}
