package dev.nova.tv.finder.translated

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.nova.tv.data.remote.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Narrow JavaScript-rendering aid for discovery, implemented with Android WebView.
 *
 * This is not a general browser application and is not behavior-equivalent to
 * Playwright. It returns a bounded DOM snapshot and a capped list of requested
 * URLs; it does not expose response bodies, POST payloads, reliable resource
 * types, a browser context per candidate, or an interactive user session.
 * Direct HTTP remains the normal path for JSON/API and title requests. The
 * precision server verifier reuses this view only for a small, obvious SPA shell.
 *
 * Human CAPTCHA/browser challenges are reported or skipped. This class never
 * solves them and never copies WebView cookies into OkHttp. First-party WebView
 * storage is still managed by Android's shared WebView profile; do not describe
 * it as an isolated ephemeral browser profile.
 *
 * URL checks below reject unsafe schemes and private/loopback IP literals, but
 * WebView resolves hostnames independently of the app's PublicDns pinning. A
 * hostname that changes from public to private after admission is not fully
 * prevented here; real devices and DNS-rebinding cases require security tests.
 *
 * A WebView is created and driven on the main looper, so renders are serialized
 * and bounded by [LOAD_TIMEOUT_MS]. Timeouts return an empty snapshot and stop
 * loading, which is safe but can miss slow or heavily scripted pages.
 */
class FinderBrowser(private val context: Context? = null) {

    /** One reusable view; building one per page is slow and leaks. */
    private var web: WebView? = null

    /**
     * A single `WebView` shows exactly one document, and the harvesters call
     * `render` from 64 concurrent coroutines. Without this lock two navigations
     * interleave and one caller reads the other's page -- which would put the
     * wrong hosts in the pool. Rendering is slower serialised, but it is
     * correct, and the per-load timeout below keeps it from stalling.
     */
    private val gate = Mutex()
    private val navigationId = AtomicLong()

    companion object {
        /**
         * Ceiling for one navigation. Kept well under the harvesters' 45 s
         * budget: a serialised queue of slow pages must still leave the
         * harvest time to probe what it found.
         */
        private const val LOAD_TIMEOUT_MS = 8_000L

        /** Longest DOM handed back; the JS expression also slices before IPC. */
        private const val MAX_DOM = 1_500_000
        private const val MAX_NETWORK_URLS = 400

        /** Desktop-looking identity; this is not a real browser fingerprint. */
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }

    /** True when a context was supplied, i.e. rendering will actually happen. */
    val available: Boolean get() = context != null

    /** True only when a Context was supplied; it does not prove WebView startup will succeed. */
    suspend fun start(): Boolean = available

    suspend fun stop() {
        withContext(Dispatchers.Main) {
            navigationId.incrementAndGet()
            runCatching {
                web?.stopLoading()
                web?.destroy()
            }
            web = null
        }
    }

    /**
     * Navigate, settle, and return the DOM plus a capped URL log. For compatibility
     * with the translated harvester the log label is `xhr`, but WebView's hook
     * does not reliably identify request type or expose the response/body. Do not
     * treat this list as a complete Playwright network log.
     */
    suspend fun render(
        url: String,
        referer: String? = null,
        waitMs: Int = 1600
    ): Pair<String, List<Pair<String, String>>> {
        if (!available) return "" to emptyList()
        val net = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val html = load(url, referer, waitMs.toLong(), net)
        return html to synchronized(net) { net.toList() }
    }

    /** Compatibility wrapper returning only the rendered DOM, or `""` on failure. */
    suspend fun renderText(url: String, referer: String? = null, waitMs: Int = 1500): String {
        if (!available) return ""
        return load(url, referer, waitMs.toLong(), null)
    }

