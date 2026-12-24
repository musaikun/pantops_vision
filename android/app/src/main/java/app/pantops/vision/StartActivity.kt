package app.pantops.vision

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText

/** 測り方の説明と、条件のメモ */
class StartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_start)
        padForSystemBars(findViewById(R.id.root)) { v, top, bottom -> v.setPadding(0, top, 0, bottom) }
        findViewById<Button>(R.id.start).setOnClickListener {
            val note = findViewById<EditText>(R.id.condition).text.toString()
            startActivity(Intent(this, MeasureActivity::class.java).putExtra(MeasureActivity.EXTRA_CONDITION, note))
        }
    }
}

/** 時計やナビゲーションの帯（と文字入力の欄）に隠れない余白を付ける */
@Suppress("DEPRECATION")   // 新しい API は Android 11 から。こちらは 7.0 から今まで使える
fun padForSystemBars(root: View, apply: (View, Int, Int) -> Unit) {
    root.setOnApplyWindowInsetsListener { v, insets ->
        apply(v, insets.systemWindowInsetTop, insets.systemWindowInsetBottom)
        insets
    }
}
