package dev.omnihub.thor.core

enum class Category(val label: String, val color: Int) {
    GAMES("Games & ROMs", 0xFF8B5CF6.toInt()),
    VIDEO("Videos", 0xFFEF4444.toInt()),
    IMAGE("Pictures", 0xFFF59E0B.toInt()),
    AUDIO("Music", 0xFF10B981.toInt()),
    APK("App installers", 0xFF22D3EE.toInt()),
    ARCHIVE("Archives", 0xFFEC4899.toInt()),
    DOC("Documents", 0xFF60A5FA.toInt()),
    OTHER("Other", 0xFF6B7280.toInt());

    companion object {
        private val byExt: Map<String, Category> = buildMap {
            fun add(c: Category, list: String) = list.split(' ').forEach { put(it, c) }
            add(VIDEO, "mp4 mkv avi mov webm m4v wmv flv ts 3gp")
            add(IMAGE, "jpg jpeg png gif webp heic bmp svg avif")
            add(AUDIO, "mp3 flac wav ogg m4a aac opus wma")
            add(APK, "apk apks xapk apkm obb")
            add(ARCHIVE, "zip 7z rar tar gz xz zst bz2")
            add(DOC, "pdf txt doc docx xls xlsx ppt pptx epub cbz cbr md json xml")
            Roms.EXTENSIONS.forEach { put(it, GAMES) }
        }

        fun of(n: Node): Category {
            val c = byExt[n.extension] ?: OTHER
            // A zipped game in a ROM folder is a game, not just an archive.
            return if ((c == ARCHIVE || c == OTHER) && Roms.systemOf(n) != null) GAMES else c
        }
    }
}

data class TypeStat(val extension: String, val size: Long, val count: Int)

object Analysis {
    fun largest(root: Node, limit: Int = 200): List<Node> {
        // A small heap keeps this fast on big cards.
        val heap = java.util.PriorityQueue<Node>(compareBy { it.size })
        for (f in root.files()) {
            heap.add(f)
            if (heap.size > limit) heap.poll()
        }
        return heap.sortedByDescending { it.size }
    }

    fun types(root: Node): List<TypeStat> =
        root.files().groupBy { it.extension }
            .map { (e, l) -> TypeStat(e, l.sumOf { it.size }, l.size) }
            .sortedByDescending { it.size }

    fun categories(root: Node): Map<Category, Long> {
        val sums = LinkedHashMap<Category, Long>()
        for (f in root.files()) {
            val c = Category.of(f)
            sums[c] = (sums[c] ?: 0) + f.size
        }
        return sums.entries.sortedByDescending { it.value }.associate { it.key to it.value }
    }

    fun search(root: Node, query: String, limit: Int = 300): List<Node> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Node>()
        val stack = ArrayDeque<Node>()
        stack.addAll(root.children)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            if (n.name.lowercase().contains(q)) out.add(n)
            if (n.isDir) stack.addAll(n.children)
        }
        return out.sortedByDescending { it.size }.take(limit)
    }

    fun csv(root: Node): String {
        fun q(s: String): String {
            // Keep a spreadsheet from running a file name as a formula.
            val safe = if (s.isNotEmpty() && s[0] in "=+-@") "'$s" else s
            return "\"" + safe.replace("\"", "\"\"") + "\""
        }
        val sb = StringBuilder("path,type,size_bytes,files,modified\n")
        for (dir in root.folders()) {
            for (c in dir.children) {
                sb.append(q(c.path)).append(',').append(if (c.isDir) "folder" else "file").append(',')
                    .append(c.size).append(',').append(c.fileCount).append(',').append(formatDate(c.modified)).append('\n')
            }
        }
        return sb.toString()
    }
}
