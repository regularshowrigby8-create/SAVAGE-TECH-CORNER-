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

/** What one WebView sniff produced: direct media URLs, plus the player/embed
 *  URLs discovered along the way (iframes, API responses, server-list clicks)
 *  that the caller can feed back into the static chain. */
data class SniffResult(
    val media: List<String> = emptyList(),
    val embeds: List<String> = emptyList(),
    /** Same-site watch/episode page links found on the page (home/catalogue crawl). */
    val links: List<String> = emptyList()
)

/**
 * Last-resort extraction stage: render the page in a hidden WebView and sniff
 * the media requests it makes (.m3u8/.mp4/.mpd). This is the on-device
 * equivalent of the headless-browser tools (Puppeteer/Selenium), and the only
 * stage that works on JS-player sites like BingeBox24, whose server picker
 * never appears in static HTML.
 *
 * Generic by design — no site constants. Besides media requests it harvests:
 *  - embed/player URLs from fetch/XHR *responses* (modern SPA sites return
 *    their server lists as JSON, e.g. {"serverName","dataLink"} entries, or
 *    iframe URLs in "src"/"url" fields),
 *  - iframe srcs present in the DOM,
 *  - subframe navigations,
 * and it generically interacts with the page the way a user would: dismiss
 * overlays, tap play affordances, expand "show all servers", and click
 * server entries (class/data-attribute/name heuristics — see CLICK_SCRIPT).
 * That makes the same code path work across differently-structured sites.
 *
 * Injected into [WebsiteFinder] as `webSniff`; pass `null` (tests, previews)
 * to disable. The WebView always runs on the main thread and is destroyed
 * before returning.
 */
object WebEmbedSniffer {

    private val MEDIA = Regex("""\.(?:m3u8|mp4|mpd)(?:\?|#|$)""", RegexOption.IGNORE_CASE)
    private val EMBED_PATH = Regex("""/(e|embed|stream|player|watch)/""")

    /**
     * JS-hook capture (Tier 3b): wrap fetch/XHR so media URLs the player
     * constructs at runtime are recorded even when the request itself is
     * served from cache or a service worker (which request interception
     * cannot see), and scan JSON/text responses for embed URLs so API-driven
     * server lists are harvested without knowing the site's API shape.
     * Injected at page start and again on finish; the guard flag makes
     * re-injection a no-op. Results are polled from `window.__novaMedia`
     * and `window.__novaEmbeds`.
     */
    private const val HOOK_SCRIPT = """
(function(){if(window.__novaHooked)return;window.__novaHooked=true;
window.__novaMedia=window.__novaMedia||[];window.__novaEmbeds=window.__novaEmbeds||[];
function pushM(u){try{if(u&&/\.(m3u8|mp4|mpd)(\?|#|$)/i.test(u)&&window.__novaMedia.indexOf(u)<0)window.__novaMedia.push(u);}catch(e){}}
function pushE(u){try{if(u&&window.__novaEmbeds.indexOf(u)<0)window.__novaEmbeds.push(u);}catch(e){}}
function scanText(t){try{
if(!t||t.length<10)return;var s=t.length>80000?t.slice(0,80000):t;var m;
var r1=/"(?:dataLink|embedUrl|embed_url|iframeUrl|embed)"\s*:\s*"(https?:\/\/[^"]+)"/g;
while((m=r1.exec(s))){pushE(m[1]);}
var r2=/"(?:sourceUrl|source_url|url|link|src)"\s*:\s*"(https?:\/\/[^"]+)"/g;
while((m=r2.exec(s))){if(/\/(e|embed|stream|player|watch)\//.test(m[1]))pushE(m[1]);}
var r3=/"(https?:\/\/[^"\s]+)"/g;
while((m=r3.exec(s))){if(/\/(e|embed|stream|player|watch)\//.test(m[1]))pushE(m[1]);}
}catch(e){}}
try{var of=window.fetch;if(of){window.fetch=function(r,o){
try{pushM(typeof r==='string'?r:(r&&r.url));}catch(e){}
var p=of.apply(this,arguments);
try{p.then(function(resp){try{
var ct=(resp.headers&&resp.headers.get&&resp.headers.get('content-type'))||'';
pushM(resp.url);
if(/(json|text|html|javascript|xml)/i.test(ct)&&resp.clone){resp.clone().text().then(function(t){scanText(t);}).catch(function(){});}
}catch(e){}}).catch(function(){});}catch(e){}
return p;};}}catch(e){}
try{var oo=XMLHttpRequest.prototype.open;var os=XMLHttpRequest.prototype.send;
XMLHttpRequest.prototype.open=function(m,u){try{pushM(u);}catch(e){}return oo.apply(this,arguments);};
XMLHttpRequest.prototype.send=function(b){try{
var x=this;
x.addEventListener('load',function(){try{
var t=null;
if(x.responseType===''||x.responseType==='text')t=x.responseText;
else if(x.responseType==='json'&&x.response)t=JSON.stringify(x.response);
if(t)scanText(t);
}catch(e){}});
}catch(e){}return os.apply(this,arguments);};}catch(e){}
try{document.querySelectorAll('source,video').forEach(function(v){pushM(v.src||v.getAttribute('src'));});}catch(e){}
try{document.querySelectorAll('iframe').forEach(function(f){if(f.src&&f.src.indexOf('about:')!==0)pushE(f.src);});}catch(e){}
})()"""

