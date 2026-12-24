package app.pantops.vision

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** 映像は画面の端まで。時計と操作の帯は隠し、端からなぞると出る。文字だけはカメラの穴を避ける（[place] に上下の幅を渡す） */
fun Activity.fillScreen(place: (top: Int, bottom: Int) -> Unit) {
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
    ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
        val safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        place(safe.top, safe.bottom)
        insets
    }
}
