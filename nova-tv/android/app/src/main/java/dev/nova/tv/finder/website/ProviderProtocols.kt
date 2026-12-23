package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Extraction protocols that go beyond "find the playlist in the page":
 *
 *  - Tier 1 host handshakes (MoonGetter, MIT): Doodstream's /pass_md5 token
 *    handshake, Streamtape's robotlink split, Abyss's AES-CTR payload,
 *    RPMStream's hex AES-CBC API, Fireload's single-use ticket jump, and the
 *    packed-player hosts (Mixdrop/Uqload/Lulustream/Vimeos/Savefiles/Senvid/
 *    Hexload).
 *  - Tier 1b host handshakes (MediaFlow Proxy, MIT): TurboVidPlay's
 *    urlPlay hop, GUpload's base64 payload, Vidoza's file/res shape,
 *    VidFast's three-hop cookie chain, and VixCloud's Inertia token page.
 *  - Tier 2 provider protocols (sussy-code/providers, MIT; Consumet's public
 *    VidCloud flow): VidCloud's encrypted getSources, VidPlay's RC4 id
 *    encoding + fuToken handshake, VidSrc.to's RC4 source list, and Miruro's
 *    base64+gzip pipe.
 *
 * Every function returns empty on mismatch and never throws: these run inside
 * [WebsiteFinder]'s failsafe chain, where the next stage is always entitled
 * to try. Key material that rotates upstream (VidCloud/VidPlay keys) is
 * fetched through [ExtractorBundle] URLs so it can be repointed without an
 * app release; built-in defaults apply when the bundle is unavailable.
 */

// -- small JSON helpers (file-local names; HosterExtractors has its own) ------

private fun JsonObject.prStr(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.prInt(key: String): Int? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonObject.prLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

private fun JsonObject.prObj(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.prArr(key: String): JsonArray? = this[key] as? JsonArray

private val protocolJson = Json { ignoreUnknownKeys = true; isLenient = true }

// -- shared URL helpers --------------------------------------------------------

private fun pUrlOrNull(url: String): URL? = runCatching { URL(url) }.getOrNull()

private fun pOriginOf(url: String): String =
    pUrlOrNull(url)?.let { "${it.protocol}://${it.authority}" } ?: url

private fun pLastSegment(url: String): String =
    pUrlOrNull(url)?.path?.trimEnd('/')?.substringAfterLast('/').orEmpty()

private fun pQueryParams(url: String): Map<String, String> {
    val raw = pUrlOrNull(url)?.query ?: return emptyMap()
    return raw.split('&').mapNotNull { pair ->
        val eq = pair.indexOf('=')
        if (eq < 0) null else runCatching {
            URLDecoder.decode(pair.substring(0, eq), "UTF-8") to
                URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
        }.getOrNull()
    }.toMap()
}

private fun pResolve(value: String, base: String): String =
    runCatching { URL(URL(base), value).toString() }.getOrDefault(value)

private fun pUnescapeHtml(value: String): String =
    value.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

/** JS decodeURIComponent, run twice (VidSrc.to double-encodes its payload). */
private fun pJsDecodeTwice(value: String): String {
    fun once(s: String): String = runCatching {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(s)
    return once(once(value))
}

private fun pIsMediaUrl(value: String): Boolean =
    WebsiteRules.guardUrl(value) != null &&
        listOf(".m3u8", ".mp4", ".mpd", ".webm").any { value.contains(it, ignoreCase = true) }

// -- crypto --------------------------------------------------------------------

internal object ProtocolCrypto {

    /** RC4 stream cipher (symmetric: encrypts and decrypts). */
    fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0..255) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        val out = ByteArray(data.size)
        var i = 0; j = 0
        for (n in data.indices) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
            out[n] = (data[n].toInt() xor s[(s[i] + s[j]) and 0xFF]).toByte()
        }
        return out
    }

    fun rc4Text(key: String, latin1Data: String): String =
        String(rc4(key.toByteArray(Charsets.UTF_8), latin1Data.toByteArray(Charsets.ISO_8859_1)), Charsets.ISO_8859_1)

    fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        cipher.doFinal(data)
    }.getOrNull()

    fun aesCtrDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        cipher.doFinal(data)
    }.getOrNull()

    /**
     * CryptoJS passphrase decryption (the VidCloud getSources format):
     * base64 "Salted__" payload, EVP_BytesToKey (MD5) key+IV derivation.
     * Falls back to a raw-key interpretation for non-salted payloads.
     */
    fun cryptoJsDecrypt(base64Cipher: String, passphrase: String): String? = runCatching {
        val cipherBytes = Base64.getDecoder().decode(base64Cipher.trim())
        val password = passphrase.trim().toByteArray(Charsets.UTF_8)
        val salted = cipherBytes.size > 16 &&
            String(cipherBytes, 0, 8, Charsets.US_ASCII) == "Salted__"
        val (key, iv, data) = if (salted) {
            val derived = evpBytesToKey(password, cipherBytes.copyOfRange(8, 16), 48)
            Triple(
                derived.copyOfRange(0, 32),
                derived.copyOfRange(32, 48),
                cipherBytes.copyOfRange(16, cipherBytes.size)
            )
        } else {
            Triple(ByteArray(32).also { password.copyInto(it) }, ByteArray(16), cipherBytes)
        }
        aesCbcDecrypt(key, iv, data)?.toString(Charsets.UTF_8)
    }.getOrNull()

    private fun evpBytesToKey(password: ByteArray, salt: ByteArray, total: Int): ByteArray {
        val out = ByteArray(total)
        var produced = 0
        var previous = ByteArray(0)
        val md = MessageDigest.getInstance("MD5")
        while (produced < total) {
            md.update(previous); md.update(password); md.update(salt)
            previous = md.digest()
            val n = minOf(previous.size, total - produced)
            previous.copyInto(out, produced, 0, n)
            produced += n
        }
        return out
    }

    fun md5Hex(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun hexToBytes(hex: String): ByteArray? = runCatching {
        if (hex.length % 2 != 0) null else ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[2 * i], 16) shl 4) + Character.digit(hex[2 * i + 1], 16)).toByte()
        }
    }.getOrNull()
}

