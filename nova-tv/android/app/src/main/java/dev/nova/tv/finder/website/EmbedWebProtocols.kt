package dev.nova.tv.finder.website

import android.content.Context
import dev.nova.tv.data.repo.DiagTrace
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * WebView-backed embed-service extraction (§55, extended §57): services
 * whose streams only exist after JS runs. VidLink's player fetches an
 * `/api/b/` JSON blob ({stream:{playlist, captions}}) that a fetch/XHR
 * hook can capture (HTTP AES protocol in the registry is primary;
 * this is the fallback). VidSrc.ru's player requests a file2 .m3u8
 * that request interception can sniff. §57 added generic media-sniff
 * stages for VidFast/PStream/MovieSrc, whose players are standard JS
 * HLS apps with no stable HTTP protocol to port. Same techniques
 * Streamflix uses, on Nova's ResolvedMedia contract (subtitles from
 * the VidLink blob are not carried — ResolvedMedia has no subtitle
 * slot). Deliberately NOT copied into the JVM harness (android.webkit).
 */
/** WebView-backed extraction contract (§58: moved here from the deleted EmbedServices). */
interface EmbedWebExtractor {
    fun supports(url: String): Boolean
    suspend fun extract(url: String): List<ResolvedMedia>
}

class EmbedWebProtocols(context: Context) : EmbedWebExtractor {

    private val appContext: Context = context.applicationContext
    /** Caps concurrent WebViews so 12+ embeds never starve Chromium's renderer to 18s timeouts. */
    private val sniffGate = Semaphore(3)

    // §57: injected at page START as well as finish (WebEmbedSniffer's
    // pattern): vidlink's player fetches /api/b/ during initial load,
    // before onPageFinished ever fires. XHR hooked alongside fetch.
    private val vidlinkHookJs = """
        (function(){if(window.__novaHooked)return;window.__novaHooked=true;
        function emit(d){try{window.Android.onStreamFound(typeof d==='string'?d:JSON.stringify(d));}catch(e){}}
        function scan(u,t){try{if(u&&u.indexOf('/api/b/')>=0&&t)emit(t);}catch(e){}}
        try{var of=window.fetch;if(of){window.fetch=function(){var p=of.apply(this,arguments);try{p.then(function(r){try{if(r&&r.url&&r.clone){r.clone().json().then(function(d){scan(r.url,JSON.stringify(d));}).catch(function(){});}}catch(e){}}).catch(function(){});}catch(e){}return p;};}}catch(e){}
        try{var oo=XMLHttpRequest.prototype.open,os=XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.open=function(m,u){try{this.__novaUrl=u;}catch(e){}return oo.apply(this,arguments);};
        XMLHttpRequest.prototype.send=function(b){try{var x=this;x.addEventListener('load',function(){try{scan(x.__novaUrl,x.responseType==='json'&&x.response?JSON.stringify(x.response):x.responseText);}catch(e){}});}catch(e){}return os.apply(this,arguments);};}catch(e){}
        })()
    """.trimIndent()

    override fun supports(url: String): Boolean {
        val host = runCatching { java.net.URL(url).host.lowercase() }.getOrNull().orEmpty()
        return host == "vidlink.pro" || host == "vidsrc.ru" ||
            host == "vidfast.pro" || host == "vidfast.vc" || host == "vidfast.in" ||
            host == "iframe.pstream.org" || host == "movie-src.xyz" ||
            dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsHost(host) ||
            dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsDynamicHost(host)
    }

    override suspend fun extract(url: String): List<ResolvedMedia> {
        DiagTrace.log("SNIFF", "webview extract " + DiagTrace.urlPreview(url))
        val host = runCatching { java.net.URL(url).host.lowercase() }.getOrNull().orEmpty()
        val origin = dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.originOf(url)
        return when {
            host == "vidlink.pro" -> vidlink(url)
            host == "vidsrc.ru" -> vidsrcRu(url)
            host == "vidfast.pro" || host == "vidfast.vc" || host == "vidfast.in" -> sniffMedia(url, origin)
            host == "iframe.pstream.org" -> sniffMedia(url, "https://iframe.pstream.org")
            host == "movie-src.xyz" -> sniffMedia(url, "https://movie-src.xyz")
            dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsHost(host) ||
                dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsDynamicHost(host) -> sniffMedia(url, origin)
            else -> emptyList()
        }
    }

    /** Always stops media/JS and destroys the WebView on the Main Looper (prevents leaked background audio). */
    private fun destroyViewSafely(view: WebView, handler: Handler) {
        handler.post {
            runCatching {
                view.onPause()
                view.loadUrl("about:blank")
                view.stopLoading()
                view.webViewClient = WebViewClient()
                view.removeJavascriptInterface("Android")
                view.removeJavascriptInterface("NovaMedia")
                view.destroy()
            }
        }
    }

    // -- VidLink: fetch-hook capture of the /api/b/ stream blob -------------

