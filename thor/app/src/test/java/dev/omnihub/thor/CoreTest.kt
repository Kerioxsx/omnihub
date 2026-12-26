package dev.omnihub.thor

import dev.omnihub.thor.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun File.put(path: String, size: Int, fill: Byte = 1): File {
        val f = File(this, path)
        f.parentFile!!.mkdirs()
        f.writeBytes(ByteArray(size) { fill })
        return f
    }

    @Test fun scanAddsUpAndSkipsLinks() {
        val r = tmp.root
        r.put("a/one.bin", 100)
        r.put("a/b/two.bin", 200)
        java.nio.file.Files.createSymbolicLink(File(r, "loop").toPath(), r.toPath())
        val t = Scanner.scan(r)
        assertEquals(300, t.size)
        assertEquals(2, t.fileCount)
        assertEquals(200, t.find("${t.path}/a/b")!!.size)
        t.find("${t.path}/a/b")!!.detach()
        assertEquals(100, t.size)
        assertEquals(1, t.fileCount)
    }

    @Test fun duplicatesNeedTheSameContent() {
        val r = tmp.root
        r.put("x/a.bin", 300_000, 1)
        r.put("y/a.bin", 300_000, 1)
        r.put("y/c.bin", 300_000, 2)
        // Same start and end, different middle.
        val d = r.put("y/d.bin", 300_000, 1)
        java.io.RandomAccessFile(d, "rw").use { it.seek(150_000); it.write(9) }
        val g = Duplicates.find(Scanner.scan(r), minSize = 1)
        assertEquals(1, g.size)
        assertEquals(2, g[0].files.size)
        assertEquals(300_000, g[0].wasted)
    }

    @Test fun romsAreFoundBySystem() {
        val r = tmp.root
        r.put("ROMs/snes/Zelda (USA).sfc", 10)
        r.put("ROMs/snes/Zelda (Europe).zip", 8)
        r.put("ROMs/megadrive/Sonic.md", 5)
        r.put("Documents/notes.md", 5)
        r.put("ROMs/snes/saves/Zelda.srm", 5)
        val t = Scanner.scan(r)
        val lib = Roms.library(t).associateBy { it.system }
        assertEquals(2, lib.getValue("SNES").games.size)
        assertEquals(1, lib.getValue("Mega Drive").games.size)
        assertEquals(2, lib.size)
        assertEquals(8, Roms.tips(t).single().saves)
    }

    @Test fun cleanupNeverListsSaves() {
        val r = tmp.root
        r.put("Download/x.part", 10)
        r.put("RetroArch/saves/game.tmp", 10)
        r.put("Download/pack.zip", 10)
        r.put("Download/pack/file", 10)
        File(r, "Download/nothing").mkdirs()
        val s = Cleanup.suggest(Scanner.scan(r), System.currentTimeMillis() + 3 * 86_400_000L).associateBy { it.id }
        assertEquals(listOf("x.part"), s.getValue("temp").nodes.map { it.name })
        assertEquals(listOf("pack.zip"), s.getValue("unpacked").nodes.map { it.name })
        assertEquals(listOf("nothing"), s.getValue("empty").nodes.map { it.name })
    }

    @Test fun trashPutsBackAndGuardsFolders() {
        val r = tmp.newFolder("vol")
        val f = r.put("Download/a.txt", 4)
        val trash = Trash(listOf(r.path))
        assertFalse(trash.put(r, 0))
        assertFalse(trash.put(File(r, "Android").apply { mkdirs() }, 0))
        assertFalse(trash.put(tmp.newFile("outside"), 0))
        assertTrue(trash.put(f, 4))
        assertFalse(f.exists())
        val item = trash.list().single()
        assertTrue(trash.restore(item))
        assertTrue(f.exists())
        assertTrue(trash.list().isEmpty())
    }

    @Test fun moveVerifiesAndNeverOverwrites() {
        val a = tmp.newFolder("internal")
        val b = tmp.newFolder("card")
        a.put("ROMs/ps2/game.iso", 5000, 3)
        val src = File(a, "ROMs/ps2")
        val dst = Mover.target(src, a.path, b.path)
        Mover.move(src, dst)
        assertFalse(src.exists())
        assertEquals(5000, File(b, "ROMs/ps2/game.iso").length())
        a.put("ROMs/ps2/game.iso", 5000, 4)
        assertThrows(java.io.IOException::class.java) { Mover.move(File(a, "ROMs/ps2"), dst) }
        assertTrue(File(a, "ROMs/ps2/game.iso").exists())
    }

    @Test fun treemapFillsTheArea() {
        val r = tmp.root
        r.put("a", 600)
        r.put("b", 300)
        r.put("c", 100)
        val boxes = Treemap.layout(Scanner.scan(r), 100f, 100f)
        assertEquals(10_000f, boxes.map { it.w * it.h }.sum(), 5f)
    }

    @Test fun growthBackupCsvAndPhotos() {
        val r = tmp.root
        r.put("g/saves/s.srm", 10)
        val t = Scanner.scan(r)
        val zip = File(tmp.root, "out/b.zip")
        assertEquals(1, SaveBackup.zip(SaveBackup.folders(t), t.path, zip))
        val f = File(tmp.root, "snap")
        Growth.save(f, mapOf("a" to 0L))
        assertEquals(2L shl 20, Growth.changes(Growth.load(f), mapOf("a" to (2L shl 20))).single().delta)
        r.put("=cmd", 1)
        assertTrue(Analysis.csv(Scanner.scan(r)).contains("=cmd\""))
        assertEquals(1, PhotoHash.groups(listOf("a" to 1L, "b" to 3L, "c" to -1L)).size)
    }
}