    /**
     * Generic interaction, run on page finish and on every poll tick:
     * dismiss adblock/notice overlays, tap play affordances, start any
     * <video>, expand "show all servers", and click server entries by
     * class name, data attributes (data-link-id, data-sv-id, data-ep-id… —
     * the shapes AniSuge-style sites use), or short known server-name text.
     * Also harvests current iframe srcs into `__novaEmbeds`.
     */
    private const val CLICK_SCRIPT = """
(function(){
function click(el){try{if(el&&el.click)el.click();}catch(e){}}
try{document.querySelectorAll('.sn-no,.tg-mlater,.btn-close,[aria-label="Close"]').forEach(click);}catch(e){}
try{document.querySelectorAll('button,a,[role="button"],li,div,span').forEach(function(b){
var t=((b.innerText||b.title||'')+'').trim().toLowerCase();
if(t.length<40&&/(not now|later|close|got it|dismiss)/.test(t))click(b);
});}catch(e){}
try{document.querySelectorAll('.player-main.playable,.movie-player,.player-bg,[class*="playable"]').forEach(click);}catch(e){}
try{document.querySelectorAll('.fa-circle-play').forEach(function(i){click(i.closest('button,a,div'));});}catch(e){}
try{document.querySelectorAll('.vjs-big-play-button,[class*="play-btn"],[class*="big-play"],#playbutton,.play-btn').forEach(click);}catch(e){}
try{var v=document.querySelector('video');if(v){v.muted=true;v.play().catch(function(){});}}catch(e){}
try{document.querySelectorAll('button,a,[role="button"],li,div,span').forEach(function(b){
var t=((b.innerText||'')+'').trim().toLowerCase();
if(t.length<60&&/^(server\s*\d+|keepfast|vidfast|vidbuzz|vidsrc|vidapi|vidcore|cinextream|1taptv|111movies|vidrift|embedmaster|embedbandit|vidlink|vidnest|vixsrc|vip|vidstream|vidplay|megaplay|flixcloud|hd[- ]?\d|kiwi|gdrive|megacloud|upcloud|rapidcloud|vizcloud|gogocdn|streamsb|filemoon|streamwish|doodstream)/.test(t))click(b);
});}catch(e){}
try{document.querySelectorAll('div,button,a,li,span').forEach(function(b){
var c=(b.className&&b.className.toString)?b.className.toString():'';
var t=((b.innerText||'')+'').trim();
if(t&&t.length<40&&/(^|[\s_-])server($|[\s_-])/.test(c))click(b);
});}catch(e){}
try{document.querySelectorAll('[data-link-id],[data-sv-id],[data-ep-id],[data-server],[data-embed],[data-source]').forEach(function(b){click(b.closest('button,a,[role="button"],div,li')||b);});}catch(e){}
try{document.querySelectorAll('button,a,div,span').forEach(function(b){
var t=((b.innerText||'')+'').trim().toLowerCase();
if(t.length<40&&(t.indexOf('show all')===0||t.indexOf('view all')===0))click(b);
});}catch(e){}
try{
var E=window.__novaEmbeds||(window.__novaEmbeds=[]);
document.querySelectorAll('iframe').forEach(function(f){
if(f.src&&f.src.indexOf('about:')!==0&&E.indexOf(f.src)<0)E.push(f.src);
});
document.querySelectorAll('select option').forEach(function(o){
var v=o.value||'';if(v.indexOf('http')===0&&E.indexOf(v)<0)E.push(v);
});
}catch(e){}
try{document.querySelectorAll('select').forEach(function(s){
try{
if(s.options&&s.options.length>1){
for(var i=0;i<s.options.length;i++){if(s.options[i].value){s.selectedIndex=i;break;}}
s.dispatchEvent(new Event('input',{bubbles:true}));
s.dispatchEvent(new Event('change',{bubbles:true}));
if(typeof s.onchange==='function')s.onchange(new Event('change'));
}
}catch(e){}});}catch(e){}
try{window.scrollTo(0,Math.floor(document.body?document.body.scrollHeight/2:0));}catch(e){}
try{
var L=window.__novaLinks||(window.__novaLinks=[]);
document.querySelectorAll('a[href]').forEach(function(a){
var h=a.href||'';if(!h||h.indexOf('http')!==0)return;
if(!/\/(watch|movies?|series|serie|anime|episodes?|play|stream|ep[-_]\d+)/i.test(h))return;
if(L.length<24&&L.indexOf(h)<0)L.push(h);
});
}catch(e){}
return true;})()"""

