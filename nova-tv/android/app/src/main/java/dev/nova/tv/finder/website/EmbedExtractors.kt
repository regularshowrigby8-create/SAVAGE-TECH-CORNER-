package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Shared plumbing for the embed-service extractors (§56): HTTP fetch
 * with browser headers, origin/json helpers, and the file-host hop
 * delegation Streamflix extractors do between themselves.
 */
class EmbedServiceContext(
    val http: HttpClient,
    val hostExtractors: HosterExtractors? = null
) {
    val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile var vidzeeMasterKey: String? = null
    @Volatile var vidsrcKeys: Pair<List<String>, List<String>>? = null

    suspend fun getText(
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

    suspend fun postText(
        url: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
        val headers = buildMap {
            put("User-Agent", WebsiteRules.BROWSER_UA)
            put("Accept", "application/json")
            putAll(extraHeaders)
        }
        return http.post(url, body, headers = headers, attempts = 1, limitBytes = 2_000_000L)
    }

    fun originOf(url: String): String {
        val u = runCatching { java.net.URL(url) }.getOrNull() ?: return url
        return "${u.protocol}://${u.host}" +
            if (u.port in 1..65535 && u.port != u.defaultPort) ":${u.port}" else ""
    }

    fun parseObj(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    /** One file-host hop: hand an embed-page URL to the tier-1 extractors. */
    suspend fun hopToHost(url: String, referer: String): List<ResolvedMedia> {
        val ex = hostExtractors
        if (ex != null && ex.supports(url)) {
            val found = runCatching { ex.extract(url, referer) }
                .getOrDefault(emptyList())
                .map { ResolvedMedia(it.url, it.referer) }
            if (found.isNotEmpty()) return found
        }
        // §57: never hand back the embed PAGE as if it were media. The
        // classifier accepts extensionless URLs as playable CDNs, so a
        // page fallback poisoned the candidate (playback failure marked
        // the server failed) and blocked every later stage. Only a URL
        // that already looks like media may pass through unextracted.
        return if (looksLikeMedia(url)) listOf(ResolvedMedia(url, referer)) else emptyList()
    }

    private fun looksLikeMedia(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".m3u") || path.endsWith(".mpd") ||
            path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") ||
            path.endsWith(".webm") || path.endsWith(".mkv") || path.endsWith(".ts")
    }

    fun mediaOnly(list: List<ResolvedMedia>): List<ResolvedMedia> =
        list.filter {
            dev.nova.tv.finder.FinderRules.classifyStream(
                dev.nova.tv.data.model.Stream(url = it.url)
            ) is dev.nova.tv.finder.FinderRules.Verdict.Playable
        }
}

/** Blank-safe string field read shared by the embed extractors. */
internal fun JsonObject.emStr(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/**
 * One embed service's wire protocol (§56) — the same contract as
 * Streamflix's Extractor: identity (name/mainUrl/aliases/rotating
 * domains) plus extraction. Registry dispatch mirrors Streamflix's
 * companion `extract`: exact host prefix, then domain-stem prefix
 * (rotated TLDs), then rotatingDomain regexes, then server name.
 */
abstract class EmbedExtractor(val ctx: EmbedServiceContext) {
    abstract val name: String
    abstract val mainUrl: String
    open val aliasUrls: List<String> = emptyList()
    open val rotatingDomain: List<Regex> = emptyList()

    abstract suspend fun extract(link: String): List<ResolvedMedia>
}

/**
 * The registry (§56): Streamflix's extractor list, filtered to the
 * HTTP-protocol services Nova carries (VidLink/VidSrc.ru are WebView
 * services behind [EmbedWebExtractor]) plus Nova's extra Playerjs
 * mirrors. Order matters — dispatch walks this list.
 */
object EmbedExtractorRegistry {

    fun all(ctx: EmbedServiceContext): List<EmbedExtractor> = listOf(
        VidsrcNetExtractor(ctx),
        PlayerjsMirrorExtractor(ctx, "VidSrc.xyz", "https://vidsrc.xyz", emptyList()),
        PlayerjsMirrorExtractor(ctx, "VidSrc.sh", "https://vidsrc.sh", emptyList()),
        VidsrcToExtractor(ctx),
        TwoEmbedExtractor(ctx),
        VidflixExtractor(ctx),
        RpmvidExtractor(ctx),
        MoviesapiExtractor(ctx),
        VidrockExtractor(ctx),
        VidzeeExtractor(ctx),
        PrimeSrcExtractor(ctx),
        VixSrcExtractor(ctx),
        VidoraExtractor(ctx),
        VidLinkExtractor(ctx),
        VidFastExtractor(ctx),
        MultiEmbedExtractor(ctx),
        SmashyExtractor(ctx),
        VideasyExtractor(ctx)
    )

    private val schemeWww = Regex("^(https?://)?(www\\.)?")
    private val stemRegex = Regex("^(https?://)?(www\\.)?(.*?)(\\.[a-z]+)")

    private fun strip(s: String): String = s.lowercase().replace(schemeWww, "")
    private fun stem(s: String): String = s.replace(stemRegex, "$3")

    /** Streamflix dispatch steps 2–5 (bridge handled by caller). */
    fun match(ctx: EmbedServiceContext, url: String, serverName: String? = null): EmbedExtractor? {
        val all = all(ctx)
        val compareUrl = strip(url)
        // 2. exact prefix on mainUrl / aliasUrls
        for (ex in all) {
            if (compareUrl.startsWith(strip(ex.mainUrl)) ||
                ex.aliasUrls.any { compareUrl.startsWith(strip(it)) }
            ) return ex
        }
        // 3. domain-stem prefix (rotated TLDs of the same service)
        for (ex in all) {
            if (compareUrl.startsWith(stem(ex.mainUrl)) ||
                ex.aliasUrls.any { compareUrl.startsWith(stem(it)) }
            ) return ex
        }
        // 4. rotating-domain regexes
        for (ex in all) {
            if (ex.rotatingDomain.any { it.containsMatchIn(compareUrl) }) return ex
        }
        // 5. server name contains extractor name
        val wanted = serverName?.lowercase().orEmpty()
        if (wanted.isNotBlank()) {
            for (ex in all) {
                if (wanted.contains(ex.name.lowercase())) return ex
            }
        }
        return null
    }

    suspend fun extract(
        ctx: EmbedServiceContext,
        url: String,
        serverName: String? = null
    ): List<ResolvedMedia> {
        var finalLink = url
        // 1. Universal bridge (StreamHG/Sync pages redirect via JS).
        if (url.contains("mysync.mov/stream/")) {
            val body = runCatching { ctx.getText(url) }.getOrDefault("")
            val redirect = body
                .substringAfter("window.location.replace(\"", "")
                .substringBefore("\"")
                .ifEmpty { body.substringAfter("window.location.href = \"", "").substringBefore("\"") }
                .ifEmpty { body.substringAfter("src=\"", "").substringBefore("\"") }
            if (redirect.startsWith("http")) finalLink = redirect
        }
        val extractor = match(ctx, finalLink, serverName) ?: return emptyList()
        return runCatching { extractor.extract(finalLink) }
            .onFailure {
                runCatching {
                    android.util.Log.w("NovaFinder", "embed extractor ${extractor.name} failed for $finalLink", it)
                }
            }
            .getOrDefault(emptyList())
    }
}

// ---------------------------------------------------------------------------
// Playerjs family: embed page -> iframe#player_iframe -> /prorcp/ script ->
// Playerjs file: (plain, or encrypted blob picked by player id).
// ---------------------------------------------------------------------------

class PlayerjsMirrorExtractor(
    ctx: EmbedServiceContext,
    override val name: String,
    override val mainUrl: String,
    override val aliasUrls: List<String>
) : EmbedExtractor(ctx) {
    override suspend fun extract(link: String): List<ResolvedMedia> = playerjs(link)
}

class VidsrcNetExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Vidsrc.net"
    override val mainUrl = "https://vidsrc-embed.ru"
    override val aliasUrls = listOf("https://vsembed.ru")
    override suspend fun extract(link: String): List<ResolvedMedia> = playerjs(link)
}

/** Shared Playerjs chain for the whole family (same wire protocol). */
internal suspend fun EmbedExtractor.playerjs(url: String): List<ResolvedMedia> {
    val page = ctx.getText(url)
    val iframeSrc = Regex("""<iframe[^>]*id=["']player_iframe["'][^>]*src=["']([^"']+)["']""")
        .find(page)?.groupValues?.get(1)
        ?: Regex("""<iframe[^>]*src=["']([^"']+)["'][^>]*id=["']player_iframe["']""")
            .find(page)?.groupValues?.get(1)
        ?: return emptyList()
    val iframedoc = if (iframeSrc.startsWith("//")) "https:$iframeSrc"
    else if (iframeSrc.startsWith("http")) iframeSrc
    else ctx.originOf(url) + iframeSrc

    val doc = ctx.getText(iframedoc, referer = url)
    val prorcp = Regex("""src:\s*'(/prorcp/[^']+)'""").find(doc)?.groupValues?.get(1)
        ?: return emptyList()
    val prorcpUrl = iframedoc.substringBefore("/rcp") + prorcp
    val script = ctx.getText(prorcpUrl, referer = iframedoc)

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

// ---------------------------------------------------------------------------
// 2Embed: page -> iframe data-src id -> uqloads (StreamWish) hop.
// ---------------------------------------------------------------------------

class TwoEmbedExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "2Embed"
    override val mainUrl = "https://www.2embed.cc"
    override val aliasUrls = listOf("https://www.2embed.skin")

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val page = ctx.getText(link)
        val iframeSrc = Regex("""<iframe[^>]*data-src=["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val id = iframeSrc.substringAfter("id=").substringBefore("&")
            .takeIf { it.isNotBlank() } ?: return emptyList()
        val referer = ctx.originOf(iframeSrc)
        return ctx.hopToHost("https://uqloads.xyz/e/$id", referer)
    }
}

// ---------------------------------------------------------------------------
// VidSrc.to: keys.json -> token sources -> RC4 embed url -> file-host hop.
// ---------------------------------------------------------------------------

class VidsrcToExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Vidsrc.to"
    override val mainUrl = "https://vidsrc.to"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val origin = ctx.originOf(link)
        val page = ctx.getText(link)
        val mediaId = Regex("""<a\b[^>]*\bdata-id\s*=\s*["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val (encryptKeys, decryptKeys) = vidsrcKeys()
        val encKey = encryptKeys.firstOrNull() ?: return emptyList()
        val decKey = decryptKeys.firstOrNull() ?: return emptyList()

        val sourcesText = ctx.getText(
            "$origin/ajax/embed/episode/$mediaId/sources?token=${vidsrcToken(encKey, mediaId)}",
            referer = link,
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
        )
        val sources = (ctx.parseObj(sourcesText)?.get("result") as? JsonArray)
            ?: return emptyList()
        val out = mutableListOf<ResolvedMedia>()
        for (entryEl in sources.take(3)) {
            val entry = entryEl as? JsonObject ?: continue
            val sourceId = entry.emStr("id") ?: continue
            val detailText = runCatching {
                ctx.getText(
                    "$origin/ajax/embed/source/$sourceId?token=${vidsrcToken(encKey, sourceId)}",
                    referer = link,
                    extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
                )
            }.getOrNull() ?: continue
            val wrapped = ctx.parseObj(detailText)?.let { root ->
                root.emStr("url") ?: (root["result"] as? JsonObject)?.emStr("url")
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
            val hopped = ctx.hopToHost(decoded, origin)
            out += ctx.mediaOnly(hopped).ifEmpty { hopped }
        }
        return out.distinctBy { it.url }
    }

    private suspend fun vidsrcKeys(): Pair<List<String>, List<String>> {
        ctx.vidsrcKeys?.let { return it }
        val text = ctx.getText("https://raw.githubusercontent.com/Ciarands/vidsrc-keys/main/keys.json")
        val root = ctx.parseObj(text) ?: return emptyList<String>() to emptyList()
        fun keysOf(k: String): List<String> =
            (root[k] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }.orEmpty()
        return (keysOf("encrypt") to keysOf("decrypt")).also { ctx.vidsrcKeys = it }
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
}

// ---------------------------------------------------------------------------
// VixSrc: api -> embed path -> window.masterPlaylist token -> playlist.
// ---------------------------------------------------------------------------

class VixSrcExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "VixSrc"
    override val mainUrl = "https://vixsrc.to"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val origin = mainUrl
        var apiPath = link.substringAfter(origin).trimStart('/')
        if (!apiPath.startsWith("api/")) apiPath = "api/$apiPath"
        if (!apiPath.contains("lang=")) {
            apiPath += (if (apiPath.contains("?")) "&" else "?") + "lang=en"
        }
        val apiText = ctx.getText("$origin/$apiPath")
        val embedPath = ctx.parseObj(apiText)?.emStr("src")?.trimStart('/') ?: return emptyList()
        val page = ctx.getText("$origin/$embedPath", referer = "$origin/$apiPath")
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
}

// ---------------------------------------------------------------------------
// Vidflix -> Rpmvid (AES-hex payload -> hls/cf path).
// ---------------------------------------------------------------------------

class VidflixExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Vidflix"
    override val mainUrl = "https://vidflix.club"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val referer = link.replace("/api/", "/")
        val text = ctx.getText(link, referer = referer)
        val videoUrl = ctx.parseObj(text)?.emStr("video_url") ?: return emptyList()
        return RpmvidExtractor(ctx).extract(videoUrl)
    }
}

class RpmvidExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Rpmvid"
    override val mainUrl = "https://rpmvid.com"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val id = link.substringAfter("#").substringBefore("&").takeIf { it.isNotBlank() }
            ?: return emptyList()
        val mainLink = ctx.originOf(link)
        val hex = ctx.getText(
            "$mainLink/api/v1/video?id=${URLEncoder.encode(id, "UTF-8")}&w=1920&h=1080",
            referer = mainLink
        )
        val plain = decryptRpmHex(hex.trim()) ?: return emptyList()
        val root = ctx.parseObj(plain) ?: return emptyList()
        val hls = root.emStr("hls")
        val hlsTiktok = root.emStr("hlsVideoTiktok")
        val cf = root.emStr("cf")
        val stream = when {
            !hls.isNullOrBlank() -> mainLink + hls
            !hlsTiktok.isNullOrBlank() -> mainLink + hlsTiktok
            !cf.isNullOrBlank() -> mainLink + cfWithParams(root, cf)
            else -> return emptyList()
        }
        return listOf(ResolvedMedia(stream, mainLink))
    }

    private fun cfWithParams(root: JsonObject, cfPath: String): String {
        val cfgText = root.emStr("streamingConfig") ?: return cfPath
        val cfg = ctx.parseObj(cfgText) ?: return cfPath
        val adjust = cfg["adjust"] as? JsonObject ?: return cfPath
        val cloudflare = adjust["Cloudflare"] as? JsonObject ?: return cfPath
        val disabled = (cloudflare["disabled"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true
        if (disabled) {
            val expire = root.emStr("cfExpire") ?: return cfPath
            val parts = expire.split("::")
            return if (parts.size >= 2) "$cfPath?t=${parts[0]}&e=${parts[1]}" else cfPath
        }
        val params = cloudflare["params"] as? JsonObject ?: return cfPath
        val t = params.emStr("t"); val e = params.emStr("e")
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
}

// ---------------------------------------------------------------------------
// VidRock: AES-encoded id -> server map -> media url.
// ---------------------------------------------------------------------------

class VidrockExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Vidrock"
    override val mainUrl = "https://vidrock.net"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val apiLink = link.substringBefore("#")
        val text = ctx.getText(
            apiLink,
            referer = "https://vidrock.net/",
            extraHeaders = mapOf("Origin" to "https://vidrock.net")
        )
        val root = ctx.parseObj(text) ?: return emptyList()
        val out = mutableListOf<ResolvedMedia>()
        for ((serverName, value) in root) {
            val obj = value as? JsonObject ?: continue
            var stream = obj.emStr("url") ?: continue
            if (serverName.equals("Atlas", ignoreCase = true)) {
                val qualitiesText = runCatching { ctx.getText(stream, referer = "https://vidrock.net/") }.getOrNull()
                val qualities = qualitiesText?.let {
                    runCatching { ctx.json.parseToJsonElement(it) as? JsonArray }.getOrNull()
                }
                val best = qualities?.mapNotNull { it as? JsonObject }
                    ?.maxByOrNull { (it["resolution"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0 }
                if (best != null) stream = best.emStr("url") ?: stream
            }
            out += ResolvedMedia(stream, "https://vidrock.net/")
            if (out.isNotEmpty()) break
        }
        return out
    }
}

// ---------------------------------------------------------------------------
// Vidzee: master key (AES-GCM) -> encrypted link (AES-CBC).
// ---------------------------------------------------------------------------

class VidzeeExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Vidzee"
    override val mainUrl = "https://player.vidzee.wtf"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val masterKey = masterKey() ?: return emptyList()
        val apiLink = if (link.contains("sr=")) link else "$link&sr=0"
        val text = ctx.getText(
            apiLink,
            referer = "https://player.vidzee.wtf/",
            extraHeaders = mapOf("Origin" to "https://player.vidzee.wtf")
        )
        val root = ctx.parseObj(text) ?: return emptyList()
        val urlArr = root["url"] as? JsonArray ?: return emptyList()
        val first = urlArr.firstOrNull() as? JsonObject ?: return emptyList()
        val encrypted = first.emStr("link") ?: return emptyList()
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

    private suspend fun masterKey(): String? {
        ctx.vidzeeMasterKey?.let { return it }
        val headers = mapOf(
            "Origin" to "https://player.vidzee.wtf",
            "Referer" to "https://player.vidzee.wtf/"
        )
        val body = runCatching {
            ctx.http.get("https://core.vidzee.wtf/api-key", headers = headers, attempts = 1, limitBytes = 64_000)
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
        }.getOrNull()?.also { ctx.vidzeeMasterKey = it }
    }
}

// ---------------------------------------------------------------------------
// PrimeSrc: server list -> key -> link -> file-host hop.
// ---------------------------------------------------------------------------

class PrimeSrcExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "PrimeSrc"
    override val mainUrl = "https://primesrc.me"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val origin = mainUrl
        val linkUrl = if ("/api/v1/l" in link) {
            link
        } else {
            val text = ctx.getText(link, referer = "$origin/")
            val servers = (ctx.parseObj(text)?.get("servers") as? JsonArray)
                ?: return emptyList()
            val key = (servers.firstOrNull() as? JsonObject)?.emStr("key") ?: return emptyList()
            "$origin/api/v1/l?key=$key"
        }
        val text = ctx.getText(linkUrl, referer = "$origin/")
        val dest = ctx.parseObj(text)?.emStr("link") ?: return emptyList()
        val hopped = ctx.hopToHost(dest, origin)
        return ctx.mediaOnly(hopped).ifEmpty { hopped }
    }
}

