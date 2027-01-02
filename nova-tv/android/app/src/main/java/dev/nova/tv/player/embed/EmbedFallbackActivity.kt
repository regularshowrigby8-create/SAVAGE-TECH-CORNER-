package dev.nova.tv.player.embed

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.nova.tv.finder.website.SniffMediaFilter
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardened HTTPS-only WebView embed fallback player for session-bound or
 * WASM/JS aggregators (ZeroPlay `BrowserPlayerActivity` + DarkFlix-TV
 * `EmbeddedWebPlayer` pattern).
 *
 * Completely separate from `dev.nova.addon.player.AddonPlayerActivity`.
 * - Preserves the device's native WebView User-Agent (no Sec-CH-UA mismatch).
 * - Accepts third-party cookies for nested player iframes.
 * - Never intercepts `/cdn-cgi/` or `recaptcha` challenge flows.
 * - Blocks ad/tracker/webcam hosts via [SniffMediaFilter].
 * - Recovers cleanly from renderer crashes (`onRenderProcessGone`).
 */
class EmbedFallbackActivity : Activity() {

    private var webView: WebView? = null
    private var statusView: TextView? = null
    private var nativeBtn: Button? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private val failed = AtomicBoolean(false)
    @Volatile private var capturedMediaUrl: String? = null
    @Volatile private var capturedHeaders: HashMap<String, String> = HashMap()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val embedUrl = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Web Embed" }
        val serverName = intent.getStringExtra(EXTRA_SERVER).orEmpty()

