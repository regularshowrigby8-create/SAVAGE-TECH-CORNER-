package dev.nova.finder.server

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.View
import android.webkit.WebView
import android.webkit.WebSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

class WebDriver(private val ctx: Context, private val transport: Transport) {

    @Volatile private var thread: HandlerThread? = null
    @Volatile private var handler: Handler? = null

    private fun looper(): Handler {
        val h = handler
        if (h != null && h.looper.thread.isAlive) return h
        synchronized(this) {
            val t = thread ?: HandlerThread("nova-driver").also { it.start(); thread = it }
            val nh = Handler(t.looper)
            handler = nh
            return nh
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun build(): WebView = WebView(ctx).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.userAgentString = Http.MOBILE_UA
        // https watch page + http stream is the common case and is blocked by default
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.databaseEnabled = true
        // players open the stream with window.open; without this the click goes nowhere
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        // images are the bulk of net= traffic and never carry a stream
        settings.blockNetworkImage = true
        settings.loadsImagesAutomatically = false
        setInitialScale(100)
        overScrollMode = View.OVER_SCROLL_NEVER
        measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, 360, 640)
    }

    /** Walks one watch page and returns everything the sniffer caught. */
    fun walk(
        url: String,
        startRung: Int,
        deadline: Long,
        bind: (WebView) -> StreamSniffer,
    ): List<RawCandidate> {
        if (startRung >= 2) return walkPlain(url, startRung)
        return runCatching { walkWebView(url, deadline, bind) }.getOrElse { emptyList() }
    }

    private fun walkWebView(url: String, deadline: Long, bind: (WebView) -> StreamSniffer): List<RawCandidate> {
        val ref = AtomicReference<StreamSniffer?>(null)
        val latch = CountDownLatch(1)
        var view: WebView? = null

        looper().post {
            val wv = build()
            view = wv
            val client = bind(wv).also { ref.set(it) }
            client.onSettled = { latch.countDown() }
            wv.loadUrl(url)
        }
        val sniffer = ref.get() ?: run {
            Thread.sleep(400); ref.get()
        } ?: return emptyList()

        val attempts = AtomicInteger(0)
        while (latch.count > 0 && SystemClock.elapsedRealtime() < deadline && attempts.get() < 3) {
            Thread.sleep(Random.nextLong(1_200, 2_500))
            if (sniffer.done() && latch.count > 0) { latch.countDown(); break }
            if (!sniffer.done()) {
                attempts.incrementAndGet()
                val clicked = clickLadder(view)
                if (!clicked) {
                    val frame = iframeSrc(view)
                    if (frame != null) looper().post { view?.loadUrl(frame) }
                }
            }
        }

        val out = sniffer.drain()
        looper().post { view?.apply { stopLoading(); loadUrl("about:blank"); destroy() } }
        if (out.isNotEmpty()) transport.succeeded(url.substringAfter("://").substringBefore('/'), 0)
        return out
    }

    /** Rungs 2 and 3: no engine, just bytes and the Wayback fallback. */
    private fun walkPlain(url: String, rung: Int): List<RawCandidate> {
        val host = url.substringAfter("://").substringBefore('/')
        val html = when (rung) {
            2 -> transport.text(url) ?: return emptyList()
            3 -> transport.viaWayback(url) ?: return emptyList()
            else -> transport.viaSolver(url) ?: return emptyList()
        }
        return StreamSniffer.scrapeStatic(html, url).also { transport.succeeded(host, rung) }
    }

    private fun clickLadder(view: WebView?): Boolean {
        view ?: return false
        val latch = CountDownLatch(1)
        var hit = false
        val script = """
            (function(){
              const sels=['[id*="consent" i]','[class*="consent" i]','[aria-label*="accept" i]',
                          '[class*="play" i]','[id*="play" i]','[data-server]','.server',
                          '[class*="server" i]','[class*="episode" i]','.watch','[role="tab"]'];
              for(const s of sels){
                const el=[...document.querySelectorAll(s)].find(e=>e.offsetParent);
                if(el){el.click();return s}
              }
              return '';
            })();
        """.trimIndent()
        looper().post { view.evaluateJavascript(script) { r -> hit = r.trim('"').isNotEmpty(); latch.countDown() } }
        latch.await(3, TimeUnit.SECONDS)
        return hit
    }

    private fun iframeSrc(view: WebView?): String? {
        view ?: return null
        val latch = CountDownLatch(1)
        var src: String? = null
        looper().post {
            view.evaluateJavascript(
                "([...document.querySelectorAll('iframe')].find(i=>i.src&&!/ads|banner/.test(i.src))||{}).src||''"
            ) { r -> src = r.trim('"').takeIf { it.length > 8 }; latch.countDown() }
        }
        latch.await(3, TimeUnit.SECONDS)
        return src
    }
}
