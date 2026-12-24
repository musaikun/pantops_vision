package app.pantops.vision

import android.app.Activity
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.exceptions.UnavailableException
import java.util.EnumSet
import kotlin.math.abs

/** ARCore の導入が要るときは null を返す（導入の画面から戻ったら、[ask] を false にしてもう一度呼ぶ） */
@Throws(UnavailableException::class)
fun openArSession(activity: Activity, ask: Boolean): Session? {
    if (ArCoreApk.getInstance().requestInstall(activity, ask) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) return null
    return Session(activity).apply {
        configure(Config(this).apply {
            depthMode = if (hasDepth) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
            focusMode = Config.FocusMode.AUTO
            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL   // 店の模型の床に使う
            lightEstimationMode = Config.LightEstimationMode.DISABLED
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
        })
    }
}

val Session.hasDepth get() = isDepthModeSupported(Config.DepthMode.AUTOMATIC)

/** 映像を 1920×1080 に近づける。初めの設定は 640×480 で、ラベルが読めない。始める前に呼ぶ */
fun Session.useSharperImages() {
    val filter = CameraConfigFilter(this).setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30))
    getSupportedCameraConfigs(filter).minByOrNull { abs(it.imageSize.width * it.imageSize.height - 1920 * 1080) }?.let { cameraConfig = it }
}

fun reasonText(r: TrackingFailureReason): String = when (r) {
    TrackingFailureReason.INSUFFICIENT_LIGHT -> "暗すぎます"
    TrackingFailureReason.EXCESSIVE_MOTION -> "動きが速すぎます"
    TrackingFailureReason.INSUFFICIENT_FEATURES -> "模様のある所を映してください"
    TrackingFailureReason.CAMERA_UNAVAILABLE -> "カメラが使えません"
    else -> "端末をゆっくり動かして、まわりを映してください"
}
