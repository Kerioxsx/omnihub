package dev.omnihub.thor.core

data class Box(val node: Node, val x: Float, val y: Float, val w: Float, val h: Float, val depth: Int)

/** Squarified treemap, the layout OmniHub's storage map uses. */
object Treemap {
    fun layout(root: Node, w: Float, h: Float, maxDepth: Int = 3, minSide: Float = 6f): List<Box> {
        val out = ArrayList<Box>()
        place(root, 0f, 0f, w, h, 1, maxDepth, minSide, out)
        return out
    }

    private fun place(dir: Node, x: Float, y: Float, w: Float, h: Float, depth: Int, maxDepth: Int, minSide: Float, out: MutableList<Box>) {
        val items = dir.children.filter { it.size > 0 }.sortedByDescending { it.size }
        val total = items.sumOf { it.size }.toDouble()
        if (total <= 0 || w < minSide || h < minSide) return
        val scale = w.toDouble() * h / total
        var rx = x.toDouble()
        var ry = y.toDouble()
        var rw = w.toDouble()
        var rh = h.toDouble()
        var i = 0
        while (i < items.size) {
            val short = minOf(rw, rh)
            if (short < 1) break
            // Grow the row while its worst aspect ratio keeps improving.
            var sum = 0.0
            var end = i
            var best = Double.MAX_VALUE
            while (end < items.size) {
                val next = sum + items[end].size * scale
                val hi = items[i].size * scale
                val lo = items[end].size * scale
                val worst = maxOf(short * short * hi / (next * next), next * next / (short * short * lo))
                if (worst > best) break
                best = worst
                sum = next
                end++
            }
            val thick = sum / short
            var off = 0.0
            for (k in i until end) {
                val len = items[k].size * scale / thick
                val b = if (rw >= rh) {
                    Box(items[k], rx.toFloat(), (ry + off).toFloat(), thick.toFloat(), len.toFloat(), depth)
                } else {
                    Box(items[k], (rx + off).toFloat(), ry.toFloat(), len.toFloat(), thick.toFloat(), depth)
                }
                off += len
                if (b.w >= minSide && b.h >= minSide) {
                    out.add(b)
                    val head = if (b.h > 44 && b.w > 60) 20f else 2f
                    if (items[k].isDir && depth < maxDepth) {
                        place(items[k], b.x + 2, b.y + head, b.w - 4, b.h - head - 2, depth + 1, maxDepth, minSide, out)
                    }
                }
            }
            if (rw >= rh) {
                rx += thick
                rw -= thick
            } else {
                ry += thick
                rh -= thick
            }
            i = end
        }
    }
}
