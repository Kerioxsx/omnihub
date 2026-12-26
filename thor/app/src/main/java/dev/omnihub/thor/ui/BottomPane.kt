package dev.omnihub.thor.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import dev.omnihub.thor.core.Node

/** One line of the bottom screen's list. */
data class Row(
    val title: String,
    val sub: String = "",
    val right: String = "",
    val color: Int = 0,
    val node: Node? = null,
    val key: Any? = null,
    val open: () -> Unit = {},
)

fun round(color: Int, radius: Float, border: Int = 0): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (border != 0) setStroke(2, border)
}

/** The small touch screen: tabs, the list, and the buttons for what is selected. */
class BottomPane(context: Context) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    val tabs = LinearLayout(context)
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs)
    }
    val title = label(17f, TEXT)
    val subtitle = label(12f, DIM)
    private val list = ListView(context)
    private val empty = label(15f, DIM).apply {
        gravity = Gravity.CENTER
        maxLines = 8
        setPadding(px(24), 0, px(24), 0)
    }
    val buttons = LinearLayout(context)
    private val inputRow = LinearLayout(context)
    private val input = EditText(context)
    private val overlay = LinearLayout(context)
    private val overlayTitle = label(16f, TEXT).apply { maxLines = 4 }
    private val overlayList = ListView(context)
    private val progress = ProgressBar(context)

    var rows: List<Row> = emptyList()
        private set
    var selected = 0
        private set
    var marked: MutableSet<Any> = mutableSetOf()
    var onSelect: () -> Unit = {}

    private var choices: List<Pair<String, () -> Unit>> = emptyList()
    private var choice = 0
    private var onCancel: (() -> Unit)? = null
    val overlayOpen: Boolean get() = overlay.visibility == VISIBLE

    private fun label(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int) = rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val v = old as? LinearLayout ?: LinearLayout(context).apply {
                setPadding(px(12), px(7), px(12), px(7))
                gravity = Gravity.CENTER_VERTICAL
                addView(View(context), LinearLayout.LayoutParams(px(5), px(30)).apply { rightMargin = px(10) })
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                col.addView(label(15f, TEXT))
                col.addView(label(11f, DIM))
                addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                addView(label(14f, DIM).apply { setPadding(px(10), 0, 0, 0) })
            }
            val r = rows[i]
            val isMarked = (r.key ?: r.node)?.let { it in marked } == true
            v.getChildAt(0).background = round(if (isMarked) WARN else r.color, 3f * dp)
            val col = v.getChildAt(1) as LinearLayout
            (col.getChildAt(0) as TextView).text = if (isMarked) "✓ ${r.title}" else r.title
            (col.getChildAt(1) as TextView).apply {
                text = r.sub
                visibility = if (r.sub.isEmpty()) GONE else VISIBLE
            }
            (v.getChildAt(2) as TextView).text = r.right
            v.background = if (i == selected) round(CARD, 10f * dp, ACCENT) else null
            return v
        }
    }

    private val overlayAdapter = object : BaseAdapter() {
        override fun getCount() = choices.size
        override fun getItem(i: Int) = choices[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val v = old as? TextView ?: label(16f, TEXT).apply { setPadding(px(16), px(11), px(16), px(11)) }
            v.text = choices[i].first
            v.background = if (i == choice) round(ACCENT, 10f * dp) else null
            return v
        }
    }

    init {
        setBackgroundColor(BG)
        val main = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        main.addView(tabScroll)
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(4), px(14), px(4))
            addView(title)
            addView(subtitle)
        }
        main.addView(head)
        list.adapter = adapter
        list.divider = null
        list.setSelector(android.R.color.transparent)
        list.isFocusable = false
        // One tap selects, a second tap on the same row opens it.
        list.setOnItemClickListener { _, _, i, _ ->
            if (i == selected) rows.getOrNull(i)?.open?.invoke() else select(i, scroll = false)
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            select(i, scroll = false)
            onLongPress()
            true
        }
        val middle = FrameLayout(context)
        middle.addView(list, LayoutParams(-1, -1))
        middle.addView(empty, LayoutParams(-1, -1))
        main.addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
        input.apply {
            setSingleLine(true)
            textSize = 15f
            setTextColor(TEXT)
            setHintTextColor(DIM)
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        inputRow.visibility = GONE
        inputRow.setPadding(px(10), 0, px(10), 0)
        main.addView(inputRow)
        buttons.setPadding(px(8), px(4), px(8), px(8))
        main.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(buttons)
        })
        addView(main, LayoutParams(-1, -1))

        overlay.orientation = LinearLayout.VERTICAL
        overlay.setPadding(px(24), px(20), px(24), px(20))
        overlay.background = round(CARD, 18f * dp, LINE)
        overlay.addView(overlayTitle)
        overlay.addView(progress, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        overlayList.adapter = overlayAdapter
        overlayList.divider = null
        overlayList.setSelector(android.R.color.transparent)
        overlayList.isFocusable = false
        overlayList.setOnItemClickListener { _, _, i, _ ->
            choice = i
            press()
        }
        overlay.addView(overlayList)
        overlay.visibility = GONE
        overlay.isClickable = true
        addView(overlay, LayoutParams(px(420), -2, Gravity.CENTER).apply { setMargins(px(16), px(16), px(16), px(16)) })
    }

    var onLongPress: () -> Unit = {}

    fun tabs(names: List<String>, current: Int, pick: (Int) -> Unit) {
        tabs.removeAllViews()
        names.forEachIndexed { i, n ->
            val t = label(14f, if (i == current) TEXT else DIM).apply {
                text = n
                setPadding(px(13), px(9), px(13), px(9))
                if (i == current) background = round(ACCENT, 16f * dp)
                setOnClickListener { pick(i) }
            }
            tabs.addView(t, LinearLayout.LayoutParams(-2, -2).apply { setMargins(px(2), px(6), px(2), px(2)) })
            if (i == current) t.post { tabScroll.smoothScrollTo(t.left - width / 2 + t.width / 2, 0) }
        }
    }

    fun show(list_: List<Row>, emptyText: String, keep: Int = 0) {
        rows = list_
        selected = keep.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
        adapter.notifyDataSetChanged()
        empty.text = emptyText
        empty.visibility = if (rows.isEmpty()) VISIBLE else GONE
        list.setSelection((selected - 2).coerceAtLeast(0))
        onSelect()
    }

    fun refresh() = adapter.notifyDataSetChanged()

    fun buttons(list_: List<Pair<String, () -> Unit>>) {
        buttons.removeAllViews()
        for ((name, run) in list_) {
            val b = label(14f, TEXT).apply {
                text = name
                setPadding(px(14), px(10), px(14), px(10))
                background = round(CARD, 12f * dp, LINE)
                setOnClickListener { run() }
            }
            buttons.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(px(3), 0, px(3), 0) })
        }
    }

    /** A text box above the buttons (search, or a message); null hides it. */
    fun input(hint: String?, done: (String) -> Unit = {}) {
        inputRow.visibility = if (hint == null) GONE else VISIBLE
        input.hint = hint ?: ""
        input.setOnEditorActionListener { _, _, event ->
            if (event == null || event.action == android.view.KeyEvent.ACTION_DOWN) {
                done(input.text.toString())
                input.setText("")
            }
            true
        }
    }

    fun typed(): String = input.text.toString().also { input.setText("") }

    fun move(by: Int) {
        if (overlayOpen) {
            if (choices.isEmpty()) return
            choice = (choice + by).coerceIn(0, choices.size - 1)
            overlayAdapter.notifyDataSetChanged()
            overlayList.smoothScrollToPosition(choice)
        } else if (rows.isNotEmpty()) {
            select((selected + by).coerceIn(0, rows.size - 1), scroll = true)
        }
    }

    fun select(i: Int, scroll: Boolean) {
        selected = i
        adapter.notifyDataSetChanged()
        if (scroll) list.smoothScrollToPosition(i)
        onSelect()
    }

    val current: Row? get() = rows.getOrNull(selected)

    fun menu(heading: String, options: List<Pair<String, () -> Unit>>, cancel: String = "Cancel", cancelled: (() -> Unit)? = null) {
        overlayTitle.text = heading
        onCancel = cancelled
        choices = options + (cancel to { cancelled?.invoke() ?: Unit })
        choice = 0
        progress.visibility = GONE
        overlayList.visibility = VISIBLE
        overlay.visibility = VISIBLE
        overlayAdapter.notifyDataSetChanged()
    }

    /** A running task: a spinner, its progress and a cancel button. */
    fun busy(text: String, cancel: () -> Unit) {
        if (!(overlayOpen && progress.visibility == VISIBLE)) {
            menu(text, emptyList(), "Stop", cancel)
            progress.visibility = VISIBLE
        }
        overlayTitle.text = text
    }

    fun press() {
        val run = choices.getOrNull(choice)?.second ?: return
        dismiss()
        run()
    }

    fun back() {
        val c = onCancel
        dismiss()
        c?.invoke()
    }

    fun dismiss() {
        overlay.visibility = GONE
        onCancel = null
    }
}