// ---------------------------------------------------------------------------
// MoviesAPI.club: page iframe -> Vidora packed-JS.
// ---------------------------------------------------------------------------

class MoviesapiExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Moviesapi"
    override val mainUrl = "https://moviesapi.club"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val page = ctx.getText(link, referer = "https://pressplay.top/")
        val iframe = Regex("""<iframe[^>]*src=["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val absolute = if (iframe.startsWith("http")) iframe
        else if (iframe.startsWith("//")) "https:$iframe"
        else ctx.originOf(link) + iframe
        return VidoraExtractor(ctx).extract(absolute)
    }
}

// ---------------------------------------------------------------------------
// Vidora: packed JS -> jwplayer file:.
// ---------------------------------------------------------------------------

class VidoraExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Vidora"
    override val mainUrl = "https://vidora.stream"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val origin = ctx.originOf(link)
        val page = ctx.getText(link, referer = "https://vidora.stream")
        val packed = Regex("""(eval\(function\(p,a,c,k,e,d\).*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(page)?.groupValues?.get(1) ?: return emptyList()
        val unpacked = runCatching { PackerUnpacker.unpack(packed) }.getOrDefault("")
        if (unpacked.isBlank()) return emptyList()
        if ("jwplayer" !in unpacked || "sources" !in unpacked || "file" !in unpacked) return emptyList()
        val source = Regex("""file\s*:\s*["']([^"']+)["']""").find(unpacked)?.groupValues?.get(1)
            ?.takeIf { it.startsWith("http") } ?: return emptyList()
        return listOf(ResolvedMedia(source, origin))
    }
}

// ---------------------------------------------------------------------------
// Videasy: metadata API returns an encrypted payload; the enc-dec
// service unwraps it with the tmdb id. Same round-trip as Streamflix's
// VideasyExtractor (sources[0].url; subtitles ride along in Streamflix's
// Video but Nova's ResolvedMedia has no subtitle slot).
// ---------------------------------------------------------------------------

class VideasyExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "Videasy"
    override val mainUrl = "https://api.videasy.net"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36"
        val encData = ctx.getText(link, extraHeaders = mapOf("User-Agent" to ua))
        val tmdbId = Regex("""[?&]tmdbId=([^&]*)""").find(link)?.groupValues?.get(1).orEmpty()
        val payload = buildJsonObject {
            put("text", encData)
            put("id", tmdbId)
        }.toString()
        val decText = ctx.postText(
            "https://enc-dec.app/api/dec-videasy", payload,
            extraHeaders = mapOf("User-Agent" to ua)
        )
        val resultStr = ctx.parseObj(decText)?.emStr("result") ?: return emptyList()
        val result = ctx.parseObj(resultStr) ?: return emptyList()
        val sources = result["sources"] as? JsonArray ?: return emptyList()
        val first = sources.firstOrNull() as? JsonObject ?: return emptyList()
        val source = first.emStr("url")?.takeIf { it.startsWith("http") } ?: return emptyList()
        return listOf(ResolvedMedia(source, "https://player.videasy.net/"))
    }
}

