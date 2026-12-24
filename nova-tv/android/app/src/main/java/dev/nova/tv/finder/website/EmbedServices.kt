package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient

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

    fun supports(url: String): Boolean =
        EmbedExtractorRegistry.match(ctx, url) != null

    suspend fun extract(url: String, serverName: String? = null): List<ResolvedMedia> =
        EmbedExtractorRegistry.extract(ctx, url, serverName)
}

/**
 * Playerjs blob decryptors (§55): the embed page hides the stream URL in
 * a div named by player id; each id is one obfuscation (chunk reversal,
 * hex/xor, caesar, base64 variants). Pure functions — unit-tested.
 */
internal object PlayerjsDecrypt {

    fun decrypt(playerId: String, encrypted: String): String? = runCatching {
        when (playerId) {
            "NdonQLf1Tzyx7bMG" -> chunkReverse(encrypted, 3)
            "sXnL9MQIry" -> sXnL9MQIry(encrypted)
            "IhWrImMIGL" -> rot13(encrypted.reversed()).reversed()
            "xTyBxQyGTA" -> String(b64decode(evenChars(encrypted)), Charsets.UTF_8)
            "ux8qjPHC66" -> ux8qjPHC66(encrypted)
            "eSfH1IRMyL" -> encrypted.reversed()
                .map { (it.code - 1).toChar() }.joinToString("")
                .chunked(2).map { it.toInt(16).toChar() }.joinToString("")
            "KJHidj7det" -> kjhidj7det(encrypted)
            "o2VSUnjnZl" -> caesar(encrypted, -3, lettersOnly = true)
            "Oi3v1dAlaM" -> chunkReverse(
                String(b64decode(encrypted.replace("-", "+").replace("_", "/")), Charsets.UTF_8), 5
            )
            "TsA2KGDGux" -> String(b64decode(evenChars(encrypted)), Charsets.UTF_8)
            "JoAHUMCLXV" -> caesar(encrypted, -3, lettersOnly = false)
            else -> null
        }
    }.getOrNull()

    private fun chunkReverse(s: String, size: Int): String =
        s.chunked(size).reversed().joinToString("")

    private fun chunk2Join(chars: List<Char>): String =
        chars.chunked(2).joinToString("") { it.joinToString("") }

    private fun evenChars(s: String): String = s.filterIndexed { i, _ -> i % 2 == 0 }

    private fun b64decode(s: String): ByteArray = Base64.getMimeDecoder().decode(s)

    /** Reverse the whole string, then parse consecutive pairs as hex. */
    private fun reverseHexPairs(s: String): List<Char> =
        s.reversed().chunked(2).map { it.toInt(16).toChar() }

    private fun hexPairs(s: String): List<Char> =
        s.chunked(2).map { it.toInt(16).toChar() }

    private fun xorCycle(chars: List<Char>, key: String): List<Char> =
        chars.mapIndexed { i, c -> (c.code xor key[i % key.length].code).toChar() }

    private fun sXnL9MQIry(a: String): String {
        val xored = xorCycle(hexPairs(a), "pWB9V)[*4I`nJpp?ozyB~dbr9yt!_n4u")
        val shifted = xored.map { (it.code - 3).toChar() }
        return String(b64decode(shifted.joinToString("")), Charsets.UTF_8)
    }

    private fun ux8qjPHC66(a: String): String {
        val xored = xorCycle(reverseHexPairs(a), "X9a(O;FMV2-7VO5x;Ao\u0005:dN1NoFs?j,")
        return xored.map { (it.code - 3).toChar() }.joinToString("")
    }

    private fun kjhidj7det(a: String): String {
        val inner = a.substring(10, a.length - 16)
        val decoded = b64decode(inner)
        val key = "3SAY~#%Y(V%>5d/Yg\"\$G[Lh1rK4a;7ok"
        val plain = decoded.mapIndexed { i, b ->
            (b.toInt() xor key[i % key.length].code).toChar()
        }
        return plain.joinToString("")
    }

    private fun rot13Char(c: Char): Char = when (c) {
        in 'a'..'m' -> (c.code + 13).toChar()
        in 'n'..'z' -> (c.code - 13).toChar()
        in 'A'..'M' -> (c.code + 13).toChar()
        in 'N'..'Z' -> (c.code - 13).toChar()
        else -> c
    }

    private fun rot13(s: String): String = s.map { rot13Char(it) }.joinToString("")

    private fun caesar(s: String, shift: Int, lettersOnly: Boolean): String =
        s.map { c ->
            if (lettersOnly && !(c in 'a'..'z')) c
            else (c.code + shift).toChar()
        }.joinToString("")
}
