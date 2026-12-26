package dev.omnihub.thor

import dev.omnihub.thor.core.ShareServer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Only runs when asked: serves the real web page so a browser can be pointed at it. */
class ServeTest {
    @Test fun serve() {
        val dir = System.getenv("THOR_SERVE")?.let { File(it) }
        assumeTrue(dir != null)
        val vol = File(dir!!, "vol").apply { mkdirs() }
        val server = ShareServer({ listOf(vol.path) }, { File(vol, "Download/OmniStorage") }, { File("src/main/assets/share.html").readBytes() })
        server.start(8765)
        server.send("Hello from the Thor")
        File(dir, "code").writeText(server.code)
        val end = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < end && !File(dir, "stop").exists()) Thread.sleep(200)
        File(dir, "messages").writeText(server.messages.joinToString("\n") { "${it.fromThor} ${it.text}" })
        server.stop()
    }
}