// ---------------------------------------------------------------------------
// VidLink (§57): pure-HTTP AES protocol. The tmdb id is AES-256-CBC
// encrypted under a fixed key, sent base64'd as "ivHex:ctHex" to
// /api/b/movie|tv/..., and the iv:ct hex reply decrypts to
// {stream:{playlist, qualities}}. Ported from the public extractor
// implementations (cross-checked across luffy/flashback/StreamX);
// the WebView fetch-hook (EmbedWebProtocols) remains the fallback.
// ---------------------------------------------------------------------------

class VidLinkExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "VidLink"
    override val mainUrl = "https://vidlink.pro"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val m = Regex("""/(movie|tv)/(\d+)(?:/(\d+)/(\d+))?""").find(link) ?: return emptyList()
        val type = m.groupValues[1]
        val tmdbId = m.groupValues[2]
        val season = m.groupValues.getOrNull(3).orEmpty()
        val episode = m.groupValues.getOrNull(4).orEmpty()
        if (type == "tv" && (season.isEmpty() || episode.isEmpty())) return emptyList()
        val encoded = vidlinkEncode(tmdbId)
        val api = if (type == "tv") {
            "https://vidlink.pro/api/b/tv/$encoded/$season/$episode?multiLang=0"
        } else {
            "https://vidlink.pro/api/b/movie/$encoded?multiLang=0"
        }
        val body = ctx.getText(
            api,
            referer = "https://vidlink.pro/",
            extraHeaders = mapOf("Origin" to "https://vidlink.pro", "Accept" to "*/*")
        )
        val playlist = vidlinkPlaylistFromBody(body) ?: return emptyList()
        return listOf(ResolvedMedia(playlist, "https://vidlink.pro/"))
    }
}

