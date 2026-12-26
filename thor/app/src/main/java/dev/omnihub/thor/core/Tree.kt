package dev.omnihub.thor.core

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A file or folder found by a scan. Folder sizes include everything below. */
class Node(
    val name: String,
    val isDir: Boolean,
    var size: Long,
    var modified: Long,
    var parent: Node?,
) {
    var children: MutableList<Node> = if (isDir) mutableListOf() else EMPTY
    var fileCount: Int = if (isDir) 0 else 1

    val path: String
        get() = parent?.let { "${it.path}/$name" } ?: name

    val file: File get() = File(path)

    val extension: String
        get() = if (isDir) "" else name.substringAfterLast('.', "").lowercase()

    fun files(): Sequence<Node> = sequence {
        val stack = ArrayDeque<Node>()
        stack.add(this@Node)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            if (n.isDir) n.children.forEach { stack.add(it) } else yield(n)
        }
    }

    fun folders(): Sequence<Node> = sequence {
        val stack = ArrayDeque<Node>()
        stack.add(this@Node)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            if (n.isDir) {
                yield(n)
                n.children.forEach { stack.add(it) }
            }
        }
    }

    fun find(childPath: String): Node? {
        var n: Node = this
        val rest = childPath.removePrefix(path).trim('/')
        if (rest.isEmpty()) return this
        for (part in rest.split('/')) n = n.children.firstOrNull { it.name == part } ?: return null
        return n
    }

    /** Takes this entry out of the tree and fixes every folder above it. */
    fun detach() {
        val p = parent ?: return
        p.children.remove(this)
        var up: Node? = p
        while (up != null) {
            up.size -= size
            up.fileCount -= fileCount
            up = up.parent
        }
        parent = null
    }

    private companion object {
        val EMPTY: MutableList<Node> = mutableListOf()
    }
}

object Scanner {
    /** Walks [root]. Folders Android hides simply come out empty. */
    fun scan(root: File, cancel: AtomicBoolean = AtomicBoolean(false), progress: (Int, Long) -> Unit = { _, _ -> }): Node {
        val top = Node(root.absolutePath.trimEnd('/'), true, 0, root.lastModified(), null)
        var files = 0
        var bytes = 0L
        val stack = ArrayDeque<Pair<File, Node>>()
        stack.add(root to top)
        val order = ArrayList<Node>()
        while (stack.isNotEmpty()) {
            if (cancel.get()) break
            val (dir, node) = stack.removeLast()
            order.add(node)
            val list = dir.listFiles() ?: continue
            for (f in list) {
                if (f.name == ".OmniTrash") continue
                // Links are skipped so nothing is counted twice or followed in a loop.
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                if (f.isDirectory) {
                    val c = Node(f.name, true, 0, f.lastModified(), node)
                    node.children.add(c)
                    stack.add(f to c)
                } else {
                    val len = f.length()
                    node.children.add(Node(f.name, false, len, f.lastModified(), node))
                    files++
                    bytes += len
                    if (files % 500 == 0) progress(files, bytes)
                }
            }
        }
        // Parents were visited before children, so add up in reverse.
        for (n in order.asReversed()) {
            var size = 0L
            var count = 0
            for (c in n.children) {
                size += c.size
                count += c.fileCount
            }
            n.size = size
            n.fileCount = count
            n.children.sortByDescending { it.size }
        }
        progress(files, bytes)
        return top
    }
}
