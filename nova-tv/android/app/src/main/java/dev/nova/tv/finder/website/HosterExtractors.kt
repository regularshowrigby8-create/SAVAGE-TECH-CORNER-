package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A direct stream pulled out of a known embed hoster's page, with the Referer its CDN wants. */
data class HosterStream(val url: String, val referer: String, val host: String)

/**
 * Per-host extractors for the embed hosts website servers iframe in
 * (FileMoon/Byse, StreamWish, VidHide, Voe, Mp4Upload, Vidmoly, ok.ru).
 *
 * Each host is a small failsafe chain of its own — e.g. FileMoon tries the
 * Byse playback API (proof-of-work + AES-GCM payload) first and falls back to
 * the classic p.a.c.k.e.r-packed player page. Every stage returns empty on
 * mismatch instead of throwing, so [extract] can layer hosts under the
 * caller's other stages without one bad page sinking the rest.
 *
 * Techniques follow the public behavior of these players as implemented by
 * the MIT-licensed OpenStream (Android), MoonGetter (Kotlin) and streamvid
 * (Python) projects; the code here is written against Nova's own HttpClient.
 */
class HosterExtractors(
    private val http: HttpClient,
    /** Extra domain-substring -> host-kind aliases from the remote bundle. */
    private val bundleKinds: () -> Map<String, String> = { emptyMap() }
) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Tier-1 handshake protocols (Doodstream, Abyss, RPMStream, Fireload, \u2026). */
    private val protocols = HostProtocols(http)

    private val client by lazy {
        http.okHttp.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
    }

    private enum class Host(val label: String, val domains: List<String>) {
        FILEMOON(
            "Filemoon", listOf(
                "filemoon", "moonplayer", "byse", "bysedikamoum", "n1mwq", "fmoonembed",
                "kerapoxy", "bf0skv", "moflix", "cinegrab"
            )
        ),
        STREAMWISH(
            "StreamWish", listOf(
                "streamwish", "wishembed", "swdyu", "wishfast", "sfastwish", "strwish", "playerwish",
                "hlswish", "awish", "dwish", "embedwish", "mwish", "flaswish", "obeywish", "cdnwish",
                "asnwish", "jodwish", "streamhg", "dhcplay", "hglink"
            )
        ),
        VIDHIDE(
            "VidHide", listOf(
                "vidhide", "filelions", "alions", "dlions", "mlions", "vidhidepro", "vidhidevip",
                "vidhidefast", "ryderjet", "smoothpre", "movearnpre", "dinisglows", "mivalyo", "dintezuvio"
            )
        ),
        VOE(
            "Voe", listOf(
                "voe.sx", "voe-", "voeun", "voeunblock", "tubelessceliolymph", "maxfinishseveral",
                "crystaltreatmenteast", "graceaddresscommunity", "christopheruntilpoint",
                "launchreliantcleaverriver", "jennifercertaindevelopment"
            )
        ),
        MP4UPLOAD("Mp4Upload", listOf("mp4upload")),
        VIDMOLY("Vidmoly", listOf("vidmoly")),
        OKRU("ok.ru", listOf("ok.ru", "odnoklassniki")),
        DOODSTREAM("Doodstream", listOf("doodstream", "dood.")),
        STREAMTAPE("Streamtape", listOf("streamtape")),
        ABYSS("Abyss", listOf("abyss")),
        RPMSTREAM("RPMStream", listOf("rpmstream")),
        FIRELOAD("Fireload", listOf("fireload")),
        HEXLOAD("Hexload", listOf("hexload")),
        MIXDROP("Mixdrop", listOf("mixdrop")),
        UQLOAD("Uqload", listOf("uqload")),
        SAVEFILES("Savefiles", listOf("savefiles")),
        LULUSTREAM("Lulustream", listOf("lulustream")),
        VIMEOS("Vimeos", listOf("vimeos")),
        SENVID("Senvid", listOf("senvid")),
        TURBOVIDPLAY(
            "TurboVidPlay", listOf(
                "turboviplay", "turbovidplay", "emturbovid", "tuborstb", "javggvideo",
                "stbturbo", "turbovidhls"
            )
        ),
        GUPLOAD("GUpload", listOf("gupload")),
        VIDOZA("Vidoza", listOf("vidoza", "videzz")),
        VIDFAST("VidFast", listOf("vidfast")),
        VIXCLOUD("VixCloud", listOf("vixcloud")),
        FASTREAM("Fastream", listOf("fastream")),
        SUPERVIDEO("Supervideo", listOf("supervideo"));

        fun matches(host: String): Boolean = domains.any { host.contains(it) }
    }

    /** True when [url] is on a host this class knows how to extract. */
    fun supports(url: String): Boolean = hostOf(url) != null

    private fun hostOf(url: String): Host? {
        val host = runCatching { URL(url).host.lowercase() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        Host.entries.firstOrNull { it.matches(host) }?.let { return it }
        ServerRegistry.familyOf(host)?.let { fam ->
            runCatching { Host.valueOf(fam) }.getOrNull()?.let { return it }
        }
        // Remote-bundle domain aliases: embed mirrors drift constantly, and
        // the bundle (extractor-bundle.json) can name a new mirror without
        // an app release.
        for ((domain, kind) in bundleKinds()) {
            if (domain.isNotEmpty() && host.contains(domain.lowercase())) {
                runCatching { Host.valueOf(kind.uppercase()) }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    /**
     * Direct streams from a hoster embed URL. Never throws: a host that stops
     * matching simply contributes nothing and the caller's next stage runs.
     */
    suspend fun extract(url: String, referer: String? = null): List<HosterStream> {
        val host = hostOf(url) ?: return emptyList()
        return runCatching {
            when (host) {
                Host.FILEMOON -> filemoon(url, referer)
                // §57: uqloads is StreamWish-network (ServerRegistry maps
                // it there too); packedPlayer's parser is a superset of
                // packedPage's, and 2Embed hops land here.
                Host.STREAMWISH, Host.VIDHIDE, Host.UQLOAD -> packedPlayer(url, referer, host)
                Host.VOE -> voe(url, referer)
                Host.MP4UPLOAD -> mp4upload(url, referer)
                Host.VIDMOLY -> vidmoly(url, referer)
                Host.OKRU -> okru(url)
                Host.DOODSTREAM -> protocols.doodstream(url)
                Host.STREAMTAPE -> protocols.streamtape(url)
                Host.ABYSS -> protocols.abyss(url)
                Host.RPMSTREAM -> protocols.rpmstream(url)
                Host.FIRELOAD -> protocols.fireload(url)
                Host.HEXLOAD -> protocols.hexload(url)
                Host.TURBOVIDPLAY -> protocols.turbovidplay(url)
                Host.GUPLOAD -> protocols.gupload(url)
                Host.VIDOZA -> protocols.vidoza(url)
                Host.VIDFAST -> protocols.vidfast(url)
                Host.VIXCLOUD -> protocols.vixcloud(url)
                Host.MIXDROP, Host.SAVEFILES,
                Host.LULUSTREAM, Host.VIMEOS, Host.SENVID,
                Host.FASTREAM, Host.SUPERVIDEO -> protocols.packedPage(url, host.label)
            }
        }.onFailure { runCatching { android.util.Log.w("NovaFinder", "host extractor failed for $host", it) } }.getOrDefault(emptyList())
    }

    /**
     * Extraction from already-fetched HTML (no network): unpack packed scripts,
     * then read the player config the way each host writes it. This is the
     * stage that rescues pages whose config Nova's plain-HTML regex cannot see.
     */
    fun extractFromHtml(html: String, pageUrl: String): List<HosterStream> {
        val unpacked = PackerUnpacker.unpack(html)
        // Tier-3 string-array stage: decode obfuscator.io indexed lookups
        // statically, then unpack the result as well. Unchanged pages are
        // never re-scanned, so this costs nothing on plain HTML.
        val decoded = StringArrayDeobfuscator.decode(html)
        val texts = buildList {
            if (unpacked != html) add(unpacked)
            add(html)
            if (decoded != html) {
                add(decoded)
                val unpackedDecoded = PackerUnpacker.unpack(decoded)
                if (unpackedDecoded != decoded) add(unpackedDecoded)
            }
        }.distinct()
        val label = hostOf(pageUrl)?.label ?: "Web"
        val out = LinkedHashMap<String, HosterStream>()
        fun add(url: String?) {
            val resolved = url?.trim()?.takeIf { it.isNotEmpty() }?.let { resolve(it, pageUrl) } ?: return
            if (resolved in out || WebsiteRules.guardUrl(resolved) == null) return
            if (!MEDIA_HINT.containsMatchIn(resolved) && !resolved.contains(".m3u8")) return
            out[resolved] = HosterStream(resolved, pageUrl, label)
        }
        for (text in texts) {
            // StreamWish / VidHide: `links: {"hls4": ..., "hls2": ..., "hls3": ...}`
            val links = Regex(""""(hls\d)"\s*:\s*"([^"]+)"""").findAll(text)
                .associate { it.groupValues[1] to it.groupValues[2] }
            listOf("hls4", "hls2", "hls3").forEach { add(links[it]) }
            // FileMoon classic / Vidmoly: jwplayer `file: "...m3u8"`
            Regex("""file\s*:\s*"([^"]+\.m3u8[^"]*)"""").find(text)?.let { add(it.groupValues[1]) }
            // Mp4Upload: `player.src({src: "...mp4"})`
            Regex("""src\s*:\s*"(https?://[^"]+\.(?:mp4|m3u8)[^"]*)"""").find(text)?.let { add(it.groupValues[1]) }
            // Voe: `'hls': '<url or base64>'`
            Regex("""['"]hls['"]\s*:\s*['"]([^'"]+)['"]""").find(text)?.let { m ->
                val v = m.groupValues[1]
                add(if (v.startsWith("http")) v else decodeBase64(v))
            }
            // ok.ru: `data-options` JSON
            add(parseOkRu(text)?.first)
            // Tier-1 packed-host page shapes: Streamtape robotlink, Abyss
            // `datas` blob, Mixdrop `wurl`, Uqload/Savefiles sources.file,
            // Senvid <source>, Lulustream/Vimeos packed .m3u8.
            for (u in PackedHosts.all(text, pageUrl)) add(u)
        }
        // Universal: any remaining literal playlist in the (unpacked) text.
        val anyText = texts.first()
        for (m in Regex("""https?://[^\s"'<>]+?\.m3u8(?:\?[^\s"'<>]*)?""").findAll(anyText)) add(m.value)
        return out.values.take(6).toList()
    }

    // -- FileMoon / Byse ------------------------------------------------------

    private suspend fun filemoon(url: String, referer: String?): List<HosterStream> {
        val first = runCatching { fetchText(url, referer) }.getOrNull()
        // Failsafe 1: Byse playback API (modern FileMoon player shell).
        if (first != null && isByse(first)) {
            byseApi(url)?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        // Failsafe 2: classic packed player page, following <=2 inner iframes.
        var pageUrl = url
        var html = first
        repeat(3) {
            if (html == null) html = runCatching { fetchText(pageUrl, referer) }.getOrNull() ?: return emptyList()
            val streams = extractFromHtml(html, pageUrl)
            if (streams.isNotEmpty()) return streams
            if (isByse(html)) byseApi(pageUrl)?.takeIf { it.isNotEmpty() }?.let { return it }
            val inner = iframeSrc(html, pageUrl) ?: return emptyList()
            referer?.let { } // (referer chain kept simple: each hop refers to its parent below)
            html = runCatching { fetchText(inner, pageUrl) }.getOrNull() ?: return emptyList()
            pageUrl = inner
        }
        return emptyList()
    }

    private fun isByse(html: String): Boolean =
        html.contains("Byse Frontend", ignoreCase = true) && html.contains("id=\"root\"")

    /**
     * Byse protocol: POST captcha -> solve proof-of-work -> verify -> playback
     * (AES-GCM payload). Mirrors MoonGetter's Filemoon module (MIT).
     */
    private suspend fun byseApi(embedUrl: String): List<HosterStream>? {
        val parsed = runCatching { URL(embedUrl) }.getOrNull() ?: return null
        val code = parsed.path.trim('/').substringAfterLast('/').substringBefore('?')
            .substringBefore('#').takeIf { it.isNotEmpty() } ?: return null
        val endpoint = "${parsed.protocol}://${parsed.authority}/api/videos/$code/embed"

        val challenge = postJson("$endpoint/captcha", "{}", embedUrl, null)
        val nonce = challenge.str("pow_nonce") ?: return null
        val difficulty = challenge.int("pow_difficulty") ?: return null
        val powToken = challenge.str("pow_token") ?: return null
        val solution = withTimeoutOrNull(BYSE_POW_TIMEOUT_MS) { ByseProofOfWork.solve(nonce, difficulty) } ?: return null

        val verification = postJson(
            "$endpoint/captcha/verify",
            """{"pow_token":${jsonString(powToken)},"solution":${jsonString(solution)}}""",
            embedUrl, null
        )
        if (verification.str("status") != "ok") return null
        val token = verification.str("token")?.takeIf { it.isNotEmpty() } ?: return null

        val playbackResponse = postJson(
            "$endpoint/playback",
            """{"fingerprint":{"token":"","viewer_id":"","device_id":""}}""",
            embedUrl, token
        )
        val playback = playbackResponse.obj("playback") ?: return null
        val decoded = BysePlayback.decode(json, playback) ?: return null
        val sources = decoded["sources"] as? JsonArray ?: return null
        val streams = sources.mapNotNull { element ->
            val source = element as? JsonObject ?: return@mapNotNull null
            val mediaUrl = source.str("url")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            HosterStream(mediaUrl, embedUrl, Host.FILEMOON.label)
        }
        return streams.ifEmpty { null }
    }

    // -- StreamWish / VidHide ---------------------------------------------------

    /** Packed jwplayer setup whose `links` object lists hls4/hls2/hls3 playlists. */
    private suspend fun packedPlayer(url: String, referer: String?, host: Host): List<HosterStream> {
        val embed = url.replace("/f/", "/e/").replace("/d/", "/e/")
        val html = try {
            fetchText(embed, referer)
        } catch (e: Exception) {
            if (embed != url) fetchText(url, referer) else throw e
        }
        // Some StreamWish-family mirrors are actually Byse shells now.
        if (isByse(html)) byseApi(embed)?.takeIf { it.isNotEmpty() }?.let { return it }
        return extractFromHtml(html, embed)
    }

    // -- Voe --------------------------------------------------------------------

    private suspend fun voe(url: String, referer: String?): List<HosterStream> {
        var pageUrl = url
        var html = fetchText(url, referer)
        Regex("""window\.location\.href\s*=\s*'(https?://[^']+)'""").find(html)?.let { m ->
            pageUrl = m.groupValues[1]
            html = runCatching { fetchText(pageUrl, url) }.getOrDefault(html)
        }
        val streams = extractFromHtml(html, pageUrl)
        if (streams.isNotEmpty()) return streams
        val source = Regex(
            """<script type="application/json">\s*\[?"?(.*?)"?\s*</script>""",
            RegexOption.DOT_MATCHES_ALL
        ).find(html)?.let { voeDecode(it.groupValues[1]) } ?: return emptyList()
        val resolved = resolve(source, pageUrl)
        return if (WebsiteRules.guardUrl(resolved) != null) {
            listOf(HosterStream(resolved, pageUrl, Host.VOE.label))
        } else emptyList()
    }

    /** Voe's newer config: rot13, junk markers, base64, char shift -3, reverse, base64, JSON. */
    private fun voeDecode(encoded: String): String? = runCatching {
        val rot13 = encoded.map { c ->
            when (c) {
                in 'a'..'z' -> 'a' + (c - 'a' + 13) % 26
                in 'A'..'Z' -> 'A' + (c - 'A' + 13) % 26
                else -> c
            }
        }.joinToString("")
        val cleaned = VOE_JUNK.fold(rot13) { text, junk -> text.replace(junk, "") }
        val step1 = decodeBase64(cleaned) ?: return null
        val shifted = step1.map { (it.code - 3).toChar() }.joinToString("").reversed()
        val configText = decodeBase64(shifted) ?: return null
        val config = json.parseToJsonElement(configText) as? JsonObject ?: return null
        config.str("source") ?: config.str("direct_access_url")
    }.getOrNull()

    // -- Mp4Upload / Vidmoly ------------------------------------------------------

    private suspend fun mp4upload(url: String, referer: String?): List<HosterStream> {
        val id = Regex("""(?:embed-)?([a-z0-9]{12})""").findAll(url.substringAfterLast('/'))
            .lastOrNull()?.groupValues?.get(1)
        val origin = runCatching { URL(url) }.getOrNull()?.let { "${it.protocol}://${it.authority}" }
        val embed = if (id != null && origin != null) "$origin/embed-$id.html" else url
        val html = fetchText(embed, referer ?: "https://www.mp4upload.com/")
        return extractFromHtml(html, embed)
    }

    private suspend fun vidmoly(url: String, referer: String?): List<HosterStream> {
        val embed = url.replace("/w/", "/embed-").let {
            if ("/embed-" in it && !it.substringBefore('?').endsWith(".html")) "$it.html" else it
        }
        val html = fetchText(embed, referer ?: "https://vidmoly.to/")
        return extractFromHtml(html, embed)
    }

    // -- ok.ru --------------------------------------------------------------------

    private suspend fun okru(url: String): List<HosterStream> {
        val id = Regex("""/video(?:embed)?/(\d+)""").find(url)?.groupValues?.get(1) ?: return emptyList()
        val embed = "https://ok.ru/videoembed/$id"
        val html = fetchText(embed, "https://ok.ru/")
        val (media, _) = parseOkRu(html) ?: return emptyList()
        return listOf(HosterStream(media, "https://ok.ru/", Host.OKRU.label))
    }

    /** data-options JSON -> (best media URL, isHls). HLS manifest wins, else best MP4 rendition. */
    private fun parseOkRu(html: String): Pair<String, Boolean>? = runCatching {
        val optionsText = Regex("""data-options="([^"]+)"""").find(html)?.groupValues?.get(1) ?: return null
        val options = json.parseToJsonElement(unescapeHtml(optionsText)) as? JsonObject ?: return null
        val metadata: JsonObject = when (val raw = (options["flashvars"] as? JsonObject)?.get("metadata")) {
            is JsonObject -> raw
            is JsonPrimitive -> raw.contentOrNull?.let { json.parseToJsonElement(it) as? JsonObject }
                ?: return null
            else -> return null
        }
        metadata.str("hlsManifestUrl")?.takeIf { it.startsWith("http") }?.let { return it to true }
        val best = (metadata["videos"] as? JsonArray).orEmpty()
            .mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val name = obj.str("name") ?: return@mapNotNull null
                val videoUrl = obj.str("url")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                name to videoUrl
            }
            .maxByOrNull { (name, _) -> OKRU_QUALITIES.indexOf(name) } ?: return null
        best.second to false
    }.getOrNull()

    // -- plumbing -------------------------------------------------------------------

    private suspend fun fetchText(url: String, referer: String?): String {
        WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
        val headers = buildMap {
            put("User-Agent", WebsiteRules.BROWSER_UA)
            put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            put("Accept-Language", "en-US,en;q=0.5")
            referer?.let { put("Referer", it) }
        }
        return http.get(url, headers = headers, attempts = 1, limitBytes = WebsiteRules.MAX_BYTES)
    }

    /** POST JSON for the Byse API. Same-origin by construction (endpoint derives from the embed URL). */
    private suspend fun postJson(url: String, body: String, embedUrl: String, token: String?): JsonObject =
        withContext(Dispatchers.IO) {
            WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Referer", embedUrl)
                .apply { if (!token.isNullOrEmpty()) header("X-Captcha-Token", token) }
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.let { body ->
                    val source = body.source()
                    source.request(1_000_001L)
                    val size = minOf(source.buffer.size, 1_000_000L)
                    source.buffer.readUtf8(size)
                }.orEmpty()
                if (!response.isSuccessful) {
                    throw HttpClient.HttpFailure("HTTP ${response.code} for $url", response.code)
                }
                (json.parseToJsonElement(text) as? JsonObject)
                    ?: throw HttpClient.HttpFailure("Non-JSON response from $url")
            }
        }

    private fun iframeSrc(html: String, base: String): String? {
        val raw = Regex("""<iframe\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() } ?: return null
        return resolve(raw, base).takeIf { WebsiteRules.guardUrl(it) != null }
    }

    private fun resolve(file: String, pageUrl: String): String = runCatching {
        URL(URL(pageUrl), file).toString()
    }.getOrDefault(file)

    private fun decodeBase64(value: String): String? = runCatching {
        val decoder = try {
            Base64.getMimeDecoder()
        } catch (e: Exception) {
            Base64.getDecoder()
        }
        String(decoder.decode(value), Charsets.UTF_8)
    }.getOrNull()

    private fun unescapeHtml(value: String): String = value
        .replace("&quot;", "\"").replace("&#34;", "\"").replace("&apos;", "'")
        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (c in value) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n")
            '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    private companion object {
        const val BYSE_POW_TIMEOUT_MS = 15_000L
        val MEDIA_HINT = Regex("""\.(?:m3u8|mp4|mpd|webm)(?:\?|#|$)""", RegexOption.IGNORE_CASE)
        val OKRU_QUALITIES = listOf("mobile", "lowest", "low", "sd", "hd", "full")
        val VOE_JUNK = listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")
    }
}

/**
 * Decodes the authenticated AES-GCM playback payload from the Byse API.
 *
 * Key derivation follows the inspected Byse player bundle (as in MoonGetter's
 * BysePlayback / streamvid's decryptor, both MIT): `key_parts` are base64url
 * fragments that must be reordered by the payload `version` before joining.
 * Several orderings/derivations are tried; the first that authenticates wins.
 */
private object BysePlayback {

    fun decode(json: Json, payload: JsonObject): JsonObject? {
        val algorithm = payload.str("algorithm") ?: return null
        if (algorithm !in listOf("AES-GCM", "AES-256-GCM")) return null
        val parts = (payload["key_parts"] as? JsonArray)?.mapNotNull { element ->
            (element as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        if (parts.isEmpty() || parts.size > 64) return null
        val version = payload.str("version")?.toIntOrNull()
        val keys = keyCandidates(parts, version)
        val ivPairs = listOf("iv" to "payload", "iv2" to "payload2")
            .mapNotNull { (ivKey, payloadKey) ->
                val iv = payload.str(ivKey)?.let { decodeB64Url(it) } ?: return@mapNotNull null
                val cipherText = payload.str(payloadKey)?.let { decodeB64Url(it) } ?: return@mapNotNull null
                if (iv.size != 12 || cipherText.size !in 16..1_048_576) null else iv to cipherText
            }
        for ((iv, cipherText) in ivPairs) {
            for (key in keys) {
                val clear = decrypt(key, iv, cipherText) ?: continue
                val text = runCatching { clear.toString(Charsets.UTF_8) }.getOrNull() ?: continue
                val decoded = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                if (decoded != null) return decoded
            }
        }
        return null
    }

    private fun keyCandidates(parts: List<String>, version: Int?): List<ByteArray> {
        val orderings = mutableListOf<List<Int>>()
        // Player bundle order: [version, 31-version] (1-based) for versions 1..20.
        if (version != null && version in 1..20 && version <= parts.size && 31 - version <= parts.size) {
            orderings += listOf(version - 1, 30 - version)
        }
        // Generalized version permutation (streamvid's Ea() reconstruction).
        if (version != null && version in 1..20) {
            orderings += eaOrder(version, parts.size)
        }
        orderings += parts.indices.toList()

        val keys = mutableListOf<ByteArray>()
        fun offer(bytes: ByteArray) {
            if (bytes.size in listOf(16, 24, 32) && keys.none { it.contentEquals(bytes) }) keys += bytes
        }
        for (ordering in orderings) {
            val decoded = ordering.mapNotNull { index -> parts.getOrNull(index)?.let { decodeB64Url(it) } }
            if (decoded.isEmpty()) continue
            val joined = decoded.fold(byteArrayOf()) { acc, part -> acc + part }
            offer(joined)
            if (joined.size >= 32) offer(joined.copyOfRange(0, 32))
            if (decoded.size >= 2 && decoded[0].size == 16 && decoded[1].size == 16) {
                offer(decoded[0] + decoded[1])
            }
            if (joined.size == 32) offer(joined)
            offer(MessageDigest.getInstance("SHA-256").digest(joined))
        }
        return keys
    }

    /** streamvid Ea(version, length): alternating sequence outward from version and 31-version. */
    private fun eaOrder(version: Int, length: Int): List<Int> {
        val lo = version
        val hi = 31 - version
        val order = mutableListOf(lo, hi)
        var i = 1
        while (order.size < length && i <= length * 2) {
            val a = lo + i
            val b = hi - i
            if (a in 1..length && a !in order) order += a
            if (b in 1..length && b !in order) order += b
            i++
        }
        for (k in 1..length) if (k !in order) order += k
        return order.take(length).map { it - 1 }
    }

    private fun decrypt(key: ByteArray, iv: ByteArray, cipherText: ByteArray): ByteArray? = runCatching {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            doFinal(cipherText)
        }
    }.getOrNull()

    private fun decodeB64Url(value: String): ByteArray? = runCatching {
        val normalized = value.trim().replace('-', '+').replace('_', '/')
        val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
        Base64.getDecoder().decode(padded)
    }.getOrNull()
}

/**
 * Proof-of-work solver for the Byse captcha (custom hash, despite the API's
 * SHA-256 label). Algorithm ported from MoonGetter's ByseProofOfWork (MIT):
 * find the smallest candidate whose hash of "$nonce:$candidate" has at least
 * [difficulty] leading zero bits.
 */
private object ByseProofOfWork {

    suspend fun solve(nonce: String, difficulty: Int, maxAttempts: Int = 1_000_000): String? {
        require(nonce.length in 1..256 && nonce.all { it.code in 0..127 })
        require(difficulty in 0..24 && maxAttempts > 0)
        repeat(maxAttempts) { candidate ->
            if (candidate % 1024 == 0) yield()
            if (leadingZeros(hash("$nonce:$candidate")) >= difficulty) return candidate.toString()
        }
        return null
    }

    private fun rotate(value: Int, bits: Int): Int = (value shl bits) or (value ushr (32 - bits))

    private fun mix(state: IntArray) {
        state[0] += state[1]
        state[3] = rotate(state[3] xor state[0], 16)
        state[2] += state[3]
        state[1] = rotate(state[1] xor state[2], 12)
        state[0] += state[1]
        state[3] = rotate(state[3] xor state[0], 8)
        state[2] += state[3]
        state[1] = rotate(state[1] xor state[2], 7)
    }

    private fun hash(input: String): IntArray {
        val state = intArrayOf(1779033703, 3144134277L.toInt(), 1013904242, 2773480762L.toInt())
        for (char in input) {
            state[0] += char.code and 255
            state[0] = rotate(state[0], 7)
            mix(state)
        }
        repeat(8) { mix(state) }
        val memory = IntArray(512) {
            mix(state)
            state[0] xor state[2]
        }
        repeat(2) {
            for (index in memory.indices) {
                val address = memory[index] and 511
                var value = rotate(memory[index] + memory[address], 13)
                value = value xor (memory[(index + 1) and 511] * 2654435761L.toInt())
                memory[index] = value
                state[0] = state[0] xor value
                mix(state)
            }
        }
        return IntArray(8) { index ->
            mix(state)
            var value = state[0]
            repeat(64) { offset ->
                val item = memory[index * 64 + offset]
                value = rotate(value + item, 5) xor (item * 2246822519L.toInt())
            }
            value xor state[2]
        }
    }

    private fun leadingZeros(hash: IntArray): Int {
        var total = 0
        for (word in hash) {
            total += word.countLeadingZeroBits()
            if (word != 0) break
        }
        return total
    }
}

// JSON access helpers used by the hoster parsers above.
private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