private val VIDLINK_KEY_HEX =
    "2de6e6ea13a9df9503b11a6117fd7e51941e04a0c223dfeacfe8a1dbb6c52783"

private fun hexToBytes(hex: String): ByteArray? {
    val cleaned = hex.trim()
    if (cleaned.length % 2 != 0) return null
    return runCatching {
        ByteArray(cleaned.length / 2) { i ->
            cleaned.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }.getOrNull()
}

private fun vidlinkKeyBytes(): ByteArray = hexToBytes(VIDLINK_KEY_HEX)!!

/** tmdb id -> base64("ivHex:ctHex") path segment (random IV per call). */
private fun vidlinkEncode(tmdbId: String): String {
    val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(
        Cipher.ENCRYPT_MODE,
        SecretKeySpec(vidlinkKeyBytes(), "AES"),
        IvParameterSpec(iv)
    )
    val ct = cipher.doFinal(tmdbId.toByteArray(Charsets.UTF_8))
    val pair = iv.joinToString("") { "%02x".format(it) } + ":" +
        ct.joinToString("") { "%02x".format(it) }
    return Base64.getEncoder().encodeToString(pair.toByteArray(Charsets.UTF_8))
}

/** Decrypts an "ivHex:ctHex" body (passes plain JSON through) and picks
 *  the playlist: stream.playlist, else best quality, else sources[0]. */
internal fun vidlinkPlaylistFromBody(body: String): String? {
    val text = body.trim()
    val jsonText = if (Regex("""^[0-9a-fA-F]+:[0-9a-fA-F]+$""").matches(text)) {
        val (ivHex, ctHex) = text.split(":", limit = 2)
        val iv = hexToBytes(ivHex) ?: return null
        val ct = hexToBytes(ctHex) ?: return null
        runCatching {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(vidlinkKeyBytes(), "AES"),
                IvParameterSpec(iv)
            )
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull() ?: return null
    } else {
        text
    }
    val root = runCatching {
        Json.parseToJsonElement(jsonText) as? JsonObject
    }.getOrNull() ?: return null
    val stream = root["stream"] as? JsonObject
    val fromStream = stream?.emStr("playlist")
        ?: stream?.get("qualities")?.let { quals ->
            (quals as? JsonObject)?.entries
                ?.maxByOrNull { it.key.toIntOrNull() ?: -1 }
                ?.let { (it.value as? JsonObject)?.emStr("url") }
        }
    val playlist = fromStream
        ?: root.emStr("playlist")
        ?: (root["sources"] as? JsonArray)?.firstNotNullOfOrNull { el ->
            (el as? JsonObject)?.emStr("file")?.takeIf { it.contains(".m3u8") }
        }
    return playlist?.takeIf { it.startsWith("http") }
}

// ---------------------------------------------------------------------------
// VidFast (§57): same cloudnestra Playerjs backend as the vidsrc family.
// Follow the page's own /rcp/ iframe (no hardcoded front-door domains):
// rcp page -> /prorcp/ script -> file: (plain, or a Playerjs blob).
// ---------------------------------------------------------------------------

class VidFastExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "VidFast"
    override val mainUrl = "https://vidfast.pro"
    override val aliasUrls = listOf("https://vidfast.vc", "https://vidfast.in")

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val page = ctx.getText(link)
        val rcpUrl = Regex("""(?i)(?:src|href)=["'](?:(?:https?:)?//)?(cloudnestra\.com/rcp/[^"'?#]+)["']""")
            .find(page)?.groupValues?.get(1)
            ?.let { "https://$it" }
            ?: Regex("""data-hash=["']([^"']+)["']""").find(page)?.groupValues?.get(1)
                ?.let { "https://cloudnestra.com/rcp/$it" }
            ?: return emptyList()
        val rcpPage = ctx.getText(rcpUrl, referer = link)
        val prorcp = Regex("""src:\s*["'](/prorcp/[^"']+)["']""")
            .find(rcpPage)?.groupValues?.get(1) ?: return emptyList()
        val script = ctx.getText("https://cloudnestra.com$prorcp", referer = rcpUrl)
        val plain = Regex("""file:\s*"(https://[^"]+)\"""").find(script)?.groupValues?.get(1)
        val stream = if (!plain.isNullOrBlank()) {
            plain
        } else {
            val playerId = Regex("""file:\s*([A-Za-z0-9]*?)\s*,""")
                .find(script)?.groupValues?.get(1).orEmpty()
            if (playerId.isBlank()) return emptyList()
            val encrypted = Regex("""<div id="$playerId" style="display:none;">\s*(.*?)\s*</div>""")
                .find(script)?.groupValues?.get(1) ?: return emptyList()
            PlayerjsDecrypt.decrypt(playerId, encrypted) ?: return emptyList()
        }
        val cleaned = stream.split(" or ").firstOrNull()
            ?.replace("{v1}", "cloudnestra.com")
            ?.replace("{v2}", "cloudnestra.com")
            ?.replace("{v3}", "cloudnestra.com")
            ?.replace("{v4}", "cloudnestra.com")
            ?.trim()?.takeIf { it.startsWith("http") } ?: return emptyList()
        return listOf(ResolvedMedia(cleaned, rcpUrl))
    }
}

