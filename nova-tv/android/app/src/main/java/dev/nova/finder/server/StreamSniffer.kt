package dev.nova.finder.server

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

data class RawCandidate(
    val url: String,
    val kind: Kind,
    val replay: Map<String, String>,
    val page: String,
    val origin: String,
    /** Populated only by the static rungs, consumed by the unpacker. */
    val rawHtml: String? = null,
) {
    enum class Kind { HLS, DASH, MP4, WEBM }
}

class StreamSniffer {

    private val sink = java.util.Collections.synchronizedList(mutableListOf<RawCandidate>())
    private val finished = AtomicBoolean(false)
    var onSettled: (() -> Unit)? = null

    fun done() = finished.get()
    fun drain(): List<RawCandidate> = synchronized(sink) { sink.toList().also { sink.clear() } }

    fun attach(view: WebView, page: String): StreamSniffer {
        view.addJavascriptInterface(Bridge(page), "NovaBridge")
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView?, req: WebResourceRequest?): WebResourceResponse? {
                val r = req ?: return null
                val url = r.url?.toString()?.trim().orEmpty()
                if (!url.startsWith("http") || finished.get()) return null
                if (JUNK.containsMatchIn(url.lowercase())) return null

                val h = r.requestHeaders.orEmpty()
                val dest = h["Sec-Fetch-Dest"].orEmpty().lowercase()
                val accept = h["Accept"].orEmpty()

                val kind = kindOf(url, accept) ?: if (dest == "video" || dest == "audio") {
                    RawCandidate.Kind.MP4
                } else return null

                val o = Uri.parse(url)
                val replay = LinkedHashMap<String, String>().apply {
                    put("Referer", page)
                    put("Origin", "${o.scheme}://${o.authority}")
                    h["User-Agent"]?.let { put("User-Agent", it) }
                    h["Cookie"]?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
                    CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
                }
                offer(RawCandidate(url, kind, replay, page, "${o.scheme}://${o.authority}"))
                return null // never rewrite the body, let it play
            }

