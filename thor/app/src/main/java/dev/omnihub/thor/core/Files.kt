package dev.omnihub.thor.core

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What may never be removed or moved, whatever asks. */
fun isProtected(path: String, roots: List<String>): Boolean {
    val p = File(path).canonicalPath
    return roots.any { r ->
        val root = File(r).canonicalPath
        p == root || p == "$root/Android" || p == "$root/Android/data" || p == "$root/Android/obb" || p == "$root/Android/media"
    } || roots.none { p.startsWith(File(it).canonicalPath + "/") }
}

data class Trashed(val id: String, val original: String, val size: Long, val at: Long, val stored: File)

/** A recycle bin per volume: moving in is a rename, so nothing is copied. */
class Trash(private val roots: List<String>) {
    private fun dir(root: String) = File(root, ".OmniTrash")
    private fun rootOf(path: String) = roots.firstOrNull { path.startsWith(it.trimEnd('/') + "/") }

    fun put(file: File, size: Long, now: Long = System.currentTimeMillis()): Boolean {
        if (isProtected(file.path, roots)) return false
        val root = rootOf(file.canonicalPath) ?: return false
        var id = now.toString()
        var slot = File(dir(root), id)
        var i = 0
        while (slot.exists()) slot = File(dir(root), "$now-${++i}").also { id = it.name }
        if (!slot.mkdirs()) return false
        File(dir(root), ".nomedia").createNewFile()
        File(slot, "info").writeText("${file.path}\n$size\n$now")
        if (file.renameTo(File(slot, file.name))) return true
        slot.deleteRecursively()
        return false
    }

    fun list(): List<Trashed> = roots.flatMap { r ->
        dir(r).listFiles()?.mapNotNull { slot ->
            val info = File(slot, "info").takeIf { it.isFile }?.readLines() ?: return@mapNotNull null
            if (info.size < 3) return@mapNotNull null
            val stored = File(slot, File(info[0]).name)
            if (!stored.exists()) return@mapNotNull null
            Trashed(slot.name, info[0], info[1].toLongOrNull() ?: 0, info[2].toLongOrNull() ?: 0, stored)
        } ?: emptyList()
    }.sortedByDescending { it.at }

    fun restore(t: Trashed): Boolean {
        val back = File(t.original)
        if (back.exists() || rootOf(back.canonicalPath) == null) return false
        back.parentFile?.mkdirs()
        if (!t.stored.renameTo(back)) return false
        t.stored.parentFile?.deleteRecursively()
        return true
    }

    fun erase(t: Trashed) {
        t.stored.parentFile?.deleteRecursively()
    }
}

/** Moving between internal storage and the SD card: copy, check, then remove. */
object Mover {
    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Where [source] lands on the other volume: the same place under its root. */
    fun target(source: File, fromRoot: String, toRoot: String): File =
        File(toRoot, source.path.removePrefix(fromRoot.trimEnd('/')).trimStart('/'))

    /** Moves a file or folder. An existing, different file is never overwritten. */
    fun move(source: File, dest: File, progress: (Long) -> Unit = {}) {
        if (source.isDirectory) {
            if (!dest.isDirectory && !dest.mkdirs()) throw IOException("Could not create ${dest.path}")
            for (c in source.listFiles() ?: throw IOException("Could not read ${source.path}")) move(c, File(dest, c.name), progress)
            source.delete()
            return
        }
        if (dest.exists()) {
            if (dest.length() == source.length() && sha(dest) == sha(source)) {
                source.delete()
                progress(dest.length())
                return
            }
            throw IOException("${dest.name} already exists there and is different")
        }
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".omnipart")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            source.inputStream().use { src ->
                java.io.FileOutputStream(part).use { out ->
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        progress(n.toLong())
                    }
                    out.fd.sync()
                }
            }
            val expected = md.digest().joinToString("") { "%02x".format(it) }
            if (sha(part) != expected) throw IOException("The copy of ${source.name} did not match")
            part.setLastModified(source.lastModified())
            if (!part.renameTo(dest)) throw IOException("Could not finish ${dest.name}")
            source.delete()
        } finally {
            part.delete()
        }
    }
}

/** Zips every saves and states folder, so they can be kept somewhere safe. */
object SaveBackup {
    private val names = setOf("saves", "states", "savestates", "savedata", "memcards")

    fun folders(root: Node): List<Node> {
        val out = ArrayList<Node>()
        val stack = ArrayDeque<Node>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            for (c in n.children) {
                if (!c.isDir || c.name == ".OmniTrash") continue
                if (c.name.lowercase() in names && c.fileCount > 0) out.add(c) else stack.add(c)
            }
        }
        return out.sortedByDescending { it.size }
    }

    fun zip(folders: List<Node>, base: String, out: File): Int {
        var count = 0
        out.parentFile?.mkdirs()
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            for (d in folders) for (f in d.files()) {
                val src = f.file
                if (!src.isFile) continue
                z.putNextEntry(ZipEntry(f.path.removePrefix(base).trimStart('/')).apply { time = f.modified })
                src.inputStream().use { it.copyTo(z) }
                z.closeEntry()
                count++
            }
        }
        return count
    }
}

/** Sequential speed of a volume, written through to the card. */
object SpeedTest {
    data class Result(val writeMBs: Double, val readMBs: Double)

    fun run(dir: File, sizeMB: Int = 256): Result {
        dir.mkdirs()
        val f = File(dir, ".omni-speedtest")
        val block = ByteArray(1 shl 20).also { java.util.Random(7).nextBytes(it) }
        try {
            var t = System.nanoTime()
            java.io.FileOutputStream(f).use { o ->
                repeat(sizeMB) { o.write(block) }
                o.fd.sync()
            }
            val write = sizeMB / ((System.nanoTime() - t) / 1e9)
            t = System.nanoTime()
            f.inputStream().use { i -> while (i.read(block) >= 0) Unit }
            val read = sizeMB / ((System.nanoTime() - t) / 1e9)
            return Result(write, read)
        } finally {
            f.delete()
        }
    }
}
