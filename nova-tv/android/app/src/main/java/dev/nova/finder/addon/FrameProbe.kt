package dev.nova.finder.addon

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class FrameProbe(private val ctx: Context) {

    private val main = Handler(Looper.getMainLooper())

    fun open(frameUrl: String, headers: Map<String, String>): RawCandidate? {
        val latch = CountDownLatch(1)
        val found = AtomicReference<RawCandidate?>(null)

        main.post {
            @SuppressLint("SetJavaScriptEnabled")
            val view = WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.blockNetworkImage = true
                settings.userAgentString = UA
                measure(
                    View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                layout(0, 0, 360, 640)
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        v: WebView?, r: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val u = r?.url?.toString() ?: return null
                        if (!u.contains(".m3u8") && !u.contains(".mpd")) return null
                        val host = u.substringAfter("://").substringBefore('/')
                        found.compareAndSet(
                            null,
                            RawCandidate(
                                u, RawCandidate.Kind.HLS,
                                headers + mapOf("Referer" to frameUrl, "Origin" to "https://$host"),
                                frameUrl, frameUrl,
                            ),
                        )
                        latch.countDown()
                        return null
                    }

                    override fun onPageFinished(v: WebView?, url: String?) {
                        v?.evaluateJavascript(CLICK, null)
                    }
                }
                loadUrl(frameUrl)
            }
            main.postDelayed({ if (latch.count > 0) view?.evaluateJavascript(CLICK, null) }, 2_500)
            main.postDelayed({ latch.countDown() }, 9_000)
            Thread {
                runCatching { latch.await(10, TimeUnit.SECONDS) }
                main.post { runCatching { view.destroy() } }
            }.start()
        }

        runCatching { latch.await(11, TimeUnit.SECONDS) }
        return found.get()
    }

    private companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/151.0.0.0 Mobile Safari/537.36"
        const val CLICK = "(function(){const s=['[class*=play i]','[id*=play i]','button','video'];" +
            "for(const q of s){const e=[...document.querySelectorAll(q)].find(x=>x.offsetParent);" +
            "if(e){e.click();return}}})()"
    }
}
