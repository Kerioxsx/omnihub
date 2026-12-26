package dev.omnihub.thor.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.omnihub.thor.core.Box
import dev.omnihub.thor.core.Category
import dev.omnihub.thor.core.Node
import dev.omnihub.thor.core.Treemap
import dev.omnihub.thor.core.count
import dev.omnihub.thor.core.formatBytes

val BG = 0xFF0B0B12.toInt()
val CARD = 0xFF151522.toInt()
val LINE = 0xFF27273A.toInt()
val TEXT = 0xFFECECF4.toInt()
val DIM = 0xFF9A9AB0.toInt()
val ACCENT = 0xFF8B5CF6.toInt()
val CYAN = 0xFF22D3EE.toInt()
val WARN = 0xFFF59E0B.toInt()
val PALETTE = intArrayOf(ACCENT, CYAN, WARN, 0xFFEF4444.toInt(), 0xFF10B981.toInt(), 0xFFEC4899.toInt(), 0xFF60A5FA.toInt(), 0xFFA3E635.toInt())

data class Gauge(val name: String, val used: Long, val total: Long)
data class Bar(val label: String, val value: Long, val color: Int, val note: String = "")

/** What the top screen shows. */
sealed class Top {
    data class Home(val gauges: List<Gauge>, val bars: List<Bar>, val note: String) : Top()
    data class Map(val dir: Node, val selected: Node?, val sunburst: Boolean) : Top()
    data class Bars(val title: String, val subtitle: String, val bars: List<Bar>, val selected: Int = -1) : Top()
    data class Detail(val title: String, val lines: List<String>, val image: Bitmap? = null, val bars: List<Bar> = emptyList()) : Top()
    data class Share(val addresses: List<String>, val code: String, val running: Boolean, val transfers: List<Bar>) : Top()
}

/** The big screen: storage map, charts and the details of what is selected. */
class TopView(context: Context) : View(context) {
    var model: Top = Top.Detail("OmniStorage", listOf("Loading…"))
        set(value) {
            field = value
            boxes = null
            invalidate()
        }

    /** Called when a block of the map is tapped. */
    var onTap: (Node) -> Unit = {}

    private var boxes: List<Box>? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

    // Everything is drawn on a 960 by 540 sheet and scaled to the screen.
    private var k = 1f
    private var w = 960f
    private var h = 540f

    override fun onDraw(c: Canvas) {
        k = minOf(width / 960f, height / 540f).coerceAtLeast(0.01f)
        w = width / k
        h = height / k
        c.drawColor(BG)
        c.save()
        c.scale(k, k)
        when (val m = model) {
            is Top.Home -> home(c, m)
            is Top.Map -> map(c, m)
            is Top.Bars -> {
                title(c, m.title, m.subtitle)
                bars(c, m.bars, 28f, 100f, w - 56, h - 120, m.selected)
            }
            is Top.Detail -> detail(c, m)
            is Top.Share -> share(c, m)
        }
        c.restore()
    }

    private fun write(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = TEXT, max: Float = w - x - 8, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT) {
        text.textSize = size
        text.color = color
        text.textAlign = align
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        c.drawText(TextUtils.ellipsize(s, text, max, TextUtils.TruncateAt.MIDDLE).toString(), x, y, text)
    }

    private fun rect(c: Canvas, x: Float, y: Float, rw: Float, rh: Float, color: Int, r: Float = 8f) {
        fill.color = color
        c.drawRoundRect(x, y, x + rw, y + rh, r, r, fill)
    }

    private fun title(c: Canvas, t: String, sub: String) {
        write(c, t, 28f, 48f, 28f, bold = true)
        write(c, sub, 28f, 76f, 16f, DIM)
    }

