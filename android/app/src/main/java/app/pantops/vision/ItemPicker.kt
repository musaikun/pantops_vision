package app.pantops.vision

import android.app.Activity
import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** 品目を選ぶ窓。見た目が近い品目 → 一覧の順に並べ、文字を入れると絞る。一覧に無い名前もそのまま使える */
class ItemPicker(private val activity: Activity, private val current: String?, catalog: List<String>) {
    private var names = catalog
    private var hints = listOf<String>()
    private var alike = listOf<String>()
    private val similar get() = (hints + alike).distinct()
    private val note = TextView(activity).apply { visibility = View.GONE; maxLines = 4 }
    private var rows = listOf<String>()   // 画面の行と同じ並びの品目名
    private val search = EditText(activity)
    private val list = ListView(activity)
    private val photo = ImageView(activity).apply { visibility = View.GONE }
    private val adapter = ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1)

    fun show(
        onPick: (String) -> Unit, onForget: (String) -> Unit, onLoad: (() -> Unit)?, onClosed: () -> Unit, onSkip: (() -> Unit)? = null,
    ) {
        val dp = activity.resources.displayMetrics.density
        search.hint = activity.getString(if (names.isEmpty()) R.string.item_name else R.string.search_items)
        search.maxLines = 1
        search.inputType = InputType.TYPE_CLASS_TEXT
        search.filters = arrayOf(InputFilter.LengthFilter(60))
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
        list.adapter = adapter
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), 0, (20 * dp).toInt(), 0)
            addView(photo)
            addView(note)
            addView(search)
            addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (300 * dp).toInt(), 1f))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (current == null) activity.getString(R.string.what_is_this) else activity.getString(R.string.now_named, current))
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .apply {
                if (current != null) setNeutralButton(R.string.forget) { _, _ -> onForget(current) }
                else if (names.isEmpty() && onLoad != null) setNeutralButton(R.string.load_items) { _, _ -> onLoad() }
                if (onSkip != null) setPositiveButton(R.string.do_not_count) { _, _ -> onSkip() }
            }
            .setOnDismissListener { onClosed() }
            .create()
        list.setOnItemClickListener { _, _, at, _ -> onPick(rows[at]); dialog.dismiss() }
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                if (names.isEmpty()) WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE else WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN,
        )
        refresh()
        dialog.show()
        if (names.isEmpty()) search.requestFocus()
    }

    /** 残してある一番きれいな写真。ラベルが読めるかを目で確かめられる */
    fun setPhoto(p: Photo) {
        val bitmap = BitmapFactory.decodeByteArray(p.jpeg, 0, p.jpeg.size) ?: return
        photo.setImageBitmap(bitmap)
        photo.contentDescription = activity.getString(R.string.photo_size, p.width, p.height)
        photo.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (160 * activity.resources.displayMetrics.density).toInt())
        photo.visibility = View.VISIBLE
    }

    /** 測った大きさ・読めた文字・推した名前を見せる。推した名前は一覧の一番上に出す */
    fun setHints(guess: String?, read: String?, size: String? = null) {
        hints = listOfNotNull(guess)
        val text = read?.takeIf { it.isNotBlank() }
        val lines = listOfNotNull(size, text?.let { activity.getString(R.string.read_text, it.replace('\n', ' ')) })
        note.text = lines.joinToString("\n")
        note.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        if (text != null) {
            hints = (hints + matchText(text, names).take(3).map { it.first }).distinct()
        }
        refresh()
    }

    /** 一覧に無くても、前に教えた名前は選べる */
    fun addTaught(taught: List<String>) { names = (names + taught).distinct(); refresh() }

    /** 見た目を読み終わったら、近い品目を上に足す。指の下で行がずれないように、触った後は変えない */
    fun setSimilar(s: List<String>) {
        if (search.text.isNotEmpty() || list.firstVisiblePosition > 0) return
        alike = s
        refresh()
    }

    private fun refresh() {
        val typed = search.text.toString().trim()
        val found = if (typed.isEmpty()) similar + (names - similar.toSet()) else searchNames(names, typed)
        val new = typed.isNotEmpty() && typed !in found
        rows = found + if (new) listOf(typed) else emptyList()
        adapter.setNotifyOnChange(false)
        adapter.clear()
        adapter.addAll(rows.mapIndexed { i, n ->
            when {
                typed.isEmpty() && i < similar.size -> activity.getString(R.string.similar_item, n)
                new && i == rows.lastIndex -> activity.getString(R.string.new_item, n)
                else -> n
            }
        })
        adapter.notifyDataSetChanged()
        list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
    }
}

/** 名前を入れ終わるのと、見た目を読み終わるのと、どちらが先でもよいようにする（画面のスレッドだけで使う） */
class PendingLook {
    private var value: FloatArray? = null
    private var waiting: ((FloatArray) -> Unit)? = null
    fun set(v: FloatArray) { value = v; waiting?.invoke(v) }
    fun whenReady(f: (FloatArray) -> Unit) { value?.let(f) ?: run { waiting = f } }
}