// -- HTTP helpers ---------------------------------------------------------------

private suspend fun pGetText(
    http: HttpClient,
    url: String,
    referer: String? = null,
    extraHeaders: Map<String, String> = emptyMap(),
    limitBytes: Long = WebsiteRules.MAX_BYTES
): String {
    WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
    val headers = buildMap {
        put("User-Agent", WebsiteRules.BROWSER_UA)
        put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        put("Accept-Language", "en-US,en;q=0.5")
        referer?.let { put("Referer", it) }
        putAll(extraHeaders)
    }
    return http.get(url, headers = headers, attempts = 1, limitBytes = limitBytes)
}

private fun pClient(http: HttpClient) =
    http.okHttp.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()

private fun pReadBodyLimited(call: okhttp3.Call, limit: Long = 1_500_000L): String =
    call.execute().use { response ->
        if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
        val source = response.body?.source()
        if (source == null) "" else {
            source.request(limit + 1)
            val size = minOf(source.buffer.size, limit)
            source.buffer.readUtf8(size)
        }
    }

// =============================================================================
// Tier 1 — packed-host page parsers (pure HTML in, URLs out)
// Patterns follow MoonGetter (MIT) and MediaFlow Proxy (MIT).
// =============================================================================

object PackedHosts {

    /** Mixdrop: after unpacking, `wurl="...mp4"` (protocol-relative). */
    fun mixdrop(html: String, pageUrl: String): List<String> {
        val text = PackerUnpacker.unpack(html)
        val found = Regex("""wurl\s*=\s*"?'?([^"';\s]+)""").find(text)?.groupValues?.get(1)
            ?: return emptyList()
        val url = if (found.startsWith("//")) "https:$found" else pResolve(found, pageUrl)
        return listOf(url).filter { pIsMediaUrl(it) }
    }

    /** Uqload / Savefiles: `sources:[{file:"http://...mp4"}]` after unpacking. */
    fun sourcesFile(html: String, pageUrl: String): List<String> {
        val text = PackerUnpacker.unpack(html)
        val block = Regex("""["']?sources["']?\s*:\s*\[([\s\S]*?)]""").find(text)?.groupValues?.get(1)
            ?: return emptyList()
        val files = Regex("""["']?file["']?\s*:\s*["']([^"']+)["']""").findAll(block)
            .map { it.groupValues[1] }.toList()
        val urls = files.ifEmpty {
            Regex("""["'](https?://[^"']+)["']""").findAll(block).map { it.groupValues[1] }.toList()
        }
        return urls.map { pResolve(pUnescapeHtml(it), pageUrl) }.filter { pIsMediaUrl(it) }.distinct()
    }

    /** Lulustream / Vimeos / Vihide-style: packed page yields a literal .m3u8. */
    fun packedM3u8(html: String): List<String> {
        val text = PackerUnpacker.unpack(html)
        return Regex("""https://[^\s"']+\.m3u8(?:\?[^\s"']*)?""").findAll(text)
            .map { it.value }.filter { pIsMediaUrl(it) }.distinct().take(3).toList()
    }