    /**
     * Navigate and return the finished DOM, or `""`.
     *
     * Resumes on `onPageFinished`, then waits a short grace period for some
     * late requests. This is not Playwright's network-idle signal; the whole
     * operation is bounded by [LOAD_TIMEOUT_MS].
     */
    private suspend fun load(
        url: String,
        referer: String?,
        waitMs: Long,
        net: MutableList<Pair<String, String>>?
    ): String = gate.withLock {
        if (!HttpClient.isAllowedUrl(url)) return@withLock ""
        val safeReferer = referer?.takeIf { HttpClient.isAllowedUrl(it) }
        withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                if (net != null) synchronized(net) { net.clear() }
                val view = view() ?: return@withContext ""
                try {
                    val finished = awaitFinish(view, url, safeReferer, net)
                    if (!finished) return@withContext ""
                    // Late requests still count; cap settling so one page cannot
                    // consume the harvest budget indefinitely.
                    delay(waitMs.coerceAtMost(1_200L))
                    // Preserve the DOM verbatim; each caller must classify a
                    // challenge before extracting or persisting any candidates.
                    readDom(view).take(MAX_DOM)
                } finally {
                    // Timeouts/cancellation must not leave background page loads
                    // running after the serialized navigation slot is released.
                    view.stopLoading()
                }
            }
        } ?: ""
    }

    /** Install the client, guard navigation/resource URLs, and wait boundedly. */
    private suspend fun awaitFinish(
        view: WebView,
        url: String,
        referer: String?,
        net: MutableList<Pair<String, String>>?
    ): Boolean = withTimeoutOrNull(LOAD_TIMEOUT_MS - 500L) {
        suspendCancellableCoroutine<Boolean> { cont ->
            val thisNavigation = navigationId.incrementAndGet()
            view.webViewClient = object : WebViewClient() {
                override fun onPageStarted(v: WebView?, u: String?, favicon: android.graphics.Bitmap?) {
                    if (navigationId.get() != thisNavigation) return
                    if (!u.isNullOrBlank() && !HttpClient.isAllowedUrl(u)) {
                        v?.stopLoading()
                        if (cont.isActive) cont.resume(false)
                    }
                }

                override fun onPageFinished(v: WebView?, u: String?) {
                    if (navigationId.get() == thisNavigation && cont.isActive) cont.resume(true)
                }

                override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString() ?: return true
                    if (!HttpClient.isAllowedUrl(target)) {
                        v?.stopLoading()
                        if (navigationId.get() == thisNavigation && cont.isActive) cont.resume(false)
                        return true
                    }
                    return false
                }

                override fun onReceivedError(
                    v: WebView?,
                    request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    // Only a main-frame network failure aborts; a broken ad script must not.
                    if (request?.isForMainFrame == true && navigationId.get() == thisNavigation && cont.isActive) {
                        cont.resume(false)
                    }
                }

                override fun onReceivedHttpError(
                    v: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true &&
                        (errorResponse?.statusCode ?: 0) >= 400 &&
                        navigationId.get() == thisNavigation && cont.isActive
                    ) {
                        cont.resume(false)
                    }
                }

                override fun shouldInterceptRequest(
                    v: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val target = request?.url?.toString() ?: return null
                    if (!HttpClient.isAllowedUrl(target)) return blockedWebResponse()
                    if (navigationId.get() == thisNavigation && net != null) {
                        synchronized(net) {
                            if (net.size < MAX_NETWORK_URLS) net.add("xhr" to target)
                        }
                    }
                    return null
                }
            }
            val headers = referer?.let { mapOf("Referer" to it) } ?: emptyMap()
            runCatching { view.loadUrl(url, headers) }
                .onFailure { if (cont.isActive) cont.resume(false) }
        }
    } ?: false

    /** Return a harmless error page instead of letting WebView request unsafe URLs. */
    private fun blockedWebResponse() = WebResourceResponse(
        "text/plain", "UTF-8", 403, "Forbidden",
        mapOf("X-Nova-Blocked" to "unsafe-url"),
        ByteArrayInputStream("Blocked by Nova URL policy".toByteArray(Charsets.UTF_8))
    )

    /** Read the live DOM. `evaluateJavascript` is callback-based and capped in JS. */
    private suspend fun readDom(view: WebView): String =
        withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine<String> { cont ->
                runCatching {
                    view.evaluateJavascript(
                        "document.documentElement ? document.documentElement.outerHTML.slice(0, $MAX_DOM) : ''"
                    ) { value ->
                        if (cont.isActive) cont.resume(unquoteJs(value))
                    }
                }.onFailure { if (cont.isActive) cont.resume("") }
            }
        } ?: ""

    /** Decode the JSON string returned by evaluateJavascript, including all escapes. */
    private fun unquoteJs(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        val value = runCatching { Json.parseToJsonElement(raw) as? JsonPrimitive }.getOrNull() ?: return ""
        return value.takeIf { it.isString }?.content.orEmpty()
    }

    /** Create the shared view on first use. Main thread only. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun view(): WebView? {
        val ctx = context ?: return null
        web?.let { return it }
        return runCatching {
            val v = WebView(ctx)
            v.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = false
                allowContentAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                // This is a rendering hint, not a real or rotating browser
                // fingerprint; site layout may still differ from desktop Chrome.
                userAgentString = DESKTOP_UA
                loadsImagesAutomatically = false
            }
            // Keep same-site session behavior, but avoid third-party cookie sharing.
            // The WebView's first-party storage remains in Android's WebView profile.
            CookieManager.getInstance().setAcceptThirdPartyCookies(v, false)
            web = v
            v
        }.getOrNull()
    }
}
