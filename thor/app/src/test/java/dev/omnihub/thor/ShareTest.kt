package dev.omnihub.thor

import dev.omnihub.thor.core.ShareServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

class ShareTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var vol: File
    private lateinit var server: ShareServer
    private var token = ""

    @Before fun start() {
        vol = tmp.newFolder("vol")
        server = ShareServer({ listOf(vol.path) }, { File(vol, "Download/OmniStorage") }, { "<p>page</p>".toByteArray() })
        server.start(0)
        token = Regex("[0-9a-f]{48}").find(call("POST", "/api/pair", server.code.toByteArray()).second)!!.value
    }

    @After fun stop() = server.stop()

    private fun call(method: String, path: String, body: ByteArray? = null, auth: Boolean = true): Pair<Int, String> {
        val c = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (auth && token.isNotEmpty()) c.setRequestProperty("X-Token", token)
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream)?.readBytes()?.toString(Charsets.UTF_8) ?: "")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    @Test fun nothingWithoutTheCode() {
        assertEquals(401, call("GET", "/api/list", auth = false).first)
        repeat(5) { call("POST", "/api/pair", "x".toByteArray(), auth = false) }
        assertEquals(429, call("POST", "/api/pair", server.code.toByteArray(), auth = false).first)
    }

    @Test fun manyFilesAtOnce() {
        val pool = Executors.newFixedThreadPool(8)
        val jobs = (1..24).map { i ->
            pool.submit<Int> { call("PUT", "/api/upload?name=f$i.dat&offset=0&key=1", ByteArray(200_000) { i.toByte() }).first }
        }
        assertTrue(jobs.all { it.get() == 200 })
        pool.shutdown()
        for (i in 1..24) {
            val bytes = File(vol, "Download/OmniStorage/f$i.dat").readBytes()
            assertEquals(200_000, bytes.size)
            assertTrue(bytes.all { it == i.toByte() })
        }
    }

    @Test fun uploadsResumeSortAndNeverOverwrite() {
        val inbox = File(vol, "Download/OmniStorage").apply { mkdirs() }
        File(inbox, "a.txt.6-1.omnipart").writeText("abc")
        assertTrue(call("GET", "/api/upload?name=a.txt&key=6-1").second.contains("3"))
        assertEquals(200, call("PUT", "/api/upload?name=a.txt&key=6-1&offset=3", "def".toByteArray()).first)
        assertEquals("abcdef", File(inbox, "a.txt").readText())
        call("PUT", "/api/upload?name=a.txt&offset=0", "new".toByteArray())
        assertEquals("abcdef", File(inbox, "a.txt").readText())
        assertEquals("new", File(inbox, "a (2).txt").readText())
        call("PUT", "/api/upload?name=game.gba&offset=0&sort=1", "rom".toByteArray())
        assertTrue(File(vol, "ROMs/gba/game.gba").isFile)
    }

    @Test fun staysInsideTheStorage() {
        tmp.newFile("secret")
        assertEquals(404, call("GET", "/api/download?path=" + enc("${vol.path}/../secret")).first)
        assertEquals(400, call("PUT", "/api/upload?name=x&offset=0&dir=" + enc(tmp.root.path), "x".toByteArray()).first)
        call("PUT", "/api/upload?offset=0&name=" + enc("../../evil"), "x".toByteArray())
        assertFalse(File(tmp.root, "evil").exists())
        assertTrue(File(vol, "Download/OmniStorage/evil").exists())
    }

    @Test fun messagesAndDownloads() {
        call("POST", "/api/message", "hello </script> \"there\"".toByteArray())
        server.send("back")
        val state = call("GET", "/api/state?after=0").second
        assertTrue(state.contains("hello \\u003c/script\\u003e \\\"there\\\""))
        assertEquals(listOf(false, true), server.messages.map { it.fromThor })
        File(vol, "d.txt").writeText("0123456789")
        assertEquals("0123456789", call("GET", "/api/download?path=" + enc("${vol.path}/d.txt")).second)
    }
}
