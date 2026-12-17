package dev.nova.finder.server

import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Rewrites a captured playlist onto a loopback origin and replays the captured headers.
 *
 * Each URI - segment, variant, AES-128 key, fMP4 init map, alternate audio or subtitle
 * rendition - gets its own ticket carrying its own absolute URL, so a child never inherits
 * the master's directory and a cross-CDN line keeps its own host.
 */
class ReplayProxy {

    private data class Ticket(val url: String, val replay: Map<String, String>)

    private val tickets = ConcurrentHashMap<String, Ticket>()

    private val workers = ThreadPoolExecutor(
        4, 8, 30, TimeUnit.SECONDS, LinkedBlockingQueue(64),
        { r -> Thread(r, "nova-replay").apply { isDaemon = true } },
    )

    private var server: ServerSocket? = null

    @Volatile private var port = 0

    fun start() {
        if (server != null) return
        synchronized(this) {
            if (server != null) return
            val srv = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            srv.soTimeout = 1_000
            port = srv.localPort
            server = srv
            Thread({
                while (!srv.isClosed) {
                    val s = runCatching { srv.accept() }.getOrNull() ?: continue
                    runCatching { workers.execute { serve(s) } }.onFailure { runCatching { s.close() } }
                }
            }, "nova-replay-accept").apply { isDaemon = true }.start()
        }
    }

    fun stop() {
        server?.let { srv -> runCatching { srv.close() } }
        server = null
        workers.shutdownNow()
    }

    /** Entry point: the player is handed this instead of the origin URL. */
    fun ticket(c: RawCandidate): String {
        val token = mint(c.url, c.replay)
        return "http://127.0.0.1:$port/s/$token"
    }

    private fun mint(url: String, replay: Map<String, String>): String {
        val token = UUID.randomUUID().toString().replace("-", "").take(16)
        tickets[token] = Ticket(url, replay)
        return token
    }

    private fun serve(sock: Socket) {
        runCatching {
            sock.use { s ->
                s.soTimeout = 20_000
                val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val requestLine = input.readLine() ?: return@use
                val parts = requestLine.split(' ')
                if (parts.size < 2) return@use
                val method = parts[0]
                val path = parts[1]

                var range: String? = null
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
                }

                val out = s.getOutputStream()
                val token = path.substringAfter("/s/", "").substringBefore('/').substringBefore('?')
                val t = tickets[token]
                if (t == null) {
                    writeHead(out, 404, "Not Found", null, 0, null)
                    return@use
                }

                val headers = LinkedHashMap(t.replay)
                if (range != null) headers["Range"] = range

                val res = Http.raw(t.url, headers, follow = true, paced = false)
                if (res.code == 0) {
                    writeHead(out, 502, "Bad Gateway", null, 0, null)
                    return@use
                }

                val playlist = res.code in 200..299 && isPlaylist(res.body)
                val body = if (playlist) rewrite(res.body, t) else res.body
                val type = if (playlist) PLAYLIST_TYPE else res.contentType

                writeHead(out, res.code, reason(res.code), type, body.size.toLong(), res.contentRange)
                if (method != "HEAD") out.write(body)
                out.flush()
            }
        }
    }

    private fun writeHead(
        out: OutputStream,
        code: Int,
        reason: String,
        type: String?,
        length: Long,
        contentRange: String?,
    ) {
        val sb = StringBuilder("HTTP/1.1 $code $reason\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
        if (type != null) sb.append("Content-Type: ").append(type).append("\r\n")
        if (contentRange != null) sb.append("Content-Range: ").append(contentRange).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        if (code != 204) sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun isPlaylist(body: ByteArray): Boolean {
        if (body.size < 7) return false
        return String(body, 0, 7, Charsets.US_ASCII) == "#EXTM3U"
    }

    private val uriAttr = Regex("""URI\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)

    private fun rewrite(source: ByteArray, t: Ticket): ByteArray {
        val out = StringBuilder(source.size + 1024)
        String(source, Charsets.UTF_8).lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> out.append(line)
                trimmed.startsWith("#") -> out.append(rewriteTag(line, t.url, t.replay))
                else -> out.append(proxyRef(trimmed, t.url, t.replay))
            }
            out.append('\n')
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    private fun rewriteTag(line: String, base: String, replay: Map<String, String>): String {
        if (!line.contains("URI", ignoreCase = true)) return line
        return uriAttr.replace(line) { m ->
            val raw = m.groupValues[1]
            val proxied = proxyRef(raw, base, replay)
            if (proxied == raw) m.value else """URI="$proxied""""
        }
    }

    /** Resolves a playlist reference and mints a ticket. Non-HTTP schemes pass through. */
    private fun proxyRef(ref: String, base: String, replay: Map<String, String>): String {
        if (ref.isBlank()) return ref
        val low = ref.lowercase()
        if (low.startsWith("data:") || low.startsWith("skd:") ||
            low.startsWith("blob:") || low.startsWith("urn:")
        ) return ref
        val absolute = resolve(base, ref) ?: return ref
        return "http://127.0.0.1:$port/s/" + mint(absolute, replay)
    }

    /** RFC 3986 relative resolution, reduced to what playlists actually contain. */
    private fun resolve(base: String, ref: String): String? = runCatching {
        val b = URL(base)
        when {
            ref.startsWith("//") -> "${b.protocol}:$ref"
            ref.startsWith("http://") || ref.startsWith("https://") -> ref
            ref.startsWith("/") -> "${b.protocol}://${b.authority}$ref"
            ref.startsWith("?") -> "${b.protocol}://${b.authority}${b.path}$ref"
            else -> URL(b, ref).toString()
        }
    }.getOrNull()

    fun export(c: RawCandidate, dir: File): File {
        val f = File(dir, "play-" + System.currentTimeMillis() + ".m3u8")
        f.writeText("#EXTM3U\n#PLAYLIST:NOVA\n" + ticket(c))
        return f
    }

    private companion object {
        const val PLAYLIST_TYPE = "application/vnd.apple.mpegurl"
        fun reason(code: Int): String = Http.reason(code)
    }
}