    /** Senvid: `<source src="...">`. */
    fun senvid(html: String, pageUrl: String): List<String> {
        val found = Regex("""<source\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        return listOf(pResolve(pUnescapeHtml(found), pageUrl)).filter { pIsMediaUrl(it) }
    }

    /**
     * Streamtape: the direct link is split across a hidden div (everything up
     * to `token=`) and the token a script writes into it.
     */
    fun streamtape(html: String): List<String> {
        val pre = Regex("""div id="robotlink" style="display:none;">(.*?token=)[^&]*""")
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        val token = Regex("""document\.getElementById\('robotlink'\)\.innerHTML\s*=\s*.*?token=([\w-]+)""")
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        val url = "https:" + pUnescapeHtml(pre) + token
        // Streamtape download links are extensionless token URLs (/dl/...?token=...),
        // so the extension-based media check would always reject them; the two
        // regexes above already constrain the shape, guardUrl still applies.
        return if (WebsiteRules.guardUrl(url) != null && url.contains("token=")) listOf(url) else emptyList()
    }

    /**
     * Abyss: the page carries a base64 JSON blob (`const datas = "..."`); when
     * its `media` is a ciphertext string it is AES-CTR encrypted with a key
     * derived as MD5("user_id:slug:md5_id") hex. Sources must validate as
     * .sssrr.org part files.
     */
    fun abyss(html: String, pageUrl: String): List<String> {
        val slug = pLastSegment(pageUrl)
        val payload = Regex("""\bconst\s+datas\s*=\s*["']([A-Za-z0-9+/=]+)["']""")
            .find(html)?.groupValues?.get(1)?.takeIf { it.length <= 262_144 } ?: return emptyList()
        val decoded = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return emptyList()
        val root = runCatching {
            protocolJson.parseToJsonElement(String(decoded, Charsets.ISO_8859_1)) as? JsonObject
        }.getOrNull() ?: return emptyList()
        if (root.prStr("slug") != slug) return emptyList()

        val media = root["media"]
        val sourcesJson: JsonArray = when (media) {
            is JsonPrimitive -> {
                val cipherText = media.contentOrNull ?: return emptyList()
                val secret = "${root.prStr("user_id") ?: ""}:$slug:${root.prStr("md5_id") ?: ""}"
                val key = ProtocolCrypto.md5Hex(secret).toByteArray(Charsets.UTF_8) // 32 bytes
                if (key.size != 32) return emptyList()
                val plain = ProtocolCrypto.aesCtrDecrypt(
                    key, key.copyOfRange(0, 16),
                    cipherText.map { it.code.toByte() }.toByteArray()
                )?.toString(Charsets.UTF_8) ?: return emptyList()
                val parsed = runCatching { protocolJson.parseToJsonElement(plain) as? JsonObject }
                    .getOrNull() ?: return emptyList()
                parsed.prObj("mp4")?.prArr("sources") ?: return emptyList()
            }
            is JsonObject -> media.prObj("mp4")?.prArr("sources")
                ?: media.prArr("sources") ?: return emptyList()
            else -> return emptyList()
        }

        val pathRe = Regex("""[a-f0-9]/[a-f0-9]/[a-f0-9]/[a-f0-9]{29}\.[0-9]+\.[0-9]+""")
        val out = LinkedHashMap<String, String>()
        for (srcEl in sourcesJson) {
            val src = srcEl as? JsonObject ?: continue
            if (src.prStr("codec") == "h264" || src.prStr("codec") == null) {
                val base = src.prStr("url") ?: continue
                val path = src.prStr("path") ?: continue
                val size = src.prStr("size") ?: continue
                val partSize = src.prLong("partSize") ?: continue
                val sizeLong = size.toLongOrNull() ?: continue
                val baseUrl = pUrlOrNull(base) ?: continue
                if (!baseUrl.host.endsWith(".sssrr.org") || baseUrl.path != "/") continue
                if (!pathRe.containsMatchIn(path)) continue
                if (path.split('.').getOrNull(1) != size) continue
                if (partSize !in 65_536L..sizeLong) continue
                val label = src.prStr("label") ?: path
                val finalUrl = base.trimEnd('/') + "/" + path
                if (pIsMediaUrl(finalUrl) || finalUrl.startsWith("https://")) out[label] = finalUrl
            }
        }
        return out.values.distinct().toList()
    }

    /**
     * Vidoza (MediaFlow Proxy, MIT): player config pairs a file/src URL with
     * a `res` quality label — `file:"...mp4", res:"720p"`.
     */
    fun vidoza(html: String, pageUrl: String): List<String> {
        val found = Regex(
            """["']?\s*(?:file|src)["']?\s*[:=,]?\s*["']([^"']+)["']?\s*res\s*["']?\s*[:=]\s*["']?([^"',\s]+)""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1) ?: return emptyList()
        val url = if (found.startsWith("//")) "https:$found" else found
        return listOf(pResolve(pUnescapeHtml(url), pageUrl)).filter { pIsMediaUrl(it) }
    }

    /** Every pure-HTML packed-host parser, for the extract-from-HTML stage. */
    fun all(html: String, pageUrl: String): List<String> =
        (streamtape(html) + abyss(html, pageUrl) + mixdrop(html, pageUrl) +
            sourcesFile(html, pageUrl) + senvid(html, pageUrl) + packedM3u8(html) +
            vidoza(html, pageUrl)).distinct()
}

// =============================================================================
// Tier 1 — network handshakes (HTML fetch + token/API round-trips)
// =============================================================================

class HostProtocols(private val http: HttpClient) {

    /** Doodstream: GET the /pass_md5 endpoint, append random chars + expiry + token suffix. */
    suspend fun doodstream(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        val endpoint = Regex("""["'](/pass_md5/[^"']+)["']""").find(html)?.groupValues?.get(1)
            ?: return@runCatching emptyList()
        val suffix = Regex("""makePlay[\s\S]*?return[\s\S]*?["'](\?token=[^"']+)["']""")
            .find(html)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return@runCatching emptyList()
        val secondsMode = Regex("""(?:Date\.now\(\)|getTime\(\))\s*/\s*1000""").containsMatchIn(html)
        val origin = pOriginOf(embedUrl)
        val base = pGetText(
            http, pResolve(endpoint, embedUrl), referer = embedUrl,
            extraHeaders = mapOf("Origin" to origin)
        ).trim()
        if (!base.startsWith("https://") || base.any { it.isWhitespace() }) return@runCatching emptyList()
        val random = (1..10).map { ALNUM.random() }.joinToString("")
        val expiry = if (secondsMode) System.currentTimeMillis() / 1000 else System.currentTimeMillis()
        listOf(HosterStream(base + random + suffix + expiry, embedUrl, "Doodstream"))
    }.getOrDefault(emptyList())

    /** Streamtape: fetch the watch page, then the robotlink split. */
    suspend fun streamtape(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        PackedHosts.streamtape(html).map { HosterStream(it, embedUrl, "Streamtape") }
    }.getOrDefault(emptyList())

    /** Abyss: fetch the embed page, then the datas-blob protocol. */
    suspend fun abyss(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        PackedHosts.abyss(html, embedUrl).map { HosterStream(it, embedUrl, "Abyss") }
    }.getOrDefault(emptyList())

    /** Mixdrop/Uqload/Lulustream/Vimeos/Savefiles/Senvid fetched-page variants. */
    suspend fun packedPage(embedUrl: String, label: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        PackedHosts.all(html, embedUrl).map { HosterStream(it, embedUrl, label) }
    }.getOrDefault(emptyList())

    /**
     * RPMStream: GET /api/v1/video?id=... returns a hex AES-CBC payload;
     * the plaintext names the Cloudflare-native HLS variant for this video.
     */
    suspend fun rpmstream(embedUrl: String): List<HosterStream> = runCatching {
        val id = pLastSegment(embedUrl).takeIf { it.isNotEmpty() } ?: return@runCatching emptyList()
        val origin = pOriginOf(embedUrl)
        val hex = pGetText(
            http, "$origin/api/v1/video?id=$id&w=1920&h=1080&r=",
            referer = "$origin/", extraHeaders = mapOf("Origin" to origin)
        ).trim()
        if (hex.length !in 32..2_097_152 || hex.length % 32 != 0) return@runCatching emptyList()
        val cipherBytes = ProtocolCrypto.hexToBytes(hex) ?: return@runCatching emptyList()
        val plain = ProtocolCrypto.aesCbcDecrypt(
            "kiemtienmua911ca".toByteArray(Charsets.UTF_8),
            "1234567890oiuytr".toByteArray(Charsets.UTF_8),
            cipherBytes
        )?.toString(Charsets.UTF_8) ?: return@runCatching emptyList()
        val root = protocolJson.parseToJsonElement(plain) as? JsonObject ?: return@runCatching emptyList()
        if (root.prStr("swarmId") != id) return@runCatching emptyList()
        val player = root.prObj("player") ?: return@runCatching emptyList()
        val visitor = root.prStr("visitorCountry")
        val restrictions = player.prStr("restrictCountry").orEmpty()
        if (visitor != null && restrictions.contains("\"$visitor\"")) return@runCatching emptyList()
        val source = player.prStr("cfNative") ?: return@runCatching emptyList()
        val parsed = pUrlOrNull(source) ?: return@runCatching emptyList()
        val embedHost = pUrlOrNull(embedUrl)?.host
        if (parsed.protocol != "https" || parsed.host != embedHost || parsed.port !in listOf(443, -1)) {
            return@runCatching emptyList()
        }
        if (!parsed.path.endsWith(".m3u8")) return@runCatching emptyList()
        val params = pQueryParams(source)
        if (params["k"].isNullOrBlank() || params["kx"].isNullOrBlank()) return@runCatching emptyList()
        if (source.any { it.isWhitespace() }) return@runCatching emptyList()
        // Light playlist verification when reachable; a blocked probe keeps
        // the source (the player sends richer headers than this client).
        val looksLive = runCatching {
            pGetText(http, source, referer = "$origin/", limitBytes = 4096).trimStart().startsWith("#EXTM3U")
        }.getOrDefault(true)
        if (!looksLive) return@runCatching emptyList()
        listOf(HosterStream(source, embedUrl, "RPMStream"))
    }.getOrDefault(emptyList())

    /**
     * Fireload: the page embeds a single-use download ticket (window.Fl).
     * After the ticket's wait, one GET consumes it and lands on the real
     * file server. The player gets the page as Referer (Origin is derivable
     * from it); the one-use ticket URL itself is never handed out.
     */
    suspend fun fireload(embedUrl: String): List<HosterStream> = runCatching {
        val id = FIRELOAD_FILE_RE.matchEntire(embedUrl)?.groupValues?.get(1)
            ?: return@runCatching emptyList()
        val client = pClient(http)
        val (html, canonical, setCookie) = withContext(Dispatchers.IO) {
            WebsiteRules.guardUrl(embedUrl) ?: throw IllegalArgumentException("Blocked URL")
            val request = Request.Builder().url(embedUrl)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Referer", embedUrl)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
                val canonicalUrl = response.request.url.toString()
                val cookieHeader = response.headers.values("Set-Cookie").firstOrNull()
                val body = response.body?.let { b ->
                    val source = b.source()
                    source.request(1_500_001L)
                    source.buffer.readUtf8(minOf(source.buffer.size, 1_500_000L))
                }.orEmpty()
                Triple(body, canonicalUrl, cookieHeader)
            }
        }
        if (FIRELOAD_FILE_RE.matchEntire(canonical)?.groupValues?.get(1) != id) return@runCatching emptyList()
        if (html.contains("Error | Fireload")) return@runCatching emptyList()
        val ticket = fireloadTicket(html, id) ?: return@runCatching emptyList()
        val origin = pOriginOf(canonical)
        val cookie = setCookie?.let { FIRELOAD_COOKIE_RE.find(it)?.groupValues?.get(1) }
        if (ticket.waitSeconds > 0) delay(ticket.waitSeconds * 1000L)
        val source = withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(ticket.url)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Referer", canonical)
                .header("Origin", origin)
            cookie?.let { builder.header("Cookie", "filehosting=$it") }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
                run {
                    val ct = response.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                    if (ct !in setOf("video/mp4", "video/webm", "video/x-matroska", "application/octet-stream")) {
                        throw IllegalStateException("placeholder response")
                    }
                }
                response.request.url.toString()
            }
        }
        if (!fireloadValidMedia(source, id)) return@runCatching emptyList()
        listOf(HosterStream(source, canonical, "Fireload"))
    }.getOrDefault(emptyList())

    /** Hexload: the page's `data:{...}` form posts back a JSON result URL. */
    suspend fun hexload(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        val fieldsBlock = Regex("""data:\s*\{\s*(.*?)\s*\}""", RegexOption.MULTILINE)
            .find(html)?.groupValues?.get(1) ?: return@runCatching emptyList()
        val fields = Regex("""(\w+):\s*['"]([^'"]+)['"]""").findAll(fieldsBlock)
            .associate { it.groupValues[1] to it.groupValues[2] }
        if (fields.isEmpty()) return@runCatching emptyList()
        val result = withContext(Dispatchers.IO) {
            val form = FormBody.Builder()
            fields.forEach { (k, v) -> form.add(k, v) }
            val request = Request.Builder().url(embedUrl)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Referer", embedUrl)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(form.build())
                .build()
            pReadBodyLimited(pClient(http).newCall(request))
        }
        val root = protocolJson.parseToJsonElement(result) as? JsonObject ?: return@runCatching emptyList()
        val url = root.prObj("result")?.prStr("url") ?: root.prStr("url")
            ?: return@runCatching emptyList()
        listOf(HosterStream(url, embedUrl, "Hexload")).filter { pIsMediaUrl(it.url) }
    }.getOrDefault(emptyList())

    // -- Fireload pure helpers --------------------------------------------------

    private data class FireloadTicket(val url: String, val waitSeconds: Long)

    private fun fireloadTicket(html: String, id: String): FireloadTicket? {
        val start = Regex("""\bwindow\.Fl\s*=\s*\{""").find(html)?.range?.last ?: return null
        var quoted = false
        var escaped = false
        var depth = 0
        var end = -1
        var i = start
        while (i < minOf(html.length, start + 16_384) && end < 0) {
            val c = html[i]
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) end = i }
            }
            i++
        }
        if (end < 0) return null
        val root = runCatching {
            protocolJson.parseToJsonElement(html.substring(start, end + 1)) as? JsonObject
        }.getOrNull() ?: return null
        val link = root.prStr("dlink") ?: return null
        if (FIRELOAD_FILE_RE.matchEntire(link)?.groupValues?.get(1) != id) return null
        val parsed = pUrlOrNull(link) ?: return null
        if (parsed.port !in listOf(443, -1)) return null
        if (pQueryParams(link)["pt"].isNullOrBlank()) return null
        val wait = root.prLong("dwait") ?: return null
        if (wait !in 0L..60L) return null
        return FireloadTicket(link, wait)
    }

    private fun fireloadValidMedia(value: String, id: String): Boolean {
        val u = pUrlOrNull(value) ?: return false
        return u.protocol == "https" &&
            Regex("""^srv[0-9]+\.fireload\.com$""").matches(u.host) &&
            u.port in listOf(443, -1) &&
            value.none { it.isWhitespace() || it.code < 32 } &&
            u.path.startsWith("/$id/") &&
            listOf(".mp4", ".webm", ".mkv").any { u.path.endsWith(it, ignoreCase = true) }
    }


    // -- MediaFlow Proxy (MIT) host handshakes ------------------------------
    // Patterns ported from mhdzumair/mediaflow-proxy extractors (MIT);
    // see THIRD_PARTY_NOTICES.md. Each returns empty on mismatch.

    /** TurboVidPlay: the embed page names an intermediate (urlPlay/data-hash) whose response carries the real .m3u8. */
    suspend fun turbovidplay(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        val media = Regex("""(?:urlPlay|data-hash)\s*=\s*['"]([^'"]+)""")
            .find(html)?.groupValues?.get(1) ?: return@runCatching emptyList()
        val intermediate = when {
            media.startsWith("//") -> "https:$media"
            media.startsWith("/") -> pOriginOf(embedUrl) + media
            else -> media
        }
        val playlist = pGetText(http, intermediate, referer = embedUrl)
        val m3u8 = Regex("""https?://[^\s'"]+\.m3u8""").find(playlist)?.value
            ?: return@runCatching emptyList()
        listOf(HosterStream(m3u8, embedUrl, "TurboVidPlay"))
    }.getOrDefault(emptyList())

    /** GUpload: a base64 payload behind decodePayload(...) hides {videoUrl} after a junk prefix. */
    suspend fun gupload(embedUrl: String): List<HosterStream> = runCatching {
        val headers = mapOf(
            "Referer" to "https://gupload.xyz/",
            "Origin" to "https://gupload.xyz"
        )
        val html = pGetText(http, embedUrl, extraHeaders = headers)
        val encoded = Regex("""decodePayload\('([^']+)'\)""")
            .find(html)?.groupValues?.get(1) ?: return@runCatching emptyList()
        val decoded = String(Base64.getDecoder().decode(encoded.trim()), Charsets.UTF_8)
        val jsonPart = decoded.split("|", limit = 2).getOrNull(1)
            ?: return@runCatching emptyList()
        val root = protocolJson.parseToJsonElement(jsonPart) as? JsonObject
            ?: return@runCatching emptyList()
        val hls = root.prStr("videoUrl")?.takeIf { pIsMediaUrl(it) }
            ?: return@runCatching emptyList()
        // MediaFlow validates the stream answers before handing it out.
        val alive = runCatching {
            pGetText(http, hls, referer = "https://gupload.xyz/", limitBytes = 2048).isNotEmpty()
        }.getOrDefault(false)
        if (!alive) return@runCatching emptyList()
        listOf(HosterStream(hls, embedUrl, "GUpload"))
    }.getOrDefault(emptyList())

    /** Vidoza: fetched-page variant of [PackedHosts.vidoza]. */
    suspend fun vidoza(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        PackedHosts.vidoza(html, embedUrl).map { HosterStream(it, embedUrl, "Vidoza") }
    }.getOrDefault(emptyList())

    /**
     * VidFast: vidfast.pro/movie/{tmdbId} (or /tv/{id}/{s}/{e}) hops through
     * ythd.org and cloudnestra.com with cookie continuity, ending at a
     * Playerjs page whose file: names the HLS master ({v1} = CDN host).
     */
    suspend fun vidfast(embedUrl: String): List<HosterStream> = runCatching {
        val tmdbId = pUrlOrNull(embedUrl)?.path?.trim('/')?.split('/')?.getOrNull(1)
            ?.takeIf { it.isNotEmpty() } ?: return@runCatching emptyList()
        val client = http.okHttp.newBuilder()
            .callTimeout(25, TimeUnit.SECONDS)
            .cookieJar(SimpleCookieJar())
            .build()
        suspend fun get(url: String, referer: String?): String = withContext(Dispatchers.IO) {
            WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
            val builder = Request.Builder().url(url)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
            referer?.let { builder.header("Referer", it) }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
                }
                val source = response.body?.source()
                if (source == null) "" else {
                    source.request(1_500_001L)
                    source.buffer.readUtf8(minOf(source.buffer.size, 1_500_000L))
                }
            }
        }
        val ythdUrl = "https://ythd.org/embed/$tmdbId"
        val hash = Regex("""data-hash="([^"]+)""").find(get(ythdUrl, null))?.groupValues?.get(1)
            ?: return@runCatching emptyList()
        val rcpUrl = "https://cloudnestra.com/rcp/$hash"
        val prorcpHash = Regex("""src:\s*'/prorcp/([^']+)'""")
            .find(get(rcpUrl, ythdUrl))?.groupValues?.get(1) ?: return@runCatching emptyList()
        val prorcpUrl = "https://cloudnestra.com/prorcp/$prorcpHash"
        val file = Regex("""file:\s*"(https://[^"]+)""")
            .find(get(prorcpUrl, rcpUrl))?.groupValues?.get(1) ?: return@runCatching emptyList()
        val stream = file.split(" or ")[0].trim().replace("{v1}", "cloudnestra.com")
        if (!stream.startsWith("https://") || !pIsMediaUrl(stream)) return@runCatching emptyList()
        listOf(HosterStream(stream, embedUrl, "VidFast"))
    }.getOrDefault(emptyList())

    /**
     * VixCloud: Inertia sites. /iframe URLs resolve through a versioned
     * Inertia landing page; /movie|/tv URLs trade their id for an /api src.
     * Either way the player page script carries token+expires for its url.
     */
    suspend fun vixcloud(embedUrl: String): List<HosterStream> = runCatching {
        if ("/iframe" in embedUrl) {
            val siteUrl = embedUrl.substringBefore("/iframe")
            val version = vixcloudVersion(siteUrl) ?: return@runCatching emptyList()
            val headers = mapOf("x-inertia" to "true", "x-inertia-version" to version)
            val landing = pGetText(http, embedUrl, extraHeaders = headers)
            val iframeSrc = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(landing)?.groupValues?.get(1) ?: return@runCatching emptyList()
            val playerUrl = pResolve(iframeSrc, siteUrl)
            vixcloudFinal(pGetText(http, playerUrl, extraHeaders = headers), embedUrl)
        } else {
            val marker = when {
                "/movie" in embedUrl -> "/movie"
                "/tv" in embedUrl -> "/tv"
                else -> return@runCatching emptyList()
            }
            val siteUrl = embedUrl.substringBefore(marker)
            val apiText = pGetText(http, siteUrl + "/api" + embedUrl.removePrefix(siteUrl))
            val src = (protocolJson.parseToJsonElement(apiText) as? JsonObject)?.prStr("src")
                ?: return@runCatching emptyList()
            val html = pGetText(
                http, pResolve(src, siteUrl),
                referer = "$siteUrl/", extraHeaders = mapOf("Origin" to siteUrl)
            )
            vixcloudFinal(html, embedUrl)
        }
    }.getOrDefault(emptyList())

    /** VixCloud player script: 'token': '...', 'expires': '...', url: '...' (+ optional FHD flag). */
    private fun vixcloudFinal(html: String, embedUrl: String): List<HosterStream> {
        val script = Regex("""<script[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
            .findAll(html).map { it.groupValues[1] }
            .firstOrNull { Regex("""['"]token['"]\s*:""").containsMatchIn(it) } ?: html
        val token = Regex("""['"]token['"]\s*:\s*'(\w+)'""").find(script)?.groupValues?.get(1)
            ?: return emptyList()
        val expires = Regex("""['"]expires['"]\s*:\s*'(\d+)'""").find(script)?.groupValues?.get(1)
            ?: return emptyList()
        val server = Regex("""url:\s*'([^']+)'""").find(script)?.groupValues?.get(1)
            ?: return emptyList()
        val separator = if ("?b=1" in server) "&" else "?"
        var final = "$server${separator}token=$token&expires=$expires"
        if ("window.canPlayFHD = true" in script) final += "&h=1"
        if (!final.startsWith("https://") || final.any { it.isWhitespace() }) return emptyList()
        return listOf(HosterStream(final, embedUrl, "VixCloud"))
    }

    /** VixCloud/Inertia asset version from the app div's data-page JSON. */
    private suspend fun vixcloudVersion(siteUrl: String): String? {
        val html = pGetText(
            http, "$siteUrl/request-a-title",
            referer = "$siteUrl/", extraHeaders = mapOf("Origin" to siteUrl)
        )
        val dataPage = Regex("""id="app"[^>]*data-page="([^"]+)""")
            .find(html)?.groupValues?.get(1) ?: return null
        val root = runCatching {
            protocolJson.parseToJsonElement(pUnescapeHtml(dataPage)) as? JsonObject
        }.getOrNull() ?: return null
        return root.prStr("version")
    }

    private companion object {
        val ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".toCharArray()
        val FIRELOAD_FILE_RE = Regex("""^https://(?:www\.)?fireload\.com/([a-fA-F0-9]{16})(?:/[^\s?#]+)?(?:\?[^\s#]*)?$""")
        val FIRELOAD_COOKIE_RE = Regex("""(?:^|[,;]\s*)filehosting=([^;,\s]+)""")
    }
}
/** Minimal host-keyed cookie store for multi-hop handshakes (VidFast). */
private class SimpleCookieJar : CookieJar {
    private val store = mutableMapOf<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: MutableList<Cookie>) {
        val list = store.getOrPut(url.host) { mutableListOf() }
        list.removeAll { saved -> cookies.any { it.name == saved.name } }
        list.addAll(cookies)
    }

    override fun loadForRequest(url: HttpUrl): MutableList<Cookie> =
        store[url.host]?.toMutableList() ?: mutableListOf()
}

// =============================================================================
// Tier 2 — provider protocols (VidCloud / VidPlay / VidSrc.to / Miruro)
// Patterns follow sussy-code/providers (MIT) and Consumet's VidCloud flow.
// =============================================================================

class ProviderExtractors(
    private val http: HttpClient,
    private val bundle: () -> ExtractorBundle = { ExtractorBundle.builtIn() }
) {
    @Volatile private var vidcloudKey: String? = null
    @Volatile private var vidplayKeys: List<String>? = null

    fun supports(url: String): Boolean {
        val host = pUrlOrNull(url)?.host?.lowercase().orEmpty()
        return "vidcloud" in host || "vidplay" in host || "vidsrc" in host || "miruro" in host
    }

    suspend fun extract(url: String, referer: String? = null): List<ResolvedMedia> {
        val host = pUrlOrNull(url)?.host?.lowercase().orEmpty()
        return runCatching {
            when {
                "miruro" in host -> miruro(url)
                "vidcloud" in host -> vidcloud(url)
                "vidplay" in host -> vidplay(url)
                "vidsrc" in host -> vidsrcto(url)
                else -> emptyList()
            }
        }.onFailure { runCatching { android.util.Log.w("NovaFinder", "provider protocol failed for host=$host", it) } }.getOrDefault(emptyList())
    }

    // -- VidCloud ---------------------------------------------------------------

    /**
     * GET /ajax/embed-4/getSources?id=... — `sources` is either a plain list
     * or a CryptoJS-AES ciphertext whose key lives in the bundle's GitHub
     * key file (Consumet's `enimax-anime/key`).
     */
    private suspend fun vidcloud(embedUrl: String): List<ResolvedMedia> {
        val id = pLastSegment(embedUrl).takeIf { it.isNotEmpty() } ?: return emptyList()
        val origin = pOriginOf(embedUrl)
        val text = pGetText(
            http, "$origin/ajax/embed-4/getSources?id=$id", referer = embedUrl,
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
        )
        val root = protocolJson.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        val holder = root.prObj("result") ?: root
        val sourcesEl = holder["sources"] ?: return emptyList()
        val items: List<JsonObject> = when (sourcesEl) {
            is JsonArray -> sourcesEl.mapNotNull { it as? JsonObject }
            is JsonPrimitive -> {
                val cipherText = sourcesEl.contentOrNull ?: return emptyList()
                val key = vidcloudKey ?: run {
                    val fetched = pGetText(http, bundle().vidcloudKeyUrl, limitBytes = 64_000).trim()
                    if (fetched.isEmpty()) {
                        runCatching { android.util.Log.w("NovaFinder", "vidcloud key fetch returned empty") }
                        return emptyList()
                    }
                    fetched.also { vidcloudKey = it }
                }
                val plain = ProtocolCrypto.cryptoJsDecrypt(cipherText, key) ?: return emptyList()
                val parsed = protocolJson.parseToJsonElement(plain) as? JsonArray ?: return emptyList()
                parsed.mapNotNull { it as? JsonObject }
            }
            else -> return emptyList()
        }
        return items.mapNotNull { item ->
            item.prStr("file")?.takeIf { pIsMediaUrl(it) }?.let { ResolvedMedia(it, embedUrl) }
        }.distinctBy { it.url }
    }

    // -- VidPlay ----------------------------------------------------------------

    /**
     * RC4-encode the embed id with two rotating keys (bundle), trade it for a
     * fuToken at /futoken, then read the stream from /mediainfo/{fuToken}.
     */
    private suspend fun vidplay(embedUrl: String): List<ResolvedMedia> {
        val origin = pOriginOf(embedUrl)
        val path = pUrlOrNull(embedUrl)?.path.orEmpty()
        val id = path.removePrefix("/e/").trimStart('/').substringBefore('?')
            .takeIf { it.isNotEmpty() } ?: return emptyList()
        val keys = vidplayKeys ?: run {
            val text = pGetText(http, bundle().vidplayKeysUrl, limitBytes = 200_000)
            val rawLines = Regex(""""rawLines"\s*:\s*\[([\s\S]*?)]""").find(text)?.groupValues?.get(1)
                ?: return emptyList()
            Regex("""["']([^"']+)["']""").findAll(rawLines).map { it.groupValues[1] }.toList()
                .takeIf { it.size >= 2 }?.also { vidplayKeys = it }
        } ?: return emptyList()

        val decodedId = ProtocolCrypto.rc4Text(keys[0], id)
        val encodedBytes = ProtocolCrypto.rc4(
            keys[1].toByteArray(Charsets.UTF_8), decodedId.toByteArray(Charsets.ISO_8859_1)
        )
        val encodedId = Base64.getEncoder().encodeToString(encodedBytes).replace("/", "_")

        val tokenPage = pGetText(http, "$origin/futoken", referer = embedUrl)
        val fuKey = Regex("""var\s+k\s*=\s*'([^']+)'""").find(tokenPage)?.groupValues?.get(1)
            ?: return emptyList()
        val tokens = encodedId.indices.map { i ->
            fuKey[i % fuKey.length].code + encodedId[i].code
        }
        val fuToken = "$fuKey,${tokens.joinToString(",")}"

        val params = pQueryParams(embedUrl).toMutableMap()
        params["autostart"] = "true"
        val query = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val mediaText = pGetText(
            http, "$origin/mediainfo/$fuToken?$query", referer = embedUrl,
            extraHeaders = mapOf("Accept" to "application/json")
        )
        val root = protocolJson.parseToJsonElement(mediaText) as? JsonObject ?: return emptyList()
        val result = root.prObj("result") ?: return emptyList()
        val file = result.prArr("sources")?.firstOrNull()?.let { it as? JsonObject }?.prStr("file")
            ?: return emptyList()
        return listOf(ResolvedMedia(file, embedUrl)).filter { pIsMediaUrl(it.url) }
    }

    // -- VidSrc.to --------------------------------------------------------------

    /**
     * The embed page carries `a[data-id]`; /ajax/embed/episode/{id}/sources
     * lists servers, each /ajax/embed/source/{id} returns a base64url+RC4
     * wrapped direct URL.
     */
    private suspend fun vidsrcto(embedUrl: String): List<ResolvedMedia> {
        val origin = pOriginOf(embedUrl)
        val page = pGetText(http, embedUrl)
        val dataId = Regex("""<a\b[^>]*\bdata-id\s*=\s*["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1)
            ?: Regex("""\bdata-id\s*=\s*["']([^"']+)["']""").find(page)?.groupValues?.get(1)
            ?: return emptyList()
        val listText = pGetText(
            http, "$origin/ajax/embed/episode/$dataId/sources", referer = embedUrl,
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
        )
        val listRoot = protocolJson.parseToJsonElement(listText) as? JsonObject ?: return emptyList()
        val sources = listRoot.prArr("result") ?: return emptyList()
        val out = LinkedHashMap<String, ResolvedMedia>()
        for (entryEl in sources.take(4)) {
            val entry = entryEl as? JsonObject ?: continue
            val sourceId = entry.prStr("id") ?: continue
            val detailText = runCatching {
                pGetText(
                    http, "$origin/ajax/embed/source/$sourceId", referer = embedUrl,
                    extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
                )
            }.getOrNull() ?: continue
            val detail = protocolJson.parseToJsonElement(detailText) as? JsonObject ?: continue
            val wrapped = detail.prStr("url") ?: detail.prObj("result")?.prStr("url") ?: continue
            val decoded = decodeVidSrcTo(wrapped) ?: continue
            if (pIsMediaUrl(decoded)) out[decoded] = ResolvedMedia(decoded, embedUrl)
        }
        return out.values.toList()
    }

    private fun decodeVidSrcTo(wrapped: String): String? = runCatching {
        val padded = wrapped.trim() + "=".repeat((4 - wrapped.trim().length % 4) % 4)
        val bytes = Base64.getUrlDecoder().decode(padded)
        String(
            ProtocolCrypto.rc4(VIDSRC_TO_KEY.toByteArray(Charsets.UTF_8), bytes),
            Charsets.ISO_8859_1
        ).let { pJsDecodeTwice(it) }
    }.getOrNull()

    // -- Miruro pipe --------------------------------------------------------------

    /**
     * Miruro's /api/secure/pipe: request is base64url(JSON), response is
     * base64url(gzip(JSON)). No AES. The upstream sits behind Cloudflare, so
     * the request impersonates Chrome 110's header set; a data-center IP may
     * still be blocked, in which case this stage simply yields nothing.
     */
    private suspend fun miruro(pageUrl: String): List<ResolvedMedia> {
        val params = pQueryParams(pageUrl)
        val episodeId = params["episodeId"] ?: params["id"] ?: return emptyList()
        val anilistId = params["anilistId"]
            ?: pUrlOrNull(pageUrl)?.path?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.all(Char::isDigit) }
            ?: return emptyList()
        val provider = params["provider"] ?: "vidcloud"
        val category = params["category"] ?: "sub"
        fun b64UrlNoPad(text: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

        val payload = buildString {
            append("{\"path\":\"sources\",\"method\":\"GET\",\"query\":{")
            append("\"episodeId\":\"").append(b64UrlNoPad(episodeId)).append("\",")
            append("\"provider\":\"").append(esc(provider)).append("\",")
            append("\"category\":\"").append(esc(category)).append("\",")
            append("\"anilistId\":\"").append(esc(anilistId)).append("\"")
            append("},\"body\":null,\"version\":\"0.1.0\"}")
        }
        val pipeUrl = "https://www.miruro.tv/api/secure/pipe?e=" +
            URLEncoder.encode(b64UrlNoPad(payload), "UTF-8")
        val headers = mapOf(
            "Referer" to "https://www.miruro.tv/",
            "Origin" to "https://www.miruro.tv",
            "Accept" to "application/json",
            "sec-fetch-site" to "same-origin",
            "sec-fetch-mode" to "cors",
            "sec-fetch-dest" to "empty",
            "sec-ch-ua" to "\"Chromium\";v=\"110\", \"Not A(Brand\";v=\"24\", \"Google Chrome\";v=\"110\"",
            "sec-ch-ua-mobile" to "?0",
            "sec-ch-ua-platform" to "\"Windows\""
        )
        val encoded = pGetText(http, pipeUrl, extraHeaders = headers, limitBytes = 2_000_000)
        val gzipped = runCatching {
            val padded = encoded.trim() + "=".repeat((4 - encoded.trim().length % 4) % 4)
            Base64.getUrlDecoder().decode(padded)
        }.getOrNull() ?: return emptyList()
        val plain = runCatching {
            GZIPInputStream(ByteArrayInputStream(gzipped)).use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull() ?: return emptyList()
        val root = protocolJson.parseToJsonElement(plain)
        val urls = mutableListOf<String>()
        findSourceUrls(root, urls)
        return urls.distinct()
            .filter { pIsMediaUrl(it) }
            .sortedByDescending { it.contains(".m3u8") }
            .take(6)
            .map { ResolvedMedia(it, "https://www.miruro.tv/") }
    }

    private fun findSourceUrls(element: JsonElement, out: MutableList<String>) {
        when (element) {
            is JsonObject -> {
                (element["sources"] as? JsonArray)?.forEach { item ->
                    (item as? JsonObject)?.prStr("url")?.let { out += it }
                }
                element.values.forEach { findSourceUrls(it, out) }
            }
            is JsonArray -> element.forEach { findSourceUrls(it, out) }
            else -> Unit
        }
    }

    private companion object {
        const val VIDSRC_TO_KEY = "WXrUARXb1aDLaZjI"
    }
}
