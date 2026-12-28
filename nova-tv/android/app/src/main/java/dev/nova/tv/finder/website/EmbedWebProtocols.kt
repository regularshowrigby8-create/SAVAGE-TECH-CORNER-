package dev.nova.tv.finder.website

import android.content.Context
import dev.nova.tv.data.repo.DiagTrace
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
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
                view.evaluateJavascript(
                    "(function(){try{document.querySelectorAll('video,audio').forEach(function(e){try{e.muted=true;e.volume=0;e.pause();e.removeAttribute('src');e.load();}catch(_){}});}catch(_){}})()",
                    null
                )
            }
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

    /** Hard-mutes all existing and dynamically created media elements in headless sniff WebViews. */
    private val muteAllMediaJs = """
        (function(){
          if(window.__novaMuteHook) return;
          window.__novaMuteHook=true;
          function silence(el){
            try{
              if(!el) return;
              el.muted=true;
              el.defaultMuted=true;
              el.volume=0;
            }catch(e){}
          }
          function sweep(){
            try{
              var list=document.querySelectorAll('video,audio');
              for(var i=0;i<list.length;i++) silence(list[i]);
            }catch(e){}
          }
          try{
            var origPlay=HTMLMediaElement.prototype.play;
            HTMLMediaElement.prototype.play=function(){
              silence(this);
              return origPlay.apply(this,arguments);
            };
          }catch(e){}
          try{
            new MutationObserver(sweep).observe(document.documentElement||document,{childList:true,subtree:true});
          }catch(e){}
          try{setInterval(sweep,250);}catch(e){}
          sweep();
        })()
    """.trimIndent()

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
                                    // Preserve VidLink captions instead of discarding them!
                                    val subs = mutableListOf<ResolvedSubtitle>()
                                    val caps = stream?.optJSONArray("captions")
                                    if (caps != null) {
                                        for (i in 0 until caps.length()) {
                                            val c = caps.optJSONObject(i) ?: continue
                                            val subUrl = c.optString("url").ifBlank { c.optString("file") }.trim()
                                            if (subUrl.startsWith("http://") || subUrl.startsWith("https://")) {
                                                val lang = c.optString("language").ifBlank { c.optString("lang") }
                                                val label = c.optString("label").ifBlank { lang }.ifBlank { "Subtitle ${i + 1}" }
                                                subs += ResolvedSubtitle(url = subUrl, label = label, lang = lang)
                                            }
                                        }
                                    }
                                    val headers = buildCapturedHeaders(playlist, "https://vidlink.pro", emptyMap())
                                    runCatching { android.webkit.CookieManager.getInstance().flush() }
                                    handler.removeCallbacks(timeout)
                                    cont.resume(
                                        listOf(
                                            ResolvedMedia(
                                                url = playlist,
                                                referer = "https://vidlink.pro/",
                                                headers = headers,
                                                subtitles = subs.distinctBy { it.url }
                                            )
                                        )
                                    )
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
                            // CloudStream parity: never intercept challenge/captcha flows.
                            if ("/cdn-cgi/" in reqUrl || "recaptcha" in reqUrl) {
                                return super.shouldInterceptRequest(v, request)
                            }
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
                            v?.evaluateJavascript(muteAllMediaJs, null)
                            v?.evaluateJavascript(vidlinkHookJs, null)
                        }

                        override fun onPageFinished(v: WebView?, finishedUrl: String?) {
                            super.onPageFinished(v, finishedUrl)
                            v?.evaluateJavascript(muteAllMediaJs, null)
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
                            if ("/cdn-cgi/" in u || "recaptcha" in u) {
                                return super.shouldInterceptRequest(v, request)
                            }
                            if (SniffMediaFilter.isBlockedAdOrTracker(u)) {
                                return emptyBlockedResponse()
                            }
                            val path = u.substringBefore("?").lowercase()
                            val isStaticAsset = path.endsWith(".js") || path.endsWith(".css") ||
                                path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                                path.endsWith(".svg") || path.endsWith(".woff") || path.endsWith(".woff2") ||
                                path.endsWith(".ico") || path.endsWith(".html")
                            if (cont.isActive && "/file2/" in path && !isStaticAsset) {
                                val cookie = runCatching { CookieManager.getInstance().getCookie(u) }.getOrNull().orEmpty()
                                val origin = runCatching {
                                    val uri = java.net.URI(url)
                                    if (uri.scheme != null && uri.host != null) "${uri.scheme}://${uri.host}" else "https://vidsrc.ru"
                                }.getOrDefault("https://vidsrc.ru")
                                val headers = buildMap<String, String> {
                                    put("Referer", url)
                                    put("Origin", origin)
                                    realWebViewUa?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                                    if (cookie.isNotBlank()) put("Cookie", cookie)
                                }
                                handler.removeCallbacks(timeout)
                                cont.resume(listOf(ResolvedMedia(url = u, referer = url, headers = headers)))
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
        try{document.querySelectorAll('video,audio').forEach(function(el){el.muted=true;el.defaultMuted=true;el.volume=0;});}catch(e){}
        try{document.querySelectorAll('.vjs-big-play-button,[class*="play-btn"],[class*="PlayButton"],[class*="play_btn"],button[aria-label*="play" i],[class*="jw-display-icon-container"],[data-play]').forEach(tap);}catch(e){}
        try{document.querySelectorAll('video').forEach(function(v){v.muted=true;v.defaultMuted=true;v.volume=0;v.play().catch(function(){});});}catch(e){}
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

    @Volatile
    private var realWebViewUa: String? = null

    private fun buildCapturedHeaders(
        mediaUrl: String,
        fallbackReferer: String,
        rawRequestHeaders: Map<String, String>
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        // ResBox + vidlink-m3u8 parity: preserve the exact iframe Referer, and
        // default to the FULL embed page URL (not just scheme://host/).
        val ref = rawRequestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?.takeIf { it.isNotBlank() } ?: fallbackReferer.ifBlank { mediaUrl }
        out["Referer"] = ref
        val origin = rawRequestHeaders.entries.firstOrNull { it.key.equals("Origin", true) }?.value
            ?.takeIf { it.isNotBlank() }
            ?: runCatching {
                val u = java.net.URI(ref)
                if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else null
            }.getOrNull()
        if (origin != null) {
            out["Origin"] = origin
        }
        // CloudStream parity: prefer the device's real WebView User-Agent so
        // Sec-CH-UA / UA headers match what Chromium actually sent.
        val ua = rawRequestHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?.takeIf { it.isNotBlank() }
            ?: realWebViewUa?.takeIf { it.isNotBlank() }
            ?: dev.nova.tv.data.remote.SF_BROWSER_UA
        out["User-Agent"] = ua
        val cookie = runCatching { android.webkit.CookieManager.getInstance().getCookie(mediaUrl) }
            .getOrNull()?.trim().orEmpty()
        if (cookie.isNotEmpty()) {
            out["Cookie"] = cookie
        }
        return out
    }

    private fun isSubtitleUrl(url: String): Boolean {
        val low = url.lowercase().substringBefore('?').substringBefore('#')
        return (low.startsWith("http://") || low.startsWith("https://")) &&
            (low.endsWith(".vtt") || low.endsWith(".srt") || low.endsWith(".ass") || low.endsWith(".ttml"))
    }

    private fun isLikelyMasterManifest(url: String): Boolean {
        val low = url.lowercase()
        return ("master" in low || "playlist" in low || "index" in low) &&
            (".m3u8" in low || ".mpd" in low)
    }

    private fun subtitleLabelFromUrl(url: String, index: Int): String {
        val file = url.substringBefore('?').substringAfterLast('/').substringBeforeLast('.')
        return if (file.length in 2..24) file else "Subtitle ${index + 1}"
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
                            // CloudStream WebViewResolver parity: DO NOT override
                            // userAgentString — overriding it causes Sec-CH-UA mismatch
                            // and triggers Cloudflare/Turnstile 403 loops.
                            realWebViewUa = userAgentString
                        }
                        val handler = Handler(Looper.getMainLooper())
                        val candidates = ArrayList<ResolvedMedia>()
                        val capturedSubs = LinkedHashMap<String, ResolvedSubtitle>()
                        var finishRunnable: Runnable? = null

                        fun finishBest() {
                            if (!cont.isActive) return
                            handler.removeCallbacksAndMessages(null)
                            runCatching { android.webkit.CookieManager.getInstance().flush() }
                            val subs = capturedSubs.values.toList()
                            // Prefer master/multi-variant manifests over single-quality child playlists.
                            val sorted = candidates.sortedByDescending { c ->
                                (if (isLikelyMasterManifest(c.url)) 10 else 0) +
                                    (if (".m3u8" in c.url.lowercase()) 4 else 0) +
                                    (if (".mpd" in c.url.lowercase()) 3 else 0)
                            }.map { it.copy(subtitles = (it.subtitles + subs).distinctBy { s -> s.url }) }
                            cont.resume(sorted)
                            destroyViewSafely(view, handler)
                        }

                        val timeout = Runnable {
                            if (candidates.isNotEmpty()) {
                                finishBest()
                            } else if (cont.isActive) {
                                cont.resumeWithException(Exception("sniff timeout"))
                                destroyViewSafely(view, handler)
                            }
                        }
                        handler.postDelayed(timeout, 18_000L)

                        fun reportSubtitle(subUrl: String) {
                            if (!cont.isActive || !isSubtitleUrl(subUrl) || SniffMediaFilter.isBlockedAdOrTracker(subUrl)) return
                            if (subUrl !in capturedSubs && capturedSubs.size < 20) {
                                val label = subtitleLabelFromUrl(subUrl, capturedSubs.size)
                                capturedSubs[subUrl] = ResolvedSubtitle(url = subUrl, label = label)
                            }
                        }

                        fun reportIfStream(candidate: String, reqHeaders: Map<String, String> = emptyMap()) {
                            if (!cont.isActive || !SniffMediaFilter.isCandidateStream(candidate)) return
                            runCatching { android.webkit.CookieManager.getInstance().flush() }
                            val headers = buildCapturedHeaders(candidate, url, reqHeaders)
                            val actualReferer = headers["Referer"] ?: referer
                            if (candidates.none { it.url == candidate }) {
                                candidates.add(
                                    ResolvedMedia(
                                        url = candidate,
                                        referer = actualReferer,
                                        headers = headers
                                    )
                                )
                            }
                            // Wait briefly (1.6s) after the first hit so nested master playlists
                            // and .vtt/.srt subtitle tracks arriving right after have time to land.
                            if (finishRunnable == null) {
                                val r = Runnable { finishBest() }
                                finishRunnable = r
                                handler.postDelayed(r, 1_600L)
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
                                // CloudStream parity: leave Cloudflare/captcha flows untouched.
                                if ("/cdn-cgi/" in u || "recaptcha" in u) {
                                    return super.shouldInterceptRequest(v, request)
                                }
                                if (SniffMediaFilter.isBlockedAdOrTracker(u)) {
                                    DiagTrace.log("SNIFF", "blocked ad " + DiagTrace.urlPreview(u))
                                    return emptyBlockedResponse()
                                }
                                val reqHeaders = request?.requestHeaders.orEmpty()
                                handler.post {
                                    reportSubtitle(u)
                                    reportIfStream(u, reqHeaders)
                                }
                                return super.shouldInterceptRequest(v, request)
                            }

                            override fun onPageStarted(
                                v: WebView?,
                                startedUrl: String?,
                                favicon: Bitmap?
                            ) {
                                super.onPageStarted(v, startedUrl, favicon)
                                v?.evaluateJavascript(muteAllMediaJs, null)
                                v?.evaluateJavascript(mediaHookJs, null)
                            }

                            override fun onPageFinished(v: WebView?, finishedUrl: String?) {
                                super.onPageFinished(v, finishedUrl)
                                v?.evaluateJavascript(muteAllMediaJs, null)
                                v?.evaluateJavascript(mediaHookJs, null)
                                v?.evaluateJavascript(playClickJs, null)
                                // Slow-hydrating players: click again once settled.
                                handler.postDelayed(
                                    { runCatching { v?.evaluateJavascript(muteAllMediaJs, null); v?.evaluateJavascript(playClickJs, null) } },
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
