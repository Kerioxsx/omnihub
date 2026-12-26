package dev.omnihub.thor.core

enum class Risk(val label: String) { SAFE("Safe to remove"), REVIEW("Look before removing") }

data class Suggestion(val id: String, val title: String, val detail: String, val risk: Risk, val nodes: List<Node>) {
    val size: Long get() = nodes.sumOf { it.size }
}

/** Suggestions only: nothing is removed without being asked. Game saves are never listed. */
object Cleanup {
    private val temp = setOf("tmp", "temp", "crdownload", "part", "partial", "download", "log", "dmp")
    private val saveWords = setOf("saves", "states", "savestates", "savedata", "memcards", "save")
    private val saveExt = setOf("srm", "sav", "state", "mcr", "mcd", "ps2", "dsv", "eep", "fla", "sra", "rtc")

    fun protectedFromCleanup(n: Node): Boolean =
        n.extension in saveExt || n.path.lowercase().split('/').any { it in saveWords }

    fun suggest(root: Node, now: Long, installed: Map<String, Long> = emptyMap(), apkInfo: (Node) -> Pair<String, Long>? = { null }): List<Suggestion> {
        val files = root.files().filterNot { protectedFromCleanup(it) }.toList()
        val out = ArrayList<Suggestion>()
        fun add(id: String, title: String, detail: String, risk: Risk, nodes: List<Node>) {
            if (nodes.isNotEmpty()) out.add(Suggestion(id, title, detail, risk, nodes.sortedByDescending { it.size }))
        }
        val day = 86_400_000L

        add("temp", "Unfinished downloads and temporary files", "Left over from broken downloads, logs and crash dumps. Files changed in the last day are left out.", Risk.SAFE,
            files.filter { it.extension in temp && now - it.modified > day })
        add("thumbs", "Thumbnail caches", "Android and emulators rebuild these.", Risk.SAFE,
            root.folders().filter { it.name == ".thumbnails" && it.size > 0 }.toList())
        val apks = files.filter { it.extension == "apk" }
        add("apk-installed", "Installers of apps you already have", "The app is installed at this version or newer, so the APK is not needed.", Risk.SAFE,
            apks.filter { a -> apkInfo(a)?.let { (pkg, ver) -> (installed[pkg] ?: -1) >= ver } == true })
        add("apk-other", "Other app installers", "APKs for apps that are not installed, or older than a month.", Risk.REVIEW,
            apks.filter { a -> apkInfo(a)?.let { (pkg, ver) -> (installed[pkg] ?: -1) >= ver } != true && now - a.modified > 30 * day })

        val unpacked = files.filter { it.extension in setOf("zip", "7z", "rar") }.filter { a ->
            val base = a.name.substringBeforeLast('.')
            a.parent!!.children.any { it !== a && ((it.isDir && it.name == base) || (!it.isDir && it.name.substringBeforeLast('.') == base && it.extension !in setOf("zip", "7z", "rar"))) }
        }
        add("unpacked", "Archives already unpacked", "A folder or file with the same name sits next to the archive.", Risk.REVIEW, unpacked)

        add("old-downloads", "Old big downloads", "In Download, over 100 MB and not changed for 90 days.", Risk.REVIEW,
            files.filter { it.size > 100L shl 20 && now - it.modified > 90 * day && "/Download/" in it.path })
        add("empty", "Empty folders", "Folders with nothing inside.", Risk.SAFE,
            root.folders().filter { it.parent != null && it.children.isEmpty() && it.parent!!.parent != null && !it.path.contains("/Android") && !protectedFromCleanup(it) }.toList())
        return out.sortedByDescending { it.size }
    }
}