// ---------------------------------------------------------------------------
// MultiEmbed (§57): the page packs its player config with the Hunter
// obfuscator (eval(function(h,u,n,t,e,r)...)). Hunter-decode, then
// read file: "...m3u8..."; raw-HTML regexes as fallback.
// ---------------------------------------------------------------------------

class MultiEmbedExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "MultiEmbed"
    override val mainUrl = "https://multiembed.mov"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val referer = ctx.originOf(link) + "/"
        val page = ctx.getText(link, referer = referer)
        val hunter = Regex(
            """eval\(function\(h,u,n,t,e,r\).*?\}\('(.+?)',\s*(\d+),\s*'(.+?)',\s*(\d+),\s*(\d+),\s*(\d+)\)""",
            RegexOption.DOT_MATCHES_ALL
        ).find(page)
        if (hunter != null) {
            val decoded = hunterDecode(
                encoded = hunter.groupValues[1],
                separator = hunter.groupValues[2].toIntOrNull() ?: 0,
                charset = hunter.groupValues[3],
                offset = hunter.groupValues[4].toIntOrNull() ?: 0,
                base1 = hunter.groupValues[5].toIntOrNull() ?: 1
                // group 6 (base2) is unused by the reference decoder
            )
            val file = Regex("""file:\s*['"]([^'"]+\.m3u8[^'"]*)['"]""")
                .find(decoded)?.groupValues?.get(1)
            if (!file.isNullOrBlank()) return listOf(ResolvedMedia(file, referer))
        }
        val raw = Regex("""(?:source|file|src):\s*['"]([^'"]+\.m3u8[^'"]*)['"]""")
            .find(page)?.groupValues?.get(1)
            ?: Regex("""["']([^"']*\.m3u8[^"']*)["']""").find(page)?.groupValues?.get(1)
        return if (!raw.isNullOrBlank()) listOf(ResolvedMedia(raw, referer)) else emptyList()
    }
}