    const val DEFAULT_TIMEOUT_MS = 12_000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(
        context: Context,
        url: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        stopOnFirstMedia: Boolean = true
    ): SniffResult {
        if (WebsiteRules.guardUrl(url) == null) return SniffResult()
        val found = LinkedHashSet<String>()
        val embeds = LinkedHashMap<String, String>()
        val links = LinkedHashSet<String>()
        fun recordEmbed(u: String) {
            if (u.isNotEmpty() && !MEDIA.containsMatchIn(u) && WebsiteRules.guardUrl(u) != null) {
                synchronized(embeds) { embeds.putIfAbsent(WebsiteRules.embedKey(u), u) }
            }
        }
        fun recordLink(u: String) {
            if (u.isNotEmpty() && WebsiteRules.guardUrl(u) != null && !WebsiteRules.isBlockedPath(u)) {
                synchronized(links) { links += u }
            }
        }
        fun result(): SniffResult = synchronized(found) {
            SniffResult(
                found.toList(),
                synchronized(embeds) { embeds.values.toList() },
                synchronized(links) { links.toList() }
            )
        }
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
                        if (hit.isNotEmpty() && WebsiteRules.guardUrl(hit) != null) {
                            if (MEDIA.containsMatchIn(hit)) {
                                synchronized(found) { found += hit }
                            } else if (request?.isForMainFrame == false && EMBED_PATH.containsMatchIn(hit)) {
                                recordEmbed(hit)
                            }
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
                        // Interact the way a user would: overlays, play, servers.
                        view?.evaluateJavascript(CLICK_SCRIPT, null)
                    }
                }
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        val handler = Handler(Looper.getMainLooper())
                        val ticker = object : Runnable {
                            override fun run() {
                                // Poll the JS-hook capture lists and merge.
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
                                runCatching {
                                    view.evaluateJavascript("JSON.stringify(window.__novaEmbeds||[])") { raw ->
                                        runCatching {
                                            val arr = JSONArray(raw)
                                            for (i in 0 until arr.length()) {
                                                recordEmbed(arr.optString(i))
                                            }
                                        }
                                    }
                                }
                                runCatching {
                                    view.evaluateJavascript("JSON.stringify(window.__novaLinks||[])") { raw ->
                                        runCatching {
                                            val arr = JSONArray(raw)
                                            for (i in 0 until arr.length()) recordLink(arr.optString(i))
                                        }
                                    }
                                }
                                // Keep interacting: sites render server lists
                                // and players asynchronously.
                                runCatching { view.evaluateJavascript(CLICK_SCRIPT, null) }
                                val hit = synchronized(found) { found.any { it.contains(".m3u8") } }
                                if (hit && stopOnFirstMedia) {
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
                result()
            } catch (e: Exception) {
                runCatching { android.util.Log.w("NovaFinder", "sniff crashed for $url", e) }
                result()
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
