package dev.nova.tv.ui.player

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.nova.tv.finder.website.WebsiteRules

/**
 * Plays a streaming site's own watch page intact, in a WebView. This is
 * the last-resort source kind (bingeGroup "webpage:<host>"): used when a
 * title matched a site but no direct media could be extracted from it,
 * so the site's player runs exactly as it would in a browser.
 */
class WebPlayerActivity : Activity() {

    private var webView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url").orEmpty()
        val referer = intent.getStringExtra("referer")
        val web = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = WebsiteRules.BROWSER_UA
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                    // Best effort: nudge an HTML5 player already in the DOM;
                    // sites needing a real tap simply keep their own button.
                    view?.evaluateJavascript("try{var v=document.querySelector('video');if(v){v.play();}}catch(e){}", null)
                }
            }
            webChromeClient = WebChromeClient()
        }
        webView = web
        setContentView(web)
        val headers = mutableMapOf<String, String>()
        referer?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
        web.loadUrl(url, headers)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val web = webView
        if (web != null && web.canGoBack()) web.goBack() else finish()
    }

    override fun onDestroy() {
        webView?.destroy()
        webView = null
        super.onDestroy()
    }
}