    private fun bars(c: Canvas, list: List<Bar>, x: Float, y: Float, bw: Float, bh: Float, selected: Int = -1) {
        if (list.isEmpty()) return write(c, "Nothing here yet.", x, y + 24, 18f, DIM)
        val row = 40f
        val fit = (bh / row).toInt().coerceAtLeast(1)
        val from = if (selected >= fit) selected - fit + 1 else 0
        val max = list.maxOf { it.value }.coerceAtLeast(1)
        for ((i, b) in list.drop(from).take(fit).withIndex()) {
            val top = y + i * row
            if (i + from == selected) rect(c, x - 8, top - 2, bw + 16, row - 2, CARD)
            write(c, b.label, x, top + 16, 16f, max = bw * 0.68f)
            write(c, b.note.ifEmpty { formatBytes(b.value) }, x + bw, top + 16, 15f, DIM, bw * 0.3f, align = Paint.Align.RIGHT)
            rect(c, x, top + 24, bw, 7f, LINE, 4f)
            rect(c, x, top + 24, (bw * b.value / max).coerceAtLeast(3f), 7f, b.color, 4f)
        }
    }

    private fun home(c: Canvas, m: Top.Home) {
        title(c, "Storage", m.note)
        val cell = 200f
        for ((i, g) in m.gauges.take(2).withIndex()) {
            val cx = 130f
            val cy = 190f + i * cell
            val r = 70f
            stroke.strokeWidth = 18f
            stroke.color = LINE
            c.drawCircle(cx, cy, r, stroke)
            val part = if (g.total > 0) g.used.toFloat() / g.total else 0f
            stroke.color = if (part > 0.9f) WARN else ACCENT
            c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, part * 360, false, stroke)
            write(c, "${(part * 100).toInt()}%", cx, cy + 8, 26f, bold = true, align = Paint.Align.CENTER)
            write(c, g.name, cx, cy + r + 30, 16f, max = 230f, align = Paint.Align.CENTER)
            write(c, "${formatBytes(g.total - g.used)} free of ${formatBytes(g.total)}", cx, cy + r + 50, 13f, DIM, 240f, align = Paint.Align.CENTER)
        }
        bars(c, m.bars, 290f, 104f, w - 320, h - 116)
    }

    private fun colorFor(n: Node, i: Int) = if (n.isDir) PALETTE[(n.name.hashCode() and 0x7fffffff) % PALETTE.size] else Category.of(n).color

    private fun shade(color: Int, factor: Float): Int {
        val r = ((color shr 16 and 255) * factor).toInt()
        val g = ((color shr 8 and 255) * factor).toInt()
        val b = ((color and 255) * factor).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun map(c: Canvas, m: Top.Map) {
        write(c, m.dir.path, 16f, 28f, 18f, max = w - 280, bold = true)
        write(c, "${formatBytes(m.dir.size)} · ${count(m.dir.fileCount, "file")}", w - 16, 28f, 16f, DIM, 200f, align = Paint.Align.RIGHT)
        m.selected?.let {
            val part = if (m.dir.size > 0) it.size * 100 / m.dir.size else 0
            write(c, "▶ ${it.name}  ${formatBytes(it.size)}  ($part%)", 16f, h - 12, 17f, CYAN)
        }
        val x = 8f
        val y = 40f
        val bw = w - 16
        val bh = h - 76
        if (m.dir.size == 0L) return write(c, "This folder is empty, or Android does not let apps look inside.", 16f, 90f, 18f, DIM)
        if (m.sunburst) return sunburst(c, m, x + bw / 2, y + bh / 2, minOf(bw, bh) / 2)
        val list = boxes ?: Treemap.layout(m.dir, bw, bh, maxDepth = 3, minSide = 5f).also { boxes = it }
        for ((i, b) in list.withIndex()) {
            val color = shade(colorFor(b.node, i), if (b.node.isDir) 0.28f + 0.1f * b.depth else 0.78f)
            rect(c, x + b.x + 0.5f, y + b.y + 0.5f, b.w - 1, b.h - 1, color, 3f)
            if (b.w > 60 && b.h > 18) write(c, b.node.name, x + b.x + 4, y + b.y + 14, 12f, max = b.w - 8)
            if (b.w > 60 && b.h > 36 && !b.node.isDir) write(c, formatBytes(b.node.size), x + b.x + 4, y + b.y + 30, 11f, max = b.w - 8)
        }
        list.firstOrNull { it.node === m.selected }?.let {
            stroke.strokeWidth = 3f
            stroke.color = TEXT
            c.drawRoundRect(x + it.x, y + it.y, x + it.x + it.w, y + it.y + it.h, 3f, 3f, stroke)
        }
    }

    private fun sunburst(c: Canvas, m: Top.Map, cx: Float, cy: Float, radius: Float) {
        val ring = radius / 4
        fun arc(n: Node, start: Float, sweep: Float, depth: Int) {
            var a = start
            for ((i, child) in n.children.sortedByDescending { it.size }.withIndex()) {
                val s = sweep * child.size / n.size.coerceAtLeast(1)
                if (s < 1.2f) break
                val r = ring * depth + ring / 2
                stroke.strokeWidth = ring - 3
                stroke.color = if (child === m.selected) TEXT else shade(colorFor(child, i), 1f - 0.18f * (depth - 1))
                c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), a, (s - 0.6f), false, stroke)
                if (child.isDir && depth < 3) arc(child, a, s, depth + 1)
                a += s
            }
        }
        arc(m.dir, -90f, 360f, 1)
        write(c, formatBytes(m.dir.size), cx, cy + 6, 20f, bold = true, align = Paint.Align.CENTER, max = ring * 1.8f)
    }

    private fun detail(c: Canvas, m: Top.Detail) {
        var left = 28f
        m.image?.let {
            val side = minOf(h - 40, w * 0.55f)
            val s = minOf(side / it.width, side / it.height)
            c.drawBitmap(it, null, RectF(20f, 20f, 20f + it.width * s, 20f + it.height * s), fill.apply { color = -1 })
            left = 40f + it.width * s
        }
        write(c, m.title, left, 52f, 26f, bold = true)
        var y = 90f
        for (line in m.lines) {
            // Wrap long lines.
            var rest = line
            do {
                text.textSize = 17f
                var n = text.breakText(rest, true, w - left - 24, null)
                if (n < rest.length) rest.lastIndexOfAny(charArrayOf(' ', '/'), n - 1).let { if (it > n / 2) n = it + 1 }
                write(c, rest.substring(0, n), left, y, 17f, DIM)
                rest = rest.substring(n)
                y += 26
            } while (rest.isNotEmpty() && y < h - 10)
        }
        if (m.bars.isNotEmpty()) bars(c, m.bars, left, y + 10, w - left - 28, h - y - 20)
    }

    private fun share(c: Canvas, m: Top.Share) {
        title(c, "Send from your PC or Mac", if (m.running) "On the computer, open this address in any browser:" else "Turn receiving on with the button below.")
        if (!m.running) return
        var y = 112f
        for (a in m.addresses.take(3)) {
            write(c, a, 28f, y, 24f, CYAN, w * 0.6f, true)
            y += 32
        }
        write(c, "Pairing code", w - 28, 46f, 15f, DIM, 320f, align = Paint.Align.RIGHT)
        write(c, m.code.chunked(3).joinToString(" "), w - 28, 96f, 46f, max = 320f, bold = true, align = Paint.Align.RIGHT)
        write(c, "Cable: USB tethering, or run  adb forward tcp:8765 tcp:8765  and open http://localhost:8765", 28f, y + 6, 14f, DIM, w - 56)
        bars(c, m.transfers, 28f, y + 30, w - 56, h - y - 40)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        val m = model as? Top.Map ?: return false
        if (e.action == android.view.MotionEvent.ACTION_UP && !m.sunburst) {
            val x = e.x / k - 8
            val y = e.y / k - 40
            boxes?.lastOrNull { x >= it.x && x <= it.x + it.w && y >= it.y && y <= it.y + it.h }?.let { onTap(it.node) }
        }
        return true
    }
}
