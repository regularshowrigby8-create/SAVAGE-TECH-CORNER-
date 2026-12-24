package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * HTTP plumbing for the ported Streamflix extractors (§58).
 *
 * Streamflix extractors talk through per-file Retrofit services (some
 * Jsoup-converted, some Gson); Nova talks through [HttpClient] (SSRF
 * guard on every hop, bounded bodies). This adapter keeps every
 * protocol byte-identical while routing the traffic through Nova's
 * guarded client: Retrofit `@GET/@Url` -> [get], Jsoup converter ->
 * [doc], form posts -> [postForm], raw/crypto round-trips -> [post].
 * [getMeta] exists for the few extractors that need the post-redirect
 * URL or response headers (it goes through the same guarded OkHttp
 * client, interceptor included).
 */
class SfClient(private val http: HttpClient) {

    /** GET a text body (Retrofit `@GET` + String/Scalars converter). */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): String = http.get(url, headers)

    /** GET parsed as Jsoup (the tanasi JsoupConverterFactory shape). */
    suspend fun doc(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): Document = Jsoup.parse(get(url, headers), url)

    /** POST a raw UTF-8 body with an explicit content type. */
    suspend fun post(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        contentType: String = "text/plain; charset=utf-8"
    ): String = http.postRaw(url, body, contentType, headers)

    /** POST an application/x-www-form-urlencoded body (file-host forms). */
    suspend fun postForm(
        url: String,
        fields: Map<String, String>,
        headers: Map<String, String> = emptyMap()
    ): String = http.postForm(url, fields, headers)

    /**
     * GET through the shared OkHttp client, returning the final URL
     * after redirects plus response headers — for extractors whose
     * protocol continues from the landed page (redirect chains, token
     * cookies echoed back as headers).
     */
    /** POST variant of [getMeta]: raw OkHttp with final URL + headers
     *  (Filemoon's cookie-carrying attestation handshake). */
    suspend fun postMeta(
        url: String,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
        contentType: String = "application/json"
    ): SfResponse = withContext(Dispatchers.IO) {
        if (!HttpClient.isAllowedUrl(url)) throw HttpClient.HttpFailure("refused unsafe url: $url")
        val requestBody = body.toRequestBody(contentType.toMediaTypeOrNull())
        val builder = Request.Builder().url(url).post(requestBody)
            .header("User-Agent", SF_BROWSER_UA)
        headers.forEach { (k, v) -> builder.header(k, v) }
        http.okHttp.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw HttpClient.HttpFailure("HTTP ${response.code} for $url", response.code)
            }
            SfResponse(
                finalUrl = response.request.url.toString(),
                headers = response.headers.toMap(),
                body = text
            )
        }
    }

    suspend fun getMeta(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): SfResponse = withContext(Dispatchers.IO) {
        if (!HttpClient.isAllowedUrl(url)) throw HttpClient.HttpFailure("refused unsafe url: $url")
        val builder = Request.Builder().url(url).header("User-Agent", SF_BROWSER_UA)
        headers.forEach { (k, v) -> builder.header(k, v) }
        http.okHttp.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw HttpClient.HttpFailure("HTTP ${response.code} for $url", response.code)
            }
            SfResponse(
                finalUrl = response.request.url.toString(),
                headers = response.headers.toMap(),
                body = body
            )
        }
    }
}

data class SfResponse(
    val finalUrl: String,
    val headers: Map<String, String>,
    val body: String
)

/** Browser UA stamped on extractor traffic (mirrors WebsiteRules.BROWSER_UA). */
const val SF_BROWSER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

/** android.util.Base64 encode replacement (JVM-testable, minSdk-safe). */
fun sfB64Encode(
    data: ByteArray,
    urlSafe: Boolean = false,
    noPad: Boolean = false,
    noWrap: Boolean = true
): String {
    val encoder = if (urlSafe) java.util.Base64.getUrlEncoder() else java.util.Base64.getEncoder()
    var out = encoder.encodeToString(data)
    if (noPad) out = out.trimEnd('=')
    if (!noWrap) {
        out = out.chunked(76).joinToString("\n")
    }
    return out
}

/** android.util.Base64 decode replacement: tolerates url-safe alphabets,
 *  missing padding and embedded whitespace, like the Android decoder. */
fun sfB64Decode(text: String): ByteArray {
    var cleaned = text.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' || it == '-' || it == '_' }
    cleaned = cleaned.replace('-', '+').replace('_', '/')
    val trimmed = cleaned.trimEnd('=')
    val padded = trimmed + "=".repeat((4 - trimmed.length % 4) % 4)
    return java.util.Base64.getDecoder().decode(padded)
}

fun sfB64DecodeString(text: String): String = String(sfB64Decode(text), Charsets.UTF_8)
