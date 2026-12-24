package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import java.util.Base64

/**
 * WebView-backed embed-service extraction (§55): services whose streams
 * only exist after JS runs (VidLink's fetch API, VidSrc.ru's player).
 * The interface lives here so the JVM harness (which copies this file)
 * compiles without android.webkit; the implementation is in
 * EmbedWebProtocols.kt (app-only) and injected by NovaApplication.
 */
interface EmbedWebExtractor {
    fun supports(url: String): Boolean
    suspend fun extract(url: String): List<ResolvedMedia>
}

/**
 * Embed-service facade (§56): the HTTP protocol set, restructured into
 * Streamflix's exact wiring shape — per-service [EmbedExtractor]s
 * behind [EmbedExtractorRegistry]'s dispatch (host prefix -> domain
 * stem -> rotating regex -> server name, mysync bridge first). This
 * class keeps the supports/extract surface ServerPlaybackEngine
 * already consumes; the player is untouched.
 */
class EmbedServices(
    http: HttpClient,
    hostExtractors: HosterExtractors? = null
) {
    private val ctx = EmbedServiceContext(http, hostExtractors)

    fun supports(url: String): Boolean {
        // Vidsrc.ru is a WebView service (EmbedWebProtocols claims it
        // by exact host); keep it out of the HTTP registry so the
        // vidsrc domain stem cannot claim it for the Vidsrc.to token
        // protocol. VidLink joined the HTTP registry in §57 (AES API
        // protocol); its WebView extractor remains the fallback.
        val host = runCatching { java.net.URL(url).host.lowercase() }.getOrNull().orEmpty()
        if (host == "vidsrc.ru") return false
        return EmbedExtractorRegistry.match(ctx, url) != null
    }

    suspend fun extract(url: String, serverName: String? = null): List<ResolvedMedia> =
        EmbedExtractorRegistry.extract(ctx, url, serverName)
}

/**
 * Playerjs blob decryptors: the embed page hides the stream URL in a
 * div named by player id; each id is one obfuscation. Function-for-
 * function port of Streamflix's VidsrcNetExtractor decrypt set (same
 * ids, same transforms). Pure functions — unit-tested.
 *
 * One adaptation: Streamflix decodes with android.util.Base64, which
 * tolerates stray padding; java.util.Base64's MimeDecoder (needed by
 * the JVM harness) throws on a leading '=' left by the reversal step.
 * The decode helper retries with leading '=' trimmed — identical
 * output whenever the strict decode succeeds.
 */
internal object PlayerjsDecrypt {

    fun decrypt(playerId: String, encrypted: String): String? = runCatching {
        when (playerId) {
            "NdonQLf1Tzyx7bMG" -> NdonQLf1Tzyx7bMG(encrypted)
            "sXnL9MQIry" -> sXnL9MQIry(encrypted)
            "IhWrImMIGL" -> IhWrImMIGL(encrypted)
            "xTyBxQyGTA" -> xTyBxQyGTA(encrypted)
            "ux8qjPHC66" -> ux8qjPHC66(encrypted)
            "eSfH1IRMyL" -> eSfH1IRMyL(encrypted)
            "KJHidj7det" -> KJHidj7det(encrypted)
            "o2VSUnjnZl" -> o2VSUnjnZl(encrypted)
            "Oi3v1dAlaM" -> Oi3v1dAlaM(encrypted)
            "TsA2KGDGux" -> TsA2KGDGux(encrypted)
            "JoAHUMCLXV" -> JoAHUMCLXV(encrypted)
            else -> null
        }
    }.getOrNull()

    private fun b64decode(s: String): ByteArray =
        runCatching { Base64.getMimeDecoder().decode(s) }
            .getOrElse { Base64.getMimeDecoder().decode(s.trimStart('=')) }

    private fun NdonQLf1Tzyx7bMG(a: String): String {
        val b = 3
        val c = mutableListOf<String>()
        for (d in a.indices step b) {
            c.add(a.substring(d, minOf(d + b, a.length)))
        }
        return c.reversed().joinToString("")
    }

    private fun sXnL9MQIry(a: String): String {
        val b = "pWB9V)[*4I`nJpp?ozyB~dbr9yt!_n4u"
        val d = a.chunked(2).map { it.toInt(16).toChar() }.joinToString("")
        var c = ""
        for (e in d.indices) {
            c += (d[e].code xor b[e % b.length].code).toChar()
        }
        var e = ""
        for (ch in c) {
            e += (ch.code - 3).toChar()
        }
        return String(b64decode(e), Charsets.UTF_8)
    }

    private fun IhWrImMIGL(a: String): String {
        val b = a.reversed()
        val c = b.map { ch ->
            when {
                (ch in 'a'..'m') || (ch in 'A'..'M') -> (ch.code + 13).toChar()
                (ch in 'n'..'z') || (ch in 'N'..'Z') -> (ch.code - 13).toChar()
                else -> ch
            }
        }.joinToString("")
        val d = c.reversed()
        return String(b64decode(d), Charsets.UTF_8)
    }

    private fun xTyBxQyGTA(a: String): String {
        val b = a.reversed()
        val c = b.filterIndexed { index, _ -> index % 2 == 0 }
        return String(b64decode(c), Charsets.UTF_8)
    }

    private fun ux8qjPHC66(a: String): String {
        val b = a.reversed()
        val c = "X9a(O;FMV2-7VO5x;Ao\u0005:dN1NoFs?j,"
        val d = b.chunked(2).map { it.toInt(16).toChar() }.joinToString("")
        var e = ""
        for (i in d.indices) {
            e += (d[i].code xor c[i % c.length].code).toChar()
        }
        return e
    }

    private fun eSfH1IRMyL(a: String): String {
        val b = a.reversed()
        val c = b.map { (it.code - 1).toChar() }.joinToString("")
        val d = c.chunked(2).map { it.toInt(16).toChar() }.joinToString("")
        return d
    }

    private fun KJHidj7det(a: String): String {
        val b = a.substring(10, a.length - 16)
        val c = "3SAY~#%Y(V%>5d/Yg\"\$G[Lh1rK4a;7ok"
        val d = String(b64decode(b), Charsets.UTF_8)
        val e = c.repeat((d.length + c.length - 1) / c.length).take(d.length)
        var f = ""
        for (i in d.indices) {
            f += (d[i].code xor e[i].code).toChar()
        }
        return f
    }

    private fun o2VSUnjnZl(a: String): String {
        val shift = 3
        return a.map { char ->
            when (char) {
                in 'a'..'z' -> {
                    val shifted = char - shift
                    if (shifted < 'a') shifted + 26 else shifted
                }
                in 'A'..'Z' -> {
                    val shifted = char - shift
                    if (shifted < 'A') shifted + 26 else shifted
                }
                else -> char
            }
        }.joinToString("")
    }

    private fun Oi3v1dAlaM(a: String): String = reversedB64Shift(a, 5)

    private fun TsA2KGDGux(a: String): String = reversedB64Shift(a, 7)

    private fun JoAHUMCLXV(a: String): String = reversedB64Shift(a, 3)

    /** Shared shape of the three base64+shift variants: reverse the
     *  blob, undo the URL-safe alphabet, base64-decode, shift back. */
    private fun reversedB64Shift(a: String, f: Int): String {
        val b = a.reversed()
        val c = b.replace("-", "+").replace("_", "/")
        val d = String(b64decode(c), Charsets.UTF_8)
        var e = ""
        for (ch in d) {
            e += (ch.code - f).toChar()
        }
        return e
    }
}
