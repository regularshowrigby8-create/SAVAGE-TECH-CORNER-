package dev.nova.tv.finder.website

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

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
 * Embed-service protocols (§55): the per-service hops Streamflix wires
 * through its Extractor registry, reimplemented against Nova's HTTP
 * plumbing. The §54 audit showed why the generic chain fails these
 * pages: MoonGetter speaks file-host protocols only, the tier-1 host
 * extractors return supports()=false for embed-service domains, and
 * Playerjs-encrypted embeds yield nothing to static regex stages.
 * Each function below is one service's wire protocol (embed page ->
 * player script/API -> media URL), with file-host hops delegated to
 * [HosterExtractors] exactly like Streamflix delegates between its
 * extractors.
 */
class EmbedServices(
    private val http: HttpClient,
    private val hostExtractors: HosterExtractors? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile private var vidzeeMasterKey: String? = null
    @Volatile private var vidsrcKeys: Pair<List<String>, List<String>>? = null

    fun supports(url: String): Boolean = serviceOf(url) != null

    private fun serviceOf(url: String): String? {
        val host = runCatching { java.net.URL(url).host.lowercase() }.getOrNull().orEmpty()
        return when {
            host in PLAYERJS_HOSTS -> "playerjs"
            host == "vidsrc.to" -> "vidsrc-to"
            host == "vixsrc.to" -> "vixsrc"
            host == "vidflix.club" -> "vidflix"
            "rpmvid" in host -> "rpmvid"
            host == "vidrock.net" -> "vidrock"
            "vidzee" in host -> "vidzee"
            host == "primesrc.me" -> "primesrc"
            host == "moviesapi.club" -> "moviesapi-club"
            host in VIDORA_HOSTS -> "vidora"
            host in TWOEMBED_HOSTS -> "2embed"
            else -> null
        }
    }

    suspend fun extract(url: String): List<ResolvedMedia> {
        val service = serviceOf(url) ?: return emptyList()
        return runCatching {
            when (service) {
                "playerjs" -> playerjs(url)
                "vidsrc-to" -> vidsrcTo(url)
                "vixsrc" -> vixsrc(url)
                "vidflix" -> vidflix(url)
                "rpmvid" -> rpmvid(url)
                "vidrock" -> vidrock(url)
                "vidzee" -> vidzee(url)
                "primesrc" -> primesrc(url)
                "moviesapi-club" -> moviesApiClub(url)
                "vidora" -> vidora(url)
                "2embed" -> twoEmbed(url)
                else -> emptyList()
            }
        }.onFailure {
            runCatching { android.util.Log.w("NovaFinder", "embed service $service failed for $url", it) }
        }.getOrDefault(emptyList())
    }

    // -- fetch plumbing (mirrors ProviderProtocols.pGetText) ----------------

    private suspend fun getText(
        url: String,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
        val headers = buildMap {
            put("User-Agent", WebsiteRules.BROWSER_UA)
            put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            put("Accept-Language", "en-US,en;q=0.5")
            referer?.let { put("Referer", it) }
            putAll(extraHeaders)
        }
        return http.get(url, headers = headers, attempts = 1, limitBytes = 2_000_000L)
    }

    private fun originOf(url: String): String {
        val u = runCatching { java.net.URL(url) }.getOrNull() ?: return url
        return "${u.protocol}://${u.host}" + if (u.port in 1..65535 && u.port != u.defaultPort) ":${u.port}" else ""
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun parseObj(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    /** One file-host hop: hand an embed-page URL to the tier-1 extractors. */
    private suspend fun hopToHost(url: String, referer: String): List<ResolvedMedia> {
        val ex = hostExtractors ?: return listOf(ResolvedMedia(url, referer))
        if (!ex.supports(url)) return listOf(ResolvedMedia(url, referer))
        return runCatching { ex.extract(url, referer) }
            .getOrDefault(emptyList())
            .map { ResolvedMedia(it.url, it.referer) }
            .ifEmpty { listOf(ResolvedMedia(url, referer)) }
    }

    private fun mediaOnly(list: List<ResolvedMedia>): List<ResolvedMedia> =
        list.filter { FinderRules.classifyStream(Stream(url = it.url)) is FinderRules.Verdict.Playable }

    // -- Playerjs family (VidSrc.net / VidSrc.xyz / VidSrc.sh) ---------------
    // embed page -> iframe#player_iframe -> /prorcp/ script -> Playerjs
    // file: (plain, or encrypted blob picked by player id).

    private suspend fun playerjs(url: String): List<ResolvedMedia> {
        val page = getText(url)
        val iframeSrc = Regex("""<iframe[^>]*id=["']player_iframe["'][^>]*src=["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1)
            ?: Regex("""<iframe[^>]*src=["']([^"']+)["'][^>]*id=["']player_iframe["']""")
                .find(page)?.groupValues?.get(1)
            ?: return emptyList()
        val iframedoc = if (iframeSrc.startsWith("//")) "https:$iframeSrc"
        else if (iframeSrc.startsWith("http")) iframeSrc
        else originOf(url) + iframeSrc

        val doc = getText(iframedoc, referer = url)
        val prorcp = Regex("""src:\s*'(/prorcp/[^']+)'""").find(doc)?.groupValues?.get(1)
            ?: return emptyList()
        val prorcpUrl = iframedoc.substringBefore("/rcp") + prorcp
        val script = getText(prorcpUrl, referer = iframedoc)

        val plain = Regex("""Playerjs.*file:\s*"([^"]*?)"\s*,""").find(script)?.groupValues?.get(1)
        val decrypted = if (!plain.isNullOrBlank()) {
            plain
        } else {
            val playerId = Regex("""Playerjs.*file:\s*([A-Za-z0-9]*?)\s*,""")
                .find(script)?.groupValues?.get(1).orEmpty()
            if (playerId.isBlank()) return emptyList()
            val encrypted = Regex("""<div id="$playerId" style="display:none;">\s*(.*?)\s*</div>""")
                .find(script)?.groupValues?.get(1) ?: return emptyList()
            PlayerjsDecrypt.decrypt(playerId, encrypted) ?: return emptyList()
        }
        val streamUrl = decrypted.split(" or ").firstOrNull()
            ?.replace(Regex("""\{[a-z]\d+\}"""), "quibblezoomfable.com")
            ?.takeIf { it.startsWith("http") }
            ?: return emptyList()
        return listOf(ResolvedMedia(streamUrl, iframedoc))
    }

    // -- 2Embed: page -> iframe data-src id -> uqloads (StreamWish) ----------

    private suspend fun twoEmbed(url: String): List<ResolvedMedia> {
        val page = getText(url)
        val iframeSrc = Regex("""<iframe[^>]*data-src=["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val id = iframeSrc.substringAfter("id=").substringBefore("&")
            .takeIf { it.isNotBlank() } ?: return emptyList()
        val referer = originOf(iframeSrc)
        return hopToHost("https://uqloads.xyz/e/$id", referer)
    }

    // -- VidSrc.to (token flow; replaces the stale unauthenticated one) -----
    // page (a[data-id]) -> keys.json -> sources?token=RC4(key,id) ->
    // source?token= -> RC4-decrypted embed page -> file-host extractor.

    private suspend fun vidsrcKeys(): Pair<List<String>, List<String>> {
        vidsrcKeys?.let { return it }
        val text = getText("https://raw.githubusercontent.com/Ciarands/vidsrc-keys/main/keys.json")
        val root = parseObj(text) ?: return emptyList<String>() to emptyList()
        fun keysOf(k: String): List<String> =
            (root[k] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }.orEmpty()
        return (keysOf("encrypt") to keysOf("decrypt")).also { vidsrcKeys = it }
    }

    private fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = ByteArray(256) { it.toByte() }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i].toInt() + key[i % key.size].toInt()) and 0xff
            val tmp = s[i]; s[i] = s[j]; s[j] = tmp
        }
        val out = ByteArray(data.size)
        var i = 0; var k = 0
        for (idx in data.indices) {
            i = (i + 1) and 0xff
            k = (k + s[i].toInt()) and 0xff
            val tmp = s[i]; s[i] = s[k]; s[k] = tmp
            val t = (s[i].toInt() + s[k].toInt()) and 0xff
            out[idx] = (data[idx].toInt() xor s[t].toInt()).toByte()
        }
        return out
    }

    private fun vidsrcToken(key: String, value: String): String {
        val encrypted = rc4(key.toByteArray(Charsets.UTF_8), value.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
            .replace("/", "_").replace("+", "-")
    }

    private suspend fun vidsrcTo(url: String): List<ResolvedMedia> {
        val origin = originOf(url)
        val page = getText(url)
        val mediaId = Regex("""<a\b[^>]*\bdata-id\s*=\s*["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val (encryptKeys, decryptKeys) = vidsrcKeys()
        val encKey = encryptKeys.firstOrNull() ?: return emptyList()
        val decKey = decryptKeys.firstOrNull() ?: return emptyList()

        val sourcesText = getText(
            "$origin/ajax/embed/episode/$mediaId/sources?token=${vidsrcToken(encKey, mediaId)}",
            referer = url,
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
        )
        val sources = (parseObj(sourcesText)?.get("result") as? kotlinx.serialization.json.JsonArray)
            ?: return emptyList()
        val out = mutableListOf<ResolvedMedia>()
        for (entryEl in sources.take(3)) {
            val entry = entryEl as? JsonObject ?: continue
            val sourceId = entry.str("id") ?: continue
            val detailText = runCatching {
                getText(
                    "$origin/ajax/embed/source/$sourceId?token=${vidsrcToken(encKey, sourceId)}",
                    referer = url,
                    extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
                )
            }.getOrNull() ?: continue
            val wrapped = parseObj(detailText)?.let { root ->
                root.str("url") ?: (root["result"] as? JsonObject)?.str("url")
            } ?: continue
            val decoded = runCatching {
                val bytes = Base64.getUrlDecoder().decode(
                    wrapped.trim() + "=".repeat((4 - wrapped.trim().length % 4) % 4)
                )
                URLDecoder.decode(
                    String(rc4(decKey.toByteArray(Charsets.UTF_8), bytes), Charsets.UTF_8), "UTF-8"
                )
            }.getOrNull()?.takeIf { it.startsWith("http") } ?: continue
            if (decoded == wrapped) continue
            val hopped = hopToHost(decoded, origin)
            out += mediaOnly(hopped).ifEmpty { hopped }
        }
        return out.distinctBy { it.url }
    }

    // -- VixSrc: api -> embed path -> window.masterPlaylist token ------------

    private suspend fun vixsrc(url: String): List<ResolvedMedia> {
        val origin = "https://vixsrc.to"
        var apiPath = url.substringAfter(origin).trimStart('/')
        if (!apiPath.startsWith("api/")) apiPath = "api/$apiPath"
        if (!apiPath.contains("lang=")) {
            apiPath += (if (apiPath.contains("?")) "&" else "?") + "lang=en"
        }
        val apiText = getText("$origin/$apiPath")
        val embedPath = parseObj(apiText)?.str("src")?.trimStart('/') ?: return emptyList()
        val page = getText("$origin/$embedPath", referer = "$origin/$apiPath")
        fun grab(anchor: String, key: String): String =
            page.substringAfter(anchor, "").substringAfter("'$key': '", "")
                .substringBefore("',", "").trim()
        val videoId = page.substringAfter("window.video = {", "")
            .substringAfter("id: '", "").substringBefore("',", "").trim()
            .ifBlank { return emptyList() }
        val token = grab("window.masterPlaylist", "token")
        val expires = grab("window.masterPlaylist", "expires")
        if (token.isBlank() || expires.isBlank()) return emptyList()
        val params = buildList {
            add("token=${URLEncoder.encode(token, "UTF-8")}")
            add("expires=${URLEncoder.encode(expires, "UTF-8")}")
            if (page.substringAfter("url:", "").substringBefore(",").contains("b=1")) add("b=1")
            if (page.contains("window.canPlayFHD = true")) add("h=1")
            add("lang=en")
        }
        val playlist = "$origin/playlist/$videoId?" + params.joinToString("&")
        return listOf(ResolvedMedia(playlist, "$origin/$embedPath"))
    }

    // -- Vidflix: api json -> rpmvid embed page ------------------------------

    private suspend fun vidflix(url: String): List<ResolvedMedia> {
        val referer = url.replace("/api/", "/")
        val text = getText(url, referer = referer)
        val videoUrl = parseObj(text)?.str("video_url") ?: return emptyList()
        return rpmvid(videoUrl)
    }

    // -- Rpmvid: AES-hex payload -> hls/cf path ------------------------------

    private suspend fun rpmvid(url: String): List<ResolvedMedia> {
        val id = url.substringAfter("#").substringBefore("&").takeIf { it.isNotBlank() }
            ?: return emptyList()
        val mainLink = originOf(url)
        val hex = getText(
            "$mainLink/api/v1/video?id=${URLEncoder.encode(id, "UTF-8")}&w=1920&h=1080",
            referer = mainLink
        )
        val plain = decryptRpmHex(hex.trim()) ?: return emptyList()
        val root = parseObj(plain) ?: return emptyList()
        val hls = root.str("hls")
        val hlsTiktok = root.str("hlsVideoTiktok")
        val cf = root.str("cf")
        val stream = when {
            !hls.isNullOrBlank() -> mainLink + hls
            !hlsTiktok.isNullOrBlank() -> mainLink + hlsTiktok
            !cf.isNullOrBlank() -> mainLink + cfWithParams(root, cf)
            else -> return emptyList()
        }
        return listOf(ResolvedMedia(stream, mainLink))
    }

    private fun cfWithParams(root: JsonObject, cfPath: String): String {
        val cfgText = root.str("streamingConfig") ?: return cfPath
        val cfg = parseObj(cfgText) ?: return cfPath
        val adjust = cfg["adjust"] as? JsonObject ?: return cfPath
        val cloudflare = adjust["Cloudflare"] as? JsonObject ?: return cfPath
        val disabled = (cloudflare["disabled"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true
        if (disabled) {
            val expire = root.str("cfExpire") ?: return cfPath
            val parts = expire.split("::")
            return if (parts.size >= 2) "$cfPath?t=${parts[0]}&e=${parts[1]}" else cfPath
        }
        val params = cloudflare["params"] as? JsonObject ?: return cfPath
        val t = params.str("t"); val e = params.str("e")
        return if (!t.isNullOrBlank() && !e.isNullOrBlank()) "$cfPath?t=$t&e=$e" else cfPath
    }

    private fun decryptRpmHex(hex: String): String? = runCatching {
        val cleaned = hex.lowercase().replace(Regex("[^0-9a-f]"), "")
        val even = if (cleaned.length % 2 == 0) cleaned else "0$cleaned"
        val bytes = ByteArray(even.length / 2) { i ->
            ((even[i * 2].digitToInt(16) shl 4) or even[i * 2 + 1].digitToInt(16)).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec("kiemtienmua911ca".toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec("1234567890oiuytr".toByteArray(Charsets.UTF_8))
        )
        String(cipher.doFinal(bytes), Charsets.UTF_8)
    }.getOrNull()

    // -- VidRock: AES-encoded id -> server map -> media url ------------------

    private suspend fun vidrock(url: String): List<ResolvedMedia> {
        val apiLink = url.substringBefore("#")
        val text = getText(
            apiLink,
            referer = "https://vidrock.net/",
            extraHeaders = mapOf("Origin" to "https://vidrock.net")
        )
        val root = parseObj(text) ?: return emptyList()
        val out = mutableListOf<ResolvedMedia>()
        for ((serverName, value) in root) {
            val obj = value as? JsonObject ?: continue
            var stream = obj.str("url") ?: continue
            if (serverName.equals("Atlas", ignoreCase = true)) {
                val qualitiesText = runCatching { getText(stream, referer = "https://vidrock.net/") }.getOrNull()
                val qualities = qualitiesText?.let {
                    runCatching { json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonArray }.getOrNull()
                }
                val best = qualities?.mapNotNull { it as? JsonObject }
                    ?.maxByOrNull { (it["resolution"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0 }
                if (best != null) stream = best.str("url") ?: stream
            }
            out += ResolvedMedia(stream, "https://vidrock.net/")
            if (out.isNotEmpty()) break
        }
        return out
    }

    // -- Vidzee: master key (AES-GCM) -> encrypted link (AES-CBC) ------------

    private suspend fun vidzeeMasterKey(): String? {
        vidzeeMasterKey?.let { return it }
        val headers = mapOf(
            "Origin" to "https://player.vidzee.wtf",
            "Referer" to "https://player.vidzee.wtf/"
        )
        val body = runCatching {
            http.get("https://core.vidzee.wtf/api-key", headers = headers, attempts = 1, limitBytes = 64_000)
        }.getOrNull() ?: return null
        val data = Base64.getMimeDecoder().decode(body.trim())
        if (data.size <= 28) return null
        val iv = data.copyOfRange(0, 12)
        val tag = data.copyOfRange(12, 28)
        val ciphertext = data.copyOfRange(28, data.size)
        val key = MessageDigest.getInstance("SHA-256")
            .digest("4f2a9c7d1e8b3a6f0d5c2e9a7b1f4d8c".toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return runCatching {
            String(cipher.doFinal(ciphertext + tag), Charsets.UTF_8)
        }.getOrNull()?.also { vidzeeMasterKey = it }
    }

    private suspend fun vidzee(url: String): List<ResolvedMedia> {
        val masterKey = vidzeeMasterKey() ?: return emptyList()
        val link = if (url.contains("sr=")) url else "$url&sr=0"
        val text = getText(
            link,
            referer = "https://player.vidzee.wtf/",
            extraHeaders = mapOf("Origin" to "https://player.vidzee.wtf")
        )
        val root = parseObj(text) ?: return emptyList()
        val urlArr = root["url"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        val first = urlArr.firstOrNull() as? JsonObject ?: return emptyList()
        val encrypted = first.str("link") ?: return emptyList()
        val stream = runCatching {
            val decodedRaw = String(Base64.getMimeDecoder().decode(encrypted), Charsets.UTF_8)
            val parts = decodedRaw.split(":")
            if (parts.size < 2) return@runCatching null
            val iv = Base64.getMimeDecoder().decode(parts[0])
            val ct = Base64.getMimeDecoder().decode(parts[1])
            val keyBytes = masterKey.toByteArray(Charsets.UTF_8)
            val padded = ByteArray(32) { i -> if (i < keyBytes.size) keyBytes[i] else 0 }
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(padded, "AES"), IvParameterSpec(iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.startsWith("http") } ?: return emptyList()
        return listOf(ResolvedMedia(stream, "https://player.vidzee.wtf"))
    }

    // -- PrimeSrc: server list -> key -> link -> file-host hop ---------------

    private suspend fun primesrc(url: String): List<ResolvedMedia> {
        val origin = "https://primesrc.me"
        val linkUrl = if ("/api/v1/l" in url) {
            url
        } else {
            val text = getText(url, referer = "$origin/")
            val servers = (parseObj(text)?.get("servers") as? kotlinx.serialization.json.JsonArray)
                ?: return emptyList()
            val key = (servers.firstOrNull() as? JsonObject)?.str("key") ?: return emptyList()
            "$origin/api/v1/l?key=$key"
        }
        val text = getText(linkUrl, referer = "$origin/")
        val link = parseObj(text)?.str("link") ?: return emptyList()
        val hopped = hopToHost(link, origin)
        return mediaOnly(hopped).ifEmpty { hopped }
    }

    // -- MoviesAPI.club: page iframe -> Vidora packed-JS ---------------------

    private suspend fun moviesApiClub(url: String): List<ResolvedMedia> {
        val page = getText(url, referer = "https://pressplay.top/")
        val iframe = Regex("""<iframe[^>]*src=["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val absolute = if (iframe.startsWith("http")) iframe
        else if (iframe.startsWith("//")) "https:$iframe"
        else originOf(url) + iframe
        return vidora(absolute)
    }

    // -- Vidora: packed JS -> jwplayer file: ---------------------------------

    private suspend fun vidora(url: String): List<ResolvedMedia> {
        val origin = originOf(url)
        val page = getText(url, referer = "https://vidora.stream")
        val packed = Regex("""(eval\(function\(p,a,c,k,e,d\).*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val unpacked = runCatching { PackerUnpacker.unpack(packed) }.getOrDefault("")
        if (unpacked.isBlank()) return emptyList()
        if ("jwplayer" !in unpacked || "sources" !in unpacked || "file" !in unpacked) return emptyList()
        val source = Regex("""file\s*:\s*["']([^"']+)["']""").find(unpacked)?.groupValues?.get(1)
            ?.takeIf { it.startsWith("http") } ?: return emptyList()
        return listOf(ResolvedMedia(source, origin))
    }

    companion object {
        private val PLAYERJS_HOSTS = setOf("vidsrc-embed.ru", "vsembed.ru", "vidsrc.xyz", "vidsrc.sh")
        private val TWOEMBED_HOSTS = setOf("2embed.cc", "www.2embed.cc", "2embed.skin", "www.2embed.skin")
        private val VIDORA_HOSTS = setOf("vidora.stream", "vidora.ac")
    }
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
