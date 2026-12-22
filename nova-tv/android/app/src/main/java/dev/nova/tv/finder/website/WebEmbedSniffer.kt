package dev.nova.tv.finder.website

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Last-resort extraction stage: render the page in a hidden WebView and sniff
 * the media requests it makes (.m3u8/.mp4/.mpd). This is the on-device
 * equivalent of the headless-browser tools (Puppeteer/Selenium), and the only
 * stage that works on JS-player sites like BingeBox24, whose server picker
 * never appears in static HTML.
 *
 * Injected into [WebsiteFinder] as `webSniff`; pass `null` (tests, previews)
 * to disable. The WebView always runs on the main thread and is destroyed
 * before returning.
 */
object WebEmbedSniffer {

    private val MEDIA = Regex("""\.(?:m3u8|mp4|mpd)(?:\?|#|$)""", RegexOption.IGNORE_CASE)

    /**
     * JS-hook capture (Tier 3b): wrap fetch/XHR so media URLs the player
     * constructs at runtime are recorded even when the request itself is
     * served from cache or a service worker (which request interception
     * cannot see). Injected at page start and again on finish; the guard
     * flag makes re-injection a no-op. Results are polled from
     * `window.__novaMedia`.
     */
    private const val HOOK_SCRIPT = """
(function(){if(window.__novaHooked)return;window.__novaHooked=true;window.__novaMedia=window.__novaMedia||[];
function hit(u){try{if(u&&/\.(m3u8|mp4|mpd)(\?|#|$)/i.test(u)){window.__novaMedia.push(u);}}catch(e){}}
try{var of=window.fetch;if(of){window.fetch=function(r,o){try{hit(typeof r==='string'?r:(r&&r.url));}catch(e){}return of.apply(this,arguments);};}}catch(e){}
try{var oo=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=function(m,u){try{hit(u);}catch(e){}return oo.apply(this,arguments);};}catch(e){}
try{var vs=document.querySelectorAll('source,video');for(var i=0;i<vs.length;i++){hit(vs[i].src||vs[i].getAttribute('src'));}}catch(e){}
})()"""

    const val DEFAULT_TIMEOUT_MS = 12_000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(context: Context, url: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): List<String> {
        if (WebsiteRules.guardUrl(url) == null) return emptyList()
        val found = LinkedHashSet<String>()
        return withContext(Dispatchers.Main) {
            val view = WebView(context.applicationContext)
            try {
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    userAgentString = WebsiteRules.BROWSER_UA
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val hit = request?.url?.toString().orEmpty()
                        if (hit.isNotEmpty() && MEDIA.containsMatchIn(hit) && WebsiteRules.guardUrl(hit) != null) {
                            synchronized(found) { found += hit }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, startedUrl, favicon)
                        // Hook fetch/XHR as early as the JS context exists.
                        view?.evaluateJavascript(HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                        view?.evaluateJavascript(HOOK_SCRIPT, null)
                        // Many players only fetch the playlist after a play tap.
                        view?.evaluateJavascript(
                            "(function(){var v=document.querySelector('video');" +
                                "if(v){v.play().catch(function(){});} " +
                                "var b=document.querySelector('.play-btn,.vjs-big-play-button,#playbutton');" +
                                "if(b){b.click();} return true;})()",
                            null
                        )
                    }
                }
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        val handler = Handler(Looper.getMainLooper())
                        val ticker = object : Runnable {
                            override fun run() {
                                // Poll the JS-hook capture list and merge.
                                runCatching {
                                    view.evaluateJavascript("JSON.stringify(window.__novaMedia||[])") { raw ->
                                        runCatching {
                                            val arr = JSONArray(raw)
                                            for (i in 0 until arr.length()) {
                                                val hitUrl = arr.optString(i)
                                                if (hitUrl.isNotEmpty() && WebsiteRules.guardUrl(hitUrl) != null) {
                                                    synchronized(found) { found += hitUrl }
                                                }
                                            }
                                        }
                                    }
                                }
                                val hit = synchronized(found) { found.any { it.contains(".m3u8") } }
                                if (hit) {
                                    if (cont.isActive) cont.resume(Unit)
                                } else if (cont.isActive) {
                                    handler.postDelayed(this, 750L)
                                }
                            }
                        }
                        val timeout = Runnable { if (cont.isActive) cont.resume(Unit) }
                        handler.postDelayed(ticker, 750L)
                        handler.postDelayed(timeout, timeoutMs)
                        cont.invokeOnCancellation {
                            handler.removeCallbacks(ticker)
                            handler.removeCallbacks(timeout)
                        }
                        view.loadUrl(url)
                    }
                }
                synchronized(found) { found.toList() }
            } catch (e: Exception) {
                synchronized(found) { found.toList() }
            } finally {
                runCatching {
                    view.stopLoading()
                    view.loadUrl("about:blank")
                    view.destroy()
                }
            }
        }
    }
}
