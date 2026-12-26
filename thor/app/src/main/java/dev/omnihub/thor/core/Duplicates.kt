package dev.omnihub.thor.core

import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

data class DupeGroup(val size: Long, val files: List<Node>) {
    val wasted: Long get() = size * (files.size - 1)
}

/**
 * Same method as OmniHub: only files of the same size can match, those are
 * narrowed by their first and last 64 KiB, and only the rest are read in full.
 */
object Duplicates {
    private const val EDGE = 64 * 1024

    fun find(root: Node, minSize: Long = 1L shl 20, cancel: AtomicBoolean = AtomicBoolean(false), progress: (Int, Int) -> Unit = { _, _ -> }): List<DupeGroup> {
        val bySize = root.files().filter { it.size >= maxOf(minSize, 1) }.groupBy { it.size }.values.filter { it.size > 1 }
        val total = bySize.sumOf { it.size }
        var done = 0
        val out = ArrayList<DupeGroup>()
        for (same in bySize) {
            if (cancel.get()) break
            val byEdge = same.groupBy {
                done++
                progress(done, total)
                hash(it, edgesOnly = true, cancel)
            }
            for ((edge, list) in byEdge) {
                if (edge == null || list.size < 2) continue
                val small = list[0].size <= EDGE * 2
                val full = if (small) listOf(list) else list.groupBy { hash(it, edgesOnly = false, cancel) }.filterKeys { it != null }.values.toList()
                full.filter { it.size > 1 }.forEach { out.add(DupeGroup(it[0].size, it.sortedBy { f -> f.path.length })) }
            }
        }
        return out.sortedByDescending { it.wasted }
    }

    fun hash(n: Node, edgesOnly: Boolean, cancel: AtomicBoolean = AtomicBoolean(false)): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(n.file, "r").use { f ->
            val len = f.length()
            val buf = ByteArray(if (edgesOnly) EDGE else 1 shl 20)
            if (edgesOnly && len > EDGE * 2) {
                f.readFully(buf)
                md.update(buf)
                f.seek(len - EDGE)
                f.readFully(buf)
                md.update(buf)
            } else {
                while (true) {
                    if (cancel.get()) return null
                    val r = f.read(buf)
                    if (r < 0) break
                    md.update(buf, 0, r)
                }
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: java.io.IOException) {
        null
    }
}
