package app.nova.plane.engines

import app.nova.plane.api.Delivery
import app.nova.plane.api.FailureClass
import app.nova.plane.api.IdBag
import app.nova.plane.pack.SourcePack
import app.nova.plane.race.EngineResult
import app.nova.plane.race.PlaneEngine
import app.nova.plane.race.RawLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Pure Kotlin engines for the zero-probe play-first Source Plane (§9).
 *
 * Notice NO `HEAD` calls: the single HTTP `GET` fetches the page/API directly,
 * demotes Cloudflare challenges to `Delivery.Iframe`, aborts immediately on
 * 401/404/503/NXDOMAIN, and returns media URLs with `Referer`/`Origin` intact.
 */
object PlaneEngineHttp {
    private val MEDIA_URL_RE = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4|webm)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val CHALLENGE_MARKERS = listOf("just a moment", "_cf_chl_opt", "checking your browser", "attention required! | cloudflare")
    private val PARKED_MARKERS = listOf("domain is for sale", "buy this domain", "parked domain", "sedoparking")

    fun isChallenge(status: Int, cfHeader: String?, body: String): Boolean {
        if (!cfHeader.isNullOrBlank()) return true
        val low = body.lowercase()
        if (CHALLENGE_MARKERS.any { it in low }) return true
        return status == 403 && ("cloudflare" in low || "challenge" in low)
    }

    fun isParked(body: String): Boolean {
        val low = body.lowercase()
        return PARKED_MARKERS.any { it in low }
    }

    fun extractMediaUrls(body: String): List<String> =
        MEDIA_URL_RE.findAll(body)
            .map { it.value.replace("\\/", "/").trimEnd(',', ';', '"', '\'') }
            .distinct()
            .take(6)
            .toList()

    fun defaultHeaders(url: String): Map<String, String> {
        val origin = runCatching {
            val u = URI(url)
            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}" else ""
        }.getOrDefault("")
        return buildMap {
            if (origin.isNotBlank()) {
                put("Origin", origin)
                put("Referer", "$origin/")
            }
            put("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
        }
    }

    fun fastClient(base: OkHttpClient, timeoutMs: Long): OkHttpClient =
        base.newBuilder()
            .connectTimeout(timeoutMs.coerceAtMost(2_500L), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
}

class EmbedEngine(
    baseClient: OkHttpClient,
    override val budgetMs: Long = 4_500L
) : PlaneEngine {
    override val delivery: Delivery = Delivery.Direct
    private val client = PlaneEngineHttp.fastClient(baseClient, budgetMs)

    override suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult =
        withContext(Dispatchers.IO) {
            try {
                val headers = PlaneEngineHttp.defaultHeaders(expandedUrl)
                val req = Request.Builder().url(expandedUrl).get().apply {
                    headers.forEach { (k, v) -> header(k, v) }
                }.build()
                client.newCall(req).execute().use { resp ->
                    val cf = resp.header("cf-mitigated")
                    val code = resp.code
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (code in setOf(401, 404, 410, 502, 503)) {
                        return@withContext EngineResult.Failed(FailureClass.IMMEDIATE_FAIL, "http $code")
                    }
                    // If server responds directly with a media content-type, play it immediately!
                    if ("mpegurl" in contentType || "dash+xml" in contentType || contentType.startsWith("video/")) {
                        return@withContext EngineResult.Links(listOf(RawLink(expandedUrl, headers, row.height)))
                    }
                    val body = resp.body?.string()?.take(200_000).orEmpty()
                    if (PlaneEngineHttp.isChallenge(code, cf, body)) {
                        return@withContext EngineResult.Challenge(expandedUrl, headers)
                    }
                    if (code !in 200..299) {
                        return@withContext EngineResult.Failed(FailureClass.IMMEDIATE_FAIL, "http $code")
                    }
                    if (PlaneEngineHttp.isParked(body)) {
                        return@withContext EngineResult.Failed(FailureClass.IMMEDIATE_FAIL, "parked")
                    }
                    val media = PlaneEngineHttp.extractMediaUrls(body)
                    if (media.isNotEmpty()) {
                        EngineResult.Links(media.map { RawLink(it, headers, row.height) })
                    } else {
                        // HTML shell with JS hydration — demote to Iframe so WebView can sniff it!
                        EngineResult.Challenge(expandedUrl, headers)
                    }
                }
            } catch (e: IOException) {
                EngineResult.Failed(FailureClass.IMMEDIATE_FAIL, e.javaClass.simpleName)
            }
        }
}

class ChainEngine(
    baseClient: OkHttpClient,
    override val budgetMs: Long = 5_500L
) : PlaneEngine {
    override val delivery: Delivery = Delivery.Chain
    private val delegate = EmbedEngine(baseClient, budgetMs)

    override suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult =
        delegate.resolve(row, expandedUrl, bag)
}

/** Zero-network PageEngine (§9): hands the entry URL straight to the Iframe/WebView path. */
class PageEngine(
    override val budgetMs: Long = 900L
) : PlaneEngine {
    override val delivery: Delivery = Delivery.Iframe

    override suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult =
        EngineResult.Links(listOf(RawLink(expandedUrl, PlaneEngineHttp.defaultHeaders(expandedUrl), row.height)))
}

object PlaneEngineRegistry {
    fun defaults(client: OkHttpClient): Map<Delivery, PlaneEngine> = mapOf(
        Delivery.Direct to EmbedEngine(client),
        Delivery.Chain to ChainEngine(client),
        Delivery.Iframe to PageEngine(),
        Delivery.Deferred to PageEngine()
    )
}
