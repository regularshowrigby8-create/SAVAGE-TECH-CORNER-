package dev.nova.tv.finder.website

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * WebView-backed embed-service extraction (§55): VidLink and VidSrc.ru
 * only reveal their streams to JavaScript — VidLink's player fetches a
 * `/api/b/` JSON blob ({stream:{playlist, captions}}) that a fetch hook
 * can capture; VidSrc.ru's player requests a `/file2/*.m3u8` that
 * request interception can sniff. Same techniques Streamflix uses,
 * reimplemented on Nova's ResolvedMedia contract (subtitles from the
 * VidLink blob are not carried — ResolvedMedia has no subtitle slot).
 * Deliberately NOT copied into the JVM harness (android.webkit).
 */
class EmbedWebProtocols(context: Context) : EmbedWebExtractor {

    private val appContext: Context = context.applicationContext

    override fun supports(url: String): Boolean {
        val host = runCatching { java.net.URL(url).host.lowercase() }.getOrNull().orEmpty()
        return host == "vidlink.pro" || host == "vidsrc.ru"
    }

    override suspend fun extract(url: String): List<ResolvedMedia> {
        val host = runCatching { java.net.URL(url).host.lowercase() }.getOrNull().orEmpty()
        return when (host) {
            "vidlink.pro" -> vidlink(url)
            "vidsrc.ru" -> vidsrcRu(url)
            else -> emptyList()
        }
    }

    // -- VidLink: fetch-hook capture of the /api/b/ stream blob -------------

    private suspend fun vidlink(url: String): List<ResolvedMedia> = withContext(Dispatchers.Main) {
        withTimeoutOrNull(30_000L) {
            suspendCancellableCoroutine { cont ->
                val view = WebView(appContext)
                view.settings.javaScriptEnabled = true
                val handler = Handler(Looper.getMainLooper())
                val timeout = Runnable {
                    if (cont.isActive) {
                        cont.resumeWithException(Exception("VidLink timeout"))
                        view.destroy()
                    }
                }
                handler.postDelayed(timeout, 30_000L)

                view.addJavascriptInterface(object : Any() {
                    // Called from the page's fetch hook with the /api/b/ JSON.
                    @JavascriptInterface
                    fun onStreamFound(jsonData: String) {
                        if (!cont.isActive) return
                        try {
                            val stream = JSONObject(jsonData).optJSONObject("stream")
                            val playlist = stream?.optString("playlist").orEmpty()
                            if (playlist.isNotBlank()) {
                                handler.removeCallbacks(timeout)
                                cont.resume(listOf(ResolvedMedia(playlist, "https://vidlink.pro")))
                            }
                        } catch (e: Exception) {
                            // keep waiting for a well-formed blob
                        } finally {
                            handler.post { runCatching { view.destroy() } }
                        }
                    }
                }, "Android")

                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView?, finishedUrl: String?) {
                        super.onPageFinished(v, finishedUrl)
                        // Hook fetch AFTER load (the player fetches lazily)
                        // and also scan any already-present player config.
                        val hook = """
                            (function() {
                                if (window.__novaHooked) return; window.__novaHooked = true;
                                const orig = window.fetch;
                                window.fetch = async function(...args) {
                                    const response = await orig(...args);
                                    try {
                                        const u = (response && response.url) || (args[0] && args[0].url) || String(args[0] || '');
                                        if (u.includes('/api/b/')) {
                                            const clone = response.clone();
                                            clone.json().then(d => { try { window.Android.onStreamFound(JSON.stringify(d)); } catch(e){} }).catch(()=>{});
                                        }
                                    } catch(e) {}
                                    return response;
                                };
                            })();
                        """.trimIndent()
                        v?.evaluateJavascript(hook, null)
                    }
                }

                cont.invokeOnCancellation {
                    handler.removeCallbacks(timeout)
                    runCatching { view.stopLoading(); view.destroy() }
                }
                view.loadUrl(url)
            }
        }.orEmpty()
    }

    // -- VidSrc.ru: sniff the /file2/*.m3u8 media request -------------------

    private suspend fun vidsrcRu(url: String): List<ResolvedMedia> = withContext(Dispatchers.Main) {
        withTimeoutOrNull(30_000L) {
            suspendCancellableCoroutine { cont ->
                val view = WebView(appContext)
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                }
                val handler = Handler(Looper.getMainLooper())
                val timeout = Runnable {
                    if (cont.isActive) {
                        cont.resumeWithException(Exception("VidSrc.ru timeout"))
                        view.destroy()
                    }
                }
                handler.postDelayed(timeout, 30_000L)

                view.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        v: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val u = request?.url?.toString().orEmpty()
                        if (cont.isActive && "/file2/" in u && u.substringBefore("?").endsWith(".m3u8")) {
                            handler.removeCallbacks(timeout)
                            cont.resume(listOf(ResolvedMedia(u, "https://vidsrc.ru")))
                            handler.post { runCatching { view.destroy() } }
                        }
                        return super.shouldInterceptRequest(v, request)
                    }
                }

                cont.invokeOnCancellation {
                    handler.removeCallbacks(timeout)
                    runCatching { view.stopLoading(); view.destroy() }
                }
                view.loadUrl(url)
            }
        }.orEmpty()
    }
}