    private suspend fun vidlink(url: String): List<ResolvedMedia> = sniffGate.withPermit {
        withContext(Dispatchers.Main) {
            withTimeoutOrNull(30_000L) {
                suspendCancellableCoroutine { cont ->
                    val view = WebView(appContext)
                    hardenWebView(view)
                    view.settings.javaScriptEnabled = true
                    val handler = Handler(Looper.getMainLooper())
                    val timeout = Runnable {
                        if (cont.isActive) {
                            cont.resumeWithException(Exception("VidLink timeout"))
                            destroyViewSafely(view, handler)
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
                                    destroyViewSafely(view, handler)
                                }
                                // blank/malformed blob: keep waiting (the old
                                // finally-destroy killed the page on any blob)
                            } catch (e: Exception) {
                                // keep waiting for a well-formed blob
                            }
                        }
                    }, "Android")

                    view.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            v: WebView?,
                            request: WebResourceRequest?
                        ): Boolean = !SniffMediaFilter.isAllowedNavigation(url, request?.url?.toString().orEmpty())

                        override fun shouldInterceptRequest(
                            v: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString().orEmpty()
                            if (SniffMediaFilter.isBlockedAdOrTracker(reqUrl)) {
                                return emptyBlockedResponse()
                            }
                            return super.shouldInterceptRequest(v, request)
                        }

                        override fun onPageStarted(
                            v: WebView?,
                            startedUrl: String?,
                            favicon: Bitmap?
                        ) {
                            super.onPageStarted(v, startedUrl, favicon)
                            v?.evaluateJavascript(vidlinkHookJs, null)
                        }

