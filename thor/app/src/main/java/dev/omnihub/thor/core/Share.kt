package dev.omnihub.thor.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

data class Message(val id: Long, val fromThor: Boolean, val text: String, val at: Long)

/** One file on its way in or out, for the progress list. */
class Transfer(val id: Long, val name: String, val total: Long, val incoming: Boolean) {
    @Volatile var done = 0L
    @Volatile var state = "active"
    val started = System.currentTimeMillis()

    @Volatile var finished = 0L

    fun speed(now: Long = System.currentTimeMillis()): Long {
        val end = if (finished > 0) finished else now
        return if (end > started) done * 1000 / (end - started) else 0
    }
}

/**
 * A small web server on the Thor. A PC or Mac opens it in any browser, over
 * Wi-Fi/LAN or through the USB cable, to swap messages and files with it.
 * Nothing leaves the local connection and every request needs the pairing code.
 */
class ShareServer(
    private val roots: () -> List<String>,
    private val inbox: () -> File,
    private val page: () -> ByteArray,
    private val onChange: () -> Unit = {},
) {
    val messages = CopyOnWriteArrayList<Message>()
    val transfers = CopyOnWriteArrayList<Transfer>()

    @Volatile var code = newCode()
        private set
    private val tokens = ConcurrentHashMap.newKeySet<String>()
    private var failures = 0
    private var lockedUntil = 0L
    private var socket: ServerSocket? = null
    private var pool = Executors.newCachedThreadPool()
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val writing = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var nextId = 1L

    val port: Int get() = socket?.localPort ?: 0
    val running: Boolean get() = socket != null

    @Synchronized
    fun start(wanted: Int = 8765) {
        if (socket != null) return
        val s = runCatching { ServerSocket(wanted, 50) }.getOrElse { ServerSocket(0, 50) }
        socket = s
        pool = Executors.newCachedThreadPool()
        pool.execute {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                if (open.size >= 48) {
                    c.close()
                    continue
                }
                open.add(c)
                pool.execute {
                    runCatching { serve(c) }
                    open.remove(c)
                    runCatching { c.close() }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        socket?.close()
        socket = null
        open.forEach { runCatching { it.close() } }
        open.clear()
        tokens.clear()
        code = newCode()
        pool.shutdownNow()
    }

    fun send(text: String, fromThor: Boolean = true) {
        if (text.isBlank()) return
        messages.add(Message(id(), fromThor, text.take(100_000), System.currentTimeMillis()))
        while (messages.size > 500) messages.removeAt(0)
        onChange()
    }

    @Synchronized private fun id() = nextId++

    private fun newCode() = "%06d".format(SecureRandom().nextInt(1_000_000))

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: InputStream) {
        val length: Long get() = headers["content-length"]?.toLongOrNull() ?: 0
        fun text(limit: Int = 200_000): String {
            val n = length.coerceAtMost(limit.toLong()).toInt()
            val b = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = body.read(b, off, n - off)
                if (r < 0) break
                off += r
            }
            return String(b, 0, off, Charsets.UTF_8)
        }
    }

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 16_384) {
            val c = i.read()
            if (c < 0) return null
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }

    private fun serve(c: Socket) {
        c.soTimeout = 30_000
        c.tcpNoDelay = true
        val input = BufferedInputStream(c.getInputStream(), 1 shl 17)
        val out = BufferedOutputStream(c.getOutputStream(), 1 shl 17)
        val first = readLine(input)?.split(' ') ?: return
        if (first.size < 2) return
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            if (headers.size > 60) return
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val url = first[1]
        val query = url.substringAfter('?', "").split('&').filter { it.contains('=') }
            .associate { dec(it.substringBefore('=')) to dec(it.substringAfter('=')) }
        handle(Request(first[0], url.substringBefore('?'), query, headers, input), out)
        out.flush()
    }

    private fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault("")

    /** Only an address typed as numbers or "localhost": a website cannot point its own name here. */
    private fun hostAllowed(host: String?): Boolean {
        val h = host?.substringBeforeLast(':', host) ?: return false
        return h == "localhost" || h.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) || h.startsWith("[")
    }

    private fun reply(out: OutputStream, status: String, type: String, body: ByteArray, extra: String = "") {
        out.write(("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n$extra\r\n").toByteArray())
        out.write(body)
    }

    private fun json(out: OutputStream, body: String, status: String = "200 OK") = reply(out, status, "application/json; charset=utf-8", body.toByteArray())

    private fun q(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) when {
            ch == '"' -> sb.append("\\\"")
            ch == '\\' -> sb.append("\\\\")
            ch == '\n' -> sb.append("\\n")
            ch < ' ' || ch == '<' || ch == '>' -> sb.append("\\u%04x".format(ch.code))
            else -> sb.append(ch)
        }
        return sb.append('"').toString()
    }

    /** A folder or file inside one of the volumes, or null. */
    fun inside(path: String): File? {
        if (path.isBlank()) return null
        val f = File(path).canonicalFile
        return f.takeIf { roots().any { r -> File(r).canonicalPath.let { f.path == it || f.path.startsWith("$it/") } } }
    }

    private fun safeName(name: String): String? =
        name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\u0000-\\u001f:*?\"<>|]"), "_").trim()
            .takeIf { it.isNotEmpty() && it != "." && it != ".." && it.length <= 240 }

    private fun authorised(r: Request) = (r.headers["x-token"] ?: r.query["token"]).let { it != null && tokens.contains(it) }

    private fun handle(r: Request, out: OutputStream) {
        if (!hostAllowed(r.headers["host"])) return reply(out, "403 Forbidden", "text/plain", "Open this by its IP address.".toByteArray())
        if (r.method == "GET" && r.path == "/") return reply(out, "200 OK", "text/html; charset=utf-8", page())
        if (r.method == "POST" && r.path == "/api/pair") return pair(r, out)
        if (!authorised(r)) return json(out, "{\"error\":\"pair\"}", "401 Unauthorized")
        when (r.method + " " + r.path) {
            "GET /api/state" -> state(out, r.query["after"]?.toLongOrNull() ?: 0)
            "POST /api/message" -> {
                send(r.text(), fromThor = false)
                json(out, "{}")
            }
            "GET /api/list" -> list(out, r.query["path"] ?: "")
            "GET /api/upload" -> {
                val target = uploadTarget(r)
                json(out, "{\"have\":${target?.let { part(it, r).length() } ?: 0}}")
            }
            "PUT /api/upload" -> upload(r, out)
            "GET /api/download" -> download(r, out)
            else -> json(out, "{\"error\":\"not found\"}", "404 Not Found")
        }
    }

    @Synchronized
    private fun pair(r: Request, out: OutputStream) {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) return json(out, "{\"error\":\"Too many tries. Wait a minute.\"}", "429 Too Many Requests")
        if (r.text(100).trim() != code) {
            if (++failures >= 5) {
                failures = 0
                lockedUntil = now + 60_000
                code = newCode()
                onChange()
            }
            return json(out, "{\"error\":\"Wrong code\"}", "403 Forbidden")
        }
        failures = 0
        val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        tokens.add(token)
        onChange()
        json(out, "{\"token\":\"$token\"}")
    }

    private fun state(out: OutputStream, after: Long) {
        val msgs = messages.filter { it.id > after }.joinToString(",") { "{\"id\":${it.id},\"thor\":${it.fromThor},\"text\":${q(it.text)},\"at\":${it.at}}" }
        val r = roots().joinToString(",") { q(it) }
        json(out, "{\"messages\":[$msgs],\"roots\":[$r],\"inbox\":${q(inbox().path)}}")
    }

    private fun list(out: OutputStream, path: String) {
        val dir = inside(path.ifBlank { roots().first() })?.takeIf { it.isDirectory } ?: return json(out, "{\"error\":\"no folder\"}", "404 Not Found")
        val items = (dir.listFiles() ?: emptyArray()).sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).take(3000)
            .joinToString(",") { "{\"name\":${q(it.name)},\"dir\":${it.isDirectory},\"size\":${if (it.isDirectory) 0 else it.length()}}" }
        json(out, "{\"path\":${q(dir.path)},\"items\":[$items]}")
    }

    /** Where an upload lands. ROMs go to their system's folder when asked. */
    private fun uploadTarget(r: Request): File? {
        val name = safeName(r.query["name"] ?: "") ?: return null
        val dirPath = r.query["dir"] ?: ""
        val dir = if (dirPath.isEmpty()) inbox() else inside(dirPath) ?: return null
        val folder = if (r.query["sort"] == "1") romFolder(name) else null
        return File(if (folder == null) dir else File(File(roots().first(), "ROMs"), folder), name)
    }

    /** Half-sent files are told apart by size and date, so resuming never mixes two files up. */
    private fun part(target: File, r: Request): File {
        val key = (r.query["key"] ?: "").filter { it.isDigit() || it == '-' }.take(40)
        return File("${target.path}.$key.omnipart")
    }

    private fun upload(r: Request, out: OutputStream) {
        val target = uploadTarget(r) ?: return json(out, "{\"error\":\"That folder or name is not allowed\"}", "400 Bad Request")
        val offset = r.query["offset"]?.toLongOrNull() ?: 0
        val total = offset + r.length
        val part = part(target, r)
        if (!writing.add(part.path)) return json(out, "{\"error\":\"Already being sent\"}", "409 Conflict")
        val t = Transfer(id(), target.name, total, true).also { transfers.add(0, it) }
        try {
            target.parentFile?.mkdirs()
            if (offset != 0L && part.length() != offset) return json(out, "{\"error\":\"resume\",\"have\":${part.length()}}", "409 Conflict")
            val space = target.parentFile?.usableSpace ?: 0
            if (space in 1 until r.length) return json(out, "{\"error\":\"Not enough space on the Thor\"}", "507 Insufficient Storage")
            RandomAccessFile(part, "rw").use { f ->
                f.setLength(offset)
                f.seek(offset)
                t.done = offset
                val buf = ByteArray(1 shl 18)
                var left = r.length
                var told = 0L
                while (left > 0) {
                    val n = r.body.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) break
                    f.write(buf, 0, n)
                    left -= n
                    t.done += n
                    if (System.currentTimeMillis() - told > 300) {
                        told = System.currentTimeMillis()
                        onChange()
                    }
                }
                if (left > 0) {
                    t.state = "stopped"
                    return
                }
            }
            val done = free(target)
            if (!part.renameTo(done)) return json(out, "{\"error\":\"Could not save\"}", "500 Internal Server Error")
            t.state = "done"
            json(out, "{\"saved\":${q(done.path)}}")
        } finally {
            if (t.state == "active") t.state = "stopped"
            t.finished = System.currentTimeMillis()
            writing.remove(part.path)
            while (transfers.size > 100) transfers.removeAt(transfers.size - 1)
            onChange()
        }
    }

    /** The same name with a number added, so nothing is overwritten. */
    private fun free(f: File): File {
        if (!f.exists()) return f
        val base = f.name.substringBeforeLast('.')
        val ext = f.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var i = 2
        while (true) {
            val c = File(f.parentFile, "$base ($i)$ext")
            if (!c.exists()) return c
            i++
        }
    }

    private fun download(r: Request, out: OutputStream) {
        val f = inside(r.query["path"] ?: "")?.takeIf { it.isFile } ?: return json(out, "{\"error\":\"no file\"}", "404 Not Found")
        val len = f.length()
        val from = r.headers["range"]?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull()?.takeIf { it in 0 until len } ?: 0
        val t = Transfer(id(), f.name, len, false).also { transfers.add(0, it) }
        try {
            val name = URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
            val status = if (from > 0) "206 Partial Content\r\nContent-Range: bytes $from-${len - 1}/$len" else "200 OK"
            out.write("HTTP/1.1 $status\r\nContent-Type: application/octet-stream\r\nContent-Length: ${len - from}\r\nContent-Disposition: attachment; filename*=UTF-8''$name\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n".toByteArray())
            RandomAccessFile(f, "r").use { s ->
                s.seek(from)
                t.done = from
                val buf = ByteArray(1 shl 18)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    t.done += n
                }
            }
            t.state = "done"
        } finally {
            if (t.state == "active") t.state = "stopped"
            t.finished = System.currentTimeMillis()
            onChange()
        }
    }

    companion object {
        private val folderFor = mapOf(
            "NES" to "nes", "SNES" to "snes", "Nintendo 64" to "n64", "GameCube / Wii" to "gc", "Wii" to "wii", "Wii U" to "wiiu",
            "GameCube" to "gc", "Switch" to "switch", "Game Boy" to "gb", "Game Boy Color" to "gbc", "Game Boy Advance" to "gba",
            "Nintendo DS" to "nds", "Nintendo 3DS" to "3ds", "PSP" to "psp", "PlayStation" to "psx", "PS Vita" to "psvita",
            "Dreamcast" to "dreamcast", "Mega Drive" to "megadrive", "Master System" to "mastersystem", "Game Gear" to "gamegear", "PC Engine" to "pcengine",
        )

        /** Only extensions that belong to one system are sorted (not .zip or .iso). */
        fun romFolder(name: String): String? =
            Roms.systemOf(Node(name, false, 0, 0, Node("/inbox", true, 0, 0, null)))?.let { folderFor[it] }

        /** This device's addresses, for the "open this on your computer" line. */
        fun addresses(): List<Pair<String, String>> = java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { n -> n.inetAddresses.toList().filter { it is java.net.Inet4Address }.map { n.name to (it as InetAddress).hostAddress.orEmpty() } }
    }
}