        if (!embedUrl.startsWith("https://")) {
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0A14"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#161024"))
            setPadding(16, 8, 16, 8)
        }

        val backBtn = Button(this).apply {
            text = "Back"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#211735"))
            setOnClickListener { finish() }
        }
        val reloadBtn = Button(this).apply {
            text = "Reload"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#9B5CFF"))
            setOnClickListener {
                failed.set(false)
                statusView?.text = "Reloading $title…"
                webView?.reload()
            }
        }
        val nativeUpgradeBtn = Button(this).apply {
            text = "Native HD"
            visibility = View.GONE
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#E63946"))
            setOnClickListener {
                val url = capturedMediaUrl ?: return@setOnClickListener
                val result = Intent().apply {
                    putExtra(EXTRA_CAPTURED_URL, url)
                    putExtra(EXTRA_CAPTURED_REFERER, embedUrl)
                    putExtra(EXTRA_CAPTURED_HEADERS, capturedHeaders)
                }
                setResult(RESULT_OK, result)
                finish()
            }
        }
        nativeBtn = nativeUpgradeBtn
        val status = TextView(this).apply {
            text = if (serverName.isNotBlank()) "$title · $serverName (Embed)" else "$title (Embed)"
            setTextColor(Color.parseColor("#F5F7FA"))
            textSize = 13f
            setPadding(20, 0, 16, 0)
            maxLines = 1
        }
        statusView = status
        bar.addView(backBtn)
        bar.addView(reloadBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = 12 })
        bar.addView(nativeUpgradeBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = 12 })
        bar.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))

        val container = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(container, LinearLayout.LayoutParams(-1, 0, 1f))

        val wv = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                loadWithOverviewMode = true
                useWideViewPort = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                // Do NOT override userAgentString (CloudStream parity: avoids Sec-CH-UA mismatch).
            }
            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) return
                    customView?.let { container.removeView(it) }
                    customView = view
                    customCallback = callback
                    bar.visibility = View.GONE
                    container.addView(view, FrameLayout.LayoutParams(-1, -1))
                }

                override fun onHideCustomView() {
                    customView?.let { container.removeView(it) }
                    customView = null
                    customCallback?.onCustomViewHidden()
                    customCallback = null
                    bar.visibility = View.VISIBLE
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    return !SniffMediaFilter.isAllowedNavigation(embedUrl, target)
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val u = request?.url?.toString().orEmpty()
                    if ("/cdn-cgi/" in u || "recaptcha" in u) {
                        return super.shouldInterceptRequest(view, request)
                    }
                    if (SniffMediaFilter.isBlockedAdOrTracker(u)) {
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                    // Optional backup-to-native upgrade chip (DarkFlix-TV StreamCapture parity):
                    // when the embed player loads a playable HLS/MP4 stream, surface "Native HD"
                    // so the viewer can jump right back into ExoPlayer with captured headers/cookies.
                    if (capturedMediaUrl == null && isLikelyStreamUrl(u)) {
                        capturedMediaUrl = u
                        val cookie = runCatching { CookieManager.getInstance().getCookie(u) }.getOrNull().orEmpty()
                        val origin = runCatching {
                            val uri = java.net.URI(embedUrl)
                            if (uri.scheme != null && uri.host != null) "${uri.scheme}://${uri.host}" else ""
                        }.getOrDefault("")
                        val hdrs = HashMap<String, String>()
                        hdrs["Referer"] = embedUrl
                        if (origin.isNotBlank()) hdrs["Origin"] = origin
                        request?.requestHeaders?.get("User-Agent")?.takeIf { it.isNotBlank() }?.let { hdrs["User-Agent"] = it }
                        if (cookie.isNotBlank()) hdrs["Cookie"] = cookie
                        capturedHeaders = hdrs
                        runOnUiThread {
                            nativeBtn?.visibility = View.VISIBLE
                            statusView?.text = "$title · Native HD stream detected"
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    runCatching { CookieManager.getInstance().flush() }
                    if (failed.get()) return
                    // Detect splash/landing pages like Vidzee root ("Use the embed routes to load content.")
                    // instead of falsely displaying "Ready".
                    val path = runCatching { android.net.Uri.parse(url.orEmpty()).path.orEmpty() }.getOrDefault("")
                    if (path.isBlank() || path == "/") {
                        view?.evaluateJavascript(
                            "(function(){var t=(document.body&&document.body.innerText||'').toLowerCase();" +
                                "var hasMedia=document.querySelectorAll('video,iframe').length>0;" +
                                "if(!hasMedia&&(t.indexOf('use the embed routes')>=0||t.indexOf('embed-ready movie and tv player')>=0))return 'SPLASH';" +
                                "return hasMedia?'MEDIA':'PAGE';})()"
                        ) { res ->
                            runOnUiThread {
                                if (res != null && res.contains("SPLASH")) {
                                    failed.set(true)
                                    statusView?.text = "Splash page (no video route) — tap Back and try another server"
                                } else {
                                    statusView?.text = "$title · Ready (use player controls for quality & subtitles)"
                                }
                            }
                        }
                    } else {
                        statusView?.text = "$title · Ready (use player controls for quality & subtitles)"
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    failed.set(true)
                    statusView?.text = "Renderer stopped — tap Reload or Back."
                    container.removeView(view)
                    runCatching { view?.destroy() }
                    webView = null
                    return true
                }
            }
        }
        webView = wv
        container.addView(wv, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        wv.loadUrl(embedUrl)
        wv.requestFocus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            customCallback?.onCustomViewHidden()
            customView = null
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        runCatching {
            webView?.let { wv ->
                wv.onPause()
                wv.loadUrl("about:blank")
                wv.stopLoading()
                wv.destroy()
            }
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "extra_embed_url"
        const val EXTRA_TITLE = "extra_embed_title"
        const val EXTRA_SERVER = "extra_embed_server"
        const val EXTRA_CAPTURED_URL = "extra_captured_url"
        const val EXTRA_CAPTURED_REFERER = "extra_captured_referer"
        const val EXTRA_CAPTURED_HEADERS = "extra_captured_headers"

        internal fun isLikelyStreamUrl(url: String): Boolean {
            if (!url.startsWith("https://", ignoreCase = true)) return false
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            if (path.endsWith(".m3u8") || path.endsWith(".mpd") || path.endsWith(".mp4")) return true
            return false
        }

        fun launch(context: Context, embedUrl: String, title: String, serverName: String = "") {
            val intent = Intent(context, EmbedFallbackActivity::class.java).apply {
                putExtra(EXTRA_URL, embedUrl)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SERVER, serverName)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
