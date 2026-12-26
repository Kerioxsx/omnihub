package dev.omnihub.thor.core

import java.io.File

data class Change(val path: String, val before: Long, val after: Long) {
    val delta: Long get() = after - before
}

/** Remembers folder sizes (three levels deep) to show what grew since last time. */
object Growth {
    fun snapshot(root: Node, depth: Int = 3): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        fun walk(n: Node, d: Int) {
            out[n.path] = n.size
            if (d < depth) n.children.filter { it.isDir }.forEach { walk(it, d + 1) }
        }
        walk(root, 0)
        return out
    }

    fun save(file: File, snap: Map<String, Long>) {
        file.parentFile?.mkdirs()
        file.writeText(snap.entries.joinToString("\n") { "${it.value}\t${it.key}" })
    }

    fun load(file: File): Map<String, Long> =
        if (!file.isFile) emptyMap() else file.readLines().mapNotNull {
            val i = it.indexOf('\t')
            if (i < 0) null else it.substring(i + 1) to (it.substring(0, i).toLongOrNull() ?: 0)
        }.toMap()

    fun changes(old: Map<String, Long>, now: Map<String, Long>): List<Change> =
        (old.keys + now.keys).map { Change(it, old[it] ?: 0, now[it] ?: 0) }
            .filter { kotlin.math.abs(it.delta) >= 1L shl 20 }
            .sortedByDescending { kotlin.math.abs(it.delta) }
}

/** Difference hash: pictures that look alike get nearly the same bits. */
object PhotoHash {
    /** [grey] is a 9 by 8 picture, row by row. */
    fun dhash(grey: IntArray): Long {
        var h = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (grey[y * 9 + x] > grey[y * 9 + x + 1]) h = h or (1L shl bit)
            bit++
        }
        return h
    }

    fun <T> groups(items: List<Pair<T, Long>>, distance: Int = 5): List<List<T>> {
        val used = BooleanArray(items.size)
        val out = ArrayList<List<T>>()
        for (i in items.indices) {
            if (used[i]) continue
            val g = mutableListOf(items[i].first)
            for (j in i + 1 until items.size) {
                if (!used[j] && java.lang.Long.bitCount(items[i].second xor items[j].second) <= distance) {
                    g.add(items[j].first)
                    used[j] = true
                }
            }
            if (g.size > 1) out.add(g)
        }
        return out
    }
}