/** Hunter-packed JS decoder: split on the separator codepoint, read
 *  each token in base [base1] over [charset], subtract [offset]. */
internal fun hunterDecode(
    encoded: String,
    separator: Int,
    charset: String,
    offset: Int,
    base1: Int
): String {
    val out = StringBuilder()
    for (token in encoded.split(separator.toChar())) {
        if (token.isEmpty()) continue
        var value = 0
        for (ch in token) {
            val idx = charset.indexOf(ch)
            if (idx >= 0) value = value * base1 + idx
        }
        value -= offset
        if (value > 0 && value < 0x110000) out.append(value.toChar())
    }
    return out.toString()
}

// ---------------------------------------------------------------------------
// SmashyStream (§57): the embed php endpoint answers JSON directly:
// {sourceUrls:[<obfuscated>], subtitles}. The first source is
// base64 with five junk markers spliced in; strip, decode, done.
// ---------------------------------------------------------------------------

class SmashyExtractor(ctx: EmbedServiceContext) : EmbedExtractor(ctx) {
    override val name = "SmashyStream"
    override val mainUrl = "https://embed.smashystream.com"

    override suspend fun extract(link: String): List<ResolvedMedia> {
        val text = ctx.getText(link, referer = link)
        val root = ctx.parseObj(text) ?: return emptyList()
        val encoded = (root["sourceUrls"] as? JsonArray)?.firstOrNull()
            ?.let { (it as? JsonPrimitive)?.contentOrNull } ?: return emptyList()
        val playlist = smashyDecode(encoded) ?: return emptyList()
        if (!playlist.contains(".m3u8")) return emptyList()
        return listOf(ResolvedMedia(playlist, "https://embed.smashystream.com"))
    }
}

private val SMASHY_MARKERS = listOf(
    "U0ZML2RVN0IvRGx4", "MGNhL0JWb0kvTlM5", "Ym94LzJTSS9aU0Zj",
    "SGJ0L1dGakIvN0dX", "eE52L1QwOC96N0Yz"
)

/** Drops the 2-char prefix, strips each junk marker (first occurrence,
 *  matching the reference JS replace semantics), base64-decodes. */
internal fun smashyDecode(encoded: String): String? = runCatching {
    var value = encoded.drop(2)
    for (i in SMASHY_MARKERS.indices.reversed()) {
        value = value.replaceFirst("//" + SMASHY_MARKERS[i], "")
    }
    String(Base64.getMimeDecoder().decode(value), Charsets.UTF_8)
}.getOrNull()