                        override fun onPageFinished(v: WebView?, finishedUrl: String?) {
                            super.onPageFinished(v, finishedUrl)
                            v?.evaluateJavascript(vidlinkHookJs, null)
                        }
                    }

                    cont.invokeOnCancellation {
                        handler.removeCallbacks(timeout)
                        destroyViewSafely(view, handler)
                    }
                    view.loadUrl(url)
                }
            }.orEmpty()
        }
    }

    // -- VidSrc.ru: sniff the /file2/*.m3u8 media request -------------------

    private suspend fun vidsrcRu(url: String): List<ResolvedMedia> = sniffGate.withPermit {
        withContext(Dispatchers.Main) {
            withTimeoutOrNull(30_000L) {
                suspendCancellableCoroutine { cont ->
                    val view = WebView(appContext)
                    hardenWebView(view)
                    view.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                    }
                    val handler = Handler(Looper.getMainLooper())
                    val timeout = Runnable {
                        if (cont.isActive) {
                            cont.resumeWithException(Exception("VidSrc.ru timeout"))
                            destroyViewSafely(view, handler)
                        }
                    }
                    handler.postDelayed(timeout, 30_000L)

                    view.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            v: WebView?,
                            request: WebResourceRequest?
                        ): Boolean = !SniffMediaFilter.isAllowedNavigation(url, request?.url?.toString().orEmpty())

                        override fun shouldInterceptRequest(
                            v: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val u = request?.url?.toString().orEmpty()
                            if (SniffMediaFilter.isBlockedAdOrTracker(u)) {
                                return emptyBlockedResponse()
                            }
                            val path = u.substringBefore("?").lowercase()
                            val isStaticAsset = path.endsWith(".js") || path.endsWith(".css") ||
                                path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                                path.endsWith(".svg") || path.endsWith(".woff") || path.endsWith(".woff2") ||
                                path.endsWith(".ico") || path.endsWith(".html")
                            if (cont.isActive && "/file2/" in path && !isStaticAsset) {
                                handler.removeCallbacks(timeout)
                                cont.resume(listOf(ResolvedMedia(u, "https://vidsrc.ru")))
                                destroyViewSafely(view, handler)
                            }
                            return super.shouldInterceptRequest(v, request)
                        }
                    }

                    cont.invokeOnCancellation {
                        handler.removeCallbacks(timeout)
                        destroyViewSafely(view, handler)
                    }
                    view.loadUrl(url)
                }
            }.orEmpty()
        }
    }

    // -- Generic JS-player sniff (§57): VidFast / PStream / MovieSrc -------
    // Standard JS HLS players with no stable HTTP protocol: intercept
    // the first media request after a generic play-click (VidSrc.ru
    // pattern, stage 0b ahead of MoonGetter's dead time on these hosts).

    private val playClickJs = """
        (function(){function tap(el){try{if(!el)return;var r=el.getBoundingClientRect();var x=r.left+r.width/2,y=r.top+r.height/2;['pointerdown','mousedown','mouseup','pointerup','click'].forEach(function(t){try{el.dispatchEvent(new MouseEvent(t,{bubbles:true,cancelable:true,clientX:x,clientY:y}));}catch(e){}});if(el.click)el.click();}catch(e){}}
        try{document.querySelectorAll('.vjs-big-play-button,[class*="play-btn"],[class*="PlayButton"],[class*="play_btn"],button[aria-label*="play" i],[class*="jw-display-icon-container"],[data-play]').forEach(tap);}catch(e){}
        try{var v=document.querySelector('video');if(v){v.muted=true;v.play().catch(function(){});}}catch(e){}
        })()
    """.trimIndent()

    private val mediaHookJs = """
        (function(){if(window.__novaMediaHook)return;window.__novaMediaHook=true;
        function emit(u){try{if(typeof u==='string'&&(u.indexOf('.m3u8')>=0||u.indexOf('.mpd')>=0)){window.NovaMedia.onMedia(u);}}catch(e){}}
        try{var of=window.fetch;if(of){window.fetch=function(a){try{emit(typeof a==='string'?a:(a&&a.url));}catch(e){}var p=of.apply(this,arguments);try{p.then(function(r){try{if(r&&r.url)emit(r.url);}catch(e){}}).catch(function(){});}catch(e){}return p;};}}catch(e){}
        try{var oo=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=function(m,u){try{emit(u);}catch(e){}return oo.apply(this,arguments);};}catch(e){}
        try{if(window.PerformanceObserver){new PerformanceObserver(function(l){l.getEntries().forEach(function(e){emit(e.name);});}).observe({entryTypes:['resource']});}}catch(e){}
        try{window.addEventListener('message',function(e){var d=e.data;if(typeof d==='string'){emit(d);try{d=JSON.parse(d);}catch(_){return;}}if(d&&Array.isArray(d.sources)){d.sources.forEach(function(s){if(s&&s.file)emit(s.file);});}if(d&&typeof d.url==='string')emit(d.url);});}catch(e){}
        })()
    """.trimIndent()

    private fun emptyBlockedResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun hardenWebView(view: WebView) {
        view.settings.apply {
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        runCatching {
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        }
    }

    private suspend fun sniffMedia(url: String, referer: String): List<ResolvedMedia> =
        sniffGate.withPermit {
            withContext(Dispatchers.Main) {
                withTimeoutOrNull(18_000L) {
                    suspendCancellableCoroutine { cont ->
                        val view = WebView(appContext)
                        hardenWebView(view)
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            mediaPlaybackRequiresUserGesture = false
                            userAgentString = dev.nova.tv.data.remote.SF_BROWSER_UA
                        }
                        val handler = Handler(Looper.getMainLooper())
                        val timeout = Runnable {
                            if (cont.isActive) {
                                cont.resumeWithException(Exception("sniff timeout"))
                                destroyViewSafely(view, handler)
                            }
                        }
                        handler.postDelayed(timeout, 18_000L)

                        fun reportIfStream(candidate: String) {
                            if (cont.isActive && SniffMediaFilter.isCandidateStream(candidate)) {
                                handler.removeCallbacks(timeout)
                                cont.resume(listOf(ResolvedMedia(candidate, referer)))
                                destroyViewSafely(view, handler)
                            }
                        }

                        view.addJavascriptInterface(object : Any() {
                            @JavascriptInterface
                            fun onMedia(candidate: String) {
                                handler.post { reportIfStream(candidate) }
                            }
                        }, "NovaMedia")

                        view.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                v: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val target = request?.url?.toString().orEmpty()
                                if (!SniffMediaFilter.isAllowedNavigation(url, target)) {
                                    DiagTrace.log("SNIFF", "blocked nav " + DiagTrace.urlPreview(target))
                                    return true
                                }
                                return false
                            }

                            override fun shouldInterceptRequest(
                                v: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val u = request?.url?.toString().orEmpty()
                                if (SniffMediaFilter.isBlockedAdOrTracker(u)) {
                                    DiagTrace.log("SNIFF", "blocked ad " + DiagTrace.urlPreview(u))
                                    return emptyBlockedResponse()
                                }
                                reportIfStream(u)
                                return super.shouldInterceptRequest(v, request)
                            }

                            override fun onPageStarted(
                                v: WebView?,
                                startedUrl: String?,
                                favicon: Bitmap?
                            ) {
                                super.onPageStarted(v, startedUrl, favicon)
                                v?.evaluateJavascript(mediaHookJs, null)
                            }

                            override fun onPageFinished(v: WebView?, finishedUrl: String?) {
                                super.onPageFinished(v, finishedUrl)
                                v?.evaluateJavascript(mediaHookJs, null)
                                v?.evaluateJavascript(playClickJs, null)
                                // Slow-hydrating players: click again once settled.
                                handler.postDelayed(
                                    { runCatching { v?.evaluateJavascript(playClickJs, null) } },
                                    3_000L
                                )
                            }
                        }
                        cont.invokeOnCancellation {
                            handler.removeCallbacks(timeout)
                            destroyViewSafely(view, handler)
                        }
                        view.loadUrl(url)
                    }
                }.orEmpty()
            }
        }
}
