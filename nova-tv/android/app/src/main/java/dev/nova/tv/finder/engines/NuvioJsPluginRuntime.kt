package dev.nova.tv.finder.engines

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Sandboxed Android WebView JavaScript runner for Nuvio-compatible
 * `getStreams(tmdbId, mediaType, season, episode)` provider modules.
 *
 * Strictly direct-server only:
 *   - ZERO Stremio addons, ZERO torrents, ZERO magnet/infohash/debrid/P2P URLs.
 *   - Only executes HTTPS `.js` provider scripts belonging to user-added
 *     manifest repositories in [SourceRegistryEngine].
 *   - No file/content/DOM/DB/cookie access inside the sandboxed WebView.
 *   - All direct WebView network calls are blocked; HTTP goes exclusively
 *     through a guarded HTTPS-only Kotlin `novaFetch` bridge with strict
 *     private-IP rejection, 2 MB response cap, and 15 s request timeout.
 *   - Every returned stream URL is later re-validated by [StreamValidatorEngine].
 */
class NuvioJsPluginRuntime(
    private val context: Context? = null,
    private val http: HttpClient? = null,
    private val scriptCache: ScriptCache = InMemoryScriptCache(),
    private val maxConcurrent: Int = 4,
    private val pluginTimeoutMs: Long = 10_000L
) {
    @Serializable
    data class CachedScript(
        val url: String,
        val sha256: String,
        val code: String,
        val fetchedAtMs: Long
    )

    interface ScriptCache {
        fun get(url: String): CachedScript?
        fun put(script: CachedScript)
        fun clear()
    }

    class InMemoryScriptCache : ScriptCache {
        private val map = ConcurrentHashMap<String, CachedScript>()
        override fun get(url: String): CachedScript? = map[url]
        override fun put(script: CachedScript) { map[script.url] = script }
        override fun clear() { map.clear() }
    }

    class FileScriptCache(private val dir: File) : ScriptCache {
        private val json = Json { ignoreUnknownKeys = true }
        private fun fileFor(url: String): File = File(dir, "${sha256Hex(url).take(24)}.json")
        override fun get(url: String): CachedScript? = runCatching {
            val f = fileFor(url)
            if (!f.exists()) null else json.decodeFromString<CachedScript>(f.readText())
        }.getOrNull()
        override fun put(script: CachedScript) {
            runCatching {
                dir.mkdirs()
                val f = fileFor(script.url)
                val tmp = File(dir, "${f.name}.tmp")
                tmp.writeText(json.encodeToString(script))
                if (!tmp.renameTo(f)) {
                    f.writeText(json.encodeToString(script))
                    tmp.delete()
                }
            }
        }
        override fun clear() {
            runCatching { dir.listFiles()?.forEach { it.delete() } }
        }
    }

    private val semaphore = Semaphore(maxConcurrent.coerceIn(1, 6))
    private val bridgePool = Executors.newCachedThreadPool()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val okClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Fetches (with cache) and executes a single Nuvio-compatible JS provider
     * inside an isolated WebView sandbox. Returns normalized Nova [Stream]s.
     */
    suspend fun runProvider(
        entry: ServerPoolEngine.Entry,
        tmdbId: Long,
        isSeries: Boolean,
        season: Int,
        episode: Int,
        tmdbApiKey: String = ""
    ): List<Stream> {
        val ctx = context ?: return emptyList()
        val scriptUrl = entry.homeUrl.trim()
        if (!isAllowedScriptUrl(scriptUrl)) return emptyList()
        if (tmdbId <= 0L) return emptyList()

        return semaphore.withPermit {
            val script = fetchScript(scriptUrl) ?: return@withPermit emptyList()
            val mediaType = if (isSeries) "tv" else "movie"
            val sArg = if (isSeries) season.coerceAtLeast(1).toString() else "null"
            val eArg = if (isSeries) episode.coerceAtLeast(1).toString() else "null"
            val rawResult = withTimeoutOrNull(pluginTimeoutMs) {
                executeInSandbox(ctx, entry.id, script.code, tmdbId.toString(), mediaType, sArg, eArg, tmdbApiKey)
            }
            if (rawResult.isNullOrBlank()) return@withPermit emptyList()
            val streams = parsePluginStreams(rawResult, entry.id, entry.name)
            DiagTrace.log("JSPLUGIN", "ran ${entry.id} -> ${streams.size} raw stream(s)")
            streams
        }
    }

    private suspend fun fetchScript(url: String): CachedScript? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = scriptCache.get(url)
        if (cached != null && now - cached.fetchedAtMs < SCRIPT_TTL_MS && cached.code.isNotBlank()) {
            return@withContext cached
        }
        val client = http ?: return@withContext cached
        val code = runCatching {
            client.get(url, attempts = 1, limitBytes = MAX_SCRIPT_BYTES)
        }.getOrNull()
        if (code.isNullOrBlank() || code.length.toLong() > MAX_SCRIPT_BYTES) {
            return@withContext cached
        }
        val updated = CachedScript(url = url, sha256 = sha256Hex(code), code = code, fetchedAtMs = now)
        scriptCache.put(updated)
        updated
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private suspend fun executeInSandbox(
        ctx: Context,
        providerId: String,
        scriptCode: String,
        tmdbId: String,
        mediaType: String,
        seasonExpr: String,
        episodeExpr: String,
        tmdbApiKey: String
    ): String? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            val webView = try {
                WebView(ctx.applicationContext)
            } catch (e: Exception) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }

            fun finish(result: String?) {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post {
                    runCatching {
                        webView.stopLoading()
                        webView.removeJavascriptInterface("NovaBridge")
                        webView.loadUrl("about:blank")
                        webView.destroy()
                    }
                }
                if (cont.isActive) cont.resume(result)
            }

            cont.invokeOnCancellation { finish(null) }

            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
            }
            webView.settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                javaScriptCanOpenWindowsAutomatically = false
                domStorageEnabled = false
                @Suppress("DEPRECATION")
                databaseEnabled = false
                cacheMode = WebSettings.LOAD_NO_CACHE
                blockNetworkImage = true
                blockNetworkLoads = true
                userAgentString = SF_BROWSER_UA
            }

            webView.webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(msg: android.webkit.ConsoleMessage?): Boolean {
                    val m = msg?.message().orEmpty()
                    if (m.isNotBlank()) {
                        DiagTrace.log("JSPLUGIN", "$providerId [console:${msg?.messageLevel()}]: ${m.take(180)}")
                        if (msg?.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR &&
                            (m.contains("SyntaxError") || m.contains("ReferenceError"))
                        ) {
                            finish("[]")
                        }
                    }
                    return true
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
            }

            val bridge = object {
                @JavascriptInterface
                fun done(jsonPayload: String?) {
                    finish(jsonPayload)
                }

                @JavascriptInterface
                fun log(msg: String?) {
                    if (!msg.isNullOrBlank()) {
                        DiagTrace.log("JSPLUGIN", "$providerId: ${msg.take(180)}")
                    }
                }

                @JavascriptInterface
                fun fetchAsync(reqId: String, url: String, method: String, headersJson: String, bodyStr: String) {
                    bridgePool.execute {
                        val responseJson = performGuardedFetch(url, method, headersJson, bodyStr)
                        val b64 = Base64.encodeToString(responseJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                        mainHandler.post {
                            if (!finished.get()) {
                                webView.evaluateJavascript("window.__novaOnFetch('$reqId','$b64');", null)
                            }
                        }
                    }
                }
            }
            webView.addJavascriptInterface(bridge, "NovaBridge")

            val html = buildHarnessHtml(scriptCode, tmdbId, mediaType, seasonExpr, episodeExpr, tmdbApiKey)
            webView.loadDataWithBaseURL("https://nova.sandbox.invalid/", html, "text/html", "UTF-8", null)
        }
    }

    private fun performGuardedFetch(
        rawUrl: String,
        method: String,
        headersJson: String,
        bodyStr: String
    ): String {
        val url = rawUrl.trim()
        if (!SourceRegistryEngine.isAllowedRegistryUrl(url) || SourceRegistryEngine.isAddonOrTorrent(url)) {
            return fetchErrorJson("blocked URL")
        }
        return try {
            val reqBuilder = Request.Builder().url(url)
            val parsedHeaders = runCatching {
                Json.parseToJsonElement(headersJson).jsonObject
            }.getOrNull()
            var hasUa = false
            parsedHeaders?.forEach { (k, v) ->
                val valStr = v.jsonPrimitive.contentOrNull ?: return@forEach
                if (k.equals("host", true) || k.equals("content-length", true)) return@forEach
                if (k.equals("user-agent", true)) hasUa = true
                reqBuilder.header(k, valStr)
            }
            if (!hasUa) reqBuilder.header("User-Agent", SF_BROWSER_UA)

            val verb = method.uppercase().ifBlank { "GET" }
            when (verb) {
                "POST", "PUT", "PATCH" -> {
                    val ct = parsedHeaders?.entries
                        ?.firstOrNull { it.key.equals("content-type", true) }
                        ?.value?.jsonPrimitive?.contentOrNull
                        ?: "application/x-www-form-urlencoded"
                    reqBuilder.method(verb, bodyStr.toRequestBody(ct.toMediaTypeOrNull()))
                }
                "HEAD" -> reqBuilder.head()
                else -> reqBuilder.get()
            }

            okClient.newCall(reqBuilder.build()).execute().use { resp ->
                val bytes = resp.body?.source()?.let { src ->
                    src.request(MAX_FETCH_BYTES + 1)
                    val avail = src.buffer.size.coerceAtMost(MAX_FETCH_BYTES)
                    src.buffer.readByteArray(avail)
                } ?: ByteArray(0)
                val outHeaders = mutableMapOf<String, String>()
                resp.headers.names().forEach { name ->
                    outHeaders[name.lowercase()] = resp.header(name).orEmpty()
                }
                Json.encodeToString(
                    JsonObject(
                        mapOf(
                            "ok" to JsonPrimitive(resp.isSuccessful),
                            "status" to JsonPrimitive(resp.code),
                            "url" to JsonPrimitive(resp.request.url.toString()),
                            "body" to JsonPrimitive(String(bytes, Charsets.UTF_8)),
                            "headers" to JsonObject(outHeaders.mapValues { JsonPrimitive(it.value) })
                        )
                    )
                )
            }
        } catch (e: Exception) {
            fetchErrorJson(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fetchErrorJson(msg: String): String =
        Json.encodeToString(
            JsonObject(
                mapOf(
                    "ok" to JsonPrimitive(false),
                    "status" to JsonPrimitive(0),
                    "error" to JsonPrimitive(msg.take(200)),
                    "body" to JsonPrimitive(""),
                    "headers" to JsonObject(emptyMap())
                )
            )
        )

    companion object {
        const val MAX_SCRIPT_BYTES = 1L * 1024 * 1024
        const val MAX_FETCH_BYTES = 2L * 1024 * 1024
        const val SCRIPT_TTL_MS = 6L * 60 * 60 * 1000L

        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

        /** Strictly allows only public HTTPS `.js` direct-server provider URLs. */
        fun isAllowedScriptUrl(url: String): Boolean {
            val clean = url.trim()
            if (!SourceRegistryEngine.isAllowedRegistryUrl(clean)) return false
            if (SourceRegistryEngine.isAddonOrTorrent(clean)) return false
            val path = clean.substringBefore('?').substringBefore('#').lowercase()
            return path.endsWith(".js")
        }

        fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        /**
         * Parses the JSON array returned by a Nuvio provider's `getStreams(...)`
         * into Nova [Stream]s, stripping any torrent/magnet/debrid/addon URLs.
         */
        fun parsePluginStreams(rawJson: String, providerId: String, providerName: String): List<Stream> {
            val arr = runCatching { jsonParser.parseToJsonElement(rawJson) as? JsonArray }.getOrNull()
                ?: return emptyList()
            val out = ArrayList<Stream>(arr.size)
            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                val url = (obj["url"]?.jsonPrimitive?.contentOrNull).orEmpty().trim()
                if (url.isBlank()) continue
                val lowUrl = url.lowercase()
                if (!(lowUrl.startsWith("https://") || lowUrl.startsWith("http://"))) continue
                if (SourceRegistryEngine.isAddonOrTorrent(url)) continue
                val name = (obj["name"]?.jsonPrimitive?.contentOrNull).orEmpty().ifBlank { providerName }
                val title = (obj["title"]?.jsonPrimitive?.contentOrNull).orEmpty()
                val quality = (obj["quality"]?.jsonPrimitive?.contentOrNull).orEmpty()
                val hdrMap = LinkedHashMap<String, String>()
                (obj["headers"] as? JsonObject)?.forEach { (k, v) ->
                    val vv = runCatching { v.jsonPrimitive.contentOrNull }.getOrNull()
                    if (!vv.isNullOrBlank()) hdrMap[k] = vv
                }
                val label = listOf(name, quality, title).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                out.add(
                    Stream(
                        name = providerName.ifBlank { name },
                        title = label.ifBlank { providerName },
                        url = url,
                        behaviorHints = StreamHints(
                            bingeGroup = "website:plugin:$providerId",
                            notWebReady = true,
                            proxyHeaders = if (hdrMap.isNotEmpty()) ProxyHeaders(request = hdrMap) else null
                        )
                    )
                )
            }
            return out
        }

        /** Builds the isolated HTML+JS harness that runs a Nuvio provider safely. */
        fun buildHarnessHtml(
            scriptCode: String,
            tmdbId: String,
            mediaType: String,
            seasonExpr: String,
            episodeExpr: String,
            tmdbApiKey: String
        ): String {
            val safeKey = tmdbApiKey.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "")
            val safeCode = scriptCode.replace("</script", "<\\/script", ignoreCase = true)
            return """
                <!doctype html><html><head><meta charset="utf-8"></head><body><script>
                (function(){
                  var __pending = {};
                  var __seq = 0;
                  function __b64decode(b64){
                    var bin = atob(b64);
                    var bytes = new Uint8Array(bin.length);
                    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                    return new TextDecoder('utf-8').decode(bytes);
                  }
                  window.__novaOnFetch = function(id, b64){
                    var cb = __pending[id];
                    if (!cb) return;
                    delete __pending[id];
                    try {
                      var data = JSON.parse(__b64decode(b64));
                      var resp = {
                        ok: !!data.ok,
                        status: data.status || 0,
                        url: data.url || '',
                        headers: {
                          get: function(k){
                            if (!data.headers) return null;
                            var v = data.headers[String(k || '').toLowerCase()];
                            return v === undefined ? null : v;
                          }
                        },
                        text: function(){ return Promise.resolve(data.body || ''); },
                        json: function(){
                          try { return Promise.resolve(JSON.parse(data.body || '{}')); }
                          catch(e) { return Promise.reject(e); }
                        }
                      };
                      if (data.error) cb.reject(new Error(data.error));
                      else cb.resolve(resp);
                    } catch (e) { cb.reject(e); }
                  };
                  window.fetch = function(input, init){
                    var url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    var method = (init && init.method) ? String(init.method) : 'GET';
                    var headers = (init && init.headers) ? init.headers : {};
                    var body = (init && init.body) ? String(init.body) : '';
                    var id = 'r' + (++__seq);
                    return new Promise(function(resolve, reject){
                      __pending[id] = { resolve: resolve, reject: reject };
                      try {
                        NovaBridge.fetchAsync(id, url, method, JSON.stringify(headers), body);
                      } catch (e) {
                        delete __pending[id];
                        reject(e);
                      }
                    });
                  };
                  window.console = {
                    log: function(){ try { NovaBridge.log(Array.prototype.slice.call(arguments).join(' ')); } catch(e){} },
                    warn: function(){ try { NovaBridge.log(Array.prototype.slice.call(arguments).join(' ')); } catch(e){} },
                    error: function(){ try { NovaBridge.log(Array.prototype.slice.call(arguments).join(' ')); } catch(e){} }
                  };
                  window.SCRAPER_SETTINGS = {};
                  window.TMDB_API_KEY = "$safeKey";
                  window.module = { exports: {} };
                  window.exports = window.module.exports;
                  window.require = function(name){
                    throw new Error('require not available in sandbox: ' + name);
                  };
                  window.onerror = function(message, source, lineno){
                    try { NovaBridge.log('onerror: ' + message + ' @' + lineno); } catch(e){}
                    try { NovaBridge.done('[]'); } catch(e){}
                    return true;
                  };
                  window.onunhandledrejection = function(ev){
                    try { NovaBridge.log('unhandled: ' + (ev && ev.reason ? ev.reason : '')); } catch(e){}
                    try { NovaBridge.done('[]'); } catch(e){}
                  };
                })();
                </script><script>
                // Separate script tag so a SyntaxError inside a third-party plugin never kills the bridge/onerror handler.
                var module = window.module;
                var exports = window.exports;
                var require = window.require;
                $safeCode
                </script><script>
                (function(){
                  try {
                    var fn = (typeof getStreams === 'function')
                      ? getStreams
                      : ((window.module && window.module.exports && typeof window.module.exports.getStreams === 'function')
                          ? window.module.exports.getStreams
                          : (window.exports && typeof window.exports.getStreams === 'function' ? window.exports.getStreams : null));
                    if (!fn) { NovaBridge.log('no getStreams export'); NovaBridge.done('[]'); return; }
                    Promise.resolve(fn("$tmdbId", "$mediaType", $seasonExpr, $episodeExpr))
                      .then(function(res){
                        try { NovaBridge.done(JSON.stringify(Array.isArray(res) ? res : [])); }
                        catch(e) { NovaBridge.done('[]'); }
                      })
                      .catch(function(e){
                        console.error(e && e.message ? e.message : String(e));
                        NovaBridge.done('[]');
                      });
                  } catch (e) {
                    console.error(e && e.message ? e.message : String(e));
                    NovaBridge.done('[]');
                  }
                })();
                </script></body></html>
            """.trimIndent()
        }
    }
}