            override fun onPageFinished(v: WebView?, url: String?) {
                v ?: return
                v.evaluateJavascript(BLOB_HOOK, null)
                v.evaluateJavascript("(function(){const s=document.documentElement.innerHTML;" +
                    "if(s.length<NovaBridge.max) NovaBridge.limit()})()", null)
            }
        }
        return this
    }

    private fun offer(c: RawCandidate) {
        synchronized(sink) {
            if (sink.none { it.url == c.url }) sink += c
        }
        if (c.kind == RawCandidate.Kind.HLS || c.kind == RawCandidate.Kind.DASH || sink.size >= 3) {
            if (finished.compareAndSet(false, true)) onSettled?.invoke()
        }
    }

    private fun kindOf(url: String, accept: String?): RawCandidate.Kind? {
        val u = url.lowercase()
        return when {
            u.contains(".m3u8") || u.contains("format=m3u8") || u.contains("type=m3u8") -> RawCandidate.Kind.HLS
            u.contains(".mpd") || u.contains("format=dash") -> RawCandidate.Kind.DASH
            accept?.contains("mpegurl", true) == true -> RawCandidate.Kind.HLS
            u.contains(".webm") -> RawCandidate.Kind.WEBM
            u.contains(".mp4") && !u.contains(".gif") -> RawCandidate.Kind.MP4
            else -> null
        }
    }

    /** Dean-Edwards packer, `atob`, and quoted-assignment scraping. */
    fun unpack(c: RawCandidate): List<RawCandidate> {
        val html = c.rawHtml ?: return listOf(c)
        val out = mutableListOf(c)
        for (packed in PACKED.findAll(html)) {
            deanEdwards(packed.value)?.let { body ->
                extract(body, c).forEach { out += it }
            }
        }
        for (ab in AT_OB.findAll(html)) {
            val decoded = runCatching {
                String(Base64.decode(ab.groupValues[1], Base64.DEFAULT))
            }.getOrNull() ?: continue
            extract(decoded, c).forEach { out += it }
        }
        return out.distinctBy { it.url }
    }

    private fun extract(text: String, parent: RawCandidate): List<RawCandidate> =
        QUOTED.findAll(text).mapNotNull { m ->
            var u = m.groupValues[1].trim()
            if (u.startsWith("//")) u = "https:$u"
            if (!u.startsWith("http")) return@mapNotNull null
            val kind = kindOf(u, null) ?: return@mapNotNull null
            RawCandidate(u, kind, parent.replay, parent.page, parent.origin)
        }.toList()

    private fun deanEdwards(src: String): String? = runCatching {
        val syms = Regex("""\}\s*\(\s*'([^']*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'([^']*)'""")
            .find(src) ?: return null
        val payload = syms.groupValues[1]
        val base = syms.groupValues[2].toInt()
        val count = syms.groupValues[3].toInt()
        val words = syms.groupValues[4].split('|')

        fun indexOf(c: Int): String {
            val n = if (c < base) c else c / base
            return if (c < base) c.toString(36) else
                indexOf(n) + (if (c % base > 35) "+" else (c % base).toString(36))
        }

        val map = HashMap<String, String>()
        for (i in 0 until count) map[indexOf(i)] = words.getOrElse(i) { indexOf(i) }

        Regex("""\b[0-9a-z+]{1,4}\b""").replace(payload) { m ->
            map[m.value] ?: m.value
        }.replace("\\'", "'")
    }.getOrNull()

    inner class Bridge(private val page: String) {
        @android.webkit.JavascriptInterface
        fun push(u: String) {
            if (!u.startsWith("http") && !u.startsWith("blob:")) return
            val url = if (u.startsWith("blob:")) page else u
            val kind = kindOf(url, null) ?: return
            val origin = "https://" + page.substringAfter("://").substringBefore('/')
            offer(RawCandidate(url, kind, mapOf("Referer" to page, "Origin" to origin), page, origin))
        }

        @android.webkit.JavascriptInterface
        fun limit() { offer(RawCandidate("", RawCandidate.Kind.MP4, emptyMap(), page, page)) }

        /** Read from JS as `NovaBridge.max`; without it the cap test compares against undefined. */
        @get:android.webkit.JavascriptInterface
        val max: Int = MAX_STATIC
    }

    companion object {
        const val MAX_STATIC = 4

        val JUNK = Regex("(ad|banner|pixel|beacon|doubleclick|prebid|vast|analytics|/t\\.gif)")

        val PACKED = Regex("""eval\(function\(p,a,c,k,e,[dr]\)\{[\s\S]{0,20000}?\}\('[\s\S]{0,40000}?'\)\)""")
        val AT_OB = Regex("""atob\(\s*['"]([A-Za-z0-9+/=]{40,})['"]\s*\)""")
        val QUOTED = Regex("""["']((?:https?:)?//[^"'\\\s<>]{12,400}?\.(?:m3u8|mpd)(?:\?[^"'\\\s<>]*)?)["']""")

        const val BLOB_HOOK = """
            (function(){
              if(window.__nova)return; window.__nova=1;
              const send=u=>{try{NovaBridge.push(u)}catch(e){}};
              const XO=XMLHttpRequest.prototype.open;
              XMLHttpRequest.prototype.open=function(m,u){if(/\.m3u8|\.mpd/.test(u))send(u);return XO.apply(this,arguments)};
              const RT=XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.send=function(){this.addEventListener('load',function(){
                if(typeof this.responseText==='string'&&/EXTM3U|\.m3u8/.test(this.responseText))send(this.responseURL||'')});
                return RT.apply(this,arguments)};
              const FT=window.fetch;
              window.fetch=function(i){const u=typeof i==='string'?i:i&&i.url;
                if(u&&/\.m3u8|\.mpd/.test(u))send(u);
                return FT.apply(this,arguments).then(r=>{const c=r.clone();
                  c.text().then(t=>{if(/EXTM3U/.test(t))send(r.url)}).catch(()=>{});return r})};
              new MutationObserver(ms=>ms.forEach(m=>m.addedNodes.forEach(n=>{
                if(n.tagName==='VIDEO'&&n.src)send(n.src);
                if(n.tagName==='SOURCE'&&n.src)send(n.src);
                if(n.tagName==='SCRIPT'&&n.textContent)send(n.textContent);
              }))).observe(document,{childList:true,subtree:true});
            })();
        """

        /** Static scrape for rungs 2 and 3 where no engine runs. */
        fun scrapeStatic(html: String, page: String): List<RawCandidate> {
            val out = mutableListOf<RawCandidate>()
            QUOTED.findAll(html).forEach { m ->
                var u = m.groupValues[1]
                if (u.startsWith("//")) u = "https:$u"
                val kind = when {
                    u.contains(".m3u8") -> RawCandidate.Kind.HLS
                    u.contains(".mpd") -> RawCandidate.Kind.DASH
                    else -> return@forEach
                }
                out += RawCandidate(u, kind, mapOf("Referer" to page), page, page)
            }
            Regex("""<source[^>]+src=["']([^"']+)["']""").findAll(html).forEach { m ->
                out += RawCandidate(m.groupValues[1], RawCandidate.Kind.MP4, mapOf("Referer" to page), page, page)
            }
            return out.distinctBy { it.url }
        }
    }
}
