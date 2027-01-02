# Nova Play-First — Full Applied Kotlin Code (Both Flavours)

This document contains the **complete Kotlin source** of every file added or changed
when the `Nova Stripped: Play-First Test Harness` logic was applied to the Nova app,
including the invariant fixes from review (hard 6-candidate cap, episode reset,
WebView cancellation, fallback on player queue exhaustion, actual HTTP request counting).
Both product flavours are covered: `tv` (`dev.nova.tv`) and `mobile` (`dev.nova.mobile`).

Source basis: `arena/2d05fa02-savage-tech-corner` (`versionCode = 510`, `versionName = "3.35.0"`).

## Flavour layout

```kotlin
// nova-tv/android/app/build.gradle.kts (existing flavour definition; unchanged)
productFlavors {
    create("tv") {
        dimension = "device"
        applicationId = "dev.nova.tv"
    }
    create("mobile") {
        dimension = "device"
        applicationId = "dev.nova.mobile"
        versionNameSuffix = "-mobile"
    }
}
```

| Source set | Flavours | Files changed here |
|---|---|---|
| `app/src/main` (shared core + TV Compose UI) | `tv` + `mobile` (core); `tv` (UI screens) | PlayFirst, SettingsStore, HttpClient, NovaApplication, SourceEngine, NovaPlayer, NovaViewModel, NovaPlayerHost, NovaDetail, NovaSources, PlayFirstMetricsTest |
| `app/src/mobile` | `mobile` only | MobileDetail, MobileSources |
| `app/src/tv` | `tv` only | no changes required (entry activity unchanged) |

## Contents

### Shared core (both flavours)

- `main/java/dev/nova/tv/player/PlayFirst.kt` — NEW — play-first config, cap invariants + 4-timestamp/actual-HTTP-request metrics
- `main/java/dev/nova/tv/data/repo/SettingsStore.kt` — MODIFIED — `playFirst` setting (default true) + persistence
- `main/java/dev/nova/tv/data/remote/HttpClient.kt` — MODIFIED — tagged scraper requests + actual HTTP request counting
- `main/java/dev/nova/tv/NovaApplication.kt` — MODIFIED — quiet boot gating of plane, harvesters, AddonFinder, ingest, gateway, registry sync, download resume
- `main/java/dev/nova/tv/finder/SourceEngine.kt` — MODIFIED — `TitleRequest.playFirst`, capped seed/snapshot, `playFirstResolve` with wave refill, per-episode `playFirstFill`
- `main/java/dev/nova/tv/player/NovaPlayer.kt` — MODIFIED — `maxQueueSize` cap, first-frame callback, queue-exhaustion callback, failover metrics
- `main/java/dev/nova/tv/ui/screens/NovaViewModel.kt` — MODIFIED — cancel on play (incl. WebView), cap play queue, episode reset, legacy fallback, post-first-frame fill, toggle
- `main/java/dev/nova/tv/ui/screens/NovaPlayerHost.kt` — MODIFIED — `resolveRaw`, `maxQueueSize`, first-frame → fill, queue-exhausted → fallback
- `test/java/dev/nova/tv/player/PlayFirstMetricsTest.kt` — NEW — JVM tests for cap enforcement, dedupe, episode reset, counter stability, metrics

### TV flavour UI

- `main/java/dev/nova/tv/ui/screens/NovaDetail.kt` — MODIFIED — on-screen play-first metrics line on TV detail screen
- `main/java/dev/nova/tv/ui/screens/NovaSources.kt` — MODIFIED — TV Settings row for Play-first toggle

### Mobile flavour UI

- `mobile/java/dev/nova/tv/mobile/MobileDetail.kt` — MODIFIED — on-screen play-first metrics line on mobile detail screen
- `mobile/java/dev/nova/tv/mobile/MobileSources.kt` — MODIFIED — mobile Settings row for Play-first toggle

## 1. Shared core (both flavours)

### `main/java/dev/nova/tv/player/PlayFirst.kt`

NEW — play-first config, cap invariants + 4-timestamp/actual-HTTP-request metrics

```kotlin
package dev.nova.tv.player

import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounds copied from the Nova Stripped play-first harness.
 *
 * The full sweep (192 race workers, 100 probes, site search, addon lane and
 * background harvesters) proved completeness, not time-to-first-frame. This
 * lane deliberately caps work to [MAX_CANDIDATES] candidates at
 * [CONCURRENCY] workers, never probes or deep-validates before play, and
 * cancels resolve as soon as playback starts.
 */
object PlayFirstConfig {
    /** Invariant: hard cap on the candidate queue (seed, lane, player, fill). */
    const val MAX_CANDIDATES = 6
    /** Concurrent extractions in the single lane (harness: 6..8). */
    const val CONCURRENCY = 6
    /** Upper bound on extraction attempts across refill waves in the lane. */
    const val MAX_LANE_ATTEMPTS = 18
    /** Quiet, post-first-frame background fill (never exceeds MAX_CANDIDATES total). */
    const val MAX_BACKGROUND_FILL = MAX_CANDIDATES
    const val BACKGROUND_CONCURRENCY = 3
    /**
     * Safety net only: if the single lane has produced NOTHING at all after
     * this long, start the legacy sweep. A play-first resolve that completes
     * with zero candidates falls back immediately (no timer wait).
     * Kept well above normal extractor latency so the legacy burst never
     * overlaps an in-flight play-first attempt.
     */
    const val FALLBACK_AFTER_MS = 12_000L

    /** Take at most [cap] items — used at every queue boundary. */
    fun <T> capQueue(items: List<T>, cap: Int = MAX_CANDIDATES): List<T> =
        if (cap >= items.size) items else items.take(cap.coerceAtLeast(0))

    /**
     * Append distinct new items without letting the queue exceed [cap].
     * Keying by [key] (URL for streams) also prevents duplicates from eating
     * slots before dedupe.
     */
    fun <T> appendCapped(
        current: List<T>,
        incoming: List<T>,
        key: (T) -> String?,
        cap: Int = MAX_CANDIDATES
    ): List<T> {
        val out = current.toMutableList()
        val known = current.mapNotNull(key).toHashSet()
        for (item in incoming) {
            if (out.size >= cap) break
            val k = key(item) ?: continue
            if (known.add(k)) out += item
        }
        return out
    }
}

/**
 * Four-timestamp + request-count instrumentation from the stripped harness:
 * `open`, `candidate`, `tap`, `firstFrame`, plus `requests` per resolve.
 *
 * [countHttp] is toggled only while the play-first lane is running and
 * [addHttpRequest] is called by the tagged scraper interceptor in [dev.nova.tv.data.remote.HttpClient],
 * so the number is actual HTTP requests (including retries/redirects), not
 * extraction attempts and not ExoPlayer media segment traffic.
 */
object PlayFirstMetrics {

    data class Snapshot(
        val mode: String = "off",
        val candidateMs: Long? = null,
        val tapMs: Long? = null,
        val firstFrameMs: Long? = null,
        val requests: Int = 0,
        val candidates: Int = 0,
        val failovers: Int = 0
    ) {
        fun screenLine(): String = buildString {
            append("Play-first")
            if (mode == "legacy") append(" (legacy fallback)")
            append(" · open 0")
            candidateMs?.let { append(" · candidate ${formatMs(it)}") }
            tapMs?.let { append(" · tap ${formatMs(it)}") }
            firstFrameMs?.let { append(" · firstFrame ${formatMs(it)}") }
            append(" · $requests req")
        }

        fun logLine(): String = buildString {
            append("mode=$mode")
            append(" open=0ms")
            append(" candidate=").append(candidateMs?.let { "${it}ms" } ?: "-")
            append(" tap=").append(tapMs?.let { "${it}ms" } ?: "-")
            append(" firstFrame=").append(firstFrameMs?.let { "${it}ms" } ?: "-")
            append(" requests=$requests candidates=$candidates failovers=$failovers")
        }

        private fun formatMs(ms: Long): String =
            if (ms >= 1_000L) "${ms / 1_000}.${(ms % 1_000) / 100}s" else "${ms}ms"
    }

    /** Request tag attached to scraper calls so playback traffic is never counted. */
    const val HTTP_TAG = "nova-play-first-count"

    /** True only while a play-first resolve or fill is in flight. */
    @Volatile var countHttp: Boolean = false

    private val openedAt = AtomicLong(-1L)
    private val candidateAt = AtomicLong(-1L)
    private val tapAt = AtomicLong(-1L)
    private val firstFrameAt = AtomicLong(-1L)
    private val requests = AtomicInteger(0)
    private val candidates = AtomicInteger(0)
    private val failovers = AtomicInteger(0)
    @Volatile private var mode: String = "play-first"

    private val _line = MutableStateFlow("")
    val line: StateFlow<String> = _line.asStateFlow()

    private fun now(): Long = System.nanoTime() / 1_000_000L

    /**
     * Detail screen opened OR episode changed: resets all four timestamps and
     * counters via CAS so a new episode never inherits the previous one's.
     */
    fun onDetailOpen(playFirst: Boolean) {
        openedAt.set(now())
        candidateAt.set(-1L)
        tapAt.set(-1L)
        firstFrameAt.set(-1L)
        requests.set(0)
        candidates.set(0)
        failovers.set(0)
        countHttp = false
        mode = if (playFirst) "play-first" else "legacy"
        publish("open")
    }

    /**
     * A resolve leg started. Never resets counters — a metadata re-resolve or
     * legacy fallback must keep the original open timestamp and request total
     * so the on-screen numbers stay comparable to the harness.
     */
    fun onResolveStart(playFirst: Boolean, backgroundFill: Boolean = false) {
        mode = if (playFirst) "play-first" else "legacy"
        publish("resolve start${if (backgroundFill) " (background fill)" else ""}")
    }

    /** Called by the tagged scraper interceptor for every actual HTTP request. */
    fun addHttpRequest() {
        requests.incrementAndGet()
    }

    /** First candidate became available to the UI / player. */
    fun onFirstCandidate(count: Int) {
        candidates.set(count)
        val start = openedAt.get()
        if (start >= 0L && candidateAt.compareAndSet(-1L, (now() - start).coerceAtLeast(0L))) {
            publish("candidate")
        }
    }

    /** Play tapped — resolve is expected to be cancelled at this instant. */
    fun onPlayTap() {
        val start = openedAt.get()
        if (start >= 0L && tapAt.compareAndSet(-1L, (now() - start).coerceAtLeast(0L))) {
            publish("tap")
        }
    }

    /** ExoPlayer rendered its first frame for this playback. */
    fun onFirstFrame() {
        val start = openedAt.get()
        if (start >= 0L && firstFrameAt.compareAndSet(-1L, (now() - start).coerceAtLeast(0L))) {
            publish("firstFrame")
        }
    }

    /** Player error moved playback to the next queued candidate. */
    fun onFailover(index: Int, errorCode: Int) {
        failovers.incrementAndGet()
        DiagTrace.log("PLAYFIRST", "failover index=$index code=$errorCode " + snapshot().logLine())
        publish("failover")
    }

    fun snapshot(): Snapshot = Snapshot(
        mode = mode,
        candidateMs = candidateAt.get().takeIf { it >= 0L },
        tapMs = tapAt.get().takeIf { it >= 0L },
        firstFrameMs = firstFrameAt.get().takeIf { it >= 0L },
        requests = requests.get(),
        candidates = candidates.get(),
        failovers = failovers.get()
    )

    fun clear() {
        openedAt.set(-1L)
        countHttp = false
        _line.value = ""
    }

    private fun publish(event: String) {
        val line = snapshot().logLine()
        DiagTrace.log("PLAYFIRST", "$event $line")
        _line.value = snapshot().screenLine()
    }
}
```

### `main/java/dev/nova/tv/data/repo/SettingsStore.kt`

MODIFIED — `playFirst` setting (default true) + persistence

```kotlin
package dev.nova.tv.data.repo

import android.content.SharedPreferences
import dev.nova.tv.data.remote.DnsProvider
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.player.CaptionTone
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.player.preload.PreloadMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persisted preferences. Addon URLs are user data, never hard-coded. */
class SettingsStore(private val prefs: SharedPreferences) : CatalogRepository.AddonUrlStore {

    data class Settings(
        val addonUrls: List<String> = emptyList(),
        val autoplayNext: Boolean = true,
        /** Best available by default; viewers can explicitly choose 720p/1080p/4K. */
        val preferredQuality: String = "auto",
        /** Playback ceiling: auto (4K only when the link sustains it), 1080p, or 4k. */
        val qualityCeiling: String = "auto",
        val subtitleSize: Int = 100,
        /** Caption box opacity and lift off the bottom edge, see [SubtitleStyle]. */
        val subtitleBackground: Int = 55,
        val subtitleBottom: Int = 8,
        val subtitleTone: String = CaptionTone.CINEMA.name,
        /** Caption axes; null until the viewer changes them (tone presets seed them). */
        val subtitleFont: String? = null,
        val subtitleText: String? = null,
        val subtitleBorder: String? = null,
        val reduceMotion: Boolean = false,
        val volume: Float = 1f,
        val playbackRate: Float = 1f,
        val finders: Set<FinderKind> = FinderKind.entries.toSet(),
        /** FastStream-style pre-download; on by default, switched from the player. */
        val preload: PreloadMode = PreloadMode.ON,
        val dns: DnsProvider = DnsProvider.AUTO,
        /** Dual Audio picks: prefer English audio and dual/multi audio files. */
        val preferEnglishAudio: Boolean = true,
        /**
         * Main resolution path: one play-first lane, at most 6 candidates,
         * no pre-play probing or validation, resolve cancelled on play.
         * When off (or on an explicit deep sweep), the legacy multi-engine
         * sweep acts as the fallback.
         */
        val playFirst: Boolean = true
    ) {
        val subtitleStyle: SubtitleStyle
            get() = SubtitleStyle.from(
                subtitleSize, subtitleBackground, subtitleBottom, subtitleTone,
                subtitleFont, subtitleText, subtitleBorder
            )
    }

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private fun load(): Settings = Settings(
        addonUrls = prefs.getString(KEY_ADDONS, null)
            ?.split("\n")
            ?.filter { it.isNotBlank() }
            ?: emptyList(),
        autoplayNext = prefs.getBoolean(KEY_AUTOPLAY, true),
        preferredQuality = prefs.getString(KEY_QUALITY, "auto") ?: "auto",
        qualityCeiling = prefs.getString(KEY_CEILING, "auto") ?: "auto",
        subtitleSize = prefs.getInt(KEY_SUBTITLE, 100),
        subtitleBackground = prefs.getInt(KEY_SUBTITLE_BG, 55),
        subtitleBottom = prefs.getInt(KEY_SUBTITLE_BOTTOM, 8),
        subtitleTone = prefs.getString(KEY_SUBTITLE_TONE, CaptionTone.CINEMA.name) ?: CaptionTone.CINEMA.name,
        subtitleFont = prefs.getString(KEY_SUBTITLE_FONT, null),
        subtitleText = prefs.getString(KEY_SUBTITLE_TEXT, null),
        subtitleBorder = prefs.getString(KEY_SUBTITLE_BORDER, null),
        reduceMotion = prefs.getBoolean(KEY_MOTION, false),
        volume = prefs.getFloat(KEY_VOLUME, 1f),
        playbackRate = prefs.getFloat(KEY_RATE, 1f),
        finders = FinderKind.entries.filter { prefs.getBoolean(KEY_FINDER + it.name, true) }.toSet(),
        preload = PreloadMode.entries.firstOrNull { it.name == prefs.getString(KEY_PRELOAD, null) } ?: PreloadMode.ON,
        dns = DnsProvider.entries.firstOrNull { it.name == prefs.getString(KEY_DNS, null) } ?: DnsProvider.AUTO,
        preferEnglishAudio = prefs.getBoolean(KEY_ENGLISH, true),
        playFirst = prefs.getBoolean(KEY_PLAY_FIRST, true)
    )

    override fun savedAddonUrls(): List<String> = _settings.value.addonUrls

    override fun saveAddonUrls(urls: List<String>) = saveAddons(urls)

    fun saveAddons(urls: List<String>) {
        prefs.edit().putString(KEY_ADDONS, urls.distinct().joinToString("\n")).apply()
        _settings.value = _settings.value.copy(addonUrls = urls.distinct())
    }

    fun setAutoplayNext(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTOPLAY, enabled).apply()
        _settings.value = _settings.value.copy(autoplayNext = enabled)
    }

    fun setPreferredQuality(quality: String) {
        val normalised = quality.ifBlank { "auto" }
        prefs.edit().putString(KEY_QUALITY, normalised).apply()
        _settings.value = _settings.value.copy(preferredQuality = normalised)
    }

    fun setReduceMotion(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MOTION, enabled).apply()
        _settings.value = _settings.value.copy(reduceMotion = enabled)
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        prefs.edit().putFloat(KEY_VOLUME, clamped).apply()
        _settings.value = _settings.value.copy(volume = clamped)
    }

    fun setPlaybackRate(rate: Float) {
        val clamped = rate.coerceIn(0.25f, 3f)
        prefs.edit().putFloat(KEY_RATE, clamped).apply()
        _settings.value = _settings.value.copy(playbackRate = clamped)
    }

    fun setFinders(kinds: Set<FinderKind>) {
        val edit = prefs.edit()
        FinderKind.entries.forEach { edit.putBoolean(KEY_FINDER + it.name, it in kinds) }
        edit.apply()
        _settings.value = _settings.value.copy(finders = kinds)
    }

    fun setPreload(mode: PreloadMode) {
        prefs.edit().putString(KEY_PRELOAD, mode.name).apply()
        _settings.value = _settings.value.copy(preload = mode)
    }

    fun setQualityCeiling(ceiling: String) {
        val normalised = when (ceiling) {
            "1080p" -> "1080p"
            "4k" -> "4k"
            else -> "auto"
        }
        prefs.edit().putString(KEY_CEILING, normalised).apply()
        _settings.value = _settings.value.copy(qualityCeiling = normalised)
    }

    fun setSubtitleStyle(style: SubtitleStyle) {
        prefs.edit()
            .putInt(KEY_SUBTITLE, style.sizePercent)
            .putInt(KEY_SUBTITLE_BG, style.backgroundPercent)
            .putInt(KEY_SUBTITLE_BOTTOM, style.bottomPercent)
            .putString(KEY_SUBTITLE_TONE, style.tone.name)
            .putString(KEY_SUBTITLE_FONT, style.font.name)
            .putString(KEY_SUBTITLE_TEXT, style.textColor.name)
            .putString(KEY_SUBTITLE_BORDER, style.border.name)
            .apply()
        _settings.value = _settings.value.copy(
            subtitleSize = style.sizePercent,
            subtitleBackground = style.backgroundPercent,
            subtitleBottom = style.bottomPercent,
            subtitleTone = style.tone.name,
            subtitleFont = style.font.name,
            subtitleText = style.textColor.name,
            subtitleBorder = style.border.name
        )
    }

    fun setDns(provider: DnsProvider) {
        prefs.edit().putString(KEY_DNS, provider.name).apply()
        _settings.value = _settings.value.copy(dns = provider)
    }

    fun setPreferEnglishAudio(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENGLISH, enabled).apply()
        _settings.value = _settings.value.copy(preferEnglishAudio = enabled)
    }

    fun setPlayFirst(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PLAY_FIRST, enabled).apply()
        _settings.value = _settings.value.copy(playFirst = enabled)
    }

    fun clear() {
        prefs.edit().clear().apply()
        _settings.value = Settings()
    }

    companion object {
        private const val KEY_ADDONS = "addon_urls"
        private const val KEY_AUTOPLAY = "autoplay_next"
        private const val KEY_QUALITY = "preferred_quality"
        private const val KEY_CEILING = "quality_ceiling"
        private const val KEY_SUBTITLE = "subtitle_size"
        private const val KEY_SUBTITLE_BG = "subtitle_background"
        private const val KEY_SUBTITLE_BOTTOM = "subtitle_bottom"
        private const val KEY_SUBTITLE_TONE = "subtitle_tone"
        private const val KEY_SUBTITLE_FONT = "subtitle_font"
        private const val KEY_SUBTITLE_TEXT = "subtitle_text_color"
        private const val KEY_SUBTITLE_BORDER = "subtitle_border"
        private const val KEY_MOTION = "reduce_motion"
        private const val KEY_VOLUME = "volume"
        private const val KEY_RATE = "playback_rate"
        private const val KEY_FINDER = "finder_"
        private const val KEY_PRELOAD = "preload_mode"
        private const val KEY_DNS = "dns_provider"
        private const val KEY_ENGLISH = "prefer_english_audio"
        private const val KEY_PLAY_FIRST = "play_first_mode"
    }
}
```

### `main/java/dev/nova/tv/data/remote/HttpClient.kt`

MODIFIED — tagged scraper requests + actual HTTP request counting

```kotlin
package dev.nova.tv.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import dev.nova.tv.player.PlayFirstMetrics

/**
 * Hybrid CookieJar mirroring Streamflix Reborn (`git.gay/streamflix-reborn2/streamflix`
 * `NetworkClient.kt`): bridges OkHttp cookies with Android WebView's [android.webkit.CookieManager]
 * so Cloudflare (`cf_clearance`) and session cookies solved in [EmbedWebProtocols] flow
 * automatically into OkHttp extractors and ExoPlayer playback.
 *
 * Falls back transparently to pure in-memory storage on JVM unit tests (where Android's
 * `CookieManager` is unavailable).
 */
internal class SessionCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()
    private val webCookieManager: android.webkit.CookieManager? by lazy {
        runCatching { android.webkit.CookieManager.getInstance() }.getOrNull()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            val bucket = store.computeIfAbsent(cookie.domain.lowercase()) { ArrayList() }
            synchronized(bucket) {
                bucket.removeAll { existing ->
                    existing.expiresAt <= now ||
                        (existing.name == cookie.name &&
                            existing.domain.equals(cookie.domain, ignoreCase = true) &&
                            existing.path == cookie.path)
                }
                if (cookie.expiresAt > now) {
                    bucket.add(cookie)
                }
            }
        }
        val cm = webCookieManager ?: return
        runCatching {
            val urlStr = url.toString()
            for (cookie in cookies) {
                cm.setCookie(urlStr, cookie.toString())
            }
            cm.flush()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val host = url.host.lowercase()
        val byName = LinkedHashMap<String, Cookie>()
        // 1. Seed from Android WebView CookieManager (picks up cf_clearance solved in WebView).
        webCookieManager?.let { cm ->
            runCatching {
                val raw = cm.getCookie(url.toString())
                if (!raw.isNullOrBlank()) {
                    for (pair in raw.split(";")) {
                        val trimmed = pair.trim()
                        if (trimmed.isEmpty()) continue
                        Cookie.parse(url, trimmed)?.let { byName[it.name] = it }
                    }
                }
            }
        }
        // 2. Overlay in-memory RFC-6265 jar (more recent OkHttp responses win).
        for ((domain, bucket) in store) {
            if (host != domain && !host.endsWith(".$domain")) continue
            synchronized(bucket) {
                bucket.removeAll { it.expiresAt <= now }
                for (cookie in bucket) {
                    if (cookie.matches(url)) byName[cookie.name] = cookie
                }
            }
        }
        return byName.values.toList()
    }
}

/**
 * Small HTTP layer over OkHttp.
 *
 * Addon feeds are attacker-controlled input, so this class is the place the
 * safety rules live: scheme and host are checked before every request, bodies are
 * size-capped, and transient failures are retried with backoff.
 *
 * Streamflix's contract: every extractor hop speaks with a browser User-Agent
 * and shares one cookie jar across the handshake chain. Callers that need a
 * different User-Agent (e.g. addon finders) pass it explicitly in headers.
 */
class HttpClient internal constructor(
    private val userAgent: String,
    private val maxBytes: Long,
    private val urlGuard: (String) -> Boolean,
    private val dns: okhttp3.Dns,
    private val mockInterceptor: okhttp3.Interceptor? = null
) {
    constructor(
        userAgent: String = SF_BROWSER_UA,
        maxBytes: Long = 8L * 1024 * 1024
    ) : this(userAgent, maxBytes, ::isAllowedUrl, NovaDns)

    /**
     * Separate connection pools (ARVIO OkHttpProvider parity) so 100 concurrent
     * scraper probes can never starve live HLS video segments or poster images.
     */
    private val sharedCookieJar = SessionCookieJar()
    private val scraperPool = okhttp3.ConnectionPool(100, 5, TimeUnit.MINUTES)
    private val playbackPool = okhttp3.ConnectionPool(32, 5, TimeUnit.MINUTES)
    private val imagePool = okhttp3.ConnectionPool(8, 30, TimeUnit.SECONDS)

    private val noCacheErrorsInterceptor = okhttp3.Interceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.isSuccessful) response
        else response.newBuilder().header("Cache-Control", "no-store").build()
    }

    /**
     * Shared with scraper/API callers (large pool + dispatcher for wide sweeps).
     * Redirects re-run [urlGuard] on every hop so a public host cannot 302 to
     * a private/loopback address.
     */
    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(sharedCookieJar)
        .socketFactory(NoDelaySocketFactory)
        .connectionSpecs(
            listOf(
                okhttp3.ConnectionSpec.Builder(okhttp3.ConnectionSpec.MODERN_TLS)
                    .tlsVersions(
                        okhttp3.TlsVersion.TLS_1_3,
                        okhttp3.TlsVersion.TLS_1_2,
                        okhttp3.TlsVersion.TLS_1_1,
                        okhttp3.TlsVersion.TLS_1_0
                    )
                    .build(),
                okhttp3.ConnectionSpec.COMPATIBLE_TLS,
                okhttp3.ConnectionSpec.CLEARTEXT
            )
        )
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectionPool(scraperPool)
        .dispatcher(Dispatcher().apply { maxRequests = 256; maxRequestsPerHost = 20 })
        .dns(dns)
        .retryOnConnectionFailure(true)
        .addInterceptor(noCacheErrorsInterceptor)
        // Play-first harness metric: count actual HTTP requests (including
        // retries and redirect hops) made by the scraper lane, never ExoPlayer
        // playback traffic (playbackHttp inherits this interceptor but its
        // requests do not carry HTTP_TAG).
        .addNetworkInterceptor { chain ->
            if (PlayFirstMetrics.countHttp &&
                chain.request().tag(String::class.java) == PlayFirstMetrics.HTTP_TAG
            ) {
                PlayFirstMetrics.addHttpRequest()
            }
            chain.proceed(chain.request())
        }
        // Streamflix Reborn (git.gay NetworkClient.kt) browser-parity headers:
        // fill Accept / Accept-Language / Sec-Fetch-* ONLY when unset, and never
        // force document/navigate headers onto CORS calls or media segments.
        .addInterceptor { chain ->
            val orig = chain.request()
            val path = orig.url.encodedPath.lowercase()
            val isMedia = orig.header("Range") != null ||
                path.endsWith(".m3u8") || path.endsWith(".mpd") ||
                path.endsWith(".ts") || path.endsWith(".m4s") ||
                path.endsWith(".mp4") || path.endsWith(".mkv") ||
                path.endsWith(".vtt") || path.endsWith(".srt") ||
                path.endsWith(".aac")
            val isCors = orig.header("Sec-Fetch-Mode") == "cors" ||
                orig.header("Sec-Fetch-Dest") == "empty" ||
                orig.method != "GET" ||
                path.contains("/api/") ||
                path.endsWith(".json")
            val b = orig.newBuilder()
            if (!isMedia) {
                if (orig.header("Accept") == null) {
                    b.header(
                        "Accept",
                        if (isCors) "application/json, text/plain, */*"
                        else "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
                    )
                }
                if (orig.header("Accept-Language") == null) {
                    b.header("Accept-Language", "en-US,en;q=0.9")
                }
                if (!isCors) {
                    if (orig.header("Sec-Fetch-Dest") == null) b.header("Sec-Fetch-Dest", "document")
                    if (orig.header("Sec-Fetch-Mode") == null) b.header("Sec-Fetch-Mode", "navigate")
                    if (orig.header("Sec-Fetch-Site") == null) b.header("Sec-Fetch-Site", "none")
                    if (orig.header("Upgrade-Insecure-Requests") == null) b.header("Upgrade-Insecure-Requests", "1")
                } else {
                    if (orig.header("Sec-Fetch-Dest") == null) b.header("Sec-Fetch-Dest", "empty")
                    if (orig.header("Sec-Fetch-Mode") == null) b.header("Sec-Fetch-Mode", "cors")
                }
            }
            chain.proceed(b.build())
        }
        .apply { if (mockInterceptor != null) addInterceptor(mockInterceptor) }
        .addNetworkInterceptor { chain ->
            val url = chain.request().url.toString()
            if (!urlGuard(url)) throw HttpFailure("refused unsafe redirect: $url")
            chain.proceed(chain.request())
        }
        .build()

    /**
     * Dedicated ExoPlayer / preloader client (shares cookies & TLS specs,
     * isolated pool + dispatcher + NoDelaySocketFactory so scraping never
     * stalls live HLS playback).
     */
    val playbackHttp: OkHttpClient by lazy {
        okHttp.newBuilder()
            .connectionPool(playbackPool)
            .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 12 })
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Dedicated artwork client for Coil (ARVIO OkHttpProvider parity: short 10s
     * timeouts + isolated pool so dead scrapers never freeze poster grids).
     */
    val imageHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .socketFactory(NoDelaySocketFactory)
            .connectionPool(imagePool)
            .dispatcher(Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 12 })
            .dns(dns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(noCacheErrorsInterceptor)
            .addNetworkInterceptor { chain ->
                val url = chain.request().url.toString()
                if (!urlGuard(url)) throw HttpFailure("refused unsafe redirect: $url")
                chain.proceed(chain.request())
            }
            .build()
    }

    /** Call after changing DNS provider so stale pooled sockets reconnect cleanly. */
    fun evictPools() {
        runCatching { scraperPool.evictAll() }
        runCatching { playbackPool.evictAll() }
        runCatching { imagePool.evictAll() }
    }

    private val client get() = okHttp

    val agent: String get() = userAgent

    /** Thrown for anything the caller should surface to the user. */
    class HttpFailure(message: String, val status: Int? = null) : IOException(message)

    /**
     * GET a text body.
     *
     * [attempts] and [limitBytes] exist for the source finder, which probes
     * dozens of unknown hosts: one try each, and a manifest larger than
     * 160 kB is not a manifest.
     */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(url, headers, limitBytes)
                } catch (error: HttpFailure) {
                    // 4xx other than 429 is not worth retrying.
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /**
     * POST a UTF-8 JSON body (the embed services' decrypt round-trips,
     * e.g. Videasy). Same safety rules and retry shape as [get].
     */
    suspend fun post(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(
                        url, headers, limitBytes,
                        requestBody = body.toRequestBody("application/json".toMediaTypeOrNull())
                    )
                } catch (error: HttpFailure) {
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /**
     * POST a raw UTF-8 body with a caller-chosen content type (§58: the
     * ported Streamflix extractors round-trip crypto payloads and token
     * forms that are neither JSON nor form-encoded). Same safety rules
     * and retry shape as [post].
     */
    suspend fun postRaw(
        url: String,
        body: String,
        contentType: String = "text/plain; charset=utf-8",
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            val requestBody = body.toRequestBody(contentType.toMediaTypeOrNull())
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(url, headers, limitBytes, requestBody = requestBody)
                } catch (error: HttpFailure) {
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /** POST an application/x-www-form-urlencoded body (file-host token forms). */
    suspend fun postForm(
        url: String,
        fields: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            val builder = FormBody.Builder()
            fields.forEach { (k, v) -> builder.add(k, v) }
            val requestBody = builder.build()
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(url, headers, limitBytes, requestBody = requestBody)
                } catch (error: HttpFailure) {
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /** GET parsed as Jsoup (the Streamflix Jsoup-converter shape). */
    suspend fun doc(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): Document = Jsoup.parse(get(url, headers), url)

    /**
     * GET returning the final URL after redirects plus response headers
     * (Streamflix protocol: extractors whose protocol continues from the
     * landed page — redirect chains, token cookies echoed as headers).
     * Same guarded client + SSRF rules as [get]; like the upstream
     * shape it follows redirects itself and reads the whole body.
     */
    suspend fun getMeta(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): SfResponse = withContext(Dispatchers.IO) {
        if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
        headers.forEach { (k, v) -> builder.header(k, v) }
        okHttp.newCall(builder.build()).execute().use { response ->
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "getMeta " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> HTTP " + response.code)
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw HttpFailure("HTTP ${response.code} for $url", response.code)
            }
            SfResponse(
                finalUrl = response.request.url.toString(),
                headers = response.headers.toMap(),
                body = body
            )
        }
    }

    /**
     * POST variant of [getMeta] (Streamflix protocol): raw body with final
     * URL + headers back — Filemoon's cookie-carrying attestation handshake.
     */
    suspend fun postMeta(
        url: String,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
        contentType: String = "application/json"
    ): SfResponse = withContext(Dispatchers.IO) {
        if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
        val requestBody = body.toRequestBody(contentType.toMediaTypeOrNull())
        val builder = Request.Builder().url(url).post(requestBody)
            .header("User-Agent", userAgent)
        headers.forEach { (k, v) -> builder.header(k, v) }
        okHttp.newCall(builder.build()).execute().use { response ->
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "postMeta " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> HTTP " + response.code)
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw HttpFailure("HTTP ${response.code} for $url", response.code)
            }
            SfResponse(
                finalUrl = response.request.url.toString(),
                headers = response.headers.toMap(),
                body = text
            )
        }
    }

    private fun execute(
        url: String,
        headers: Map<String, String>,
        limitBytes: Long,
        requestBody: okhttp3.RequestBody? = null
    ): String {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            .tag(String::class.java, PlayFirstMetrics.HTTP_TAG)
            .method(if (requestBody == null) "GET" else "POST", requestBody)
        headers.forEach { (key, value) -> builder.header(key, value) }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpFailure("HTTP ${response.code} for $url", response.code)
            val body = response.body ?: throw HttpFailure("empty body for $url")
            val declared = body.contentLength()
            if (declared > limitBytes) throw HttpFailure("response too large: $declared bytes")
            // Read at most limit+1 bytes, so a server that lies about (or
            // omits) Content-Length cannot make the app buffer gigabytes.
            val source = body.source()
            source.request(limitBytes + 1)
            if (source.buffer.size > limitBytes) throw HttpFailure("response too large after read")
            val text = source.buffer.readUtf8()
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", (if (requestBody == null) "GET " else "POST ") + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + response.code + " " + text.length + "b")
            return text
        }
    }

    private fun backoffMillis(attempt: Int): Long {
        val base = (400L shl attempt).coerceAtMost(8_000L)
        return (base * (0.6 + Random.nextDouble() * 0.8)).toLong()
    }

    companion object {
        private const val MAX_ATTEMPTS = 3

        /**
         * Only http/https, and never a loopback or private address. Without this
         * an addon could point the app at the user's own router or a metadata
         * service and read the response back through the UI.
         */
        fun isAllowedUrl(url: String): Boolean {
            val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val scheme = parsed.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            // A trailing dot is the same host ("localhost." resolves like
            // "localhost"), and a bare integer is still an IPv4 address
            // ("http://2130706433/" is 127.0.0.1), so neither may slip past.
            val host = parsed.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.') ?: return false
            if (host.isEmpty()) return false
            if (host.all { it.isDigit() }) return false
            if (host.startsWith("0x") && host.length > 2 && host.drop(2).all { it in '0'..'9' || it in 'a'..'f' }) return false
            if (host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal")
            ) return false
            if (host == "0.0.0.0") return false
            // IPv6 literals: loopback, unspecified, unique-local (fc00::/7),
            // link-local (fe80::/10) and IPv4-mapped private ranges.
            if (host.contains(':')) {
                if (host == "::1" || host == "::") return false
                if (host.startsWith("fc") || host.startsWith("fd")) return false
                if (host.startsWith("fe8") || host.startsWith("fe9") ||
                    host.startsWith("fea") || host.startsWith("feb")
                ) return false
                if (host.startsWith("::ffff:")) return isAllowedUrl("http://" + host.removePrefix("::ffff:") + "/")
            }
            val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
            val match = ipv4.find(host)
            if (match != null) {
                val octets = match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
                if (octets.size != 4) return false
                val (a, b) = octets
                if (a == 10 || a == 127) return false
                if (a == 192 && b == 168) return false
                if (a == 172 && b in 16..31) return false
                if (a == 169 && b == 254) return false
                if (a == 0) return false
                if (a == 100 && b in 64..127) return false // carrier-grade NAT
                if (octets.any { it > 255 }) return false
            }
            return true
        }
    }
}

/** Browser UA stamped on extractor (Streamflix-protocol) traffic. */
const val SF_BROWSER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

/** Final URL + headers + body of a [HttpClient.getMeta]/[HttpClient.postMeta] call. */
data class SfResponse(
    val finalUrl: String,
    val headers: Map<String, String>,
    val body: String
)
```

### `main/java/dev/nova/tv/NovaApplication.kt`

MODIFIED — quiet boot gating of plane, harvesters, AddonFinder, ingest, gateway, registry sync, download resume

```kotlin
package dev.nova.tv

import dev.nova.tv.player.engine.ServerPlaybackEngine
import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import dev.nova.tv.assistant.MrNovaDeviceAuth
import dev.nova.tv.assistant.MrNovaGatewayClient
import dev.nova.tv.assistant.MrNovaKeylessRouter
import dev.nova.tv.assistant.MrNovaOrchestrator
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.download.DownloadManager
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.AssistantMemory
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.data.repo.SettingsStore
import dev.nova.tv.finder.SourceEngine
import dev.nova.tv.finder.engines.DynamicServerPoolEngine
import dev.nova.tv.finder.engines.ProviderHealthEngine
import dev.nova.tv.finder.engines.ServerPoolEngine
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.finder.engines.SourceRegistryEngine
import dev.nova.tv.finder.engines.TitleStreamCacheEngine
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import dev.nova.tv.finder.SourceFinder
import dev.nova.tv.finder.StremioFinder
import dev.nova.tv.finder.servers.ServerFinder
import dev.nova.tv.finder.website.NativeServerHealth
import dev.nova.tv.player.StreamProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Manual dependency graph.
 *
 * Deliberately not Hilt: the graph is small enough that a single object is easier
 * to read, and an Android TV app has enough startup cost without codegen.
 */
class NovaApplication : Application(), ImageLoaderFactory {

    /** Survives every screen; cancelled only when the process dies. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val http: HttpClient by lazy { HttpClient() }
    val addonClient: AddonClient by lazy { AddonClient(http) }

    /**
     * Completely isolated non-torrent Addon Lane (`dev.nova.addon` + restored
     * purple-version `dev.nova.finder.addon`). Zero shared wiring or player
     * with `engine`, `serverPlaybackEngine`, or `sourceOrchestrator`.
     */
    val addonManagerStore: dev.nova.addon.AddonManagerStore by lazy {
        dev.nova.addon.AddonManagerStore.create(this)
    }
    val addonLaneEngine: dev.nova.addon.AddonLaneEngine by lazy {
        dev.nova.addon.AddonLaneEngine(addonManagerStore, this)
    }
    /** Engine 2 — Continuous mirror-first server scraper (runs until user clicks Stop). */
    val serverHarvester: dev.nova.tv.finder.engines.ServerContinuousHarvester by lazy {
        dev.nova.tv.finder.engines.ServerContinuousHarvester(
            pool = sourceOrchestrator.dynamicPool,
            baseClient = http.okHttp,
            onInstall = { record ->
                library.installDiscoveredNativeProvider(
                    LibraryStore.CustomNativeRecord(
                        id = record.id,
                        name = record.name,
                        homeUrl = record.homeUrl,
                        movieTemplate = record.movieTemplate,
                        tvTemplate = record.tvTemplate,
                        family = record.family,
                        tier = record.tier
                    )
                )
            },
            knownHosts = { library.customNativeRecords().map { it.homeUrl } }
        )
    }

    val settings: SettingsStore by lazy { SettingsStore(getSharedPreferences("nova_settings", MODE_PRIVATE)) }
    val library: LibraryStore by lazy { LibraryStore(getSharedPreferences("nova_library", MODE_PRIVATE)) }
    val repository: CatalogRepository by lazy { CatalogRepository(addonClient, settings) }
    val zeroPlayFinder: SourceFinder by lazy { SourceFinder(http, addonClient) }
    val stremioFinder: StremioFinder by lazy { StremioFinder(http) }
    val probe: StreamProbe by lazy { StreamProbe(http.okHttp) }

    /** Dedicated Media3 HLS/M3U8 offline downloader with non-evicting cache. */
    val hlsDownloads: dev.nova.tv.download.HlsDownloadEngine by lazy {
        dev.nova.tv.download.HlsDownloadEngine(
            context = this,
            cacheDir = File(getExternalFilesDir(null) ?: filesDir, "Downloads"),
            httpClient = http.okHttp
        )
    }

    /**
     * Offline downloads. Files live in app-specific external storage, which
     * needs no runtime permission and is removed with the app.
     */
    val downloads: DownloadManager by lazy {
        DownloadManager(
            dir = File(getExternalFilesDir(null) ?: filesDir, "Downloads"),
            client = http.okHttp,
            scope = appScope,
            meteredProvider = { isNetworkMetered() },
            hlsEngine = hlsDownloads
        )
    }

    /** True on a metered connection (mobile data); downloads pause there. */
    private fun isNetworkMetered(): Boolean = runCatching {
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as android.net.ConnectivityManager
        cm.isActiveNetworkMetered
    }.getOrDefault(false)

    /**
     * §58: the Streamflix extractor registry is now the single source
     * resolution path (98 upstream extractors + Nova's §57 additions).
     * The WebView sniff hook generalises the old EmbedWebProtocols
     * stages (VidLink fetch-hook, VidSrc.ru /file2/ intercept, generic
     * media sniff for PStream/MovieSrc) into (mediaUrl, referer) pairs
     * for the registry's WebView-only extractors.
     */
    val embedWeb: dev.nova.tv.finder.website.EmbedWebProtocols by lazy {
        dev.nova.tv.finder.website.EmbedWebProtocols(this)
    }
    val extractorRegistry: ExtractorRegistry by lazy {
        ExtractorRegistry(
            http = http,
            webSniff = { url -> embedWeb.extract(url).map { it.url to it.referer } },
            webSniffRich = { url -> embedWeb.extract(url) }
        )
    }

    /** Sandboxed WebView JS runtime for user-added Nuvio direct-server manifests. */
    val jsPluginRuntime: dev.nova.tv.finder.engines.NuvioJsPluginRuntime by lazy {
        dev.nova.tv.finder.engines.NuvioJsPluginRuntime(
            context = this,
            http = http,
            scriptCache = dev.nova.tv.finder.engines.NuvioJsPluginRuntime.FileScriptCache(
                File(filesDir, "plugin_js_cache")
            )
        )
    }

    /** Unified 9-engine orchestrator: health circuit breakers, parallel race,
     *  deep HLS-segment validator, live CDN dedupe/ranker, JSON recipe pack,
     *  expiry-aware title stream cache, 15,000-entry server pool, HTTPS
     *  multi-registry loader, and sandboxed Nuvio JS plugin runner. */
    val sourceOrchestrator: SourceEngineOrchestrator by lazy {
        SourceEngineOrchestrator.create(
            http = http,
            healthStore = ProviderHealthEngine.FileHealthStore(File(filesDir, "provider_health.json")),
            cacheStore = TitleStreamCacheEngine.FileCacheStore(File(filesDir, "title_stream_cache.json")),
            poolStore = ServerPoolEngine.FilePoolEngineStore(File(filesDir, "server_pool_10k.json")),
            registryStore = SourceRegistryEngine.FileRegistryStore(File(filesDir, "source_registries.json")),
            dynamicStore = DynamicServerPoolEngine.FileDynamicStore(File(filesDir, "dynamic_server_pool.json")),
            jsRuntime = jsPluginRuntime
        )
    }

    /** Auto-generated per-device token store for Mr. Nova (zero manual key creation for 1,000+ users). */
    val mrNovaDeviceAuth: MrNovaDeviceAuth by lazy {
        MrNovaDeviceAuth(getSharedPreferences("mr_nova_device", MODE_PRIVATE))
    }

    /** Live Supabase Edge Function gateway client (free-only routes, zero secrets in APK). */
    val mrNovaGateway: MrNovaGatewayClient by lazy {
        MrNovaGatewayClient(
            baseClient = http.okHttp,
            logger = { msg -> dev.nova.tv.data.repo.DiagTrace.log("MR_NOVA", msg) }
        )
    }

    /** Zero-signup, per-device-IP free LLM router (Pollinations / LLM7 / OVH / Kilo). */
    val mrNovaKeylessRouter: MrNovaKeylessRouter by lazy {
        MrNovaKeylessRouter(
            baseClient = http.okHttp,
            logger = { msg -> dev.nova.tv.data.repo.DiagTrace.log("MR_NOVA", msg) }
        )
    }

    /** 7-agent deterministic Orchestrator powering Mr. Nova on both TV and Mobile. */
    val mrNovaOrchestrator: MrNovaOrchestrator by lazy {
        MrNovaOrchestrator(
            gateway = mrNovaGateway,
            deviceAuth = mrNovaDeviceAuth,
            platform = if (packageName.contains("mobile", ignoreCase = true)) "mobile" else "tv",
            appVersion = BuildConfig.VERSION_NAME,
            keylessRouter = mrNovaKeylessRouter
        )
    }

    /** One engine for the whole app so discovery and probes are cached across titles. */
    val engine: SourceEngine by lazy {
        SourceEngine(
            library, probe,
            siteFinder = ServerFinder(this),
            serverEngine = serverPlaybackEngine,
            http = http,
            orchestrator = sourceOrchestrator,
            pageHydrator = { url -> embedWeb.hydratePage(url) }
        )
    }

    /** Server playback engine (§50, §58 registry-backed): check-on-click
     *  resolution for the native servers, backed by the 5-engine orchestrator. */
    val serverPlaybackEngine: ServerPlaybackEngine by lazy {
        ServerPlaybackEngine(extractorRegistry, orchestrator = sourceOrchestrator)
    }

    /**
     * Artwork goes through the same guarded OkHttp client as addon calls, so a
     * poster URL from an addon cannot reach a private address either.
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { http.imageHttp }
        .crossfade(true)
        .respectCacheHeaders(false)
        .build()

    override fun onCreate() {
        super.onCreate()
        // Install Conscrypt (BoringSSL TLS 1.3) at provider slot 1 before any
        // OkHttp client initializes (Flixclusive / Streamflix / Nuvio parity).
        runCatching {
            java.security.Security.insertProviderAt(org.conscrypt.Conscrypt.newProvider(), 1)
        }
        // Evict stale pooled sockets whenever DNS provider/cache resets (ARVIO pattern).
        dev.nova.tv.data.remote.NovaDns.onChange = { http.evictPools() }
        // Crash capture FIRST: every uncaught exception from here on is
        // persisted to filesDir/crashes and readable in Sources ->
        // Diagnostics on the next launch.
        CrashLog.install(filesDir)
        dev.nova.tv.data.repo.DiagTrace.install(filesDir)
        dev.nova.tv.data.repo.DiagTrace.log("BOOT", "app start pkg=" + packageName + " process=" + android.os.Process.myPid())
        CrashLog.contextSupplier = {
            AssistantMemory.snapshot().takeLast(20)
                .joinToString("\n") { "${it.tag}: ${it.message}" }
        }
        instance = this
        NovaDns.provider = settings.settings.value.dns
        // Play-first main path: do not start System B, background harvesters,
        // AddonFinder or registry syncs during detail/playback. Those are the
        // machinery that starved ExoPlayer on weak networks. The legacy branch
        // keeps all of them; toggling play-first off restores them on restart.
        val playFirstBoot = settings.settings.value.playFirst
        if (playFirstBoot) {
            dev.nova.tv.data.repo.DiagTrace.log(
                "PLAYFIRST",
                "boot main path: plane/harvesters/addon-finder/registry-sync disabled"
            )
        }
        if (!playFirstBoot) {
        // System B (nova-source-plane.md): zero-network-bytes cold boot mmap of
        // `assets/nova_plane.pack` (1,100+ compiled template slots). Runs alongside
        // System A (`sourceOrchestrator` / `SourceEngine`) as a competing fast lane.
        runCatching {
            val isTv = packageManager.hasSystemFeature("android.software.leanback")
            val plane = app.nova.plane.PlaneBoot.start(this, http.okHttp, isTv = isTv)
            DiagTrace.log(
                "PLANE",
                "boot readyMs=${app.nova.plane.api.BootTrace.planeReadyMs} rows=${app.nova.plane.api.BootTrace.packRowCount} families=${app.nova.plane.api.BootTrace.packFamilyCount} degraded=${app.nova.plane.api.BootTrace.degradedReason ?: "none"}"
            )
            if (plane.activeHosts().isEmpty()) {
                DiagTrace.log("PLANE", "empty pack — System A handles all traffic")
            }
        }
        // Immediately sync any previously discovered addons from the purple-version pool,
        // then automatically run AddonFinder in the background on startup to fill up to
        // the 10,000-addon pool without blocking the UI or playback.
        appScope.launch(Dispatchers.IO) {
            runCatching {
                val synced = addonManagerStore.syncFromFinderPool(this@NovaApplication)
                DiagTrace.log("ADDON_FINDER", "boot synced existing pool addons=$synced")
                addonLaneEngine.prewarm(limit = 16)
            }
            kotlinx.coroutines.delay(2_000L)
            runCatching {
                dev.nova.finder.addon.AddonFinder(
                    ctx = this@NovaApplication,
                    logger = { msg -> DiagTrace.log("ADDON_FINDER", msg) },
                    onFlush = { runCatching { addonManagerStore.syncFromFinderPool(this@NovaApplication) } }
                ).run(
                    budgetMs = 240_000L,
                    workers = dev.nova.finder.addon.AddonFinder.DEFAULT_WORKERS,
                    targetPool = dev.nova.finder.addon.AddonFinder.TARGET_POOL_SIZE
                )
            }
        }
        // Run the existing continuous server and addon engines alongside the
        // bounded AddonFinder. Each harvester installs safe discoveries in the
        // background; neither engine is replaced or duplicated here.
        appScope.launch(Dispatchers.IO) {
            runCatching { serverHarvester.start() }
            runCatching { dev.nova.addon.AddonContinuousHarvester.shared(addonManagerStore).start() }
        }
        // Every few days, probe the hardcoded native servers and auto-remove
        // the ones that stay dead (see NativeServerHealth).
        appScope.launch { runCatching { NativeServerHealth.sweepIfDue(http, library, this@NovaApplication) } }
        } // end legacy boot-time background machinery
        // Boot must be quiet on the play-first path: no pack/feed ingest,
        // gateway metadata refresh, registry sync, or automatic download
        // resume competing with the first frame.
        if (!playFirstBoot) {
            appScope.launch(Dispatchers.IO) {
                runCatching {
                    assets.open("nova_recipe_pack.json").bufferedReader().use { it.readText() }
                        .let { sourceOrchestrator.registries.ingestBundledPack(it, "bundled") }
                }
                runCatching {
                    assets.open("nova_verified_100.json").bufferedReader().use { it.readText() }
                        .let { raw ->
                            val added = sourceOrchestrator.dynamicPool.ingestFeedJson(raw)
                            DiagTrace.log("DYNAMIC_POOL", "loaded bundled verified_100 asset added=$added ${sourceOrchestrator.dynamicPool.statusSummary()}")
                        }
                }
                runCatching {
                    assets.open("nova_mega_servers.json").bufferedReader().use { it.readText() }
                        .let { raw ->
                            val added = sourceOrchestrator.dynamicPool.ingestFeedJson(raw)
                            DiagTrace.log("DYNAMIC_POOL", "loaded bundled mega_servers asset added=$added ${sourceOrchestrator.dynamicPool.statusSummary()}")
                        }
                }
                runCatching {
                    sourceOrchestrator.registries.syncAll(SourceRegistryEngine.DEFAULT_REFRESH_INTERVAL_MS)
                }
            }
            appScope.launch(Dispatchers.IO) {
                runCatching { mrNovaOrchestrator.refreshGatewayMetadata() }
            }
            // Mobile-data download pauses resume by themselves back on
            // unmetered Wi-Fi (and once at launch if already on it).
            runCatching {
                val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                    as android.net.ConnectivityManager
                cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        if (!isNetworkMetered()) downloads.resumeMeteredPaused()
                    }
                })
            }
            if (!isNetworkMetered()) downloads.resumeMeteredPaused()
        }
    }

    companion object {
        lateinit var instance: NovaApplication
            private set
    }
}
```

### `main/java/dev/nova/tv/finder/SourceEngine.kt`

MODIFIED — `TitleRequest.playFirst`, capped seed/snapshot, `playFirstResolve` with wave refill, per-episode `playFirstFill`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.repo.DiagTrace

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.repo.DirectSource
import dev.nova.tv.data.repo.ServerBinding
import dev.nova.tv.data.repo.SiteYield
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.servers.ServerFinder
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.SiteHost
import dev.nova.tv.finder.plugin.NativeStreamPlugin
import dev.nova.tv.finder.plugin.NativeHit
import dev.nova.tv.finder.plugin.PluginEngine
import dev.nova.tv.finder.plugin.PluginHit
import dev.nova.tv.finder.plugin.PluginOutcome
import dev.nova.tv.finder.plugin.PluginResult
import dev.nova.tv.finder.plugin.PluginRegistry
import dev.nova.tv.finder.plugin.PluginRequest
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.finder.pool.ServerHarvester
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.player.engine.ServerPlaybackEngine
import dev.nova.tv.finder.pool.ServerPool
import dev.nova.tv.player.HostHealth
import dev.nova.tv.player.ProbeResult
import dev.nova.tv.player.StreamProbe
import dev.nova.tv.player.StreamRanker
import dev.nova.tv.player.PlayFirstConfig
import dev.nova.tv.player.PlayFirstMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** The three finders the user can switch on and off. */
enum class FinderKind(val label: String) {
    ZEROPLAY("ZeroPlay finder"),
    STREMIO("Stremio finder"),
    TITLE("Title finder")
}

/** What the engine is asked: one film, or one episode. */
data class TitleRequest(
    val meta: MetaPreview,
    val season: Int = 0,
    val episode: Int = 0,
    val finders: Set<FinderKind> = FinderKind.entries.toSet(),
    val preferDualAudio: Boolean = false,
    /** Standard play target, from Settings; best available by default. */
    val preferredQuality: String = "auto",
    /**
     * Catalogue titles auto-import the native TMDB-id servers during
     * resolve, so server sources exist without a manual Title-finder run.
     * Off for internal probe resolves (finder tests on shelf titles).
     */
    val autoImportNative: Boolean = false,
    /**
     * Force a fresh native-provider sweep even when directs are already
     * imported for this title (the Sources sheet's "Sweep servers").
     */
    val refreshNative: Boolean = false,
    /** Server sweep depth (§51): FAST stops after two site waves; DEEP walks them all. */
    val serverDepth: ServerDepth = ServerDepth.FAST,
    /** Bypass fresh-miss caches (sweep/title-finder). */
    val forceServerRetry: Boolean = false,
    /**
     * Play-first main lane (default off for legacy callers/tests): one lane,
     * max 6 health-ranked candidates, no pre-play probing or deep validation.
     */
    val playFirst: Boolean = false
) {
    val type: String get() = if (meta.isSeries) "series" else "movie"
    val streamId: String get() = FinderRules.catalogueId(meta.id, meta.isSeries, season, episode)
    /** The one canonical identity server code reads (§51). */
    val identity: CatalogueIdentity get() = CatalogueIdentity.from(meta, season, episode)
}

/** How far a resolve walks the searchable sites (§51 waves). */
enum class ServerDepth { FAST, DEEP }

/**
 * Why a resolve ended with what it did (§51) — carried in every
 * intermediate and final snapshot so no outcome is unexplained.
 */
data class ServerDiagnostics(
    val identityKey: String = "",
    val eligibleNativeCount: Int = 0,
    val triedNativeCount: Int = 0,
    val eligibleSiteCount: Int = 0,
    val triedSiteCount: Int = 0,
    val matchedPages: List<String> = emptyList(),
    val playableCount: Int = 0,
    val outcomes: Map<String, Int> = emptyMap(),
    val boundServerCount: Int = 0,
    val linkedDirectCount: Int = 0,
    val exactPageHits: Int = 0,
    /** Entry-state tallies (§52), filled from the snapshot's entries. */
    val listedCount: Int = 0,
    val readyCount: Int = 0,
    val unavailableCount: Int = 0,
    val failedCount: Int = 0,
    /** Directory fleet tallies (§53): natives / sites / embed hosts. */
    val directoryNativeCount: Int = 0,
    val directorySiteCount: Int = 0,
    val directoryEmbedCount: Int = 0
) {
    val line: String
        get() {
            val o = outcomes.entries.joinToString(", ") { "${it.key}=${it.value}" }
            return "identity=$identityKey native=$triedNativeCount/$eligibleNativeCount " +
                "sites=$triedSiteCount/$eligibleSiteCount playable=$playableCount " +
                "bound=$boundServerCount linked=$linkedDirectCount exact=$exactPageHits " +
                "entries=$listedCount ready=$readyCount unavail=$unavailableCount failed=$failedCount directory=$directoryNativeCount/$directorySiteCount/$directoryEmbedCount" +
                if (o.isNotBlank()) " outcomes=$o" else ""
        }
}

/** One progressive update. The list is always ranked and always playable. */
data class SourceSnapshot(
    val streams: List<Stream> = emptyList(),
    val probes: Map<String, ProbeResult> = emptyMap(),
    val running: Set<String> = emptySet(),
    val installed: List<String> = emptyList(),
    val done: Boolean = false,
    /** Server-resolution diagnostics (§51), present in every snapshot. */
    val serverDiagnostics: ServerDiagnostics = ServerDiagnostics(),
    /**
     * Instant server refs (§52): every listed server row with its state,
     * including FAILED/UNAVAILABLE outcome rows that carry no stream.
     * Stream rows are 1:1 with [streams] (same order); outcome rows
     * append after. UI renders entries; legacy code reads [streams].
     */
    val entries: List<SourceEntry> = emptyList(),
    /** Monotonic per-snapshot revision so the UI can diff row upgrades. */
    val revision: Long = 0L
) {
    val readyCount: Int get() = entries.count { it.isReady }
    val listedCount: Int get() = entries.size
    /** bits/s to seed the player with, from the top source's probe. */
    val bandwidthEstimate: Long get() = StreamRanker.bandwidthEstimate(streams.firstOrNull()?.url?.let { probes[it] })
}

/**
 * The multi-threaded source engine.
 *
 * Opening a title starts every source at once on a bounded IO pool and merges
 * results as they arrive, so the Play button is live after the first answer
 * rather than after the slowest one:
 *
 *   installed addons ──┐
 *   ZeroPlay finder ───┤  (discover, then verify against this exact id)
 *   Stremio finder ────┼─► merge ─► size cap / no torrents ─► probe ─► rank ─► UI
 *   Title finder ──────┤  (verify every known candidate + the user's websites)
 *   websites ──────────┘
 *
 * Discovery is cached for [DISCOVERY_TTL_MS], so after the first title the
 * finders cost one `/stream` call per candidate, not a directory read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceEngine(
    private val library: LibraryStore,
    private val probe: StreamProbe,
    /** Site-discovery crawler (finder/servers); null in tests. */
    private val siteFinder: ServerFinder? = null,
    /**
     * Shared check-on-click engine (§52, §58 registry-backed): the single
     * resolve path for native servers. Warm-up extraction and a user pick
     * of the same server join one in-flight resolve (deduped by embed URL
     * inside the engine) instead of racing two extractions. Null in tests.
     */
    private val serverEngine: ServerPlaybackEngine? = null,
    /** Raw HTTP for the saved-site search leg + paste-resolve (§58 Stage C). */
    private val http: dev.nova.tv.data.remote.HttpClient? = null,
    /** Unified 5-engine orchestrator (health ranking + parallel racing + validation + dedupe). */
    private val orchestrator: SourceEngineOrchestrator? = null,
    /** Generic WebView page-hydrator backup for lazy AJAX / empty-iframe watch pages (3.26.0). */
    private val pageHydrator: (suspend (String) -> dev.nova.tv.finder.website.HydratedPage)? = null
) {
    /** At most [PARALLELISM] network calls at once, across every finder. */
    private val io = Dispatchers.IO.limitedParallelism(PARALLELISM)
    private val background = CoroutineScope(SupervisorJob() + io)
    /** Providers attempted per title/episode key, so fill never mixes visits. */
    private val playFirstAttemptedProviders = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** Plugin engine (§48): runs the whole installed plugin fleet —
     *  site projects, direct links and native servers — in parallel,
     *  emitting hits in completion order into the Details sources. */
    private val pluginEngine = PluginEngine()

    /**
     * Optional live activity lines (see FinderNarrator), set by the UI layer
     * at startup. Extraction legs call [narrate]; a throwing listener can
     * never break a sweep.
     */
    @Volatile var activityListener: ((String) -> Unit)? = null

    private fun narrate(line: String) {
        runCatching { activityListener?.invoke(line) }
    }



    /**
     * Native-provider import leg (Details Title finder): for each
     * hardcoded native server (VidFast, VidLink, VidSrc, ...), synthesize
     * its embed URL from the locked TMDB id, extract the m3u8s behind it,
     * and persist them as direct sources for exactly this
     * title/episode. Providers run in parallel (bounded): every
     * provider that answers is imported, handed out via [onImported]
     * in completion order. Returns how many were newly imported.
     */
    suspend fun importNativeProviders(
        request: TitleRequest,
        onImported: (suspend (List<DirectSource>) -> Unit)? = null,
        onRetracted: (suspend (List<DirectSource>) -> Unit)? = null,
        /** Every provider answer including empties (§51 diagnostics). */
        onResult: (suspend (PluginHit) -> Unit)? = null,
        /** Restrict to these providers (§52 warm-up lane); null = the whole fleet. */
        onlyProviderIds: Set<String>? = null
    ): Int {
        val identity = request.identity
        val tmdb = identity.tmdbId
        if (tmdb == null) {
            // Silent zero here is why a title can show no servers with
            // no explanation anywhere. Say it in Activity instead.
            narrate("No TMDB id on this catalogue entry, so the native servers cannot be linked to it yet - its servers come from your saved sites.")
            return 0
        }
        val key = identity.canonicalKey
        narrate(FinderNarrator.nativeStart(request.meta.name))
        // Every non-removed provider is asked, alive ones first. The
        // health sweep's dead mark comes from homepage probes only -
        // homepages are the most bot-defended page a provider has, and
        // excluding on that signal alone is how a title ends up with a
        // single source while twenty working providers sit idle. A
        // "dead" provider that serves a real stream is revived below.
        val deadIds = library.deadNativeIds()
        val providers = library.nativeSweepTargets()
            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
            .filter { onlyProviderIds == null || it.id in onlyProviderIds }
            .sortedBy { it.id in deadIds }
        if (providers.isEmpty()) return 0
        val imported = java.util.concurrent.atomic.AtomicInteger(0)
        val successes = java.util.concurrent.atomic.AtomicInteger(0)
        // Plugin engine (§48): each native server is a plugin whose
        // getStreams synthesizes its embed URL for this exact TMDB id
        // and extracts the media behind it (extractNativeUrl above).
        // The engine fans them all out in parallel and hands hits back
        // in completion order, so the first server to answer reaches
        // the sheet immediately — slow providers trail behind instead
        // of blocking fast ones.
        val providersById = providers.associateBy { PluginRegistry.nativePluginId(it.id) }
        val plugins = providers.map { provider ->
            NativeStreamPlugin(
                provider = provider,
                extract = { url -> extractNativeUrl(url, provider) },
                toStream = { prov, hit ->
                    directStream(
                        DirectSource(
                            key, hit.url, prov.name, hit.referer,
                            headers = hit.headers, subtitles = hit.subtitles
                        ),
                        request
                    )
                }
            )
        }
        val pluginRequest = PluginRequest(
            tmdbId = tmdb,
            title = request.meta.name,
            year = identity.year.take(4),
            isSeries = request.meta.isSeries,
            season = request.season.coerceAtLeast(1),
            episode = request.episode.coerceAtLeast(1),
            siteQuery = WebsiteRules.Query(titles = listOf(request.meta.name))
        )
        var tried = 0
        coroutineScope {
            val scope = this
            val emitters = mutableListOf<Job>()
            val summary = pluginEngine.run(
                plugins = plugins,
                request = pluginRequest,
                concurrency = PluginEngine.NATIVE_CONCURRENCY,
                onResult = onResult,
                onHit = { hit ->
                    val provider = providersById[hit.plugin.id]
                    if (provider != null) {
                        val directs = hit.streams.mapNotNull { s ->
                            s.url?.let { url ->
                                DirectSource(
                                    key, url, provider.name,
                                    s.requestHeaders["Referer"]?.takeIf { it.isNotBlank() },
                                    headers = s.requestHeaders,
                                    subtitles = s.videoSubtitles
                                )
                            }
                        }
                        if (directs.isNotEmpty()) {
                            // Emit first, verify alongside (the §46
                            // contract): extraction landing IS the title
                            // check for a TMDB-minted URL; only a
                            // clearly-not-media light-check verdict
                            // retracts, and verification runs outside
                            // the engine loop so it cannot delay the
                            // next provider's arrival.
                            emitters += scope.launch {
                                try {
                                    successes.incrementAndGet()
                                    narrate(FinderNarrator.nativeHit(provider.name, directs.size))
                                    onImported?.invoke(directs)
                                    val verdicts = coroutineScope {
                                        directs.map { d ->
                                            async { d to probe.lightCheck(directStream(d, request)) }
                                        }.awaitAll()
                                    }
                                    val dead = verdicts
                                        .filter { it.second == StreamProbe.LightVerdict.DEAD }
                                        .map { it.first }
                                    val live = directs - dead.toSet()
                                    if (dead.isNotEmpty()) {
                                        narrate(FinderNarrator.nativeDrop(provider.name))
                                        onRetracted?.invoke(dead)
                                    }
                                    if (live.isNotEmpty()) {
                                        imported.addAndGet(library.addDirectSources(key, live))
                                        if (provider.id in deadIds) library.reviveNativeProvider(provider.id)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                }
                            }
                        }
                    }
                }
            )
            tried = summary.tried
            emitters.forEach { it.join() }
        }
        DiagTrace.log("NATIVE", "import sweep done tried=" + tried + " imported=" + imported.get() + " successes=" + successes.get())
        if (tried > 0) narrate(FinderNarrator.nativeSummary(imported.get(), successes.get(), tried))
        return imported.get()
    }

    /**
     * m3u8s behind one native-provider embed URL: embed-host extractors
     * first, then provider protocols, then the full website resolution
     * chain (static stages, then the WebView sniffer) under a timeout.
     */
    private suspend fun extractNativeUrl(url: String, provider: NativeProvider? = null): List<NativeHit> {
        // §58: the shared engine IS the resolve path — one Streamflix
        // registry dispatch behind it. Pass the provider name and group
        // so pass 4 fallback and diagnostics see the real server identity.
        val eng = serverEngine ?: run {
            DiagTrace.log("NATIVE", "extract " + DiagTrace.urlPreview(url) + " -> no serverEngine")
            return emptyList()
        }
        val entry = Stream(
            url = url,
            name = provider?.name,
            sourceName = provider?.name.orEmpty(),
            behaviorHints = provider?.let {
                StreamHints(bingeGroup = "website:native:${it.id}")
            }
        )
        val shaped = eng.resolve(entry)
        if (shaped?.url.isNullOrBlank()) {
            val err = eng.lastError(url) ?: "no media"
            DiagTrace.log("NATIVE", "extract " + DiagTrace.urlPreview(url) + " -> " + err)
            return emptyList()
        }
        DiagTrace.log("NATIVE", "extract " + DiagTrace.urlPreview(url) + " -> " + DiagTrace.urlPreview(shaped.url) + " subs=" + shaped.videoSubtitles.size)
        val resolved = shaped.url?.takeIf { it.isNotBlank() } ?: return emptyList()
        return listOf(
            NativeHit(
                url = resolved,
                referer = shaped.requestHeaders["Referer"]?.takeIf { it.isNotBlank() } ?: url,
                headers = shaped.requestHeaders,
                subtitles = shaped.videoSubtitles
            )
        )
    }

    /**
     * Paste-a-link resolution (§58 Stage C): the pasted URL itself first
     * (embed pages the registry understands), then the page's embeds and
     * direct media, parsed by [WebsiteRules] and cracked by the registry.
     * Never throws; empty when nothing playable is behind the link.
     */
    suspend fun resolvePastedUrl(rawUrl: String): List<NativeHit> {
        val url = WebsiteRules.guardUrl(dev.nova.tv.finder.website.WebsiteInput.normaliseInput(rawUrl))?.toString()
            ?: return emptyList()
        DiagTrace.log("PASTE", "resolve " + DiagTrace.urlPreview(url))
        val out = mutableListOf<NativeHit>()
        out += runCatching { extractNativeUrl(url) }.getOrDefault(emptyList())
        DiagTrace.log("PASTE", "direct extract -> " + out.size + " hit(s)")
        val client = http
        if (out.isEmpty() && client != null) {
            val reqHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(url)
            val html = runCatching {
                dev.nova.tv.finder.website.HeaderPolicy.getWithBareHeaderFallback(client, url, reqHeaders)
            }.getOrNull()
            if (!html.isNullOrBlank() && !dev.nova.tv.finder.website.SniffMediaFilter.isParkedOrForSaleHtml(html)) {
                val watch = runCatching { WebsiteRules.parseWatch(html, url) }.getOrNull()
                DiagTrace.log("PASTE", "parseWatch embeds=" + (watch?.embeds?.size ?: -1) + " direct=" + (watch?.direct?.size ?: -1))
                if (watch != null) {
                    for (embed in watch.embeds.take(12)) {
                        out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList())
                    }
                    for (direct in watch.direct.take(6)) {
                        out += NativeHit(
                            url = direct,
                            referer = url,
                            headers = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(direct, referer = url),
                            mimeHint = dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(direct),
                            parentEmbedUrl = url
                        )
                    }
                }
                // Backup method (3.26.0–3.27.0): escalate deferred/lazy AJAX shells to generic WebView hydration,
                // carrying captured per-track headers, subtitles, parentEmbedUrl, and MIME hints forward.
                val hydrator = pageHydrator
                if ((out.isEmpty() || WebsiteRules.isLazyAjaxShell(html)) && hydrator != null) {
                    val hydrated = runCatching { hydrator.invoke(url) }.getOrNull()
                    if (hydrated != null) {
                        val pageSubs = hydrated.subtitles.map { sub ->
                            dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                        }
                        for (embed in hydrated.embeds.take(12)) {
                            out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                                hit.copy(
                                    subtitles = (hit.subtitles + pageSubs).distinctBy { it.url },
                                    parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed }
                                )
                            }
                        }
                        for (m in hydrated.media.take(6)) {
                            val ref = m.referer.ifBlank { url }
                            val mergedSubs = (m.subtitles.map { sub ->
                                dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                            } + pageSubs).distinctBy { it.url }
                            out += NativeHit(
                                url = m.url,
                                referer = ref,
                                headers = m.headers.ifEmpty {
                                    dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(m.url, referer = ref)
                                },
                                subtitles = mergedSubs,
                                mimeHint = m.mimeHint.ifBlank { dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(m.url) },
                                parentEmbedUrl = m.parentEmbedUrl.ifBlank { url }
                            )
                        }
                    }
                }
            } else if (html.isNullOrBlank()) {
                val hydrator = pageHydrator
                val hydrated = if (hydrator != null) runCatching { hydrator.invoke(url) }.getOrNull() else null
                if (hydrated != null) {
                    val pageSubs = hydrated.subtitles.map { sub ->
                        dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                    }
                    for (embed in hydrated.embeds.take(12)) {
                        out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                            hit.copy(
                                subtitles = (hit.subtitles + pageSubs).distinctBy { it.url },
                                parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed }
                            )
                        }
                    }
                    for (m in hydrated.media.take(6)) {
                        val ref = m.referer.ifBlank { url }
                        val mergedSubs = (m.subtitles.map { sub ->
                            dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                        } + pageSubs).distinctBy { it.url }
                        out += NativeHit(
                            url = m.url,
                            referer = ref,
                            headers = m.headers.ifEmpty {
                                dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(m.url, referer = ref)
                            },
                            subtitles = mergedSubs,
                            mimeHint = m.mimeHint.ifBlank { dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(m.url) },
                            parentEmbedUrl = m.parentEmbedUrl.ifBlank { url }
                        )
                    }
                }
            }
        }
        val deduped = out.distinctBy { it.url }
        DiagTrace.log("PASTE", "resolve done hits=" + deduped.size)
        return deduped
    }

    /** One searched site's outcome: registry hits behind its best title page. */
    private data class SitePageHits(val hits: List<NativeHit>, val pageUrl: String, val score: Int)

    /**
     * Search one saved site for [query] (§58 Stage C): its search templates
     * (stored, else the common shapes) -> best-scoring title page (>=
     * [minScore]) -> that page's embeds cracked by the registry, plus any
     * direct media found on the page. Series hub pages fall through to
     * their episode page. Never throws (cancellation propagates).
     */
    private suspend fun searchSiteForHits(
        site: SavedWebsite,
        query: WebsiteRules.Query,
        searchText: String,
        minScore: Int = 80
    ): SitePageHits? {
        val client = http ?: return null
        val ua = mapOf("User-Agent" to WebsiteRules.BROWSER_UA)
        val homeHtml = runCatching { client.get(site.url, headers = ua, attempts = 1) }.getOrNull().orEmpty()
        val discovered = if (homeHtml.isNotBlank()) {
            runCatching { WebsiteRules.searchTemplatesFromHtml(homeHtml, site.url) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        // Try up to 8 templates (prioritising WordPress /?s={q} & discovered forms)
        // and skip fake-200 homepage echoes so sites like wlext.is never stop early.
        val templates = (discovered + site.templates + WebsiteRules.commonSearchTemplates(site.url))
            .filter { it.isNotBlank() }
            .distinct()
            .take(8)
        var best: Pair<WebsiteRules.Candidate, Int>? = null
        for (template in templates) {
            val searchUrl = runCatching { WebsiteRules.buildSearchUrl(template, searchText) }.getOrNull() ?: continue
            val isAjax = template.contains("/livesearch", ignoreCase = true) ||
                template.contains("/ajax/", ignoreCase = true) ||
                template.contains("/api/", ignoreCase = true)
            val searchHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(
                targetUrl = searchUrl,
                referer = dev.nova.tv.finder.website.HeaderPolicy.originRefererOf(site.url),
                ajax = isAjax
            )
            val html = runCatching {
                dev.nova.tv.finder.website.HeaderPolicy.getWithBareHeaderFallback(client, searchUrl, searchHeaders)
            }.getOrNull() ?: continue
            if (homeHtml.isNotBlank() && WebsiteRules.isFakeHomepageEcho(homeHtml, html)) {
                DiagTrace.log("SITE", "echo skipped ${site.name} tpl=${template.take(48)}")
                continue
            }
            val cands = runCatching { WebsiteRules.parseResultLinks(html, searchUrl) }.getOrDefault(emptyList())
            for (cand in cands) {
                val score = runCatching { WebsiteRules.titleScore(cand, query) }.getOrDefault(0)
                if (score >= minScore && (best == null || score > best.second)) best = cand to score
            }
            if (best != null) break
        }
        val (candidate, score) = best ?: return null
        var pageUrl = candidate.url
        var hits = hitsFromWatchPage(pageUrl)
        if (hits.isEmpty() && query.isSeries) {
            val hubHtml = runCatching { client.get(candidate.url, headers = ua) }.getOrNull()
            val epUrl = hubHtml?.let {
                runCatching { WebsiteRules.findEpisodeUrl(it, candidate.url, query.season, query.episode) }.getOrNull()
            } ?: runCatching {
                WebsiteRules.adjustEpisodeInUrl(candidate.url, query.season, query.episode)
            }.getOrNull()
            if (!epUrl.isNullOrBlank() && epUrl != candidate.url) {
                pageUrl = epUrl
                hits = hitsFromWatchPage(epUrl)
            }
        }
        return SitePageHits(hits, pageUrl, score)
    }


    /**
     * Registry hits behind one watch page: its embeds cracked by the
     * registry (cap 3) plus direct media found on the page (cap 2).
     * Shared by the site search and the binding fast-path (§58 Stage D).
     */
    private suspend fun hitsFromWatchPage(pageUrl: String): List<NativeHit> {
        val client = http ?: return emptyList()
        val reqHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(pageUrl)
        val html = runCatching {
            dev.nova.tv.finder.website.HeaderPolicy.getWithBareHeaderFallback(client, pageUrl, reqHeaders)
        }.getOrNull().orEmpty()
        if (html.isNotBlank() && dev.nova.tv.finder.website.SniffMediaFilter.isParkedOrForSaleHtml(html)) {
            return emptyList()
        }
        val out = mutableListOf<NativeHit>()
        // Method 1 (fastest, primary): static HTML parseWatch + direct media.
        val watch = if (html.isNotBlank()) runCatching { WebsiteRules.parseWatch(html, pageUrl) }.getOrNull() else null
        if (watch != null) {
            for (embed in watch.embeds.take(4)) {
                out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                    hit.copy(parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed })
                }
            }
            for (direct in watch.direct.take(2)) {
                out += NativeHit(
                    url = direct,
                    referer = pageUrl,
                    headers = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(direct, referer = pageUrl),
                    mimeHint = dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(direct),
                    parentEmbedUrl = pageUrl
                )
            }
        }
        // Method 2 (backup, 3.26.0–3.27.0): escalate empty or lazy AJAX/click-to-load shells
        // to the generic WebView page-hydrator, preserving ALL captured headers, subtitles,
        // parentEmbedUrl, and MIME hints (never dropping them).
        val needsHydrate = out.isEmpty() || WebsiteRules.isLazyAjaxShell(html)
        val hydrator = pageHydrator
        if (needsHydrate && hydrator != null) {
            val hydrated = runCatching { hydrator.invoke(pageUrl) }.getOrNull()
            if (hydrated != null) {
                DiagTrace.log("HYDRATE", "page embeds=${hydrated.embeds.size} media=${hydrated.media.size} subs=${hydrated.subtitles.size}")
                val pageSubs = hydrated.subtitles.map { sub ->
                    dev.nova.tv.data.model.SubtitleRef(
                        id = sub.label.ifBlank { sub.lang },
                        url = sub.url,
                        lang = sub.lang,
                        label = sub.label
                    )
                }
                for (embed in hydrated.embeds.take(6)) {
                    out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                        hit.copy(
                            subtitles = (hit.subtitles + pageSubs).distinctBy { it.url },
                            parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed }
                        )
                    }
                }
                for (m in hydrated.media.take(3)) {
                    val ref = m.referer.ifBlank { pageUrl }
                    val mergedSubs = (m.subtitles.map { sub ->
                        dev.nova.tv.data.model.SubtitleRef(
                            id = sub.label.ifBlank { sub.lang },
                            url = sub.url,
                            lang = sub.lang,
                            label = sub.label
                        )
                    } + pageSubs).distinctBy { it.url }
                    out += NativeHit(
                        url = m.url,
                        referer = ref,
                        headers = m.headers.ifEmpty {
                            dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(m.url, referer = ref)
                        },
                        subtitles = mergedSubs,
                        mimeHint = m.mimeHint.ifBlank { dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(m.url) },
                        parentEmbedUrl = m.parentEmbedUrl.ifBlank { pageUrl }
                    )
                }
            }
        }
        return out.distinctBy { it.url }
    }

    /** The installed plugin fleet (every active site + native server)
     *  as a CloudStream-style repo manifest, for export/debug (§48). */
    fun pluginManifestJson(): String = PluginRegistry.manifestJson(library.websites.value)

    /**
     * Catalogue-search leg: playable matches from the user's OWN saved
     * websites for a free-text query. The catalogue itself is addon-fed
     * (websites expose no browsable catalogue), so server hits attach to
     * search as direct playable results. Bounded fan-out + overall budget;
     * never throws.
     */
    suspend fun searchWebsites(text: String, capSites: Int = WEBSITE_SEARCH_CAP): List<Stream> {
        // §58 Stage C: restored on the registry — the viewer's saved sites
        // are searched by their templates and the best page's embeds are
        // cracked like any native embed. Bounded fan-out; never throws.
        if (http == null) return emptyList()
        val sites = library.websites.value
            .filter { !library.isPluginDisabled(PluginRegistry.sitePluginId(it.url)) }
            .take(capSites)
        if (sites.isEmpty()) return emptyList()
        val query = WebsiteRules.Query(titles = listOf(text))
        val out = java.util.Collections.synchronizedList(mutableListOf<Stream>())
        coroutineScope {
            sites.chunked(SITE_CONCURRENCY).forEach { batch ->
                batch.map { site ->
                    async {
                        val found = try {
                            searchSiteForHits(site, query, text, minScore = 60)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        } ?: return@async
                        val label = site.name.ifBlank { SiteHost.hostKey(site.url) }
                        for (hit in found.hits) {
                            out += Stream(
                                url = hit.url,
                                name = label,
                                title = text,
                                behaviorHints = StreamHints(
                                    proxyHeaders = ProxyHeaders(
                                        request = hit.headers.ifEmpty {
                                            mapOf(
                                                "Referer" to hit.referer,
                                                "User-Agent" to WebsiteRules.BROWSER_UA
                                            )
                                        }
                                    ),
                                    bingeGroup = "website:site:" + SiteHost.hostKey(site.url)
                                ),
                                sourceName = label,
                                sourceBase = hit.referer,
                                videoSubtitles = hit.subtitles
                            )
                        }
                    }
                }.awaitAll()
            }
        }
        DiagTrace.log("SITE", "searchWebsites text=" + text + " sites=" + sites.size + " streams=" + out.size)
        return out.distinctBy { it.url }
    }

    /** An imported direct source as a primary-tier [Stream] (mirrors WebsiteFinder.toStream). */
    private fun directStream(d: DirectSource, request: TitleRequest): Stream {
        val title = request.meta.name +
            if (request.meta.isSeries) " S${request.season.coerceAtLeast(1)}E${request.episode.coerceAtLeast(1)}" else ""
        val s = Stream(
            url = d.url,
            name = d.label,
            title = title,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(
                    request = d.headers.ifEmpty {
                        mapOf(
                            "Referer" to (d.referer ?: ""),
                            "User-Agent" to WebsiteRules.BROWSER_UA
                        )
                    }
                ),
                bingeGroup = "website:direct:${d.titleKey}"
            ),
            sourceName = d.label,
            sourceBase = d.referer.orEmpty(),
            videoSubtitles = d.subtitles
        )
        return if (FinderRules.classifyStream(s) is FinderRules.Verdict.Rejected) s.copy(url = null) else s
    }

    /**
     * One budgeted round of the site-discovery crawler ([siteFinder]): every
     * verified streaming site is saved as a user website, which makes it a
     * primary-tier server source from then on (see [serverFirstTier]), until
     * the viewer removes it in Sources. Returns how many sites were newly
     * saved (capped per round so the Sources list stays readable).
     */
    /**
     * One unchecked native-server entry (§50): all 22 servers are listed
     * for a catalogue title the moment the title opens, embed URL and all;
     * picking one runs the title check in the player (ServerPlaybackEngine)
     * instead of gating the whole sheet on 22 parallel extractions first.
     * Background extraction still upgrades entries as servers answer.
     */
    private fun nativeServerEntry(provider: NativeProvider, request: TitleRequest, tmdb: Long): Stream {
        val identity = request.identity
        val embed = dev.nova.tv.finder.website.HeaderPolicy.resolveProviderUrl(
            provider = provider,
            tmdbId = tmdb,
            title = identity.title,
            year = identity.year,
            imdbId = identity.imdbId.orEmpty(),
            isSeries = request.meta.isSeries,
            season = request.season,
            episode = request.episode
        )
        val title = request.meta.name +
            if (request.meta.isSeries) " S${request.season.coerceAtLeast(1)}E${request.episode.coerceAtLeast(1)}" else ""
        val requestHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(
            targetUrl = embed,
            referer = dev.nova.tv.finder.website.HeaderPolicy.originRefererOf(provider.homeUrl)
        )
        return Stream(
            url = embed,
            name = provider.name,
            title = title,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = requestHeaders),
                bingeGroup = "website:native:${provider.id}"
            ),
            sourceName = provider.name,
            sourceBase = provider.homeUrl
        )
    }

    /**
     * Instant seed (§52): every server row the title opens with, built
     * ONLY from already-loaded local state — persisted direct links
     * (READY), the native fleet (LISTED unchecked), positive site
     * bindings (LISTED saved title pages). No network, no probing.
     * Background work upgrades these same rows in place (stable ref
     * ids), so servers are visible on the first detail frame.
     */
    fun seedEntries(request: TitleRequest): List<SourceEntry> {
        val identity = request.identity
        val out = mutableListOf<SourceEntry>()
        library.linkedDirectSources(identity).forEach { d ->
            directStream(d, request).takeIf { it.url != null }
                ?.let { out += it.toSourceEntry(SourceEntryState.READY) }
        }
        val tmdb = identity.tmdbId
        if (orchestrator != null) {
            // Verified-only mode: seed ONLY fresh, already-validated streams
            // from the expiry-aware title cache (answers revisits in <5ms with
            // zero dead/static unchecked rows).
            orchestrator.titleCache.getValidStreams(identity.canonicalKey).forEach { cached ->
                if (!cached.url.isNullOrBlank()) {
                    out += cached.toSourceEntry(SourceEntryState.READY)
                }
            }
        } else if (request.autoImportNative && tmdb != null) {
            val deadIds = library.deadNativeIds()
            library.nativeSweepTargets()
                .filter { it.id !in deadIds }
                .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                .forEach { provider ->
                    val entry = nativeServerEntry(provider, request, tmdb)
                    if (!entry.url.isNullOrBlank()) {
                        out += entry.toSourceEntry(SourceEntryState.LISTED)
                    }
                }
        }
        library.positiveBindings(identity).forEach { b ->
            val page = b.pageUrl ?: return@forEach
            if (!b.serverKey.startsWith("site:")) return@forEach
            out += SourceEntry(
                refId = "sitepage:${b.serverKey}:${page.hashCode().toUInt().toString(16)}",
                kind = SourceEntryKind.SITE,
                label = b.serverKey.removePrefix("site:"),
                state = SourceEntryState.LISTED,
                pageUrl = page,
                detail = "Saved title page"
            )
        }
        // Play-first invariant: never seed more than the candidate cap.
        return if (request.playFirst) PlayFirstConfig.capQueue(out) else out
    }

    /** First-frame snapshot for a freshly opened title (§52). */
    fun seedSnapshot(request: TitleRequest): SourceSnapshot {
        val entries = seedEntries(request)
        val seededStreams = entries.mapNotNull { it.stream }.let {
            if (request.playFirst) PlayFirstConfig.capQueue(it) else it
        }
        return SourceSnapshot(
            streams = seededStreams,
            entries = entries,
            revision = 1L,
            serverDiagnostics = ServerDiagnostics(
                identityKey = request.identity.canonicalKey,
                linkedDirectCount = entries.count { it.kind == SourceEntryKind.DIRECT },
                eligibleNativeCount = entries.count { it.kind == SourceEntryKind.NATIVE },
                listedCount = entries.size,
                readyCount = entries.count { it.isReady }
            )
        )
    }

    suspend fun discoverSites(budgetMs: Long = 180_000L): Int {
        val finder = siteFinder ?: return 0
        narrate(FinderNarrator.discoverStart())
        val report = runCatching { finder.runRound(budgetMs) }.getOrNull() ?: return 0
        narrate("round ${report.roundId}: entered=${report.entered} alive=${report.alive} ms=${report.ms}")
        report.tally.filterValues { it > 0 }.forEach { (o, n) -> narrate("  $o=$n") }
        val existingHosts = library.websites.value.mapTo(HashSet()) { site ->
            site.url.removePrefix("https://").removePrefix("http://").substringBefore('/').removePrefix("www.").lowercase()
        }
        var saved = 0
        val verified = finder.verifiedSites()
        for (site in verified) {
            if (saved >= MAX_DISCOVERED_SITES) break
            val host = site.host.removePrefix("www.").lowercase()
            if (host in existingHosts) continue
            val url = "https://$host/"
            library.addWebsite(
                SavedWebsite(url, host, WebsiteRules.commonSearchTemplates(url).take(4))
            )
            existingHosts += host
            saved++
        }
        DiagTrace.log("DISCOVER", "saved=" + saved + " verified=" + verified.size)
        narrate(FinderNarrator.discoverSummary(saved, verified.size))
        return saved
    }


    fun resolve(request: TitleRequest): Flow<SourceSnapshot> = channelFlow {
        val state = EngineState(request)
        val identity = request.identity
        DiagTrace.log("RESOLVE", "start title=" + request.meta.name + " tmdb=" + identity.tmdbId + " S" + request.season + "E" + request.episode + " autoImportNative=" + request.autoImportNative + " refresh=" + request.refreshNative + " depth=" + request.serverDepth + " forceRetry=" + request.forceServerRetry + " finders=" + request.finders)
        val opBindings = java.util.concurrent.ConcurrentLinkedQueue<ServerBinding>()
        val opYields = java.util.concurrent.ConcurrentHashMap<String, SiteYield>()
        val opOutcomes = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val opMatchedPages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        // Plain captured counters (diagnostics is best-effort; @Volatile
        // is not a legal target for local variables in Kotlin).
        var opTriedSites = 0
        var opEligibleSites = 0
        val opTriedNative = java.util.concurrent.atomic.AtomicInteger(0)
        var opEligibleNative = 0
        var opExactHits = 0
        var opBoundCount = 0
        var opLinkedDirects = 0
        fun outcomeCount(k: String) {
            opOutcomes.computeIfAbsent(k) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()
        }
        fun recordYield(host: String, outcome: PluginOutcome, playable: Int) {
            val y = SiteYield(
                hostKey = host,
                attempts = 1,
                matches = if (outcome == PluginOutcome.STREAMS ||
                    outcome == PluginOutcome.MATCH_NO_MEDIA
                ) 1 else 0,
                playable = playable,
                lastSuccessAt = if (playable > 0) System.currentTimeMillis() else 0
            )
            opYields.compute(host) { _, old ->
                if (old == null) y else old.copy(
                    attempts = old.attempts + y.attempts,
                    matches = old.matches + y.matches,
                    playable = old.playable + y.playable,
                    lastSuccessAt = maxOf(old.lastSuccessAt, y.lastSuccessAt)
                )
            }
        }
        fun durableBinding(
            serverKey: String,
            status: String,
            pageUrl: String? = null,
            score: Int = 0,
            ttlMs: Long = 0
        ) {
            val now = System.currentTimeMillis()
            opBindings += ServerBinding(
                identityKey = identity.canonicalKey,
                serverKey = serverKey,
                pageUrl = pageUrl,
                score = score,
                status = status,
                checkedAt = now,
                expiresAt = if (ttlMs > 0) now + ttlMs else 0
            )
        }
        fun finishServerOperation() {
            val b = opBindings.toList()
            if (b.isNotEmpty()) runCatching { library.recordServerBindings(b) }
            val y = opYields.values.toList()
            if (y.isNotEmpty()) runCatching { library.recordSiteOutcomes(y) }
        }
        state.diagnosticsProvider = {
            val dc = library.directoryCounts()
            ServerDiagnostics(
                identityKey = identity.canonicalKey,
                eligibleNativeCount = opEligibleNative,
                triedNativeCount = opTriedNative.get(),
                eligibleSiteCount = opEligibleSites,
                triedSiteCount = opTriedSites,
                matchedPages = opMatchedPages.toList().distinct().take(20),
                playableCount = state.streamCount(),
                outcomes = opOutcomes.mapValues { it.value.get() },
                boundServerCount = opBoundCount,
                linkedDirectCount = opLinkedDirects,
                exactPageHits = opExactHits,
                directoryNativeCount = dc.first,
                directorySiteCount = dc.second,
                directoryEmbedCount = dc.third
            )
        }
        val last = library.lastSource(request.meta.id)
        state.ctx = StreamRanker.Context(
            runtimeSeconds = request.meta.runtimeSeconds,
            preferredGroup = last?.bingeGroup,
            preferredSource = last?.sourceBase?.ifBlank { null },
            hostScore = HostHealth::score,
            preferDualAudio = request.preferDualAudio,
            preferredQuality = request.preferredQuality
        )

        // §52 seed: local-state rows publish BEFORE any producer starts,
        // so the sheet is populated from the first emission. (The
        // ViewModel seeds the same snapshot synchronously on open.)
        val seeded = seedEntries(request)
        DiagTrace.log("RESOLVE", "seeded=" + seeded.size)
        val playFirst = request.playFirst
        val snapshotCap = if (playFirst) PlayFirstConfig.MAX_CANDIDATES else MAX_SHOWN
        if (playFirst) {
            state.addCapped(seeded.mapNotNull { it.stream }, PlayFirstConfig.MAX_CANDIDATES)
        } else {
            state.add(seeded.mapNotNull { it.stream })
        }
        send(state.snapshot(done = false, maxShown = snapshotCap))

        // Main path: the stripped play-first harness. One lane, capped
        // candidates, no probing, no validation, no harvesters, no parallel
        // systems. The entire legacy multi-engine sweep below is skipped.
        if (playFirst) {
            playFirstResolve(request, state, identity)
            return@channelFlow
        }

        coroutineScope {
            // Verified-only 6-engine pipeline:
            //   1. If titleCache already has >=2 non-expired verified streams
            //      and refreshNative is false, skip the race (<5ms instant hit!).
            //   2. Otherwise race eligible native providers in bounded parallel
            //      waves, deep-validate HLS playlists + first segment, dedupe
            //      shared CDNs LIVE, mark 404s absent for 1h, and publish ONLY
            //      real working streams into state (never static unchecked 26).
            val tmdbForRace = identity.tmdbId
            if (orchestrator != null && serverEngine != null && request.autoImportNative && tmdbForRace != null) {
                val cachedNow = if (request.refreshNative) {
                    orchestrator.titleCache.clearTitle(identity.canonicalKey)
                    emptyList()
                } else {
                    orchestrator.titleCache.getValidStreams(identity.canonicalKey)
                }
                if (cachedNow.size >= 2) {
                    DiagTrace.log("ENGINE", "instant cache hit count=${cachedNow.size} title=${identity.canonicalKey}")
                    narrate("Instant cache: ${cachedNow.size} verified server(s) ready — scanning more…")
                }
                // Always run the continuous background scanner so even cached
                // revisits keep discovering additional verified working servers
                // while you browse or watch (cancelled instantly on title switch).
                val cachedProviderIds = cachedNow
                    .mapNotNull { dev.nova.tv.finder.engines.SourceEngineOrchestrator.providerIdOf(it) }
                    .toSet()
                val deadIds = library.deadNativeIds()
                val eligibleProviders = library.nativeSweepTargets()
                    .filter { it.id !in deadIds }
                    .filter { it.id !in cachedProviderIds }
                    .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                val orderedProviders = orchestrator.rankSeeded(
                    providers = eligibleProviders,
                    skipOpen = true,
                    titleKey = identity.canonicalKey
                )
                val builtInCandidates = orderedProviders
                    .map { nativeServerEntry(it, request, tmdbForRace) }
                    .filter { !it.url.isNullOrBlank() }
                val alreadyQueuedIds = buildSet {
                    addAll(cachedProviderIds)
                    builtInCandidates.mapNotNull { dev.nova.tv.finder.engines.SourceEngineOrchestrator.providerIdOf(it) }
                        .forEach { add(it) }
                }
                val poolExtras = orchestrator.poolCandidates(
                    tmdbId = tmdbForRace,
                    isSeries = request.meta.isSeries,
                    season = request.season,
                    episode = request.episode,
                    titleKey = identity.canonicalKey,
                    excludeIds = alreadyQueuedIds
                )
                // The built-in lane gets priority, while the combined title
                // candidate ceiling remains bounded at the requested 10,000.
                val nativeCandidates = (builtInCandidates + poolExtras)
                    .take(SourceEngineOrchestrator.MAX_POOL_BATCH_PER_TITLE)
                val poolTotal = orchestrator.pool.size
                if (nativeCandidates.isNotEmpty()) {
                    launch(io) {
                        try {
                            val jsJob = async {
                                orchestrator.runJsPlugins(
                                    tmdbId = tmdbForRace,
                                    isSeries = request.meta.isSeries,
                                    season = request.season,
                                    episode = request.episode,
                                    titleKey = identity.canonicalKey,
                                    excludeIds = alreadyQueuedIds,
                                    onValid = { ranked ->
                                        state.add(listOf(ranked.stream))
                                        send(state.snapshot(done = false))
                                    }
                                )
                            }
                            val winners = orchestrator.raceAndValidate(
                                entries = nativeCandidates,
                                titleKey = identity.canonicalKey,
                                minWorking = if (request.refreshNative) 14 else dev.nova.tv.finder.engines.SourceEngineOrchestrator.TARGET_MIN_WORKING,
                                continuousMode = true,
                                onProgress = { checked, total, found ->
                                    if (found <= 10 || checked == total || checked % 5 == 0) {
                                        val shown = cachedNow.size + found
                                        val poolNote = if (poolTotal > 0) " (pool $poolTotal)" else ""
                                        narrate("Verified $shown server(s) · scanning $checked/$total$poolNote…")
                                    }
                                },
                                resolveOne = { entry ->
                                    opTriedNative.incrementAndGet()
                                    val res = serverEngine.resolveRaw(entry)
                                    if (res == null) {
                                        val fail = serverEngine.lastFailure(entry.url)
                                        if (fail?.kind == ServerPlaybackEngine.FailureKind.TITLE_ABSENT) {
                                            dev.nova.tv.finder.engines.SourceEngineOrchestrator.providerIdOf(entry)?.let { pid ->
                                                orchestrator.titleCache.markAbsent(identity.canonicalKey, pid)
                                            }
                                        }
                                    }
                                    res
                                },
                                onValid = { ranked ->
                                    state.add(listOf(ranked.stream))
                                    send(state.snapshot(done = false))
                                }
                            )
                            val jsWinners = runCatching { jsJob.await() }.getOrDefault(emptyList())
                            val totalValid = cachedNow.size + winners.size + jsWinners.size
                            narrate("Verified $totalValid working server(s) for ${request.meta.name}" +
                                if (jsWinners.isNotEmpty()) " (+${jsWinners.size} via JS repos)" else "")
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Best-effort background scan never crashes the detail view.
                        }
                    }
                }
            }

            // System B (competing zero-probe SourcePlane): races head-to-head against
            // System A above — whichever emits a playable target first wins playback,
            // while the other keeps filling unique backups.
            val planeB = app.nova.plane.PlaneBoot.plane
            if (planeB != null && tmdbForRace != null && tmdbForRace > 0) {
                launch(io) {
                    val bStartedMs = System.currentTimeMillis()
                    var bFirstLogged = false
                    var bCount = 0
                    try {
                        val bag = app.nova.plane.api.IdBag(
                            tmdbId = tmdbForRace.toInt(),
                            type = if (request.meta.isSeries) app.nova.plane.api.MediaType.TV else app.nova.plane.api.MediaType.MOVIE,
                            imdb = identity.imdbId?.takeIf { it.startsWith("tt") },
                            title = request.meta.name,
                            year = identity.year.toIntOrNull()
                        )
                        val req = app.nova.plane.api.PlayRequest(
                            bag = bag,
                            season = if (request.meta.isSeries) request.season else null,
                            episode = if (request.meta.isSeries) request.episode else null,
                            maxCandidates = 180
                        )
                        planeB.resolve(req).collect { target ->
                            val directUrl = target.mediaUrl
                            if (target.delivery == app.nova.plane.api.Delivery.Direct && !directUrl.isNullOrBlank()) {
                                val stream = Stream(
                                    url = directUrl,
                                    name = target.label,
                                    title = "${target.label} · Fast",
                                    sourceName = target.label,
                                    sourceBase = target.pageUrl.orEmpty(),
                                    behaviorHints = StreamHints(
                                        proxyHeaders = if (target.headers.isNotEmpty()) ProxyHeaders(request = target.headers) else null,
                                        bingeGroup = "website:plane:${target.family.v}"
                                    )
                                )
                                bCount++
                                if (!bFirstLogged) {
                                    bFirstLogged = true
                                    DiagTrace.log("PLANE_B", "first direct winner in ${System.currentTimeMillis() - bStartedMs}ms src=${target.source.v} fam=${target.family.v}")
                                }
                                state.add(listOf(stream))
                                send(state.snapshot(done = false))
                            }
                        }
                        if (bCount > 0) {
                            DiagTrace.log("PLANE_B", "done direct=$bCount elapsedMs=${System.currentTimeMillis() - bStartedMs}")
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // System B is purely additive; System A continues unimpeded.
                    }
                }
            }

            // 0. Already-linked servers: directs persisted for exactly
            // this title/episode (catalogue TMDB id -> servers) publish
            // INSTANTLY, before any network producer answers. This is
            // the instant link on every revisit; fresh sweeps below
            // append newly extracted servers as they land.
            val linkedDirects = library.linkedDirectSources(identity)
            opLinkedDirects = linkedDirects.size
            DiagTrace.log("RESOLVE", "step0 linked directs=" + linkedDirects.size + " [" + linkedDirects.take(12).joinToString(", ") { it.label } + "]")
            if (linkedDirects.isNotEmpty()) {
                launch {
                    state.track("Linked servers") {
                        state.add(
                            linkedDirects
                                .map { directStream(it, request) }
                                .filter { it.url != null }
                        )
                    }
                    publish(state)
                }
            }

            // Website servers are PRIMARY: always searched on every title,
            // whatever finder toggles say. An m3u8 server outranks addons.
            // §58: the saved-websites PRIMARY leg is cut this run
            // (Streamflix wholesale — sites return in a later pass).
            // Servers come from already-linked directs (step 0), the
            // native fleet below, and addons merged by the caller.
            // Native TMDB-id servers (VidFast, VidLink, ...): auto-imported
            // for catalogue titles too, so server sources exist without a
            // manual Title-finder run. Each provider's directs are emitted
            // the moment they land (onImported), so servers reach the sheet
            // in seconds (state.add dedupes by URL against step 0).
            // Budget-capped; titles
            // already imported skip the network entirely.
            if (request.autoImportNative) {
                launch {
                    // §50 presence: every active native server is listed
                    // immediately (unchecked); background extraction below
                    // upgrades the ones that answer, and picking an
                    // unchecked one checks it on the spot in the player.
                    val tmdb = identity.tmdbId
                    opEligibleNative = if (tmdb != null) {
                        library.nativeSweepTargets().count {
                            !library.isPluginDisabled(
                                PluginRegistry.nativePluginId(it.id)
                            )
                        }
                    } else {
                        outcomeCount(PluginOutcome.NOT_ELIGIBLE.name.lowercase())
                        0
                    }
                    if (tmdb != null && orchestrator == null) {
                        val entries = library.nativeSweepTargets()
                            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                            .map { nativeServerEntry(it, request, tmdb) }
                            .filter { !it.url.isNullOrBlank() }
                        if (entries.isNotEmpty()) {
                            state.track("Native servers") { state.add(entries) }
                            publish(state)
                            entries.forEach { DiagTrace.log("NATIVE", "listed " + it.name + " -> " + DiagTrace.urlPreview(it.url)) }
                            narrate("Native servers: ${entries.size} servers listed for ${request.meta.name} - checked when picked")
                        }
                    }
                    // Streamflix 1.7.251 contract: list servers immediately
                    // on open with zero speculative extracts; resolve the
                    // selected server on Play tap. Only an explicit sweep
                    // (request.refreshNative) extracts across the fleet.
                    if (request.refreshNative && orchestrator == null) {
                        withTimeoutOrNull(NATIVE_AUTO_IMPORT_BUDGET_MS) {
                            runCatching {
                                importNativeProviders(
                                    request,
                                    onlyProviderIds = null,
                                    onResult = { hit ->
                                        outcomeCount(hit.result.outcome.name.lowercase())
                                        opTriedNative.incrementAndGet()
                                        state.markNativeResolving(hit.plugin.name, false)
                                        val pid = hit.plugin.id.removePrefix("native:")
                                        // §52 contract caveat: a server that
                                        // cannot resolve this title FAILS
                                        // visibly (row + reason), never silently.
                                        val badState = when (hit.result.outcome) {
                                            PluginOutcome.EMPTY ->
                                                SourceEntryState.UNAVAILABLE
                                            PluginOutcome.TIMEOUT,
                                            PluginOutcome.FAILED ->
                                                SourceEntryState.FAILED
                                            else -> null
                                        }
                                        if (badState != null) {
                                            val providerObj = library.nativeSweepTargets().firstOrNull { it.id == pid }
                                            val embedUrl = if (tmdb != null && providerObj != null) {
                                                nativeServerEntry(providerObj, request, tmdb).url
                                            } else null
                                            val reason = serverEngine?.lastError(embedUrl)
                                                ?: hit.result.outcome.name.lowercase()
                                            state.noteOutcome(
                                                SourceEntry(
                                                    refId = "website:native:$pid",
                                                    kind = SourceEntryKind.NATIVE,
                                                    label = hit.plugin.name,
                                                    state = badState,
                                                    detail = reason
                                                )
                                            )
                                            durableBinding(
                                                "native:$pid", "failed",
                                                ttlMs = NATIVE_NEGATIVE_TTL_MS
                                            )
                                        }
                                        publish(state)
                                    },
                                    onImported = { directs ->
                                        state.track("Native servers") {
                                            state.add(
                                                directs.map { directStream(it, request) }
                                                    .filter { it.url != null }
                                            )
                                        }
                                        publish(state)
                                    },
                                    onRetracted = { directs ->
                                        state.retract(directs.mapNotNull { it.url }.toSet())
                                        publish(state)
                                    }
                                )
                            }
                        }
                    }
                }
            }
            // §58 Stage C: saved-site tier restored on the registry. Each
            // searchable site is searched once (fresh misses sit out their
            // TTL unless this is a sweep); a matched page's embeds are
            // cracked by the Streamflix registry and imported as directs —
            // primary tier, exactly like the native fleet above.
            if (request.autoImportNative && http != null) {
                launch {
                    val sites = library.searchableWebsites(identity.canonicalKey)
                        .distinctBy { it.url }
                        .filter { !library.isPluginDisabled(PluginRegistry.sitePluginId(it.url)) }
                    opEligibleSites = sites.size
                    val freshMisses = if (request.refreshNative) emptySet()
                        else library.freshMissServerKeys(identity)
                    val capped = when (request.serverDepth) {
                        ServerDepth.DEEP -> sites
                        ServerDepth.FAST -> sites.take(SITE_FAST_CAP)
                    }
                    val targets = capped.filter { PluginRegistry.sitePluginId(it.url) !in freshMisses }
                    if (targets.isNotEmpty()) {
                        val query = WebsiteRules.Query(
                            titles = listOf(request.meta.name),
                            type = if (request.meta.isSeries) "series" else "movie",
                            year = identity.year.take(4),
                            season = request.season.coerceAtLeast(1),
                            episode = request.episode.coerceAtLeast(1)
                        )
                        val key = identity.canonicalKey
                        // §58 Stage D: durable page bindings, checked first.
                        val positiveByKey = library.positiveBindings(identity)
                            .associateBy { it.serverKey }
                        withTimeoutOrNull(WEBSITE_LEG_BUDGET_MS) {
                            targets.chunked(SITE_CONCURRENCY).forEach { batch ->
                                coroutineScope {
                                    batch.map { site ->
                                        async {
                                            opTriedSites++
                                            val host = SiteHost.hostKey(site.url)
                                            val label = site.name.ifBlank { host }
                                            // §58 Stage D fast-path: a durable
                                            // binding re-checks its known page
                                            // (episode-adjusted for series)
                                            // instead of re-searching the site.
                                            var found: SitePageHits? = null
                                            var boundHit = false
                                            val bound = positiveByKey["site:$host"]
                                            val boundUrl = bound?.pageUrl?.takeIf { it.isNotBlank() }
                                            if (boundUrl != null) {
                                                val pages = linkedSetOf<String>()
                                                if (query.isSeries) {
                                                    runCatching {
                                                        WebsiteRules.adjustEpisodeInUrl(boundUrl, query.season, query.episode)
                                                    }.getOrNull()?.let { pages += it }
                                                }
                                                pages += boundUrl
                                                for (page in pages) {
                                                    val hits = try {
                                                        hitsFromWatchPage(page)
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        emptyList()
                                                    }
                                                    if (hits.isNotEmpty()) {
                                                        found = SitePageHits(hits, page, bound?.score ?: 0)
                                                        boundHit = true
                                                        break
                                                    }
                                                }
                                            }
                                            if (found == null) {
                                                found = try {
                                                    searchSiteForHits(site, query, request.meta.name)
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    null
                                                }
                                            }
                                            if (found == null) {
                                                recordYield(host, PluginOutcome.EMPTY, 0)
                                                durableBinding("site:$host", "miss", ttlMs = MISS_TTL_MS)
                                                outcomeCount("empty")
                                                DiagTrace.log("SITE", "miss host=" + host + " site=" + DiagTrace.urlPreview(site.url))
                                            } else {
                                                val pairs = found.hits
                                                    .map { hit ->
                                                        DirectSource(
                                                            key, hit.url, label, hit.referer,
                                                            headers = hit.headers, subtitles = hit.subtitles
                                                        )
                                                    }
                                                    .map { d -> d to directStream(d, request) }
                                                    .filter { it.second.url != null }
                                                if (pairs.isNotEmpty()) {
                                                    library.addDirectSources(key, pairs.map { it.first })
                                                    state.track("Saved sites") {
                                                        state.add(pairs.map { it.second })
                                                    }
                                                    opMatchedPages += found.pageUrl
                                                    recordYield(host, PluginOutcome.STREAMS, pairs.size)
                                                    durableBinding("site:$host", "bound", found.pageUrl, found.score)
                                                    outcomeCount(PluginOutcome.STREAMS.name.lowercase())
                                                    DiagTrace.log("SITE", "hit host=" + host + " via=" + (if (boundHit) "binding" else "search") + " page=" + DiagTrace.urlPreview(found.pageUrl) + " score=" + found.score + " streams=" + pairs.size)
                                                } else {
                                                    recordYield(host, PluginOutcome.MATCH_NO_MEDIA, 0)
                                                    durableBinding(
                                                        "site:$host", "page_no_media",
                                                        found.pageUrl, found.score, ttlMs = PAGE_NO_MEDIA_TTL_MS
                                                    )
                                                    outcomeCount(PluginOutcome.MATCH_NO_MEDIA.name.lowercase())
                                                    DiagTrace.log("SITE", "page-no-media host=" + host + " page=" + DiagTrace.urlPreview(found.pageUrl) + " score=" + found.score)
                                                }
                                            }
                                            publish(state)
                                        }
                                    }.awaitAll()
                                }
                            }
                        }
                        if (opTriedSites > 0) {
                            narrate("Saved sites: searched $opTriedSites of ${targets.size} targeted - streams appear above as they land")
                        }
                    }
                }
            }
        }
        // (Imported directs are emitted at step 0 inside the scope now -
        // instant on revisit - plus per-provider via onImported during
        // the native sweep. The old post-scope tier waited for the
        // slowest producer, which is why linked servers showed late.)
        // Everything has answered: probe whatever is now on top, then finish.
        DiagTrace.log("RESOLVE", "done streams=" + state.streamCount() + " triedSites=" + opTriedSites + "/" + opEligibleSites + " triedNative=" + opTriedNative.get() + "/" + opEligibleNative + " linked=" + opLinkedDirects)
        runCatching { finishServerOperation() }
        state.probe(probe)
        send(state.snapshot(done = true))
    }.flowOn(io)

    /**
     * Play-first main lane, copied from the stripped harness:
     *  - one lane only (no plane B, no saved-site search, no JS plugins,
     *    no harvesters, no addon lane);
     *  - at most [PlayFirstConfig.MAX_CANDIDATES] candidates, best past health
     *    first, extracted at [PlayFirstConfig.CONCURRENCY];
     *  - no deep validation and no [StreamProbe.probeAll] before play —
     *    ExoPlayer is the test, and player errors fail over down the queue.
     * The viewer's play tap cancels this resolve outright.
     */
    private suspend fun ProducerScope<SourceSnapshot>.playFirstResolve(
        request: TitleRequest,
        state: EngineState,
        identity: CatalogueIdentity
    ) {
        val started = System.currentTimeMillis()
        val titleKey = identity.canonicalKey
        PlayFirstMetrics.onResolveStart(playFirst = true)
        PlayFirstMetrics.countHttp = true
        try {
            val cap = PlayFirstConfig.MAX_CANDIDATES

            // Zero-request local candidates: persisted title directs and cached
            // verified winners. addCapped dedupes by URL BEFORE slot counting,
            // so duplicates never shrink the provider list.
            val local = ArrayList<Stream>()
            library.linkedDirectSources(identity).forEach { d ->
                val s = directStream(d, request)
                if (s.url != null) local += s
            }
            state.addCapped(local, cap)
            val cached = orchestrator?.titleCache?.getValidStreams(titleKey).orEmpty()
                .filter { it.url != null }
            state.addCapped(cached, cap)
            if (state.streamCount() > 0) publishPlayFirst(state)

            // Health-ranked native providers refill in bounded waves until the
            // queue is full: a failed extraction does not shrink the lane.
            val tmdb = identity.tmdbId
            val resolver = serverEngine
            if (tmdb != null && resolver != null) {
                val dead = library.deadNativeIds()
                val eligible = library.nativeSweepTargets()
                    .filter { it.id !in dead }
                    .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                val ranked = orchestrator?.rankSeeded(
                    providers = eligible,
                    skipOpen = true,
                    titleKey = titleKey
                ) ?: eligible.sortedByDescending { orchestrator?.health?.score(it.id) ?: 0 }
                val semaphore = Semaphore(PlayFirstConfig.CONCURRENCY)
                val attempted = java.util.concurrent.atomic.AtomicInteger(0)
                val attemptedIds = HashSet<String>()
                var cursor = 0
                while (cursor < ranked.size &&
                    attempted.get() < PlayFirstConfig.MAX_LANE_ATTEMPTS &&
                    state.streamCount() < cap
                ) {
                    val wave = ranked.subList(cursor, minOf(ranked.size, cursor + PlayFirstConfig.CONCURRENCY))
                    cursor += wave.size
                    attemptedIds.addAll(wave.map { it.id })
                    coroutineScope {
                        wave.map { provider ->
                            async(io) {
                                semaphore.withPermit {
                                    val entry = nativeServerEntry(provider, request, tmdb)
                                    // resolveRaw extracts only — no StreamValidatorEngine
                                    // HLS/segment check, no StreamProbe.
                                    val resolved = try {
                                        resolver.resolveRaw(entry)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null
                                    }
                                    attempted.incrementAndGet()
                                    if (resolved?.url != null && state.streamCount() < cap) {
                                        state.addCapped(listOf(resolved), cap)
                                        publishPlayFirst(state)
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
                playFirstAttemptedProviders[titleKey] = attemptedIds
            }
            DiagTrace.log(
                "PLAYFIRST",
                "resolve done streams=" + state.streamCount() +
                    " requests=" + PlayFirstMetrics.snapshot().requests +
                    " elapsedMs=" + (System.currentTimeMillis() - started) +
                    " title=" + titleKey
            )
            send(state.snapshot(done = true, maxShown = cap))
        } finally {
            PlayFirstMetrics.countHttp = false
        }
    }

    private suspend fun ProducerScope<SourceSnapshot>.publishPlayFirst(state: EngineState) {
        send(state.snapshot(done = false, maxShown = PlayFirstConfig.MAX_CANDIDATES))
        PlayFirstMetrics.onFirstCandidate(state.streamCount().coerceAtMost(PlayFirstConfig.MAX_CANDIDATES))
    }

    /**
     * Quiet, capped background fill: ONLY called after the first rendered
     * frame. [limit] is the exact number of free slots in the 6-candidate
     * queue, [titleKey] scopes the attempted-provider set to this episode,
     * and no probing or validation ever runs.
     */
    suspend fun playFirstFill(
        request: TitleRequest,
        excludeUrls: Set<String>,
        limit: Int,
        titleKey: String = request.identity.canonicalKey
    ): List<Stream> {
        val tmdb = request.identity.tmdbId ?: return emptyList()
        val resolver = serverEngine ?: return emptyList()
        if (limit <= 0) return emptyList()
        val attemptedBefore = playFirstAttemptedProviders[titleKey].orEmpty()
        val dead = library.deadNativeIds()
        val eligible = library.nativeSweepTargets()
            .filter { it.id !in dead }
            .filter { it.id !in attemptedBefore }
            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
        val ranked = orchestrator?.rankSeeded(
            providers = eligible,
            skipOpen = true,
            titleKey = titleKey
        ) ?: eligible.sortedByDescending { orchestrator?.health?.score(it.id) ?: 0 }
        val pairs = ranked.take(limit).map { it to nativeServerEntry(it, request, tmdb) }
            .filter { (_, entry) -> entry.url !in excludeUrls }
        if (pairs.isEmpty()) return emptyList()
        PlayFirstMetrics.countHttp = true
        try {
            val semaphore = Semaphore(PlayFirstConfig.BACKGROUND_CONCURRENCY)
            val found = coroutineScope {
                pairs.map { (_, entry) ->
                    async(io) {
                        semaphore.withPermit {
                            try {
                                resolver.resolveRaw(entry)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }.awaitAll()
            }
            playFirstAttemptedProviders[titleKey] = attemptedBefore + pairs.map { (provider, _) -> provider.id }
            val fresh = found.filterNotNull()
                .filter { it.url != null && it.url !in excludeUrls }
                .distinctBy { it.url }
                .take(limit)
            DiagTrace.log("PLAYFIRST", "background fill added=" + fresh.size + " title=" + titleKey)
            return fresh
        } finally {
            PlayFirstMetrics.countHttp = false
        }
    }

    private suspend fun ProducerScope<SourceSnapshot>.publish(state: EngineState) {
        send(state.snapshot(done = false))
        // Keep probing as late sources land: websites and native directs
        // are the slow producers, and streams arriving after the last
        // scheduled probe round would stay unprobed — and hidden by the
        // working-set filter — for the whole resolve (the "1 server,
        // 9 addons" symptom). Rounds are capped; probing never blocks
        // the producers.
        if (state.claimProbe()) {
            launch {
                try {
                    var rounds = 0
                    while (rounds < MAX_PROBE_ROUNDS) {
                        rounds++
                        val before = state.probedCount()
                        try { state.probe(probe) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
                        try { send(state.snapshot(done = false)) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
                        if (state.probedCount() == before || !state.hasUnprobed()) break
                    }
                } finally {
                    state.releaseProbe()
                }
            }
        }
    }

    /** Mutable per-request state; every access is under [lock]. */
    private class EngineState(val request: TitleRequest) {
        private val lock = Any()
        private val streams = LinkedHashMap<String, Stream>()
        private val probes = HashMap<String, ProbeResult>()
        /** URLs already shown this resolve: membership never shrinks mid-resolve. */
        private val everShown = HashSet<String>()
        private val running = LinkedHashSet<String>()
        private val claimed = HashSet<String>()
        /** Outcome rows (no stream) from servers that answered (§52). */
        private val outcomeEntries = LinkedHashMap<String, SourceEntry>()
        /** Native server names with a resolve currently in flight (§52). */
        private val resolvingNativeNames = HashSet<String>()
        private var revisionCounter = 0L
        private val installed = mutableListOf<String>()
        private var installs = 0
        @Volatile var ctx = StreamRanker.Context()
        @Volatile var diagnosticsProvider: () -> ServerDiagnostics = { ServerDiagnostics() }

        fun add(found: List<Stream>) = synchronized(lock) {
            for (s in found) {
                val url = s.url?.trim() ?: continue
                if (!s.isPlayable) continue
                streams.putIfAbsent(url + "|" + s.requestHeaders.hashCode(), s)
            }
        }

        /** Add up to [cap] playable streams total for the play-first lane. */
        fun addCapped(found: List<Stream>, cap: Int) = synchronized(lock) {
            for (s in found) {
                if (streams.size >= cap) break
                val url = s.url?.trim() ?: continue
                if (!s.isPlayable) continue
                streams.putIfAbsent(url + "|" + s.requestHeaders.hashCode(), s)
            }
        }

        fun noteInstalled(name: String) = synchronized(lock) { installed += name }

        /** Record a server's verdict row (§52): same ref id upgrades in place. */
        fun noteOutcome(entry: SourceEntry) = synchronized(lock) {
            outcomeEntries[entry.refId] = entry
        }

        fun markNativeResolving(name: String, resolving: Boolean) = synchronized(lock) {
            if (resolving) resolvingNativeNames += name else resolvingNativeNames -= name
        }

        /** Pull sources back out (a just-emitted link the title check condemned). */
        fun retract(urls: Set<String>) = synchronized(lock) {
            if (urls.isEmpty()) return@synchronized
            streams.keys.removeAll { it.substringBefore('|') in urls }
            probes.keys.removeAll(urls)
        }

        fun claim(base: String) = synchronized(lock) { claimed.add(base.trimEnd('/').lowercase()) }

        fun isClaimed(base: String) = synchronized(lock) { base.trimEnd('/').lowercase() in claimed }

        fun isEmpty() = synchronized(lock) { streams.isEmpty() }

        fun streamCount(): Int = synchronized(lock) { streams.size }

        fun reserveInstall() = synchronized(lock) { if (installs < MAX_AUTO_INSTALL) { installs++; true } else false }

        suspend fun track(name: String, block: suspend () -> Unit) {
            synchronized(lock) { running += name }
            try { block() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally { synchronized(lock) { running -= name } }
        }

        @Volatile private var probing = false

        /** One continuous-probing loop at a time per resolve. */
        fun claimProbe(): Boolean = synchronized(lock) {
            if (probing) false else { probing = true; true }
        }

        fun releaseProbe() {
            synchronized(lock) { probing = false }
        }

        fun probedCount(): Int = synchronized(lock) { probes.size }

        fun hasUnprobed(): Boolean = synchronized(lock) {
            streams.values.any { val u = it.url; !u.isNullOrBlank() && u !in probes && !it.isNativeServerEntry }
        }

        /** Probe the current top [StreamProbe.DEFAULT_LIMIT] that have not been probed yet. */
        suspend fun probe(probe: StreamProbe) {
            val todo = synchronized(lock) {
                // Servers first: website streams are probed before
                // secondaries, so snapshot()'s working-set filter can
                // promote them as soon as one answers.
                serverFirstTier(StreamRanker.rank(streams.values.toList(), ctx.copy(probes = probes.toMap())))
                    .filter { val u = it.url; !u.isNullOrBlank() && u !in probes && !it.isNativeServerEntry }.take(StreamProbe.DEFAULT_LIMIT)
            }
            if (todo.isEmpty()) return
            val results = probe.probeAll(todo)
            synchronized(lock) { probes.putAll(results) }
        }

        fun snapshot(done: Boolean, maxShown: Int = MAX_SHOWN): SourceSnapshot = synchronized(lock) {
            val p = probes.toMap()
            val ranked = StreamRanker.rank(streams.values.toList(), ctx.copy(probes = p))
            // The race engine dedupes its own winners, but cached/Plane-B and
            // later arrivals can still repeat a signed CDN URL. Apply the same
            // canonical/family view at the final state boundary as well.
            val deduped = dev.nova.tv.finder.engines.StreamDedupeRankEngine.dedupeForDisplay(ranked)
            // PRIMARY tier first: the user's website servers outrank every
            // addon/finder stream, whatever the ranker alone would say.
            val tiered = serverFirstTier(deduped)
            // §50: an unchecked server entry steps aside once a resolved
            // direct for the same server exists (extraction landed, or a
            // persisted link) - one row per server, never both.
            val resolvedNativeNames = tiered
                .filter { it.behaviorHints?.bingeGroup?.startsWith("website:direct:") == true }
                .map { it.sourceName }
                .toSet()
            val tieredNow = tiered.filter { !(it.isNativeServerEntry && it.sourceName in resolvedNativeNames) }
            // "Only ones that work": once anything has been probed, a stream
            // that failed its probe is not shown. Before the first probe there
            // is nothing to filter by, so the discoverable list stays live.
            // Tier order is preserved, so if every server failed its probe
            // but an addon passes, only secondaries remain — the fallback.
            val working = tieredNow.filter { val u = it.url; u != null && (p[u]?.ok == true || u in everShown) }
            val shown = shownStreams(tieredNow, working, p, maxShown)
            // Latch shown membership: an addon vanishing merely because its
            // probe landed badly made the counts jump around mid-resolve.
            // Once listed, a source stays listed for this resolve; the
            // viewer's pick (and playback failover) sorts out the dead.
            everShown.addAll(shown.mapNotNull { it.url })
            // §52 entries: stream rows 1:1 with `shown` (state from the
            // probe map / in-flight set), then outcome-only rows for
            // servers that answered without media. Probe failure is a
            // state, never a disappearance (probe demotion).
            val shownRefIds = HashSet<String>()
            val streamEntries = shown.map { s ->
                val e = s.toSourceEntry(SourceEntryState.READY)
                shownRefIds += e.refId
                val u = s.url
                val oc = outcomeEntries[e.refId]
                when {
                    s.isNativeServerEntry && s.sourceName in resolvingNativeNames ->
                        e.copy(state = SourceEntryState.RESOLVING)
                    // §52: a checked-and-empty native keeps its row but
                    // flips to the verdict state (tapping re-checks it).
                    s.isNativeServerEntry && oc != null ->
                        e.copy(state = oc.state, detail = oc.detail)
                    s.isNativeServerEntry -> e.copy(state = SourceEntryState.LISTED)
                    u != null && p[u]?.ok == false && e.kind != SourceEntryKind.PAGE ->
                        e.copy(state = SourceEntryState.FAILED, detail = "link dead")
                    else -> e
                }
            }
            val allEntries = streamEntries +
                outcomeEntries.values.filter { it.refId !in shownRefIds }
            val baseDiagnostics = runCatching { diagnosticsProvider() }
                .getOrDefault(ServerDiagnostics())
            SourceSnapshot(
                streams = shown,
                probes = p,
                running = running.toSet(),
                installed = installed.toList(),
                done = done,
                serverDiagnostics = baseDiagnostics.copy(
                    listedCount = allEntries.size,
                    readyCount = allEntries.count { it.isReady },
                    unavailableCount = allEntries.count {
                        it.state == SourceEntryState.UNAVAILABLE
                    },
                    failedCount = allEntries.count {
                        it.state == SourceEntryState.FAILED
                    }
                ),
                entries = allEntries,
                revision = ++revisionCounter
            )
        }
    }

    companion object {
        const val PARALLELISM = 192

        /**
         * PRIMARY/secondary source tiers: streams resolved from the user's
         * own websites are always presented ahead of addon/finder streams.
         * Secondaries surface only when no server stream exists — or none
         * survives probing (the working-set filter in EngineState.snapshot
         * then keeps just the working secondaries).
         */
        internal fun serverFirstTier(ranked: List<Stream>): List<Stream> =
            ranked.filter { it.isWebsiteServer } + ranked.filter { !it.isWebsiteServer }

        /**
         * What the source sheet (and therefore the player's failover queue)
         * shows: the working set capped at [MAX_SHOWN], or the tiered list
         * capped when nothing has probed working yet. A probe only fetches
         * the playlist head, so probe-ok is not player-ok (an encrypted
         * playlist answers the probe but dies in ExoPlayer); when a long
         * server tier fills the cap, the best secondaries are still kept
         * reachable behind it as [MAX_FALLBACK_TAIL] extra entries.
         */
        internal fun shownStreams(
            tiered: List<Stream>,
            working: List<Stream>,
            probes: Map<String, ProbeResult> = emptyMap(),
            cap: Int = MAX_SHOWN
        ): List<Stream> {
            val workingUrls = working.mapNotNull { it.url }.toSet()
            // §52 probe demotion: probing ranks, it never hides. Servers
            // always lead; addons follow in working -> unprobed -> failed
            // order inside the same cap, so a dead addon stays listed
            // (state FAILED on its entry) instead of vanishing, and an
            // unprobed one is never punished for the probe's slowness.
            val servers = tiered.filter { it.isWebsiteServer }
            val addons = tiered.filter { !it.isWebsiteServer }
            val workingAddons = addons.filter { it.url != null && it.url in workingUrls }
            val unprobedAddons = addons.filter {
                it.url !in workingUrls && (it.url == null || it.url !in probes)
            }
            val failedAddons = addons.filter {
                it.url !in workingUrls && it.url != null && it.url in probes
            }
            val ordered = servers + workingAddons + unprobedAddons + failedAddons
            val limit = cap.coerceAtLeast(0)
            val shown = ordered.take(limit).toMutableList()
            // The fallback tail is a legacy-sweep feature only; play-first
            // keeps [cap] as a strict invariant at every boundary.
            if (cap == MAX_SHOWN && shown.size >= MAX_SHOWN) {
                val known = shown.mapNotNull { it.url }.toSet()
                // Keep the best remaining secondaries reachable behind
                // a full server tier: working addons first. (The tail
                // is for fallback diversity, never more servers.)
                shown += (workingAddons + unprobedAddons + failedAddons)
                    .filter {
                        val u = it.url
                        !u.isNullOrBlank() && u !in known
                    }
                    .take(MAX_FALLBACK_TAIL)
            }
            return shown
        }
        /** A fill round that adds nothing is not the end; four in a row is. */
        private const val POOL_EMPTY_ROUNDS = 4
        private const val POOL_FILL_PAUSE_MS = 750L
        private const val POOL_RETRY_PAUSE_MS = 4_000L
        private const val VERIFY_CONCURRENCY = 100
        const val POOL_BATCH = 150
        private const val NATIVE_PARALLEL = 100
        private const val NATIVE_PROVIDER_TIMEOUT_MS = 15_000L
        /** Linked directs older than this are re-verified on sweep. */
        private const val NATIVE_AUTO_IMPORT_BUDGET_MS = 45_000L
        private const val WEBSITE_SEARCH_CAP = 24
        private const val WEBSITE_SEARCH_BUDGET_MS = 12_000L
        private const val SITE_CONCURRENCY = 24
        /** FAST depth searches at most this many saved sites (DEEP walks all). */
        private const val SITE_FAST_CAP = 96
        /** Hard cap on the whole websites leg: late sites are dropped, partial results stay. */
        private const val WEBSITE_LEG_BUDGET_MS = 75_000L // §51: wave budget; site budget 35s, site plugin timeout 40s
        /** Web-search discovery allowance inside the leg budget. */
        private const val WEB_DISCOVERY_TIMEOUT_MS = 4_000L
        private const val NATIVE_EXTRACT_TIMEOUT_MS = 20_000L
        const val SCRAMBLE_LABEL = "New servers"
        private const val MAX_VERIFY = 180
        private const val RANKED_IMPORT_LIMIT = 10
        /** The source sheet lists at most this many entries (servers first). */
        private const val MAX_SHOWN = 250
        private const val MAX_PROBE_ROUNDS = 10
        /** Secondaries kept reachable behind a full server tier; see shownStreams. */
        private const val MAX_FALLBACK_TAIL = 12
        private const val MAX_AUTO_INSTALL = 3
        private const val DISCOVERY_TTL_MS = 30 * 60_000L
        private const val DISCOVERY_BUDGET_MS = 30_000L
        private const val MAX_DISCOVERED_SITES = 40
        // §51 binding/yield TTLs.
        private const val PAGE_NO_MEDIA_TTL_MS = 24 * 60 * 60_000L
        private const val MISS_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val SHORT_TTL_MS = 6 * 60 * 60_000L
        // §52 native negative cache.
        private const val NATIVE_NEGATIVE_TTL_MS = 10 * 60_000L
    }
}
```

### `main/java/dev/nova/tv/player/NovaPlayer.kt`

MODIFIED — `maxQueueSize` cap, first-frame callback, queue-exhaustion callback, failover metrics

```kotlin
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player

import dev.nova.tv.data.repo.DiagTrace

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.AssistantMemory
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.player.engine.PlayerEngine
import dev.nova.tv.player.engine.ServerEngine
import dev.nova.tv.player.engine.SeekEngine
import dev.nova.tv.player.engine.PlayerEngineFactory
import dev.nova.tv.player.engine.PlayerEngineState
import dev.nova.tv.player.engine.PlayerEngineType
import dev.nova.tv.player.engine.exoplayer.NovaExoPlayerBundle
import dev.nova.tv.player.engine.exoplayer.NovaExoPlayerFactory
import dev.nova.tv.player.engine.exoplayer.compatibleSurroundTrack
import dev.nova.tv.player.engine.MAX_AUTO_FAILOVER_OPTIONS
import dev.nova.tv.player.engine.autoFailoverAllowed
import dev.nova.tv.player.engine.nextFailoverIndex
import dev.nova.tv.player.engine.safePlaybackHeaders
import dev.nova.tv.player.preload.FragmentPreloader
import dev.nova.tv.player.preload.PreloadCache
import dev.nova.tv.player.preload.PreloadMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The single player every source feeds.
 *
 * Playback is ARVIO's engine layer (`player/engine`, Apache-2.0): an ExoPlayer
 * built with ARVIO's buffer, renderer and track-selection settings, wrapped in
 * ARVIO's [PlayerEngine] so the UI reads one [PlayerEngineState] for position,
 * audio and subtitle tracks.
 *
 * Nova owns the part ARVIO kept inside its 7,000-line PlayerScreen: the ranked
 * source queue. Every stream the addons and the source finder returned is in
 * [Session.sources]; the viewer can switch with the Sources panel, and a
 * stream that fails is replaced by the next untried one automatically.
 *
 * Fixes against the previous NovaPlayer:
 *  - request headers were put in `RequestMetadata.extras`, which ExoPlayer
 *    never sends; they now go to the OkHttp data source;
 *  - the 500 ms position loop ran on the application scope forever, one more
 *    loop per title; the player now owns a scope that [release] cancels;
 *  - `isPlaying()` returned `playWhenReady`, so a buffering or failed stream
 *    read as "Playing".
 */
class NovaPlayer(
    context: Context,
    http: HttpClient,
    initialBitrateEstimate: Long = 0L,
    preferredAudioLanguage: String? = null,
    initialPreload: PreloadMode = PreloadMode.OFF,
    /** §50 check-on-click resolver for unchecked native-server entries. */
    private val serverResolver: (suspend (Stream) -> Stream?)? = null,
    /** Notified when a server entry resolved, so the link can persist. */
    private val onServerResolved: ((Stream) -> Unit)? = null,
    /**
     * §54: notified with the ORIGINAL server entry and whether its
     * check-on-click resolved (true) or failed (false), so real-use
     * outcomes feed provider health. The resolved stream's group is
     * rewritten on success, so the provider id must come from here.
     */
    private val onServerOutcome: ((Stream, Boolean) -> Unit)? = null,
    /** Play-first harness: fired once on the first rendered frame of a session. */
    private val onFirstFrame: (() -> Unit)? = null,
    /** Hard cap on the failover queue (PlayFirstConfig.MAX_CANDIDATES in play-first). */
    private val maxQueueSize: Int = Int.MAX_VALUE,
    /** Fired once when the whole queue fails, so play-first can invoke its fallback. */
    private val onQueueExhausted: (() -> Unit)? = null
) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val cache = PreloadCache.get(context)

    // Always wear the browser UA for playback segments so CDN requests match
    // the UA that resolved the playlist (even if a caller built an HttpClient
    // with a custom addon UA).
    private val playbackUserAgent: String = WebsiteRules.BROWSER_UA

    private val bundle: NovaExoPlayerBundle = NovaExoPlayerFactory.create(
        context, http.playbackHttp, playbackUserAgent,
        preferredAudioLanguage = preferredAudioLanguage,
        initialBitrateEstimate = initialBitrateEstimate,
        cache = cache
    )

    /** FastStream-style pre-download into the cache the player reads. */
    private val preloader = FragmentPreloader(cache, http.playbackHttp, playbackUserAgent)
    val preloadStatus: StateFlow<FragmentPreloader.Status> get() = preloader.status
    private var preloadMode: PreloadMode = initialPreload
    private var preloadTicker: Job? = null

    private val probe = StreamProbe(http.playbackHttp)
    private val httpPlaybackClient = http.playbackHttp
    private val exo: ExoPlayer = bundle.player
    @Volatile private var released: Boolean = false

    /** ARVIO's engine abstraction; ExoPlayer is the only linked engine. */
    val engine: PlayerEngine =
        PlayerEngineFactory.createEngine(PlayerEngineType.EXOPLAYER, context, exo, scope)

    val engineState: StateFlow<PlayerEngineState> get() = engine.state

    /** The percentage ring both players draw while waiting; null when playing. */
    private val _buffering = MutableStateFlow<BufferingStatus?>(null)
    val buffering: StateFlow<BufferingStatus?> = _buffering.asStateFlow()
    private var bufferJob: Job? = null

    /**
     * Probed `#EXT-X-STREAM-INF` quality renditions for the active stream.
     * Populated asynchronously whenever an HLS master playlist prepares so the
     * Quality panel offers real choices even when ExoPlayer surfaces < 2 tracks.
     */
    private val _probedVariants = MutableStateFlow<List<HlsVariant>>(emptyList())
    val probedVariants: StateFlow<List<HlsVariant>> = _probedVariants.asStateFlow()
    private var variantProbeJob: Job? = null
    private var lastMasterStreamKey: String? = null

    /** The source queue and what happened to it. */
    data class Session(
        val sources: List<Stream> = emptyList(),
        val index: Int = -1,
        val tried: Set<Int> = emptySet(),
        /** Short failure reason per tried index so the Sources sheet shows why it failed. */
        val triedReasons: Map<Int, String> = emptyMap(),
        val subtitles: List<SubtitleRef> = emptyList(),
        val failure: PlaybackFailure? = null,
        /** Keep-or-change card is showing (stall escalation, see ServerEngine). */
        val stallPrompt: Boolean = false,
        /** "Source 2 failed (timeout) — trying source 3", shown for a few seconds. */
        val notice: String? = null,
        val started: Boolean = false,
        val ended: Boolean = false,
        /** Automatic hard-failure failovers already used for this title (§49). */
        val autoFailovers: Int = 0
    ) {
        val current: Stream? get() = sources.getOrNull(index)
    }

    private val _session = MutableStateFlow(Session())
    val session: StateFlow<Session> = _session.asStateFlow()

    /** Kept for the existing failure surface and tests. */
    private val _failure = MutableStateFlow<PlaybackFailure?>(null)
    val failure: StateFlow<PlaybackFailure?> = _failure.asStateFlow()

    private var startupJob: Job? = null
    private var noticeJob: Job? = null
    private var stallJob: Job? = null
    private var resolveJob: Job? = null
    private val recoveredOnce = mutableSetOf<String>()
    /** Extensionless URLs (e.g. addon /proxy/bound?...) promoted to HLS after NoDeclaredBrand. */
    private val forcedHlsUrls = mutableSetOf<String>()
    /** Sources whose bitrate was already capped after a stall. */
    private val downshifted = mutableSetOf<String>()
    private val stalls = StallTracker()
    private var firstFrameReported = false
    private var queueExhaustedReported = false
    private var lastErrorCode: Int = -1
    private val serverEngine = ServerEngine()
    private val seekEngine = SeekEngine()
    private var ffJob: Job? = null
    private var currentRate = 1f
    private var ffPrevRate = 1f
    private var preloadRunning = false
    private var preloadPausedByBuffer = false
    private var lastSeekAt = 0L
    private var autoFailoverStartedAt = 0L

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        startupJob?.cancel()
                        stallJob?.cancel()
                        endBuffering()
                        val firstStart = !_session.value.started
                        val durMs = exo.duration.takeIf { it > 0 } ?: 0L
                        DiagTrace.log("PLAY", "STATE_READY firstStart=" + firstStart + " pos=" + exo.currentPosition + " dur=" + durMs + "ms")
                        if (firstStart && !exo.isCurrentMediaItemLive && durMs in 1L until MIN_FEATURE_DURATION_MS) {
                            DiagTrace.log("PLAY", "rejecting short clip/ad dur=" + durMs + "ms url=" + DiagTrace.urlPreview(_session.value.current?.url))
                            exo.stop()
                            fail(PlaybackFailure("clip-too-short", "Skipped a short clip or ad (${durMs / 1000}s).", retryable = false))
                            return
                        }
                        // Recovery dismisses the keep-or-change prompt silently.
                        _session.update { it.copy(started = true, stallPrompt = false) }
                        if (firstStart) {
                            HostHealth.noteSuccess(_session.value.current?.url)
                            serverEngine.noteSuccess(_session.value.current)
                            prewarmNext()
                        }
                        if (preloadPausedByBuffer) {
                            preloadPausedByBuffer = false
                            restartPreload(exo.currentPosition.coerceAtLeast(0L))
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        beginBuffering()
                        // Preloading pauses the moment the video buffers so it
                        // never competes with the stream being watched; the
                        // READY branch resumes it.
                        if (preloadRunning) {
                            preloader.stop()
                            preloadPausedByBuffer = true
                            preloadRunning = false
                        }
                        if (_session.value.started) onRebuffer()
                    }
                    Player.STATE_ENDED -> {
                        stallJob?.cancel()
                        endBuffering()
                        _session.update { it.copy(ended = true) }
                    }
                    else -> Unit
                }
            }

            override fun onRenderedFirstFrame() {
                if (!firstFrameReported) {
                    firstFrameReported = true
                    PlayFirstMetrics.onFirstFrame()
                    onFirstFrame?.invoke()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                lastErrorCode = error.errorCode
                val cause = error.cause
                val root = generateSequence<Throwable>(cause) { it.cause }.lastOrNull()
                DiagTrace.log(
                    "PLAY",
                    "playerError code=" + error.errorCodeName +
                        " msg=" + error.message +
                        (if (cause != null) " cause=" + cause.javaClass.simpleName + ":" + cause.message else "") +
                        (if (root != null && root !== cause) " root=" + root.javaClass.simpleName + ":" + root.message else "")
                )
                if (tryRecoverSameSource(error)) {
                    DiagTrace.log("PLAY", "playerError recovered same-source")
                    return
                }
                // Extensionless addon/proxy URLs (e.g. CNCVerse /proxy/bound?d=...) are
                // classified as DIRECT progressive media by FinderRules and fail with
                // ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED / NoDeclaredBrand. Retry once
                // forcing HlsMediaSource before burning a failover slot!
                val curUrl = _session.value.current?.url
                val errText = buildString {
                    append(error.message.orEmpty()).append(' ')
                    append(cause?.message.orEmpty()).append(' ')
                    append(root?.message.orEmpty())
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
                    !curUrl.isNullOrBlank() &&
                    !curUrl.substringBefore('?').substringBefore('#').lowercase().let { p ->
                        p.endsWith(".mp4") || p.endsWith(".mkv") || p.endsWith(".webm") || p.endsWith(".avi")
                    } &&
                    recoveredOnce.add("hls-retry:$curUrl")
                ) {
                    forcedHlsUrls.add(curUrl)
                    val resumeAt = if (_session.value.started) exo.currentPosition.coerceAtLeast(0L) else 0L
                    DiagTrace.log("PLAY", "NoDeclaredBrand/unsupported container -> one-shot HLS retry url=" + DiagTrace.urlPreview(curUrl))
                    prepareCurrent(resumeAt)
                    return
                }
                val problem = if (errText.contains("ContentCompAlgo", ignoreCase = true)) {
                    PlaybackFailure("container", "Unsupported MKV compression.", retryable = false)
                } else {
                    classify(error)
                }
                DiagTrace.log("PLAY", "playerError classified " + problem)
                fail(problem)
            }
        })
    }

    // -- source queue -------------------------------------------------------

    /** Load the whole ranked list and start at [index]. */
    fun load(
        sources: List<Stream>,
        index: Int,
        startPositionMs: Long = 0L,
        subtitles: List<SubtitleRef> = emptyList()
    ) {
        val playable = PlayFirstConfig.capQueue(sources.filter { it.isPlayable }, maxQueueSize)
        if (playable.isEmpty()) {
            fail(PlaybackFailure("no-source", "None of these sources can be played here.", retryable = false))
            return
        }
        val start = index.coerceIn(0, playable.lastIndex)
        firstFrameReported = false
        queueExhaustedReported = false
        stalls.reset()
        downshifted.clear()
        clearQualityCeiling()
        serverEngine.resetForTitle()
        autoFailoverStartedAt = System.currentTimeMillis()
        val first = playable[start]
        val initialSubs = if (first.videoSubtitles.isEmpty()) subtitles
            else dev.nova.tv.finder.rankSubtitles((subtitles + first.videoSubtitles).distinctBy { it.url })
        _session.value = Session(sources = playable, index = start, tried = setOf(start), subtitles = initialSubs)
        DiagTrace.log("PLAY", "load sources=" + playable.size + " start=" + start + " first=" + (first.name ?: "-") + " nativeEntry=" + first.isNativeServerEntry + " subs=" + initialSubs.size + " url=" + DiagTrace.urlPreview(first.url) + " group=" + first.behaviorHints?.bingeGroup)
        if (first.isNativeServerEntry && serverResolver != null) {
            resolveAndPlay(start, first, startPositionMs)
        } else {
            prepareCurrent(startPositionMs)
        }
    }

    /**
     * Sources keep arriving after Play (slow addons, the finders). Add the
     * new ones to the end of the failover queue without touching playback.
     */
    fun appendSources(more: List<Stream>) {
        val current = _session.value
        val slots = (maxQueueSize - current.sources.size).coerceAtLeast(0)
        if (slots == 0) return
        val known = current.sources.mapNotNull { it.url }.toHashSet()
        val fresh = PlayFirstConfig.appendCapped(
            emptyList(), more.filter { it.isPlayable }, { it.url }, slots
        )
        if (fresh.isEmpty()) return
        // Sources can arrive before there is a session to append to (Play was
        // pressed with nothing playable yet). Dropping them left the viewer on
        // the "no source" screen until another Play press.
        if (current.sources.isEmpty()) {
            _failure.value = null
            val mergedSubs = if (fresh.first().videoSubtitles.isEmpty()) current.subtitles
            else dev.nova.tv.finder.rankSubtitles((current.subtitles + fresh.first().videoSubtitles).distinctBy { it.url })
        _session.value = Session(sources = fresh, index = 0, tried = setOf(0), subtitles = mergedSubs)
            val first = fresh[0]
            if (first.isNativeServerEntry && serverResolver != null) resolveAndPlay(0, first, 0L)
            else prepareCurrent(0L)
            return
        }
        // Server-first: website streams arriving late (the websites are
        // the slow producers, so they usually land after Play) jump directly
        // behind the playing source in the failover queue instead of after
        // every secondary. Current playback is untouched either way.
        val serverFresh = fresh.filter { it.isWebsiteServer }
        val restFresh = fresh.filter { !it.isWebsiteServer }
        val merged = current.sources.toMutableList().apply {
            addAll(current.index + 1, serverFresh)
            addAll(restFresh)
        }
        // tried holds INDICES into sources. Inserting behind the playing
        // source shifts every later source by serverFresh.size, so remap
        // those entries -- otherwise tried points at the wrong streams and
        // a fresh server can land on a tried index and be skipped forever
        // by nextFailoverIndex.
        val shift = serverFresh.size
        val remappedTried = if (shift == 0) current.tried else current.tried.mapNotNull { i ->
            if (i > current.index) i + shift else i
        }.toSet()
        val remappedReasons = if (shift == 0) current.triedReasons else current.triedReasons.mapKeys { (i, _) ->
            if (i > current.index) i + shift else i
        }
        _session.value = current.copy(sources = merged, tried = remappedTried, triedReasons = remappedReasons)
        // Every source had failed; the first new one gets its turn.
        if (current.failure != null) {
            _failure.value = null
            selectSource(if (serverFresh.isNotEmpty()) current.index + 1 else current.sources.size)
        }
    }

    fun durationMs(): Long = exo.duration.takeIf { it > 0 } ?: 0L

    /** The viewer picked another source; keep their place in the film. */
    fun selectSource(index: Int) {
        val current = _session.value
        if (index !in current.sources.indices) return
        val resumeAt = if (current.started) exo.currentPosition.coerceAtLeast(0L) else 0L
        // §50: an unchecked native-server entry is checked first — the
        // title check (does this server carry it?) runs now, on click.
        val picked = current.sources[index]
        if (picked.isNativeServerEntry && serverResolver != null) {
            resolveAndPlay(index, picked, resumeAt)
            return
        }
        _session.value = current.copy(index = index, tried = current.tried + index, failure = null, stallPrompt = false, notice = null, ended = false, autoFailovers = 0)
        autoFailoverStartedAt = System.currentTimeMillis()
        stalls.reset()
        resetQualityForSourceChange()
        prepareCurrent(resumeAt)
    }

    /**
     * §50 check-on-click: resolve an unchecked native-server entry through
     * the server playback engine, swap the resolved media into the queue,
     * then play it from the same spot. No media found means this server
     * does not carry the title — the normal failure ladder takes over
     * (automatic options walk the remaining servers, §49/§50).
     */
    private fun resolveAndPlay(
        index: Int,
        entry: Stream,
        resumeAt: Long,
        autoFailover: Boolean = false,
        notice: String? = null
    ) {
        val resolver = serverResolver ?: return
        resolveJob?.cancel()
        val prev = _session.value
        _session.value = prev.copy(
            index = index,
            tried = prev.tried + index,
            failure = null,
            stallPrompt = false,
            notice = notice ?: "Checking ${entry.name ?: "server"} - does it have this title?",
            ended = false,
            autoFailovers = if (autoFailover) prev.autoFailovers + 1 else 0
        )
        if (!autoFailover) autoFailoverStartedAt = System.currentTimeMillis()
        stalls.reset()
        beginBuffering()
        AssistantMemory.record("PLAY", "Checking server source ${index + 1} (${entry.name}) for this title.")
        resolveJob = scope.launch {
            val resolved = try {
                resolver(entry)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            DiagTrace.log("PLAY", "check source " + (index + 1) + " (" + (entry.name ?: "-") + ") -> " + (resolved?.url?.let { DiagTrace.urlPreview(it) } ?: "null"))
            endBuffering()
            val s = _session.value
            // Viewer moved on (or the session was replaced) while checking.
            if (s.index != index || s.sources.getOrNull(index) !== entry) return@launch
            if (resolved?.url != null) {
                onServerOutcome?.invoke(entry, true)
                onServerResolved?.invoke(resolved)
                val mergedSubs = if (resolved.videoSubtitles.isEmpty()) s.subtitles
                    else dev.nova.tv.finder.rankSubtitles(s.subtitles + resolved.videoSubtitles)
                _session.value = s.copy(
                    sources = s.sources.mapIndexed { i, st -> if (i == index) resolved else st },
                    subtitles = mergedSubs,
                    notice = "${entry.name} has this title - playing"
                )
                showNoticeBriefly()
                resetQualityForSourceChange()
                prepareCurrent(resumeAt)
            } else {
                onServerOutcome?.invoke(entry, false)
                AssistantMemory.record("FAIL", "Server ${entry.name} doesn't carry this title.")
                fail(PlaybackFailure("server-unavailable", "This server doesn't have the title.", retryable = true))
            }
        }
    }

    // -- anti-buffering -------------------------------------------------------

    /** The player's Preload button: Off → Preload → Multi-thread → Off. */
    fun setPreload(mode: PreloadMode) {
        preloadMode = mode
        restartPreload()
    }

    fun preloadMode(): PreloadMode = preloadMode

    /**
     * Start preloading as soon as a source is prepared, not at READY: the
     * opening fragments land on disk while ExoPlayer is still opening the
     * container, which is the difference between an instant start and a
     * spinner. The head window needs no duration, so nothing waits here.
     */
    private fun restartPreload(startPositionMs: Long = 0L) {
        preloadTicker?.cancel()
        preloadPausedByBuffer = false
        preloader.stop()
        preloader.playheadMs = startPositionMs
        preloader.durationMs = 0
        val stream = _session.value.current ?: return
        val url = stream.url ?: return
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        when {
            preloadMode == PreloadMode.OFF -> { preloadRunning = false; preloader.waiting(PreloadMode.OFF); return }
            // HLS / DASH fetch their own segments ahead, and the cache data
            // source still serves them; pre-warm the playlist + first chunk so
            // addon & server HLS streams start faster when Preload is enabled.
            kind != FinderRules.StreamKind.DIRECT -> {
                preloadRunning = false
                preloader.unavailable(preloadMode)
                if (kind == FinderRules.StreamKind.HLS) {
                    val reqHeaders = stream.requestHeaders.safePlaybackHeaders()
                    preloadTicker = scope.launch(Dispatchers.IO) {
                        runCatching {
                            val req = okhttp3.Request.Builder().url(url).apply {
                                header("User-Agent", playbackUserAgent)
                                reqHeaders.forEach { (k, v) -> header(k, v) }
                            }.build()
                            val body = httpPlaybackClient.newCall(req).execute().use { r ->
                                if (r.isSuccessful) {
                                    r.body?.byteStream()?.bufferedReader()?.use { br ->
                                        val sb = StringBuilder()
                                        val buf = CharArray(4096)
                                        while (sb.length < 32 * 1024) {
                                            val n = br.read(buf)
                                            if (n <= 0) break
                                            sb.append(buf, 0, n)
                                        }
                                        sb.toString()
                                    }
                                } else null
                            }
                            if (!body.isNullOrBlank()) {
                                val firstSeg = body.lineSequence()
                                    .map { it.trim() }
                                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                                if (!firstSeg.isNullOrBlank()) {
                                    val resolved = runCatching { java.net.URI(url).resolve(firstSeg).toString() }.getOrNull()
                                    if (!resolved.isNullOrBlank() && resolved.startsWith("http")) {
                                        val segReq = okhttp3.Request.Builder().url(resolved).apply {
                                            header("User-Agent", playbackUserAgent)
                                            header("Range", "bytes=0-524287")
                                            reqHeaders.forEach { (k, v) -> header(k, v) }
                                        }.build()
                                        httpPlaybackClient.newCall(segReq).execute().use { segRes ->
                                            // Drain up to 512 KiB max so HTTP keep-alive & TLS stay hot without OOM on 200 responses.
                                            val streamIn = segRes.body?.byteStream()
                                            if (streamIn != null) {
                                                val buf = ByteArray(16 * 1024)
                                                var total = 0
                                                while (total < 512 * 1024) {
                                                    val n = streamIn.read(buf)
                                                    if (n <= 0) break
                                                    total += n
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                return
            }
        }
        preloader.start(preloadMode, url, stream.requestHeaders.safePlaybackHeaders(), 0)
        preloadRunning = true
        // The workers run off the main thread; ExoPlayer may only be read on it.
        preloadTicker = scope.launch {
            while (true) {
                preloader.playheadMs = exo.currentPosition.coerceAtLeast(0)
                preloader.durationMs = exo.duration.takeIf { it > 0 } ?: 0
                delay(PRELOAD_TICK_MS)
            }
        }
    }

    // -- buffering meter ------------------------------------------------------

    private fun beginBuffering() {
        if (bufferJob?.isActive == true) return
        val startedAt = System.currentTimeMillis()
        _buffering.value = BufferingStatus(percent = 1, label = "Starting playback")
        bufferJob = scope.launch {
            while (true) {
                val ahead = (exo.bufferedPosition - exo.currentPosition).coerceAtLeast(0L)
                val elapsedMs = System.currentTimeMillis() - startedAt
                val raw = BufferingMeter.percent(ahead, elapsedMs = elapsedMs)
                val shown = BufferingMeter.monotonic(_buffering.value?.percent, raw)
                val session = _session.value
                val pre = preloader.status.value
                _buffering.value = BufferingStatus(
                    percent = shown,
                    label = when {
                        session.notice != null -> session.notice!!
                        !session.started && elapsedMs >= STILL_CONNECTING_MS -> "Still connecting…"
                        !session.started -> "Starting playback"
                        pre.sequential -> "Buffering · caching file"
                        pre.active -> "Buffering · ${pre.workers} ${if (pre.workers == 1) "connection" else "connections"}"
                        else -> "Buffering"
                    }
                )
                delay(BUFFER_TICK_MS)
            }
        }
    }

    private fun endBuffering() {
        bufferJob?.cancel()
        bufferJob = null
        _buffering.value = null
    }

    /**
     * Watchdog: a single rebuffer longer than [StallTracker.LONG_STALL_MS], or
     * [StallTracker.MAX_STALLS] rebuffers inside a minute, means this host
     * cannot keep up. Switch to the next healthy source at the same position
     * instead of letting the viewer watch a spinner.
     */
    private fun onRebuffer() {
        val now = System.currentTimeMillis()
        // A seek always buffers; that is the viewer's doing, not the host's.
        if (now - lastSeekAt < SEEK_GRACE_MS) return
        if (stalls.note(now)) {
            switchForStall()
            return
        }
        stallJob?.cancel()
        stallJob = scope.launch {
            delay(StallTracker.LONG_STALL_MS)
            if (exo.playbackState == Player.STATE_BUFFERING) switchForStall()
        }
    }

    private fun switchForStall() {
        stallJob?.cancel()
        val current = _session.value
        val stream = current.current
        // Blame the source only when the measured link could have carried
        // it; a slow link is answered with lower quality, not abandonment.
        val neededBps = runCatching { exo.videoFormat?.bitrate ?: 0 }.getOrDefault(0)
        if (serverEngine.blameStall(bundle.bandwidthMeter.bitrateEstimate, neededBps.toLong())) {
            HostHealth.noteStall(stream?.url)
            serverEngine.noteStall(stream)
        }
        // Fallback ladder, cheapest fix first: ask the same source for a lower
        // bitrate (ExoPlayer re-selects without re-preparing), and only move to
        // another host when even that keeps stalling.
        if (serverEngine.isLocked(stream)) {
            // Locked: never abandoned automatically. Lower quality and say so.
            if (downshiftQuality(stream?.url)) stalls.reset()
            _session.update { it.copy(notice = "Source locked — staying on it") }
            showNoticeBriefly()
            return
        }
        if (downshiftQuality(stream?.url)) {
            stalls.reset()
            _session.update { it.copy(notice = "Lowering quality to keep playing") }
            showNoticeBriefly()
            return
        }
        val next = nextFailoverIndex(current.sources, current.index, current.tried)
        if (next < 0) return // nothing better to go to; keep buffering
        if (!current.stallPrompt) {
            // Ask before abandoning the chosen source: keep (locks it for
            // this title) or change (resumes at the same spot). Nothing
            // changes on its own if the viewer does nothing.
            AssistantMemory.record("STALL", "Playback stalled on source ${current.index + 1} of ${current.sources.size}; waiting for your keep/change choice.")
            DiagTrace.log("PLAY", "stall prompt shown pos=" + exo.currentPosition)
            _session.update { it.copy(stallPrompt = true) }
            return
        }
        // Prompt already on screen and still stalling: the decision
        // belongs to the card (keep / change).
    }

    /** Viewer chose to stay: lock this source for the rest of the title. */
    fun keepCurrentSource() {
        AssistantMemory.record("LOCK", "You locked source ${_session.value.index + 1} after a stall.")
        serverEngine.lock(_session.value.current)
        stalls.reset()
        _session.update { it.copy(stallPrompt = false, notice = "Source locked for this title") }
        showNoticeBriefly()
    }

    /** Viewer chose to move: switch to the next source at the same spot. */
    fun changeSourceAfterStall() {
        val current = _session.value
        if (!current.stallPrompt) return
        _session.update { it.copy(stallPrompt = false) }
        val next = nextFailoverIndex(current.sources, current.index, current.tried)
        if (next < 0) return
        performSwitch(next, exo.currentPosition.coerceAtLeast(0L), "Switching to a faster source")
    }

    private fun performSwitch(next: Int, resumeAt: Long, notice: String, autoFailover: Boolean = false) {
        DiagTrace.log("PLAY", "switch -> source " + (next + 1) + " auto=" + autoFailover + " notice=" + notice)
        val current = _session.value
        val nextStream = current.sources.getOrNull(next) ?: return
        AssistantMemory.record("SWITCH", "Player switched to source ${next + 1} of ${current.sources.size} ($notice).")
        if (nextStream.isNativeServerEntry && serverResolver != null) {
            resetQualityForSourceChange()
            resolveAndPlay(next, nextStream, resumeAt, autoFailover = autoFailover, notice = notice)
            return
        }
        stalls.reset()
        _session.value = current.copy(
            index = next,
            tried = current.tried + next,
            failure = null,
            stallPrompt = false,
            notice = notice,
            autoFailovers = if (autoFailover) current.autoFailovers + 1 else current.autoFailovers
        )
        showNoticeBriefly()
        resetQualityForSourceChange()
        prepareCurrent(resumeAt)
    }

    /** Open connections to the next two failover sources while this one plays. */
    /**
     * Second anti-buffering fallback: cap the video bitrate the measured link
     * can actually sustain. Adaptive streams switch down by themselves, but a
     * progressive file has no switch — the track selector has to be told.
     */
    private fun downshiftQuality(url: String?): Boolean {
        if (url == null || url in downshifted) return false
        // A single-track file has nothing to switch down to. Capping there would
        // only delay the source switch and promise a fix that cannot happen.
        if (videoTrackCount() <= 1) return false
        val estimate = bundle.bandwidthMeter.bitrateEstimate.takeIf { it > 0 } ?: return false
        val cap = (estimate * BITRATE_MARGIN).toInt().coerceAtLeast(MIN_BITRATE_CAP)
        val currentCap = exo.trackSelectionParameters.maxVideoBitrate
        downshifted += url
        if (currentCap <= cap) return false
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setMaxVideoBitrate(cap)
            .build()
        return true
    }

    private fun videoTrackCount(): Int {
        val tracks = exo.currentTracks
        return tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }.sumOf { it.length }
    }

    /**
     * A source switch starts uncapped: a bitrate ceiling chosen for the host
     * that kept stalling must not follow the viewer onto a faster one.
     */
    private fun resetQualityForSourceChange() {
        downshifted.clear()
        clearQualityCeiling()
    }

    private fun clearQualityCeiling() {
        runCatching {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setMaxVideoBitrate(Integer.MAX_VALUE)
                .build()
        }
    }

    private fun prewarmNext() {
        val s = _session.value
        val upcoming = generateSequence(s.index) { i ->
            nextFailoverIndex(s.sources, i, s.tried + i).takeIf { it >= 0 && it != s.index }
        }.drop(1).take(PREWARM_COUNT).mapNotNull { s.sources.getOrNull(it) }.filter { !serverEngine.isKnownBad(it) }.toList()
        scope.launch { upcoming.forEach { probe.prewarm(it) } }
    }

    /** Retry the current source from where it stopped. */
    fun retry() {
        val current = _session.value
        _session.value = current.copy(failure = null)
        prepareCurrent(exo.currentPosition.coerceAtLeast(0L))
    }

    fun setSubtitles(subtitles: List<SubtitleRef>) {
        if (subtitles.isEmpty()) return
        val merged = dev.nova.tv.finder.rankSubtitles(_session.value.subtitles + subtitles)
        if (merged == _session.value.subtitles) return
        _session.update { it.copy(subtitles = merged) }
        // Sideloaded files are part of the MediaItem, so re-prepare in place
        // even if the first frame hasn't rendered yet (avoids dropping addon
        // subtitles that arrive while buffering). Keep the preloader running.
        val current = _session.value.current ?: return
        if (!current.isNativeServerEntry) {
            val pos = if (_session.value.started) exo.currentPosition.coerceAtLeast(0L) else 0L
            prepareCurrent(pos, keepPlaying = exo.playWhenReady, restartPreload = false)
        }
    }

    private fun prepareCurrent(startPositionMs: Long, keepPlaying: Boolean = true, restartPreload: Boolean = true) {
        if (released) {
            DiagTrace.log("PLAY", "prepareCurrent ignored (player released)")
            return
        }
        val stream = _session.value.current ?: return
        val rawUrl = stream.url ?: return
        // Hard invariant: never feed an unresolved native-server embed/API URL
        // directly to ExoPlayer (covers retry, late arrival, and any future path).
        if (stream.isNativeServerEntry && serverResolver != null) {
            resolveAndPlay(_session.value.index, stream, startPositionMs)
            return
        }
        val isInlineHls = rawUrl.startsWith("data:application/vnd.apple.mpegurl", ignoreCase = true)
        val playbackUri = if (isInlineHls) {
            materializeInlineHls(rawUrl) ?: run {
                fail(PlaybackFailure("container", "Inline HLS playlist could not be decoded.", retryable = false))
                return
            }
        } else {
            Uri.parse(rawUrl)
        }
        // A new source restarts the preloader once it is READY.
        preloadTicker?.cancel()
        preloader.waiting(preloadMode)
        _failure.value = null
        _session.update { it.copy(failure = null, started = false, ended = false) }

        val safeHeaders = stream.requestHeaders.safePlaybackHeaders()
        val bareForCdn = safeHeaders.isEmpty() && rawUrl.lowercase().contains("hakunaymatata.com")
        bundle.setRequestHeaders(safeHeaders, bare = bareForCdn)
        val kind = if (isInlineHls || rawUrl in forcedHlsUrls) {
            FinderRules.StreamKind.HLS
        } else {
            (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        }
        DiagTrace.log("PLAY", "prepare kind=" + kind + " url=" + DiagTrace.urlPreview(rawUrl) + " uriScheme=" + playbackUri.scheme + " bare=" + bareForCdn + " headers=" + safeHeaders.keys.joinToString(","))
        val item = MediaItem.Builder()
            .setUri(playbackUri)
            .apply {
                when (kind) {
                    FinderRules.StreamKind.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    FinderRules.StreamKind.DASH -> setMimeType(MimeTypes.APPLICATION_MPD)
                    else -> Unit
                }
                val langCounts = HashMap<String, Int>()
                val subs = _session.value.subtitles.mapIndexed { i, sub ->
                    val baseLabel = sub.displayLabel
                    val n = (langCounts[baseLabel] ?: 0) + 1
                    langCounts[baseLabel] = n
                    val label = if (n > 1) "$baseLabel #$n" else baseLabel
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                        .setId("ext:$i")
                        .setMimeType(subtitleMime(sub.url))
                        .setLanguage(sub.lang.ifBlank { null })
                        .setLabel(label)
                        .build()
                }
                if (subs.isNotEmpty()) setSubtitleConfigurations(subs)
            }
            .build()
        exo.setMediaSource(bundle.mediaSource(item, progressive = kind == FinderRules.StreamKind.DIRECT), startPositionMs)
        exo.prepare()
        exo.playWhenReady = keepPlaying
        // A new prepare is a new buffering episode: without this the ring would
        // hold the previous episode's 97% through a failover.
        endBuffering()
        beginBuffering()
        if (restartPreload && !isInlineHls) restartPreload(startPositionMs)
        // Probe HLS master playlist variants in the background so multi-quality
        // options populate even before ExoPlayer emits all video track groups.
        val isVariantOfCurrentMaster = lastMasterStreamKey != null &&
            _probedVariants.value.any { it.url == rawUrl }
        if (!isVariantOfCurrentMaster) {
            variantProbeJob?.cancel()
            _probedVariants.value = emptyList()
            lastMasterStreamKey = null
            if (kind == FinderRules.StreamKind.HLS || kind == FinderRules.StreamKind.DASH || isInlineHls) {
                lastMasterStreamKey = rawUrl
                variantProbeJob = scope.launch {
                    val variants = runCatching { probe.probeVariants(stream) }.getOrDefault(emptyList())
                    DiagTrace.log("QUALITY_PROBE", "kind=$kind variants=${variants.size} url=${rawUrl.take(80)}")
                    if (_session.value.current?.url == rawUrl && variants.isNotEmpty()) {
                        _probedVariants.value = variants
                    }
                }
            }
        }
        armStartupTimeout()
    }

    /**
     * Switch playback directly to a specific probed HLS rendition at the
     * current playback timestamp, preserving headers and subtitles.
     */
    fun selectProbedVariant(variant: HlsVariant) {
        val current = _session.value
        val curStream = current.current ?: return
        // DASH representations can share one MPD URL. In that case there is
        // no new media source to prepare; apply the selected rendition cap to
        // the existing adaptive track set instead of reloading the same URL.
        if (variant.url == curStream.url && variant.height > 0) {
            engine.setQualityCap(variant.height)
            _session.update { it.copy(notice = "Quality cap: ${variant.displayLabel()}") }
            showNoticeBriefly()
            return
        }
        val resumeAt = exo.currentPosition.coerceAtLeast(0L)
        val variantStream = curStream.copy(
            url = variant.url,
            name = listOfNotNull(curStream.name, variant.resolutionLabel().ifEmpty { null }).joinToString(" · ")
        )
        val updated = current.sources.toMutableList()
        if (current.index in updated.indices) {
            updated[current.index] = variantStream
        }
        _session.update {
            it.copy(
                sources = updated,
                failure = null,
                stallPrompt = false,
                notice = "Switching to ${variant.displayLabel()}"
            )
        }
        showNoticeBriefly()
        engine.selectVideoTrack(-1)
        prepareCurrent(resumeAt, keepPlaying = exo.playWhenReady, restartPreload = false)
    }

    /** Decode a base64/plain data:application/vnd.apple.mpegurl playlist to a local .m3u8 file. */
    private fun materializeInlineHls(dataUri: String): Uri? = runCatching {
        val comma = dataUri.indexOf(',')
        if (comma < 0) return@runCatching null
        val meta = dataUri.substring(0, comma)
        val payload = dataUri.substring(comma + 1)
        val bytes = if (meta.contains(";base64", ignoreCase = true)) {
            android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
        } else {
            java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
        }
        val text = bytes.toString(Charsets.UTF_8)
        if (!text.trimStart().startsWith("#EXTM3U")) {
            DiagTrace.log("PLAY", "inline HLS did not start with #EXTM3U (len=${bytes.size})")
            return@runCatching null
        }
        // Content-addressed filename so distinct titles/episodes never collide
        // on disk or in any URI-keyed player cache.
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .take(8)
            .joinToString("") { "%02x".format(it) }
        val dir = java.io.File(appContext.cacheDir, "nova_inline_playlists").apply { mkdirs() }
        // Remove legacy fixed-name playlist if present so it can never be reused.
        java.io.File(appContext.cacheDir, "nova_inline_playlist.m3u8").takeIf { it.exists() }?.delete()
        val out = java.io.File(dir, "inline_$hash.m3u8")
        if (!out.exists() || out.length() != bytes.size.toLong()) {
            out.writeBytes(bytes)
        } else {
            out.setLastModified(System.currentTimeMillis())
        }
        // Keep the cache folder bounded to the 8 most recently played playlists.
        dir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(8)
            ?.forEach { stale -> runCatching { stale.delete() } }
        Uri.fromFile(out)
    }.onFailure {
        DiagTrace.log("PLAY", "inline HLS decode failed: ${it.message}")
    }.getOrNull()

    /**
     * A dead CDN link often never errors, it just never answers. ARVIO times
     * out the first frame and moves on; so does Nova.
     */
    private fun armStartupTimeout() {
        startupJob?.cancel()
        startupJob = scope.launch {
            delay(STARTUP_TIMEOUT_MS)
            if (!_session.value.started && _session.value.failure == null) {
                fail(PlaybackFailure("timeout", "The stream did not start.", retryable = true))
            }
        }
    }

    /** Move to the next untried source, or surface the failure if none is left. */
    private fun fail(problem: PlaybackFailure) {
        AssistantMemory.record("FAIL", "Playback failure: ${problem.reason}.")
        startupJob?.cancel()
        stallJob?.cancel()
        endBuffering()
        val current = _session.value
        val curStream = current.current
        val curUrl = curStream?.url
        val resumeAt = if (current.started) exo.currentPosition.coerceAtLeast(0L) else 0L
        // One-shot retry for header-caused 403/bad-http before blaming the
        // host or burning an automatic failover:
        //   - if the failing request already carried Referer/Origin, retry
        //     with those stripped (CDNs like hakunaymatata.com 403 on foreign
        //     Referer or spoofed browser User-Agent);
        //   - otherwise, retry with browser UA and matching origin Referer.
        if (problem.reason == "bad-http" && !curUrl.isNullOrBlank()) {
            val currentHeaders = curStream.requestHeaders.safePlaybackHeaders()
            val hasRefOrOrigin = currentHeaders.keys.any {
                it.equals("Referer", ignoreCase = true) || it.equals("Origin", ignoreCase = true)
            }
            if (hasRefOrOrigin && recoveredOnce.add("hdr-strip:$curUrl")) {
                val stripped = currentHeaders.filterKeys { k ->
                    !k.equals("Referer", ignoreCase = true) &&
                        !k.equals("Origin", ignoreCase = true) &&
                        !k.equals("User-Agent", ignoreCase = true)
                }
                DiagTrace.log("PLAY", "bad-http one-shot retry with stripped headers url=" + DiagTrace.urlPreview(curUrl))
                val updatedStream = curStream.copy(
                    behaviorHints = (curStream.behaviorHints ?: dev.nova.tv.data.model.StreamHints()).copy(
                        proxyHeaders = dev.nova.tv.data.model.ProxyHeaders(request = stripped)
                    )
                )
                _session.update { s ->
                    s.copy(sources = s.sources.mapIndexed { idx, st -> if (idx == s.index) updatedStream else st })
                }
                prepareCurrent(resumeAt)
                return
            }
            if (!hasRefOrOrigin && recoveredOnce.add("hdr-add:$curUrl")) {
                val baseHeaders = currentHeaders.toMutableMap()
                if (baseHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    baseHeaders["User-Agent"] = playbackUserAgent
                }
                if (baseHeaders.keys.none { it.equals("Referer", ignoreCase = true) }) {
                    val origin = runCatching {
                        val u = java.net.URI(curUrl)
                        if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}/" else null
                    }.getOrNull()
                    if (origin != null) baseHeaders["Referer"] = origin
                }
                DiagTrace.log("PLAY", "bad-http one-shot retry with browser headers url=" + DiagTrace.urlPreview(curUrl))
                val updatedStream = curStream.copy(
                    behaviorHints = (curStream.behaviorHints ?: dev.nova.tv.data.model.StreamHints()).copy(
                        proxyHeaders = dev.nova.tv.data.model.ProxyHeaders(request = baseHeaders.safePlaybackHeaders())
                    )
                )
                _session.update { s ->
                    s.copy(sources = s.sources.mapIndexed { idx, st -> if (idx == s.index) updatedStream else st })
                }
                prepareCurrent(resumeAt)
                return
            }
        }
        DiagTrace.log("PLAY", "fail reason=" + problem.reason + " index=" + current.index + " source=" + (curStream?.name ?: "-") + " url=" + DiagTrace.urlPreview(curUrl))
        val updatedReasons = current.triedReasons + (current.index to problem.reason)
        if (current.index >= 0) {
            _session.update { it.copy(triedReasons = it.triedReasons + (current.index to problem.reason)) }
        }
        // Only genuine network problems count against a host; codec and
        // container failures say nothing about the server.
        if (serverEngine.isNetworkFailure(problem.reason)) {
            HostHealth.noteFailure(curUrl)
            serverEngine.noteNetworkFailure(curStream)
        }
        // Automatic options (§49): a hard failure usually means this
        // server does not carry the title (or its link is dead), so the
        // player moves on by itself — up to MAX_AUTO_FAILOVER_OPTIONS
        // automatic servers or MAX_AUTO_FAILOVER_TIME_MS elapsed, each
        // announced, resuming at the same spot.
        val locked = serverEngine.isLocked(curStream)
        val next = if (locked) -1
            else nextFailoverIndex(current.sources, current.index, current.tried)
        val elapsedFailoverMs = if (autoFailoverStartedAt > 0L) System.currentTimeMillis() - autoFailoverStartedAt else 0L
        val timeBudgetLeft = elapsedFailoverMs < MAX_AUTO_FAILOVER_TIME_MS
        DiagTrace.log("PLAY", "failover decision locked=" + locked + " next=" + next + " auto=" + current.autoFailovers + "/" + MAX_AUTO_FAILOVER_OPTIONS + " elapsedMs=" + elapsedFailoverMs + " sources=" + current.sources.size)
        if (!locked && next >= 0 && autoFailoverAllowed(current.autoFailovers) && timeBudgetLeft) {
            PlayFirstMetrics.onFailover(next, lastErrorCode)
            performSwitch(
                next, resumeAt,
                "Source ${current.index + 1} failed (${problem.reason}) — trying source ${next + 1} of ${current.sources.size} (auto ${current.autoFailovers + 1}/$MAX_AUTO_FAILOVER_OPTIONS)",
                autoFailover = true
            )
        } else {
            _failure.value = problem
            if (!queueExhaustedReported) {
                queueExhaustedReported = true
                onQueueExhausted?.invoke()
            }
            val exhausted = !locked && next >= 0
            _session.value = current.copy(
                triedReasons = updatedReasons,
                failure = problem,
                stallPrompt = false,
                notice = if (exhausted) {
                    if (!timeBudgetLeft) "Stopped auto-switching after ${MAX_AUTO_FAILOVER_TIME_MS / 1000}s — pick another source"
                    else "$MAX_AUTO_FAILOVER_OPTIONS automatic servers tried — pick another source"
                } else null
            )
        }
    }

    private fun showNoticeBriefly() {
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(NOTICE_MS)
            _session.update { it.copy(notice = null) }
        }
    }

    /**
     * ARVIO's audio recovery ladder, in order: block a crashed audio decoder
     * and use the software one; pick a compatible AC-3 track when surround
     * output fails; fall back from passthrough to PCM. Each runs once per
     * source and keeps the viewer's position.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun tryRecoverSameSource(error: PlaybackException): Boolean {
        val source = _session.value.current?.url ?: return false
        val exoError = error as? ExoPlaybackException
        val decoderName = (exoError?.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException)
            ?.codecInfo?.name
            ?: (exoError?.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException)?.codecInfo?.name
        val audioRenderer = exoError?.type == ExoPlaybackException.TYPE_RENDERER &&
            exoError.rendererFormat?.sampleMimeType?.let { MimeTypes.isAudio(it) } == true
        if (audioRenderer && decoderName != null && bundle.renderers.blockAudioDecoder(decoderName, exoError?.rendererFormat)) {
            return restartInPlace()
        }
        val outputFailure = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
        val failedFormat = exoError?.rendererFormat ?: exo.audioFormat
        if (outputFailure && recoveredOnce.add("surround:$source")) {
            val alternate = compatibleSurroundTrack(failedFormat, exo.currentTracks)
            if (alternate != null) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setOverrideForType(alternate).build()
                return restartInPlace()
            }
        }
        if (outputFailure && bundle.renderers.blockAudioPassthrough(failedFormat)) {
            return restartInPlace()
        }
        return false
    }

    private fun restartInPlace(): Boolean {
        val resumeAt = exo.currentPosition.coerceAtLeast(0L)
        val keepPlaying = exo.playWhenReady
        exo.stop()
        exo.prepare()
        exo.seekTo(resumeAt)
        exo.playWhenReady = keepPlaying
        return true
    }

    // -- transport ----------------------------------------------------------

    /** The engine, for the one thing Compose cannot do: attach a Surface. */
    val player: ExoPlayer get() = exo

    /** True only while frames are actually advancing. */
    fun isPlaying(): Boolean = exo.isPlaying

    fun play() {
        if (released) return
        DiagTrace.log("PLAY", "play()")
        engine.play()
    }

    fun pause() {
        if (released) return
        DiagTrace.log("PLAY", "pause()")
        exo.playWhenReady = false
        engine.pause()
    }

    fun togglePlay() {
        if (released) return
        DiagTrace.log("PLAY", "togglePlay wasPlaying=${exo.isPlaying}")
        engine.togglePlayPause()
    }

    fun seekBy(deltaMs: Long) {
        lastSeekAt = System.currentTimeMillis()
        cancelFastForward()
        val stream = _session.value.current
        val target = when (val result = seekBy(exo.currentPosition, deltaMs, exo.duration)) {
            is SeekResult.SeekedTo -> result.targetMs
            is SeekResult.Clamped -> result.targetMs
            is SeekResult.Ignored -> return
        }
        val sessionNow = _session.value
        when (val d = seekEngine.decide(stream, target, deltaMs, exo.bufferedPosition, sessionNow.sources, sessionNow.index, sessionNow.tried)) {
            is SeekEngine.Decision.SeekTo -> {
                engine.seekTo(d.targetMs)
                if (stream != null) scheduleSeekCheck(stream, d.targetMs)
            }
            is SeekEngine.Decision.SwitchTo -> performSwitch(d.index, d.targetMs, "Switching source to skip")
            is SeekEngine.Decision.FastForward -> fastForwardTo(d.targetMs)
            is SeekEngine.Decision.Notice -> {
                _session.update { it.copy(notice = d.message) }
                showNoticeBriefly()
            }
            SeekEngine.Decision.Ignore -> Unit
        }
    }

    /** Short forward hop at double speed on a source that cannot jump. */
    private fun fastForwardTo(targetMs: Long) {
        ffPrevRate = currentRate
        engine.setPlaybackSpeed(2f)
        ffJob = scope.launch {
            while (true) {
                delay(FF_CHECK_MS)
                if (exo.currentPosition >= targetMs || !exo.isPlaying) break
            }
            ffJob = null
            engine.setPlaybackSpeed(ffPrevRate)
        }
    }

    private fun cancelFastForward() {
        if (ffJob != null) {
            ffJob?.cancel()
            ffJob = null
            engine.setPlaybackSpeed(ffPrevRate)
        }
    }

    /**
     * Learn whether this host honoured the seek. Polls until the player
     * is actually ready and playing (a seek into unbuffered territory
     * buffers for seconds — judging then would miss every verdict, and
     * the next skip would restart again). If the playhead restarted
     * from the beginning, recover at the target on a source that can
     * skip instead of leaving the viewer at zero.
     */
    private fun scheduleSeekCheck(stream: Stream, targetMs: Long) {
        scope.launch {
            val startedAt = System.currentTimeMillis()
            var waitedMs = 0L
            while (waitedMs <= SEEK_LEARN_WINDOW_MS) {
                delay(SEEK_CHECK_POLL_MS)
                waitedMs += SEEK_CHECK_POLL_MS
                val now = _session.value.current ?: return@launch
                if (now.url != stream.url) return@launch
                if (exo.playbackState != Player.STATE_READY || !exo.isPlaying) continue
                val elapsedSec = (System.currentTimeMillis() - startedAt) / 1000.0
                val expected = targetMs + (elapsedSec * currentRate * 1000).toLong()
                val pos = exo.currentPosition
                val honoured = seekEngine.adjudicate(pos, targetMs, expected)
                seekEngine.noteSeek(stream, honoured)
                if (!honoured) {
                    val sessionNow = _session.value
                    val alt = seekEngine.recoveryIndex(pos, targetMs, sessionNow.sources, sessionNow.index, sessionNow.tried)
                    if (alt >= 0) performSwitch(alt, targetMs, "Switching source to skip")
                }
                return@launch
            }
            // Never became ready+playing inside the window: leave the
            // host unjudged — a buffering (or paused) seek proves nothing.
        }
    }

    fun setRate(rate: Float) {
        currentRate = rate.coerceIn(0.25f, 3f)
        engine.setPlaybackSpeed(currentRate)
    }

    fun setResizeMode(mode: dev.nova.tv.player.engine.ResizeMode) {
        engine.setResizeMode(mode)
    }

    fun cycleResizeMode(): dev.nova.tv.player.engine.ResizeMode {
        engine.cycleResizeMode()
        return engine.state.value.resizeMode
    }

    /**
     * Global playback ceiling: auto allows 4K only when the measured
     * connection can sustain it; 1080p / 4k cap the rendition size.
     * Independent of the stall-downshift bitrate cap, and survives
     * source switches (only the bitrate cap resets per source).
     */
    fun setQualityCeiling(ceiling: String) {
        val (maxW, maxH) = when (ceiling) {
            "1080p" -> 1920 to 1080
            "720p" -> 1280 to 720
            "480p" -> 854 to 480
            "4k" -> 3840 to 2160
            // Never silently cap "auto" to 1080p on fresh sessions before ABR
            // throughput ramps up — that hid 1440p/4K options completely.
            else -> Int.MAX_VALUE to Int.MAX_VALUE
        }
        runCatching {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(maxW, maxH)
                .build()
        }
    }

    fun resumePosition(): Long = exo.currentPosition.coerceAtLeast(0L)

    fun release() {
        if (released) return
        released = true
        DiagTrace.log("PLAY", "release() stop+clear+release url=${DiagTrace.urlPreview(_session.value.current?.url)}")
        preloadTicker?.cancel()
        variantProbeJob?.cancel()
        preloader.release()
        startupJob?.cancel()
        stallJob?.cancel()
        noticeJob?.cancel()
        ffJob?.cancel()
        endBuffering()
        runCatching {
            exo.playWhenReady = false
            exo.pause()
            exo.stop()
            exo.clearMediaItems()
        }
        runCatching { engine.release() }
        runCatching { exo.release() }
        scope.cancel()
    }

    /** Turn an engine error into a reason the caller can act on. */
    private fun classify(error: PlaybackException): PlaybackFailure = classifyError(error.errorCode, error.message)

    companion object {
        /**
         * With probed sources a dead start is obvious sooner than ARVIO's
         * 20 s: drop it after 8 s, and say "still connecting" from 4 s so
         * the screen never looks frozen.
         */
        const val STARTUP_TIMEOUT_MS = 8_000L
        const val MAX_AUTO_FAILOVER_TIME_MS = 45_000L
        private const val AUTO_4K_MIN_BPS = 25_000_000L
        private const val FF_CHECK_MS = 250L
        private const val SEEK_CHECK_POLL_MS = 700L
        private const val SEEK_LEARN_WINDOW_MS = 9_000L
        private const val STILL_CONNECTING_MS = 4_000L
        private const val PREWARM_COUNT = 2
        private const val SEEK_GRACE_MS = 4_000L
        private const val NOTICE_MS = 4_000L
        private const val PRELOAD_TICK_MS = 500L
        private const val BUFFER_TICK_MS = 150L
        private const val BITRATE_MARGIN = 0.7
        private const val MIN_BITRATE_CAP = 600_000
        /** Clips shorter than 60s on non-live playback are pre-roll/popup ads or bumpers. */
        private const val MIN_FEATURE_DURATION_MS = 60_000L

        internal fun classifyError(code: Int, message: String?): PlaybackFailure = when (code) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                PlaybackFailure("bad-http", "The server refused this stream.", retryable = false)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                PlaybackFailure("network", "Network unreachable.", retryable = true)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT ->
                PlaybackFailure("timeout", "The stream timed out.", retryable = true)
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                PlaybackFailure("container", "This format cannot be decoded.", retryable = false)
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                PlaybackFailure("decoder", "The device decoder rejected this stream.", retryable = false)
            else -> PlaybackFailure("unknown", message ?: "Playback failed.", retryable = true)
        }

        /** ARVIO defaults unknown subtitle files to SubRip; so does Nova. */
        internal fun subtitleMime(url: String): String =
            dev.nova.tv.player.subtitle.SubtitleEnricher.subtitleMimeFor(url)
    }
}

/**
 * Counts rebuffers in a sliding minute. Pure, so the thresholds are tested.
 */
class StallTracker {
    private val times = ArrayDeque<Long>()

    /** Record a rebuffer; true when the source should be abandoned. */
    fun note(now: Long): Boolean {
        times.addLast(now)
        while (times.isNotEmpty() && now - times.first() > WINDOW_MS) times.removeFirst()
        return times.size >= MAX_STALLS
    }

    fun reset() = times.clear()

    companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_STALLS = 3
        const val LONG_STALL_MS = 8_000L
    }
}

data class PlaybackFailure(
    val reason: String,
    val message: String,
    val retryable: Boolean
)

/**
 * Shared quality-panel option built from ExoPlayer live tracks, probed HLS
 * master variants (`#EXT-X-STREAM-INF`), adaptive height caps, and alternate
 * quality sources for the same title.
 */
data class QualityPanelItem(
    val label: String,
    val detail: String?,
    val selected: Boolean,
    val onClick: () -> Unit
)

/**
 * Assemble quality options for both TV and Mobile player panels so viewers
 * never hit an almost-empty Quality menu when a stream or title has multiple
 * renditions or sources available.
 */
fun buildQualityPanelItems(
    player: NovaPlayer,
    engine: PlayerEngineState,
    session: NovaPlayer.Session,
    probedVariants: List<HlsVariant>,
    onDone: () -> Unit
): List<QualityPanelItem> {
    val items = ArrayList<QualityPanelItem>()
    val activeRes = when {
        engine.currentVideoHeight >= 2000 -> "4K"
        engine.currentVideoHeight >= 1400 -> "1440p"
        engine.currentVideoHeight > 0 -> "${engine.currentVideoHeight}p"
        else -> null
    }
    val autoSelected = engine.isAutoQuality && engine.maxVideoHeight == Int.MAX_VALUE
    items.add(
        QualityPanelItem(
            label = "Auto",
            detail = if (autoSelected && activeRes != null) "Now $activeRes · Adaptive" else "Adaptive",
            selected = autoSelected,
            onClick = {
                player.engine.selectVideoTrack(-1)
                onDone()
            }
        )
    )

    // 1. Live ExoPlayer ABR video tracks (sorted highest-to-lowest by ExoPlayerEngine).
    val liveTracks = engine.videoTracks
    if (liveTracks.size >= 2) {
        liveTracks.forEach { track ->
            val unsupportedNote = if (!track.isSupported) " · Unsupported" else ""
            items.add(
                QualityPanelItem(
                    label = track.displayLabel(),
                    detail = if (track.index == engine.selectedVideoIndex && !engine.isAutoQuality) {
                        "Locked$unsupportedNote"
                    } else if (!track.isSupported) {
                        "Device may not decode"
                    } else {
                        "In-stream rendition"
                    },
                    selected = !engine.isAutoQuality && track.index == engine.selectedVideoIndex,
                    onClick = {
                        player.engine.selectVideoTrack(track.index)
                        onDone()
                    }
                )
            )
        }
    } else if (probedVariants.size >= 2) {
        // 2. Fallback: ExoPlayer exposed < 2 video tracks, but StreamProbe parsed
        // real #EXT-X-STREAM-INF renditions directly from the HLS master playlist.
        val currentUrl = session.current?.url
        probedVariants.forEach { variant ->
            val isCurrent = currentUrl == variant.url
            items.add(
                QualityPanelItem(
                    label = variant.displayLabel(),
                    detail = if (isCurrent) "Playing · HLS variant" else "HLS master variant",
                    selected = isCurrent,
                    onClick = {
                        player.selectProbedVariant(variant)
                        onDone()
                    }
                )
            )
        }
    } else if (liveTracks.size == 1) {
        val only = liveTracks.first()
        items.add(
            QualityPanelItem(
                label = only.displayLabel(),
                detail = "Only rendition in this source",
                selected = !engine.isAutoQuality && only.index == engine.selectedVideoIndex,
                onClick = {
                    player.engine.selectVideoTrack(only.index)
                    onDone()
                }
            )
        )
    }

    // 3. Adaptive resolution ceiling caps whenever the source supports adaptation.
    val canCap = liveTracks.size >= 2 || probedVariants.size >= 2
    if (canCap) {
        val caps = listOf(2160 to "Cap at 4K", 1080 to "Cap at 1080p", 720 to "Cap at 720p", 480 to "Cap at 480p")
        caps.forEach { (maxH, label) ->
            val selected = engine.isAutoQuality && engine.maxVideoHeight == maxH
            items.add(
                QualityPanelItem(
                    label = label,
                    detail = "Data saver / stability cap",
                    selected = selected,
                    onClick = {
                        player.engine.setQualityCap(maxH)
                        onDone()
                    }
                )
            )
        }
    }

    // 4. Same-addon quality / mirror options FIRST (so users switch 1080p/720p/mirrors
    // inside Quality at the current timestamp instead of flooding the Sources list).
    val currentIdx = session.index
    val currentGroup = session.current?.behaviorHints?.bingeGroup
    val isAddonGroup = currentGroup?.startsWith("addon:") == true
    val rankOf: (Stream) -> Int = { s ->
        val q = s.quality.lowercase()
        when {
            "4k" in q || "2160" in q -> 2160
            "1440" in q -> 1440
            "1080" in q -> 1080
            "720" in q -> 720
            "480" in q -> 480
            "360" in q -> 360
            else -> 0
        }
    }
    if (isAddonGroup) {
        val siblings = session.sources.withIndex()
            .filter { (_, s) -> s.behaviorHints?.bingeGroup == currentGroup }
            .sortedByDescending { (_, s) -> rankOf(s) }
        if (siblings.size > 1) {
            siblings.forEachIndexed { pos, (i, s) ->
                val isPlaying = i == currentIdx
                val qLabel = s.quality.takeIf { it.isNotBlank() } ?: "Option ${pos + 1}"
                val mirrorDetail = s.title
                    ?.replace(s.sourceName, "", ignoreCase = true)
                    ?.replace('\n', ' ')
                    ?.trim(' ', '·', '-', ':')
                    ?.take(34)
                    ?.ifBlank { "Mirror ${pos + 1}" }
                    ?: "Mirror ${pos + 1}"
                items.add(
                    QualityPanelItem(
                        label = qLabel,
                        detail = if (isPlaying) "Playing" else mirrorDetail,
                        selected = isPlaying,
                        onClick = {
                            if (!isPlaying) player.selectSource(i)
                            onDone()
                        }
                    )
                )
            }
            return items
        }
    }

    // 5. Other quality sources for this exact title (especially useful for MP4
    // or single-variant HLS where only 1 rendition exists inside the stream).
    val altSources = session.sources.withIndex()
        .filter { (i, s) -> i != currentIdx && s.isPlayable && i !in session.tried }
        .sortedByDescending { (_, s) -> rankOf(s) }
        .take(6)
    altSources.forEach { (i, s) ->
        val qLabel = s.quality.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
        items.add(
            QualityPanelItem(
                label = "${qLabel}${s.label}".take(46),
                detail = "Switch source at current time",
                selected = false,
                onClick = {
                    player.selectSource(i)
                    onDone()
                }
            )
        )
    }
    return items
}

/** One deduplicated addon row inside NovaPlayer's `Sources -> Addons` tab. */
data class GroupedAddonOption(
    val index: Int,
    val label: String,
    val detail: String,
    val selected: Boolean
)

/**
 * Collapses multiple mirror/quality entries from the same addon (`bingeGroup = "addon:<id>"`)
 * into a single clean source row (e.g. `Addon Latam` · `1080P` · `3 options`).
 * All mirror/quality variants remain accessible inside `Quality`.
 */
fun groupedAddonOptions(session: NovaPlayer.Session): List<GroupedAddonOption> {
    val rankOf: (Stream) -> Int = { s ->
        val q = s.quality.lowercase()
        when {
            "4k" in q || "2160" in q -> 2160
            "1440" in q -> 1440
            "1080" in q -> 1080
            "720" in q -> 720
            "480" in q -> 480
            else -> 0
        }
    }
    return session.sources.withIndex()
        .filter { !it.value.isWebsiteServer }
        .groupBy { (_, s) ->
            s.behaviorHints?.bingeGroup?.takeIf { it.isNotBlank() }
                ?: "addon:${s.sourceName.ifBlank { s.label }.lowercase()}"
        }
        .mapNotNull { (_, pairs) ->
            val active = pairs.firstOrNull { it.index == session.index }
            val best = active ?: pairs.maxByOrNull { (_, s) -> rankOf(s) } ?: return@mapNotNull null
            val isSelected = active != null
            val tried = best.index in session.tried && !isSelected
            val failReason = session.triedReasons[best.index]
            val name = best.value.sourceName.ifBlank {
                best.value.name?.substringBefore("·")?.trim().orEmpty()
            }.ifBlank { best.value.label }
            val detail = when {
                isSelected -> "Playing"
                tried && !failReason.isNullOrBlank() -> "Failed ($failReason)"
                tried -> "Failed"
                best.value.quality.isNotBlank() && pairs.size > 1 -> "${best.value.quality} · ${pairs.size} options"
                best.value.quality.isNotBlank() -> best.value.quality
                pairs.size > 1 -> "${pairs.size} options"
                else -> "Addon"
            }
            GroupedAddonOption(
                index = best.index,
                label = name,
                detail = detail,
                selected = isSelected
            )
        }
}
```

### `main/java/dev/nova/tv/ui/screens/NovaViewModel.kt`

MODIFIED — cancel on play (incl. WebView), cap play queue, episode reset, legacy fallback, post-first-frame fill, toggle

```kotlin
package dev.nova.tv.ui.screens

import dev.nova.tv.data.repo.DiagTrace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.nova.tv.NovaApplication
import dev.nova.tv.assistant.AgentEnvelope
import dev.nova.tv.assistant.AgentId
import dev.nova.tv.assistant.MrNovaActionOutcome
import dev.nova.tv.assistant.MrNovaActionPlanner
import dev.nova.tv.assistant.MrNovaActionType
import dev.nova.tv.assistant.MrNovaChatEntry
import dev.nova.tv.assistant.MrNovaConfig
import dev.nova.tv.assistant.MrNovaConnectionState
import dev.nova.tv.assistant.MrNovaPlannedAction
import dev.nova.tv.assistant.MrNovaRedactor
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.model.Video
import dev.nova.tv.data.repo.DirectSource
import dev.nova.tv.data.repo.WatchProgress
import dev.nova.tv.download.DownloadJob
import dev.nova.tv.data.remote.DnsProvider
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.finder.CatalogueIdentity
import dev.nova.tv.finder.ServerDepth
import dev.nova.tv.finder.mergedWith
import dev.nova.tv.finder.DualAudio
import dev.nova.tv.finder.AssistantBrain
import dev.nova.tv.finder.AssistantContext
import dev.nova.tv.finder.AssistantMemory
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.finder.FinderNarrator
import dev.nova.tv.finder.pool.PoolState
import dev.nova.tv.player.preload.PreloadMode
import dev.nova.tv.player.PlayFirstConfig
import dev.nova.tv.player.PlayFirstMetrics
import dev.nova.tv.finder.FinderReport
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.SourceSnapshot
import dev.nova.tv.finder.TitleRequest
import dev.nova.tv.finder.engines.AiFallbackPlayback
import dev.nova.tv.finder.website.ResolvedMedia
import dev.nova.tv.finder.website.ServerEntry
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.WebsiteInput
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.player.ChromeController
import dev.nova.tv.player.HoldReason
import dev.nova.tv.player.PlayerUiState
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.ui.nav.BackAction
import dev.nova.tv.ui.nav.NavSnapshot
import dev.nova.tv.ui.nav.resolveBack
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.CrashReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.net.URL
import java.util.Calendar

/** Rail destinations, in rail order. */
enum class Route(val label: String) {
    HOME("Home"),
    MOVIES("Movies"),
    SERIES("Series"),
    DUAL_AUDIO("Dual Audio"),
    SEARCH("Search"),
    MY_LIST("My List"),
    DOWNLOADS("Downloads"),
    SOURCES("Sources"),
    SETTINGS("Settings")
}

enum class ShelfStyle { POSTER, LANDSCAPE }

/** One endless row. [skip] is how many the catalogue has already given. */
data class Shelf(
    val key: String,
    val title: String,
    val type: String = "movie",
    val catalog: String = "top",
    val genre: String? = null,
    val items: List<MetaPreview> = emptyList(),
    val style: ShelfStyle = ShelfStyle.POSTER,
    val loading: Boolean = false,
    val exhausted: Boolean = false,
    /** Progress for landscape cards, by title id. */
    val progress: Map<String, Float> = emptyMap(),
    /** Dual Audio rows keep only international titles, so they page by [cursor], not item count. */
    val international: Boolean = false,
    val cursor: Int = 0,
    /** Explicit addon base URL for non-Cinemeta catalog addons (Kitsu, IMDb Catalogs, Streaming Catalogs). */
    val addonBaseUrl: String? = null
)

/** Movies / Series screens: one genre at a time, endless grid. */
data class BrowseState(
    val genre: String? = null,
    val items: List<MetaPreview> = emptyList(),
    val loading: Boolean = false,
    val exhausted: Boolean = false
)

/** The opened title. Sources stream in while the viewer looks at it. */
data class DetailState(
    val meta: MetaPreview,
    val full: MetaPreview? = null,
    val season: Int = 1,
    val episode: Int = 1,
    val sources: SourceSnapshot = SourceSnapshot(),
    val resolving: Boolean = true,
    val inList: Boolean = false,
    val resume: WatchProgress? = null,
    val showSources: Boolean = false,
    /** Details Title-finder sweep running (see runTitleFinder). */
    val titleFinding: Boolean = false,
    /** Latest live line of the Title-finder run, shown on the Details button. */
    val findStatus: String = "",
    /** Identity fingerprint last resolved against (§51 diagnostics). */
    val resolvedIdentityFingerprint: String = "",
    /** Opened from the Dual Audio row: the source sheet starts at that lane. */
    val fromDualAudio: Boolean = false,
    /** Supabase AI zero-source fallback state (probes 126+ reserve servers). */
    val aiFallbackLoading: Boolean = false,
    val aiFallbackSuggestions: List<dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackServer> = emptyList(),
    val aiFallbackMessage: String = ""
) {
    /** Preview + full merged field-by-field (§51) — never replaced. */
    val title: MetaPreview get() = meta.mergedWith(full ?: meta)
    val isSeries: Boolean get() = meta.isSeries
    val streamId: String get() = FinderRules.catalogueId(meta.id, isSeries, season, episode)
    val currentVideo: Video? get() = title.videos.firstOrNull { it.season == season && it.episode == episode }
}

/** Which panel is open over the player. */
enum class PlayerPanel(val label: String) { SOURCES("Sources"), AUDIO("Audio"), SUBTITLES("Subtitles"), QUALITY("Quality") }

/** Everything one playback needs: the whole ranked list, not one stream. */
data class PlaybackRequest(
    val title: String,
    val meta: MetaPreview,
    val season: Int,
    val episode: Int,
    val streams: List<Stream>,
    val startIndex: Int,
    val startPositionMs: Long = 0L,
    val bandwidthEstimate: Long = 0L,
    val subtitles: List<SubtitleRef> = emptyList(),
    /** Bumped on every Play press so the same list can be restarted. */
    val token: Long = System.nanoTime()
)

/** The up-next card at the end of an episode. */
data class UpNext(val season: Int, val episode: Int, val label: String, val thumbnail: String?)

data class NovaState(
    val route: Route = Route.HOME,
    val homeLoading: Boolean = true,
    val shelves: List<Shelf> = emptyList(),
    val hero: List<MetaPreview> = emptyList(),
    val homeError: String? = null,
    val browse: Map<Route, BrowseState> = emptyMap(),
    val genres: Map<String, List<String>> = emptyMap(),
    val query: String = "",
    val results: List<MetaPreview> = emptyList(),
    val searching: Boolean = false,
    val myList: List<MetaPreview> = emptyList(),
    val detail: DetailState? = null,
    val playback: PlaybackRequest? = null,
    val playerPanel: PlayerPanel? = null,
    val upNext: UpNext? = null,
    val restoreFocusId: String? = null,
    val addons: List<NovaAddon> = emptyList(),
    val websites: List<SavedWebsite> = emptyList(),
    val websiteTestReports: Map<String, dev.nova.tv.finder.engines.UniversalWebsiteEngine.WebsiteTestReport> = emptyMap(),
    val testingWebsites: Set<String> = emptySet(),
    /** FMHY-directory built-in sites currently offered (minus removed). */
    val builtinWebsites: List<SavedWebsite> = emptyList(),
    /** Hardcoded native servers currently offered (minus removed/dead). */
    val nativeProviders: List<NativeProvider> = emptyList(),
    /** Native servers temporarily paused by health checks / 404 strikes. */
    val deadNativeCount: Int = 0,
    /** User-added HTTPS direct-server manifest repos (no addons/torrents). */
    val directRegistries: List<dev.nova.tv.finder.engines.SourceRegistryEngine.RegistryRecord> = emptyList(),
    /** Total indexed entries across all direct-server repos in the pool. */
    val poolSize: Int = 0,
    /** Honest live/completed parallel probe summary across the ENTIRE pool. */
    val poolProbeReport: dev.nova.tv.finder.engines.PoolSweepCoordinator.PoolProbeReport =
        dev.nova.tv.finder.engines.PoolSweepCoordinator.PoolProbeReport(),
    /** m3u8s imported per title by the Title finder (removable in Sources). */
    val directSources: List<DirectSource> = emptyList(),
    /** Hardcoded embed servers currently offered (minus removed/dead). */
    val embedServers: List<ServerEntry> = emptyList(),
    val finders: Set<FinderKind> = FinderKind.entries.toSet(),
    val finderReports: Map<FinderKind, FinderReport> = emptyMap(),
    val finderRunning: Set<FinderKind> = emptySet(),
    /** Live extraction activity lines (see FinderNarrator), oldest first. */
    val finderLog: List<String> = emptyList(),
    /** Captured crashes (newest first), shown in Sources -> Diagnostics. */
    val crashes: List<CrashReport> = emptyList(),

    /** DiagTrace ring snapshot, shown in Sources -> Diagnostics. */
    val traceLines: List<String> = emptyList(),
    /** A crash happened since the user last acknowledged it: show the banner. */
    val crashBanner: Boolean = false,
    /** Sources should auto-expand Diagnostics (set by banner/Settings jumps). */
    val focusDiagnostics: Boolean = false,
    /** Latest assistant line, shown as a popup card while fresh. */
    val assistantLine: String? = null,
    val assistantSheetOpen: Boolean = false,
    val assistantHistory: List<Pair<String, String>> = emptyList(),
    val mrNovaEntries: List<MrNovaChatEntry> = emptyList(),
    val mrNovaBusy: Boolean = false,
    val mrNovaRefreshing: Boolean = false,
    val mrNovaOnline: Boolean = false,
    val mrNovaConnectionState: MrNovaConnectionState = MrNovaConnectionState.CHECKING,
    val mrNovaModeLabel: String = "Checking providers...",
    val mrNovaQuotaLabel: String = "",
    val mrNovaDeviceShortId: String = "",
    val mrNovaShowAllAgents: Boolean = false,
    val mrNovaLastUndoLabel: String? = null,
    val toast: String? = null,
    val addingWebsite: Boolean = false,
    val websiteDraft: String = "",
    /** Paste-a-link extraction (Sources screen): full chain on a pasted URL. */
    val showPaste: Boolean = false,
    val pasteDraft: String = "",
    val pasting: Boolean = false,
    val pastedResults: List<ResolvedMedia> = emptyList(),
    val pasteError: String? = null,
    val reduceMotion: Boolean = false,
    val autoplayNext: Boolean = true,
    val preload: PreloadMode = PreloadMode.ON,
    val dns: DnsProvider = DnsProvider.AUTO,
    val preferEnglishAudio: Boolean = true,
    /** Play-first main path (on by default); legacy sweep available as fallback. */
    val playFirst: Boolean = true,
    /** On-screen four-timestamp + request-count line for play-first A/B tests. */
    val playFirstMetrics: String = "",
    /** Caption size, box and tone; applied live by both player surfaces. */
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    /** Standard play target; best available unless the viewer chooses otherwise. */
    val preferredQuality: String = "auto",
    /** Playback ceiling applied by the player engine: auto, 1080p, or 4k. */
    val qualityCeiling: String = "auto",
    /** Player speed, persisted so the next title starts at the same rate. */
    val playbackRate: Float = 1f,
    /** Offline downloads, newest last. */
    val downloads: List<DownloadJob> = emptyList(),
    /** Pool servers that have answered for a title; the only ones listed. */
    val workingServers: List<String> = emptyList(),
    val dualShelves: List<Shelf> = emptyList(),
    val dualLoading: Boolean = false,
    val pool: PoolState = PoolState(),
    val poolBusy: Boolean = false
) {
    val opened: MetaPreview? get() = detail?.meta
}

class NovaViewModel : ViewModel() {

    private val app: NovaApplication = NovaApplication.instance
    private val settings = app.settings
    private val repository = app.repository
    private val library = app.library
    private val engine = app.engine

    private val _state = MutableStateFlow(NovaState())
    val state: StateFlow<NovaState> = _state.asStateFlow()

    /** video.js `computeVisible`, owned here so BACK can ask whether the controls show. */
    val chrome = ChromeController(viewModelScope)
    val chromeState: StateFlow<PlayerUiState> get() = chrome.state
    private var menuHold: (() -> Unit)? = null

    private var resolveJob: Job? = null
    private var fallbackJob: Job? = null
    private var backgroundFillJob: Job? = null
    /** True only while the play-first lane (not the legacy sweep) is active. */
    private var playFirstResolveActive: Boolean = false
    /** One legacy fallback per title visit, so play-first stays the main path. */
    private var legacyFallbackUsed: Boolean = false
    private var metaJob: Job? = null
    private var subtitlePreloadJob: Job? = null
    private val titleSessionId = java.util.concurrent.atomic.AtomicLong(0L)
    /** Subtitle preload cache (§53): filled on title open, consumed by play(). */
    private var preloadedSubtitles: List<dev.nova.tv.data.model.SubtitleRef> = emptyList()
    private var preloadedSubtitleId: String = ""
    private var autoPlayJob: Job? = null
    private var searchJob: Job? = null
    /** Playable streams behind catalogue-search website rows, by row id. */
    private val websiteSearchStreams = HashMap<String, Stream>()
    private var toastJob: Job? = null
    private var assistantJob: Job? = null
    private val shelfJobs = HashMap<String, Job>()
    private var shelfPlan: List<Shelf> = emptyList()
    private var dualPlan: List<Shelf> = emptyList()
    private val dualEmpty = HashSet<String>()

    // Declared ABOVE the init block on purpose: init launches
    // refreshCrashes() on Dispatchers.IO, which reads this delegate.
    // Below init, the delegate field is still null when that coroutine
    // wins the race - the startup getValue()-on-null crash.
    private val diagPrefs by lazy { app.getSharedPreferences("nova_diag", 0) }

    init {
        engine.activityListener = { line -> narrate(line) }
        app.serverPlaybackEngine.activityListener = { line -> narrate(line) }
        refreshCrashes()
        val saved = settings.settings.value
        _state.value = _state.value.copy(
            reduceMotion = saved.reduceMotion,
            autoplayNext = saved.autoplayNext,
            finders = saved.finders,
            preload = saved.preload,
            dns = saved.dns,
            preferEnglishAudio = saved.preferEnglishAudio,
            playFirst = saved.playFirst,
            subtitleStyle = saved.subtitleStyle,
            preferredQuality = saved.preferredQuality,
            qualityCeiling = saved.qualityCeiling,
            playbackRate = saved.playbackRate,
            websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), deadNativeCount = library.deadNativeIds().size, directSources = library.directSources.value, embedServers = library.effectiveServers(),
            myList = library.myList.value.map { it.toMeta() }
        )
        refresh()
        viewModelScope.launch {
            app.downloads.jobs.collect { jobs -> _state.update { it.copy(downloads = jobs) } }
        }
        viewModelScope.launch {
            PlayFirstMetrics.line.collect { line -> _state.update { it.copy(playFirstMetrics = line) } }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { supabaseSources.fetchCoreConfig() }
        }
    }

    val supabaseSources: dev.nova.tv.finder.engines.SupabaseSourcesClient by lazy {
        dev.nova.tv.finder.engines.SupabaseSourcesClient(app.http.okHttp)
    }

    // -- navigation -----------------------------------------------------------

    fun navigate(route: Route) {
        val s = _state.value
        DiagTrace.log("NAV", "navigate ${s.route} -> $route (hadPlayback=${s.playback != null} hadDetail=${s.detail != null})")
        if (s.playback != null) stopPlayback()
        if (s.route == route && s.detail == null) return
        closeTitle()
        _state.update { it.copy(route = route, addingWebsite = false, showPaste = false) }
        when (route) {
            Route.MOVIES, Route.SERIES -> if (_state.value.browse[route]?.items.isNullOrEmpty()) loadBrowse(route, reset = true)
            Route.DUAL_AUDIO -> if (_state.value.dualShelves.isEmpty()) loadDualAudio()
            Route.MY_LIST -> _state.update { it.copy(myList = library.myList.value.map { t -> t.toMeta() }) }
            Route.SOURCES -> _state.update {
                val sz = app.sourceOrchestrator.pool.size
                it.copy(
                    addons = repository.addons.value,
                    websites = library.userWebsites(),
                    builtinWebsites = library.builtinWebsites(),
                    nativeProviders = library.effectiveNativeProviders(),
                    deadNativeCount = library.deadNativeIds().size,
                    directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                    poolSize = sz,
                    poolProbeReport = if (it.poolProbeReport.probed == 0 && !it.poolProbeReport.running)
                        it.poolProbeReport.copy(total = sz) else it.poolProbeReport,
                    directSources = library.directSources.value,
                    embedServers = library.effectiveServers()
                )
            }
            else -> Unit
        }
    }

    private fun snapshot(): NavSnapshot {
        val s = _state.value
        return NavSnapshot(
            atHome = s.route == Route.HOME,
            detailOpen = s.detail != null,
            playing = s.playback != null,
            panelOpen = s.playerPanel != null,
            chromeVisible = chrome.state.value.chromeVisible,
            queryNotEmpty = s.route == Route.SEARCH && s.query.isNotEmpty(),
            sheetOpen = s.detail?.showSources == true || s.addingWebsite || s.showPaste
        )
    }

    /** BACK: peel exactly one layer. Returns false only when the app should exit. */
    fun back(): Boolean {
        if (_state.value.assistantSheetOpen) {
            closeAssistant()
            return true
        }
        when (resolveBack(snapshot())) {
            BackAction.CLOSE_PLAYER_PANEL -> closePlayerPanel()
            BackAction.SHOW_PLAYER_CHROME -> chrome.onUserActive()
            BackAction.STOP_PLAYBACK -> stopPlayback()
            BackAction.CLOSE_SHEET -> closeSheet()
            BackAction.CLOSE_DETAIL -> closeTitle()
            BackAction.CLEAR_QUERY -> setQuery("")
            BackAction.GO_HOME -> navigate(Route.HOME)
            BackAction.EXIT -> return false
        }
        return true
    }

    private fun closeSheet() {
        _state.update { s ->
            s.copy(detail = s.detail?.copy(showSources = false), addingWebsite = false, showPaste = false)
        }
    }

    // -- home -------------------------------------------------------------------

    fun refresh() {
        _state.update { it.copy(homeLoading = true, homeError = null) }
        viewModelScope.launch {
            runCatching { repository.installDefaults() }
            // Dead-addon prune: drop addons whose manifest stopped answering,
            // unless everything is unreachable (that is an outage, not rot).
            viewModelScope.launch {
                val dead = runCatching { repository.deadAddons() }.getOrDefault(emptyList())
                val enabled = repository.addons.value.count { it.enabled }
                if (dead.isNotEmpty() && dead.size < enabled) {
                    dead.forEach { repository.remove(it.baseUrl) }
                    _state.update { it.copy(addons = repository.addons.value) }
                    toast(if (dead.size == 1) "Removed 1 unavailable addon" else "Removed ${dead.size} unavailable addons")
                }
            }
            shelfPlan = planShelves()
            val first = shelfPlan.take(INITIAL_SHELVES)
            val loaded = first.map { shelf -> async { shelf.copy(items = repository.loadPage(shelf.type, shelf.catalog, shelf.genre, addonBaseUrl = shelf.addonBaseUrl)) } }
                .awaitAll().filter { it.items.isNotEmpty() }
            // Cross-shelf dedupe: a title already on Continue Watching / My
            // List or an earlier shelf is not repeated further down.
            val seen = libraryShelves().flatMap { s -> s.items.map { it.id } }.toMutableSet()
            val deduped = loaded.map { shelf ->
                shelf.copy(items = shelf.items.filter { seen.add(it.id) })
            }.filter { it.items.isNotEmpty() }
            val because = becauseYouWatched(seen)
            val hero = deduped.firstOrNull()?.items.orEmpty().filter { !it.background.isNullOrBlank() }.take(HERO_COUNT)
            _state.update {
                it.copy(
                    homeLoading = false,
                    shelves = libraryShelves() + deduped + listOfNotNull(because),
                    hero = hero,
                    homeError = if (loaded.isEmpty()) "Couldn't reach the catalogue." else null,
                    addons = repository.addons.value,
                    genres = mapOf("movie" to repository.genres("movie"), "series" to repository.genres("series"))
                )
            }
        }
    }

    /**
     * The endless home: Popular / Featured / New for both types, then every
     * genre for both, interleaved. Only the first few load; the rest load as
     * the viewer scrolls down ([loadMoreShelves]).
     */
    private fun planShelves(): List<Shelf> {
        val year = Calendar.getInstance().get(Calendar.YEAR).toString()
        val base = listOf(
            Shelf("movie:top", "Popular Movies", "movie", "top"),
            Shelf("series:top", "Popular Series", "series", "top"),
            Shelf("movie:imdbRating", "Top Rated Movies", "movie", "imdbRating"),
            Shelf("series:imdbRating", "Top Rated Series", "series", "imdbRating"),
            Shelf("movie:year", "New Movies", "movie", "year", genre = year),
            Shelf("series:year", "New Series", "series", "year", genre = year)
        )
        val movieGenres = repository.genres("movie")
        val seriesGenres = repository.genres("series")
        val genreShelves = (0 until maxOf(movieGenres.size, seriesGenres.size)).flatMap { i ->
            listOfNotNull(
                movieGenres.getOrNull(i)?.let { Shelf("movie:top:$it", "$it Movies", "movie", "top", it) },
                seriesGenres.getOrNull(i)?.let { Shelf("series:top:$it", "$it Series", "series", "top", it) }
            )
        }
        val extraCatalogs = repository.extraCatalogShelves().map { ext ->
            Shelf(
                key = ext.key,
                title = ext.title,
                type = ext.type,
                catalog = ext.catalogId,
                addonBaseUrl = ext.addonBaseUrl
            )
        }
        return base + extraCatalogs + genreShelves
    }

    private fun libraryShelves(): List<Shelf> = buildList {
        val cw = library.continueWatching()
        if (cw.isNotEmpty()) add(
            Shelf(
                key = KEY_CONTINUE, title = "Continue Watching", items = cw.map { it.toMeta() },
                style = ShelfStyle.LANDSCAPE, exhausted = true, progress = cw.associate { it.id to it.fraction }
            )
        )
        val list = library.myList.value
        if (list.isNotEmpty()) add(Shelf(key = KEY_MY_LIST, title = "My List", items = list.map { it.toMeta() }, exhausted = true))
    }

    /**
     * "Because you watched": same-type top titles the viewer has not started,
     * seeded by their most recent Continue Watching entry. Null when there is
     * no watch history or nothing new to show.
     */
    private suspend fun becauseYouWatched(seen: MutableSet<String>): Shelf? {
        val recent = library.continueWatching().firstOrNull() ?: return null
        val items = repository.loadPage(recent.type, "top")
            .filter { seen.add(it.id) }
            .take(18)
        if (items.isEmpty()) return null
        return Shelf(
            key = "because", title = "Because you watched", type = recent.type,
            catalog = "top", items = items, exhausted = true
        )
    }

    /** Long-press removal from Continue Watching (both flavours' cards). */
    fun removeFromContinueWatching(id: String) {
        library.removeProgress(id)
        refreshLibraryShelves()
        toast("Removed from Continue Watching")
    }

    private fun refreshLibraryShelves() {
        _state.update { s ->
            s.copy(
                shelves = libraryShelves() + s.shelves.filterNot { it.key == KEY_CONTINUE || it.key == KEY_MY_LIST },
                myList = library.myList.value.map { it.toMeta() }
            )
        }
    }

    /** Focus reached the last loaded rows: add the next few. */
    fun loadMoreShelves() {
        val s = _state.value
        if (s.homeLoading || shelfJobs.containsKey(KEY_MORE)) return
        val loadedKeys = s.shelves.map { it.key }.toSet()
        val next = shelfPlan.filter { it.key !in loadedKeys }.take(MORE_SHELVES)
        if (next.isEmpty()) return
        shelfJobs[KEY_MORE] = viewModelScope.launch {
            val loaded = next.map { shelf -> async { shelf.copy(items = repository.loadPage(shelf.type, shelf.catalog, shelf.genre, addonBaseUrl = shelf.addonBaseUrl)) } }
                .awaitAll()
            // Empty genre rows are dropped from the plan, not shown.
            shelfPlan = shelfPlan.filterNot { p -> loaded.any { it.key == p.key && it.items.isEmpty() } }
            _state.update { st ->
                val seen = st.shelves.flatMap { s -> s.items.map { it.id } }.toMutableSet()
                val fresh = loaded.map { sh ->
                    sh.copy(items = sh.items.filter { seen.add(it.id) })
                }.filter { it.items.isNotEmpty() }
                st.copy(shelves = st.shelves + fresh)
            }
            shelfJobs.remove(KEY_MORE)
        }
    }

    /** Focus reached the end of a row: fetch its next page. */
    fun loadMoreInShelf(key: String) {
        val shelf = (_state.value.shelves + _state.value.dualShelves).firstOrNull { it.key == key } ?: return
        if (shelf.exhausted || shelf.loading || shelfJobs.containsKey(key)) return
        updateShelf(key) { it.copy(loading = true) }
        if (shelf.international) {
            shelfJobs[key] = viewModelScope.launch {
                val (found, cursor, end) = loadInternational(shelf, shelf.cursor, DUAL_MORE)
                updateShelf(key) { current ->
                    val fresh = found.filter { p -> current.items.none { it.id == p.id } }
                    current.copy(items = current.items + fresh, loading = false, exhausted = end || fresh.isEmpty(), cursor = cursor)
                }
                shelfJobs.remove(key)
            }
            return
        }
        shelfJobs[key] = viewModelScope.launch {
            val page = repository.loadPage(shelf.type, shelf.catalog, shelf.genre, skip = shelf.items.size, addonBaseUrl = shelf.addonBaseUrl)
            updateShelf(key) { current ->
                val fresh = page.filter { p -> current.items.none { it.id == p.id } }
                current.copy(items = current.items + fresh, loading = false, exhausted = fresh.isEmpty())
            }
            shelfJobs.remove(key)
        }
    }

    private fun updateShelf(key: String, change: (Shelf) -> Shelf) {
        _state.update { s ->
            s.copy(
                shelves = s.shelves.map { if (it.key == key) change(it) else it },
                dualShelves = s.dualShelves.map { if (it.key == key) change(it) else it }
            )
        }
    }

    // -- dual audio ---------------------------------------------------------------

    /**
     * Dual Audio: titles made outside the English-speaking world, where
     * releases often carry the original track plus an English dub. Rows are the
     * normal catalogues filtered by [DualAudio.isInternational]; the source
     * engine then ranks streams that carry English plus another language first.
     */
    fun loadDualAudio() {
        if (_state.value.dualLoading) return
        _state.update { it.copy(dualLoading = true) }
        viewModelScope.launch {
            if (repository.addons.value.isEmpty()) runCatching { repository.installDefaults() }
            dualPlan = buildList {
                add(Shelf("dual:movie:top", "World Cinema", "movie", "top", international = true))
                add(Shelf("dual:series:top", "International Series", "series", "top", international = true))
                add(Shelf("dual:movie:imdbRating", "Acclaimed Abroad", "movie", "imdbRating", international = true))
                add(Shelf("dual:series:imdbRating", "Top Rated International Series", "series", "imdbRating", international = true))
                DUAL_GENRES.forEach { g ->
                    add(Shelf("dual:series:top:$g", "$g · International", "series", "top", g, international = true))
                    add(Shelf("dual:movie:top:$g", "$g · World Cinema", "movie", "top", g, international = true))
                }
            }
            val loaded = loadDualShelves(dualPlan.take(INITIAL_SHELVES))
            _state.update { it.copy(dualShelves = loaded, dualLoading = false) }
        }
    }

    /** Focus reached the last Dual Audio rows: add the next few. */
    fun loadMoreDualShelves() {
        val s = _state.value
        if (s.dualLoading || shelfJobs.containsKey(KEY_MORE_DUAL)) return
        val shown = s.dualShelves.map { it.key }.toSet()
        val next = dualPlan.filter { it.key !in shown && it.key !in dualEmpty }.take(MORE_SHELVES)
        if (next.isEmpty()) return
        shelfJobs[KEY_MORE_DUAL] = viewModelScope.launch {
            val loaded = loadDualShelves(next)
            dualEmpty += next.map { it.key } - loaded.map { it.key }.toSet()
            _state.update { st -> st.copy(dualShelves = st.dualShelves + loaded) }
            shelfJobs.remove(KEY_MORE_DUAL)
        }
    }

    private suspend fun loadDualShelves(plan: List<Shelf>): List<Shelf> = coroutineScope {
        plan.map { shelf ->
            async {
                val (items, cursor, end) = loadInternational(shelf, 0, DUAL_FIRST)
                shelf.copy(items = items, cursor = cursor, exhausted = end)
            }
        }.awaitAll().filter { it.items.isNotEmpty() }
    }

    /** Page a catalogue from [start] until [want] international titles or [DUAL_PAGES] pages. */
    private suspend fun loadInternational(shelf: Shelf, start: Int, want: Int): Triple<List<MetaPreview>, Int, Boolean> {
        val out = LinkedHashMap<String, MetaPreview>()
        var cursor = start
        repeat(DUAL_PAGES) {
            val page = runCatching { repository.loadPage(shelf.type, shelf.catalog, shelf.genre, skip = cursor, addonBaseUrl = shelf.addonBaseUrl) }.getOrDefault(emptyList())
            if (page.isEmpty()) return Triple(out.values.toList(), cursor, true)
            cursor += page.size
            page.filter { DualAudio.isInternational(it) }.forEach { out.putIfAbsent(it.id, it) }
            if (out.size >= want) return Triple(out.values.toList(), cursor, false)
        }
        return Triple(out.values.toList(), cursor, false)
    }

    // -- movies / series --------------------------------------------------------

    fun selectGenre(route: Route, genre: String?) {
        val current = _state.value.browse[route]
        if (current != null && current.genre == genre && current.items.isNotEmpty()) return
        _state.update { it.copy(browse = it.browse + (route to BrowseState(genre = genre))) }
        loadBrowse(route, reset = true)
    }

    fun loadBrowse(route: Route, reset: Boolean = false) {
        val type = if (route == Route.SERIES) "series" else "movie"
        val current = _state.value.browse[route] ?: BrowseState()
        if (!reset && (current.loading || current.exhausted)) return
        val key = "browse:$route"
        if (reset) {
            shelfJobs.remove(key)?.cancel()
        } else if (shelfJobs.containsKey(key)) {
            return
        }
        val skip = if (reset) 0 else current.items.size
        _state.update { it.copy(browse = it.browse + (route to current.copy(loading = true, items = if (reset) emptyList() else current.items))) }
        shelfJobs[key] = viewModelScope.launch {
            if (repository.addons.value.isEmpty()) runCatching { repository.installDefaults() }
            val page = repository.loadPage(type, "top", current.genre, skip)
            _state.update { st ->
                val b = st.browse[route] ?: BrowseState()
                val fresh = page.filter { p -> b.items.none { it.id == p.id } }
                st.copy(
                    browse = st.browse + (route to b.copy(items = b.items + fresh, loading = false, exhausted = fresh.isEmpty())),
                    genres = st.genres + (type to repository.genres(type))
                )
            }
            shelfJobs.remove(key)
        }
    }

    // -- detail -------------------------------------------------------------------

    fun openTitle(title: MetaPreview) {
        val mySession = titleSessionId.incrementAndGet()
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        autoPlayJob?.cancel()
        metaJob?.cancel()
        subtitlePreloadJob?.cancel()
        playFirstResolveActive = false
        legacyFallbackUsed = false
        preloadedSubtitles = emptyList()
        preloadedSubtitleId = ""
        PlayFirstMetrics.onDetailOpen(settings.settings.value.playFirst)
        // Catalogue-search hits from the user's own websites are playable
        // streams, not catalogue metas: play them directly.
        if (title.id.startsWith("website:")) {
            val stream = websiteSearchStreams[title.id]
            if (stream?.url != null) {
                _state.update {
                    it.copy(
                        playback = PlaybackRequest(
                            title = title.name,
                            meta = MetaPreview(id = "website", name = title.name),
                            season = 0, episode = 0,
                            streams = listOf(stream),
                            startIndex = 0,
                            startPositionMs = 0L
                        ),
                        playerPanel = null,
                        upNext = null
                    )
                }
                chrome.clear()
                chrome.onUserActive()
            }
            return
        }
        val resume = library.progress.value.firstOrNull { it.id == title.id }
        val season = if (title.isSeries) resume?.season?.takeIf { it > 0 } ?: 1 else 0
        val episode = if (title.isSeries) resume?.episode?.takeIf { it > 0 } ?: 1 else 0
        _state.update {
            it.copy(
                // Clear any previous title's playback immediately so switching
                // titles can never flash or carry over the old video/streams.
                playback = null,
                playerPanel = null,
                upNext = null,
                detail = DetailState(
                    meta = title, season = season, episode = episode,
                    // §52: seed server rows synchronously from local
                    // state (linked directs READY, natives LISTED,
                    // saved pages) — visible on the first frame, before
                    // any network producer answers.
                    sources = engine.seedSnapshot(
                        TitleRequest(
                            title, season, episode, autoImportNative = true,
                            playFirst = settings.settings.value.playFirst
                        )
                    ),
                    inList = library.inList(title.id),
                    fromDualAudio = it.route == Route.DUAL_AUDIO,
                    resume = resume?.takeIf { r -> !r.finished && r.season == season && r.episode == episode }
                ),
                restoreFocusId = title.id
            )
        }
        var movedToRealEpisode = false
        metaJob = viewModelScope.launch {
            val full = repository.loadMeta(title.type, title.id) ?: return@launch
            if (titleSessionId.get() != mySession) return@launch
            val merged = title.mergedWith(full)
            _state.update { s ->
                val d = s.detail ?: return@update s
                if (d.meta.id != title.id || titleSessionId.get() != mySession) return@update s
                // A series with a known list starts on its first real episode.
                val firstSeason = full.seasons.firstOrNull { it > 0 } ?: d.season
                val keep = full.videos.any { it.season == d.season && it.episode == d.episode }
                val season = if (keep) d.season else firstSeason
                val episode = if (keep) d.episode else (full.episodes(firstSeason).firstOrNull()?.episode ?: 1)
                // §51: re-resolve when the move changed episode OR when
                // fuller metadata improved the identity (TMDB id/year
                // appeared) — without it, a no-TMDB preview permanently
                // skipped the ID-addressed servers for the whole visit.
                val provisional = d.copy(full = full, season = season, episode = episode)
                val fpBefore = CatalogueIdentity.from(d.title, d.season, d.episode).fingerprint
                val fpAfter = CatalogueIdentity.from(
                    provisional.title, season, episode
                ).fingerprint
                movedToRealEpisode = season != d.season || episode != d.episode ||
                    fpBefore != fpAfter
                s.copy(detail = provisional.copy(resolvedIdentityFingerprint = fpAfter))
            }
            if (movedToRealEpisode && titleSessionId.get() == mySession) resolve()
        }
        // §53 preload (hybrid doc's PreloadEngine, Nova-adapted):
        // subtitles + artwork warm behind the first frame. Nothing here
        // blocks Play — play() falls back to loading subtitles itself,
        // and artwork preload is fire-and-forget through Coil.
        val preloadId = DetailState(meta = title, season = season, episode = episode).streamId
        subtitlePreloadJob = viewModelScope.launch {
            val subs = runCatching { repository.loadSubtitles(title.type, preloadId) }
                .getOrDefault(emptyList())
            if (subs.isNotEmpty() && titleSessionId.get() == mySession && _state.value.detail?.meta?.id == title.id) {
                preloadedSubtitles = subs
                preloadedSubtitleId = preloadId
            }
        }
        runCatching {
            val loader = coil.ImageLoader(app)
            listOf(title.poster, title.background).forEach { url ->
                if (!url.isNullOrBlank()) {
                    loader.enqueue(
                        coil.request.ImageRequest.Builder(app).data(url).build()
                    )
                }
            }
        }
        resolve()
    }

    /**
     * Play straight from a card: open the title, then start the best source
     * the moment one is ranked. Leaving the page cancels the wait.
     */
    fun openAndPlay(title: MetaPreview) {
        openTitle(title)
        autoPlayJob?.cancel()
        autoPlayJob = viewModelScope.launch {
            val playFirst = settings.settings.value.playFirst
            val waitMs = if (playFirst) PLAY_FIRST_AUTOPLAY_WAIT_MS else NEXT_WAIT_MS
            val ready = withTimeoutOrNull(waitMs) {
                state.first { s ->
                    val d = s.detail
                    d == null || d.meta.id != title.id || s.playback != null ||
                        (playFirst && d.sources.streams.isNotEmpty()) ||
                        (d.sources.streams.isNotEmpty() && (d.sources.probes.isNotEmpty() || d.sources.done)) || d.sources.done
                }
            }
            val s = _state.value
            val d = s.detail
            if (d == null || d.meta.id != title.id || s.playback != null) return@launch
            when {
                d.sources.streams.isNotEmpty() -> play(0)
                ready != null -> toast("No source found yet")
                else -> Unit // still searching: the page's Play button takes over
            }
        }
    }

    fun selectEpisode(season: Int, episode: Int) {
        val d = _state.value.detail ?: return
        if (!d.isSeries || (d.season == season && d.episode == episode)) return
        val resume = library.progressFor(d.meta.id, season, episode)?.takeIf { !it.finished }
        // New episode = fresh metrics via CAS and a fresh legacy-fallback
        // budget; never inherit episode 1's timestamps or exhausted fallback.
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        playFirstResolveActive = false
        legacyFallbackUsed = false
        PlayFirstMetrics.onDetailOpen(settings.settings.value.playFirst)
        _state.update { it.copy(detail = d.copy(season = season, episode = episode, resume = resume, sources = SourceSnapshot(), resolving = true)) }
        resolve()
    }

    fun selectSeason(season: Int) {
        val d = _state.value.detail ?: return
        val first = d.title.episodes(season).firstOrNull()?.episode ?: 1
        selectEpisode(season, first)
    }

    /**
     * Start (or restart) the source engine for whatever the detail shows.
     *
     * Main path is the play-first lane ([PlayFirstConfig]): one capped lane,
     * no pre-play probing, cancelled on play. The legacy multi-engine sweep
     * stays as an automatic fallback (no candidate in time) and as the explicit
     * path for deep sweeps / manual Title-finder runs.
     */
    private fun resolve(
        forceTitle: Boolean = false,
        refreshNative: Boolean = false,
        serverDepth: ServerDepth = ServerDepth.FAST,
        playFirstOverride: Boolean? = null
    ) {
        val d = _state.value.detail ?: return
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        val st = _state.value
        val usePlayFirst = playFirstOverride ?: (
            st.playFirst && !forceTitle && !refreshNative && serverDepth != ServerDepth.DEEP
            )
        playFirstResolveActive = usePlayFirst
        PlayFirstMetrics.onResolveStart(usePlayFirst)
        val dual = st.preferEnglishAudio && (st.route == Route.DUAL_AUDIO || DualAudio.isInternational(d.title))
        val request = TitleRequest(
            d.title, d.season, d.episode, if (forceTitle) st.finders + FinderKind.TITLE else st.finders,
            preferDualAudio = dual, preferredQuality = st.preferredQuality,
            autoImportNative = true, refreshNative = refreshNative,
            serverDepth = serverDepth,
            forceServerRetry = refreshNative || serverDepth == ServerDepth.DEEP,
            playFirst = usePlayFirst
        )
        val id = d.streamId
        AssistantMemory.record("RESOLVE", "Source sweep started for ${d.title.name}.")
        DiagTrace.log("OPEN", "title=" + d.title.name + " tmdb=" + request.identity.tmdbId + " S" + d.season + "E" + d.episode + " streamId=" + d.streamId + " autoImportNative=" + request.autoImportNative + " refresh=" + request.refreshNative + " depth=" + request.serverDepth + " forceRetry=" + request.forceServerRetry + " finders=" + request.finders + " playFirst=" + usePlayFirst)
        _state.update { s ->
            s.copy(
                detail = s.detail?.copy(
                    sources = SourceSnapshot(),
                    resolving = true,
                    resolvedIdentityFingerprint = CatalogueIdentity.from(
                        d.title, d.season, d.episode
                    ).fingerprint
                )
            )
        }
        val mySession = titleSessionId.get()
        resolveJob = viewModelScope.launch {
            engine.resolve(request).collect { snap ->
                if (usePlayFirst && snap.streams.isNotEmpty()) {
                    fallbackJob?.cancel()
                    PlayFirstMetrics.onFirstCandidate(snap.streams.size.coerceAtMost(PlayFirstConfig.MAX_CANDIDATES))
                }
                _state.update { s ->
                    val cur = s.detail ?: return@update s
                    if (titleSessionId.get() != mySession || cur.streamId != id) return@update s
                    s.copy(detail = cur.copy(sources = snap, resolving = !snap.done))
                }
                if (titleSessionId.get() == mySession && snap.installed.isNotEmpty()) {
                    DiagTrace.log("RESOLVE", "addon streams installed=" + snap.installed.size)
                    _state.update { it.copy(addons = repository.addons.value) }
                }
                if (titleSessionId.get() == mySession && snap.done && snap.streams.isEmpty()) {
                    val curDetail = _state.value.detail
                    if (usePlayFirst) {
                        triggerLegacyFallback(id, mySession)
                    } else if (curDetail != null && curDetail.streamId == id && !curDetail.aiFallbackLoading && curDetail.aiFallbackSuggestions.isEmpty()) {
                        triggerAiZeroSourceFallback(curDetail, request, mySession)
                    }
                }
            }
        }
        if (usePlayFirst && !legacyFallbackUsed) {
            fallbackJob = viewModelScope.launch {
                delay(PlayFirstConfig.FALLBACK_AFTER_MS)
                val cur = _state.value
                if (titleSessionId.get() != mySession || cur.playback != null) return@launch
                val detail = cur.detail ?: return@launch
                if (detail.streamId != id || detail.sources.streams.isNotEmpty()) return@launch
                triggerLegacyFallback(id, mySession)
            }
        }
    }

    /** Old multi-engine sweep, kept as the play-first fallback. */
    private fun triggerLegacyFallback(streamId: String, session: Long) {
        if (legacyFallbackUsed || titleSessionId.get() != session) return
        val cur = _state.value.detail
        if (cur == null || cur.streamId != streamId || cur.sources.streams.isNotEmpty()) return
        legacyFallbackUsed = true
        fallbackJob?.cancel()
        DiagTrace.log("PLAYFIRST", "fallback to legacy sweep title=" + streamId)
        // Launch so the current play-first collect can finish cleanly before
        // resolveJob is replaced by the legacy sweep.
        viewModelScope.launch { resolve(playFirstOverride = false) }
    }

    /**
     * Zero-source AI recovery: asks the Supabase `nova-sources` backend to check cached
     * title winners and probe the 126+ reserve pool in parallel, installs verified server(s)
     * into [DynamicServerPoolEngine], and prompts the user to play on the new source.
     */
    fun triggerAiZeroSourceFallback(
        d: DetailState? = _state.value.detail,
        request: TitleRequest? = null,
        sessionId: Long = titleSessionId.get()
    ) {
        val target = d ?: return
        val id = target.streamId
        val reqIdentity = request?.identity ?: CatalogueIdentity.from(target.title, target.season, target.episode)
        val tmdbId = reqIdentity.tmdbId ?: 0L
        val mediaType = when {
            target.title.genres.any { it.equals("Anime", ignoreCase = true) || it.equals("Animation", ignoreCase = true) } && target.isSeries -> "anime"
            target.isSeries -> "series"
            else -> "movie"
        }
        val triedIds = target.sources.entries.map { it.refId }.distinct()
        _state.update { s ->
            val cur = s.detail ?: return@update s
            if (cur.streamId != id) return@update s
            s.copy(detail = cur.copy(aiFallbackLoading = true, aiFallbackMessage = "No sources yet — AI is probing backup pool…"))
        }
        viewModelScope.launch(Dispatchers.IO) {
            val res = supabaseSources.probeZeroSourceFallback(
                dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackProbeRequest(
                    titleKey = id,
                    mediaType = mediaType,
                    tmdbId = tmdbId,
                    title = target.title.name,
                    originalTitle = target.title.name,
                    season = target.season,
                    episode = target.episode,
                    triedServerIds = triedIds
                )
            )
            val suggestions = res.found.mapNotNull { srv ->
                resolveAiSuggestion(srv, reqIdentity, mediaType)?.let { srv to it }
            }
            suggestions.forEach { (_, playback) ->
                playback.dynamicRecord?.let { app.sourceOrchestrator.dynamicPool.installActive(it) }
            }
            val fallbackMessage = when {
                suggestions.isNotEmpty() ->
                    "AI found ${suggestions.size} playable backup server(s). Tap to play."
                res.found.isNotEmpty() -> "No playable title routes in the AI backup results."
                else -> res.suggestion.ifBlank { "No extra backup servers responded for this title." }
            }
            _state.update { s ->
                val cur = s.detail ?: return@update s
                if (titleSessionId.get() != sessionId || cur.streamId != id) return@update s
                s.copy(
                    detail = cur.copy(
                        aiFallbackLoading = false,
                        aiFallbackSuggestions = suggestions.map { it.first },
                        aiFallbackMessage = fallbackMessage
                    )
                )
            }
            if (suggestions.isNotEmpty()) {
                narrate("AI found playable backup server: ${suggestions.first().first.name}")
                toast("Backup found: ${suggestions.first().first.name} — tap to play")
            }
        }
    }

    private fun resolveAiSuggestion(
        server: dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackServer,
        identity: CatalogueIdentity,
        mediaType: String
    ): AiFallbackPlayback.Resolved? = AiFallbackPlayback.resolve(
        server = server,
        identity = identity,
        mediaType = mediaType,
        audio = server.audio ?: "sub",
        extraProviders = app.sourceOrchestrator.dynamicPool.allRecords()
            .filterNot { app.sourceOrchestrator.dynamicPool.isRemoved(it.id) }
            .map { it.toNativeProvider() }
    )

    /** Resolves & plays a backup server surfaced by the Supabase AI zero-source fallback. */
    fun playAiSuggestion(server: dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackServer) {
        val d = _state.value.detail ?: return
        val identity = CatalogueIdentity.from(d.title, d.season, d.episode)
        val mediaType = when {
            d.title.genres.any { it.equals("Anime", ignoreCase = true) || it.equals("Animation", ignoreCase = true) } && d.isSeries -> "anime"
            d.isSeries -> "series"
            else -> "movie"
        }
        val playback = resolveAiSuggestion(server, identity, mediaType) ?: run {
            toast("${server.name} has no playable title route. Try another backup server.")
            return
        }
        playback.dynamicRecord?.let { app.sourceOrchestrator.dynamicPool.installActive(it) }
        val label = d.title.name + if (d.isSeries) "  ·  S${d.season} E${d.episode}" else ""
        val req = PlaybackRequest(
            title = label,
            meta = d.title,
            season = d.season,
            episode = d.episode,
            streams = listOf(playback.stream),
            startIndex = 0
        )
        DiagTrace.log("SUPABASE_AI", "play suggestion id=${server.id} url=${playback.targetUrl}")
        viewModelScope.launch {
            val (media, webFallback) = withContext(Dispatchers.IO) {
                val resolved = if (playback.stream.isNativeServerEntry) {
                    app.serverPlaybackEngine.resolve(playback.stream)
                } else {
                    playback.stream
                }
                val canUseWebFallback = resolved == null && playback.webFallback
                supabaseSources.reportOutcome(
                    serverId = server.id,
                    titleKey = d.streamId,
                    ok = resolved != null || canUseWebFallback,
                    latencyMs = server.latencyMs.toLong(),
                    streamUrl = resolved?.url ?: playback.targetUrl,
                    quality = server.quality,
                    audio = server.audio
                )
                resolved to canUseWebFallback
            }
            when {
                media != null -> _state.update { it.copy(playback = req.copy(streams = listOf(media))) }
                webFallback -> dev.nova.tv.player.embed.EmbedFallbackActivity.launch(
                    context = app,
                    embedUrl = playback.targetUrl,
                    title = label,
                    serverName = server.name
                )
                else -> toast("${server.name} did not provide playable media for this title.")
            }
        }
    }

    /** Re-check every callable server AND refresh/discover direct-server repos (no addons, no torrents). */
    fun sweepServers() {
        AssistantMemory.record("RESOLVE", "Manual server sweep + direct-server repo refresh requested.")
        refreshDirectRegistries()
        resolve(refreshNative = true, serverDepth = ServerDepth.DEEP)
    }

    /** Registers and syncs an HTTPS direct-server manifest (`manifest.json` / `repo.json` / `plugins.json`). */
    fun addDirectRegistry(rawUrl: String) {
        val url = rawUrl.trim()
        val added = app.sourceOrchestrator.registries.addRegistry(url)
        if (added == null) {
            toast("Use a public HTTPS direct-server manifest URL (no addons/torrents).")
            return
        }
        toast("Syncing ${added.label}…")
        viewModelScope.launch(Dispatchers.IO) {
            val res = app.sourceOrchestrator.registries.syncOne(added.id)
            _state.update {
                it.copy(
                    directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                    poolSize = app.sourceOrchestrator.pool.size
                )
            }
            if (res.ok) {
                narrate("Added ${added.label}: ${res.parsedCount} entries (+${res.addedCount} new, pool ${app.sourceOrchestrator.pool.size})")
                toast("Synced ${res.parsedCount} entries from ${added.label}")
            } else {
                toast("Sync failed: ${res.error.take(60)}")
            }
        }
    }

    fun removeDirectRegistry(id: String) {
        app.sourceOrchestrator.registries.removeRegistry(id)
        _state.update {
            it.copy(
                directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                poolSize = app.sourceOrchestrator.pool.size
            )
        }
    }

    private var poolSweepJob: Job? = null

    /** Discovers direct-server provider repos on GitHub and syncs all enabled repos. */
    fun refreshDirectRegistries() {
        viewModelScope.launch(Dispatchers.IO) {
            val summary = runCatching { app.sourceOrchestrator.registries.refreshAndDiscover() }.getOrNull()
            val sz = app.sourceOrchestrator.pool.size
            _state.update {
                it.copy(
                    directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                    poolSize = sz,
                    poolProbeReport = if (it.poolProbeReport.probed == 0 && !it.poolProbeReport.running)
                        it.poolProbeReport.copy(total = sz) else it.poolProbeReport
                )
            }
            if (summary != null) {
                val msg = "Synced ${summary.reposSynced} direct repos" +
                    (if (summary.reposDiscovered > 0) " (+${summary.reposDiscovered} new)" else "") +
                    " · +${summary.newlyAdded} servers (pool ${summary.poolTotal})"
                narrate(msg)
                toast(msg)
            }
        }
    }

    /**
     * Sweeps 100% of the direct server pool (all 800+ entries, zero 60-cap)
     * in parallel across PoolFastReachEngine (32x) -> PoolDeepProbeEngine (12x)
     * -> PoolSweepCoordinator, updating ProviderHealthEngine + ServerPoolEngine
     * and publishing honest proven counts.
     */
    fun probeEntirePool() {
        val sweeper = app.sourceOrchestrator.poolSweeper ?: return
        if (poolSweepJob?.isActive == true) return
        val total = app.sourceOrchestrator.pool.size
        if (total == 0) {
            toast("Pool is empty — refresh direct repos first.")
            return
        }
        toast("Probing all $total pool entries in parallel…")
        narrate("Starting full parallel pool sweep across $total entries.")
        poolSweepJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val report = sweeper.sweepAll { progress ->
                    _state.update { it.copy(poolSize = app.sourceOrchestrator.pool.size, poolProbeReport = progress) }
                }
                _state.update { it.copy(poolSize = app.sourceOrchestrator.pool.size, poolProbeReport = report) }
                narrate(report.summaryLine)
                toast(report.summaryLine)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                narrate("Pool sweep stopped.")
                throw ce
            } catch (e: Exception) {
                val msg = "Pool probe failed: ${e.message?.take(80) ?: e.javaClass.simpleName}"
                narrate(msg)
                toast(msg)
            }
        }
    }

    fun cancelPoolProbe() {
        poolSweepJob?.cancel()
        poolSweepJob = null
    }

    fun toggleSourcesSheet() {
        _state.update { s -> s.copy(detail = s.detail?.let { it.copy(showSources = !it.showSources) }) }
    }

    fun toggleMyList() {
        val d = _state.value.detail ?: return
        val now = library.toggleList(d.title)
        _state.update { it.copy(detail = d.copy(inList = now)) }
        refreshLibraryShelves()
        toast(if (now) "Added to My List" else "Removed from My List")
    }

    /** One live activity line into the Sources Activity log (see FinderNarrator). */
    // -- assistant Q&A ---------------------------------------------------------
    // The assistant reads everything the app does (AssistantMemory) plus the
    // live board, and answers locally. Switching engines behind these three
    // functions later is a drop-in: the UI only sees state.

    private fun assistantContext(): AssistantContext {
        val s = _state.value
        val d = s.detail
        val sources = d?.sources?.streams.orEmpty()
        return AssistantContext(
            events = AssistantMemory.snapshot(),
            titleName = d?.title?.name.orEmpty(),
            titleOverview = d?.title?.description.orEmpty(),
            titleYear = d?.title?.releaseInfo.orEmpty(),
            isSeries = d?.isSeries ?: false,
            serverCount = sources.count { it.isWebsiteServer },
            addonCount = sources.count { !it.isWebsiteServer },
            resolving = d?.resolving ?: false,
            websitesSaved = s.websites.size + s.builtinWebsites.size,
            lastCrash = s.crashes.firstOrNull()?.let { crash ->
                "${crash.summary} at ${CrashLog.timeLabel(crash.atMs)}"
            }.orEmpty(),
            embedServersOffered = s.embedServers.size,
            nativeProvidersOffered = s.nativeProviders.size
        )
    }

    /** Reload persisted crash reports (startup + when Sources opens). */
    fun refreshCrashes() {
        viewModelScope.launch(Dispatchers.IO) {
            val reports = CrashLog.reports()
            val seenAt = diagPrefs.getLong("crash_seen_at", 0L)
            val unseen = reports.firstOrNull()?.let { it.atMs > seenAt } == true
            _state.update { it.copy(crashes = reports, crashBanner = unseen) }
            _state.update { it.copy(traceLines = DiagTrace.lines()) }
        }
    }

    /** Acknowledge the crash banner until the NEXT crash happens. */
    fun dismissCrashBanner() {
        val newest = _state.value.crashes.firstOrNull()?.atMs ?: return
        diagPrefs.edit().putLong("crash_seen_at", newest).apply()
        _state.update { it.copy(crashBanner = false) }
    }

    /** Open Sources with the Diagnostics section expanded. */
    fun showDiagnostics() {
        _state.update { it.copy(focusDiagnostics = true) }
        navigate(Route.SOURCES)
    }

    fun openDiagnosticsFromBanner() {
        dismissCrashBanner()
        showDiagnostics()
    }

    /** Reload the diag trace snapshot for the Diagnostics section. */
    fun refreshTrace() {
        _state.update { it.copy(traceLines = DiagTrace.lines()) }
    }

    fun consumeDiagnosticsFocus() {
        _state.update { it.copy(focusDiagnostics = false) }
    }

    private var lastMrNovaUndo: Pair<String, () -> Unit>? = null

    private fun refreshMrNovaMeta() {
        val health = app.mrNovaOrchestrator.latestHealth
        val quota = app.mrNovaOrchestrator.latestQuota
        val conn = app.mrNovaOrchestrator.connectionState
        val isOnline = conn == MrNovaConnectionState.LIVE_SUPABASE || conn == MrNovaConnectionState.KEYLESS_ONLINE
        val mode = when (conn) {
            MrNovaConnectionState.CHECKING -> "Checking providers..."
            MrNovaConnectionState.LIVE_SUPABASE -> {
                val p = health.configuredProviders.joinToString(" + ").ifBlank { "Supabase" }
                "Supabase Live · $p"
            }
            MrNovaConnectionState.KEYLESS_ONLINE -> {
                val p = health.configuredProviders.joinToString(" + ")
                if (p.isNotBlank() && health.mode.startsWith("live_keyless")) "Keyless Live · $p"
                else "Keyless ready · Kilo 550B + OVH 397B"
            }
            MrNovaConnectionState.LOCAL_ONLY -> "Local fallback (no keys / busy)"
            MrNovaConnectionState.OFFLINE -> "Offline · local mode"
        }
        val quotaLabel = quota?.let { "${it.remaining}/${it.dailyLimit}" }.orEmpty()
        _state.update {
            it.copy(
                mrNovaOnline = isOnline,
                mrNovaConnectionState = conn,
                mrNovaModeLabel = mode,
                mrNovaQuotaLabel = quotaLabel,
                mrNovaDeviceShortId = app.mrNovaDeviceAuth.shortId()
            )
        }
    }

    /** Manually refreshes Supabase keys/prompts, clears keyless cooldowns, and probes live reachability. */
    fun refreshAssistantStatus() {
        if (_state.value.mrNovaRefreshing) return
        _state.update {
            it.copy(
                mrNovaRefreshing = true,
                mrNovaConnectionState = MrNovaConnectionState.CHECKING,
                mrNovaModeLabel = "Checking Supabase & models..."
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val conn = runCatching {
                app.mrNovaOrchestrator.refreshGatewayMetadata(clearKeylessCooldowns = true)
            }.getOrDefault(MrNovaConnectionState.OFFLINE)
            _state.update { it.copy(mrNovaRefreshing = false) }
            refreshMrNovaMeta()
            val msg = when (conn) {
                MrNovaConnectionState.LIVE_SUPABASE ->
                    "Supabase Live: ${app.mrNovaOrchestrator.latestHealth.configuredProviders.joinToString(" + ")}"
                MrNovaConnectionState.KEYLESS_ONLINE ->
                    "Keyless AI online (Kilo 550B / OVH 397B ready)"
                MrNovaConnectionState.LOCAL_ONLY ->
                    "Supabase online (no upstream keys added yet)"
                else -> "Offline — using local 7-agent fallback"
            }
            toast(msg)
        }
    }

    fun toggleMrNovaAgentFeed() {
        _state.update { it.copy(mrNovaShowAllAgents = !it.mrNovaShowAllAgents) }
    }

    fun undoLastMrNovaAction() {
        val pending = lastMrNovaUndo ?: return
        lastMrNovaUndo = null
        runCatching { pending.second.invoke() }
        _state.update { it.copy(mrNovaLastUndoLabel = null) }
        AssistantMemory.record("ACTIVITY", "Mr. Nova undid: ${pending.first}")
        toast("Undone: ${pending.first}")
    }

    private fun buildLiveAppSnapshot(): String {
        val s = _state.value
        val d = s.detail
        val p = s.playback
        val cfg = settings.settings.value
        val livePool = app.sourceOrchestrator.pool.size
        val repos = app.sourceOrchestrator.registries.listRegistries()
        val nativeActive = library.effectiveNativeProviders()
        val deadNative = library.deadNativeIds()
        val embeds = library.effectiveServers()
        val userSites = library.userWebsites()
        val builtinSites = library.builtinWebsites()
        val sources = d?.sources?.streams.orEmpty()
        val hostStatus = app.mrNovaOrchestrator.keylessHostStatus()
        return buildString {
            append("screen=").append(s.route.name)
            append(" | open_title=").append(d?.title?.name?.ifBlank { "none" } ?: "none")
            if (p != null) {
                append(" | currently_playing=").append(p.title)
                append(" active_playback_streams=").append(p.streams.size)
                append(" index=").append(p.startIndex + 1)
                append(" subtitles=").append(p.subtitles.size)
            } else {
                append(" | currently_playing=none (idle screen — servers are ready; opening any title resolves streams from native servers + pool + websites)")
            }
            append(" | resolving=").append(d?.resolving ?: false)
            append('\n')
            append("servers_native_active=").append(nativeActive.size)
            append(" (dead_paused=").append(deadNative.size).append("): ")
            append(nativeActive.take(16).joinToString(", ") { it.name })
            if (nativeActive.size > 16) append(", +").append(nativeActive.size - 16).append(" more")
            if (deadNative.isNotEmpty()) {
                append(" | paused_ids=").append(deadNative.take(8).joinToString(","))
            }
            append('\n')
            append("server_pool_entries=").append(livePool)
            append(" | direct_repos=").append(repos.size)
            if (repos.isNotEmpty()) {
                append(" [").append(repos.take(8).joinToString(", ") { it.label }).append(']')
            }
            append(" | embed_servers=").append(embeds.size)
            append(" | direct_sources=").append(library.directSources.value.size)
            append('\n')
            append("websites_user=").append(userSites.size)
            if (userSites.isNotEmpty()) {
                append(" [").append(userSites.take(6).joinToString(", ") { it.name.ifBlank { it.url } }).append(']')
            }
            append(" | websites_builtin=").append(builtinSites.size)
            append(" | title_streams_found=").append(sources.count { it.isWebsiteServer })
            append('\n')
            append("settings: dns=").append(cfg.dns.name)
            append(" quality=").append(cfg.preferredQuality)
            append(" ceiling=").append(cfg.qualityCeiling)
            append(" autoplay=").append(cfg.autoplayNext)
            append(" preload=").append(cfg.preload.name)
            append(" english_audio=").append(cfg.preferEnglishAudio)
            append(" reduce_motion=").append(cfg.reduceMotion)
            append(" | crashes_recorded=").append(s.crashes.size)
            if (hostStatus.isNotBlank()) {
                append("\nllm_hosts: ").append(hostStatus)
            }
        }
    }

    fun openAssistant() {
        // Sync live counts BEFORE building greeting/welcome so Mr. Nova never reports stale zeros.
        val livePool = app.sourceOrchestrator.pool.size
        val liveRepos = app.sourceOrchestrator.registries.listRegistries()
        val liveNative = library.effectiveNativeProviders()
        val liveDeadNative = library.deadNativeIds().size
        val liveEmbeds = library.effectiveServers()
        val liveUserSites = library.userWebsites()
        val liveBuiltinSites = library.builtinWebsites()
        _state.update {
            it.copy(
                poolSize = livePool,
                directRegistries = liveRepos,
                nativeProviders = liveNative,
                deadNativeCount = liveDeadNative,
                embedServers = liveEmbeds,
                websites = liveUserSites,
                builtinWebsites = liveBuiltinSites
            )
        }
        val ctx = assistantContext()
        val greeting = "I'm Mr. Nova — connected live to the app map (${liveNative.size} native servers, $livePool pool entries, ${liveRepos.size} repos, ${liveUserSites.size + liveBuiltinSites.size} websites). " +
            "Ask me anything about servers, playback, DNS, crashes, or importing a direct repo/website.\n\n" +
            AssistantBrain.greeting(ctx)
        AssistantMemory.record("ASK", "You opened Mr. Nova (${ctx.titleName.ifBlank { "no title open" }}).")
        refreshMrNovaMeta()
        val welcomeEntry = MrNovaChatEntry(
            id = "welcome-${System.currentTimeMillis()}",
            speaker = "Mr. Nova",
            text = greeting,
            isUser = false,
            modeLabel = _state.value.mrNovaModeLabel,
            agentEnvelopes = listOf(
                AgentEnvelope(
                    round = 1,
                    fromAgent = AgentId.ORACLE.wireId,
                    toAgent = "orchestrator",
                    kind = "status",
                    modelUsed = "local-deterministic",
                    confidence = 0.95,
                    body = "Live App Map loaded (${liveNative.size} native, ${liveEmbeds.size} embeds, ${liveUserSites.size + liveBuiltinSites.size} websites, screen=${_state.value.route.name})."
                ),
                AgentEnvelope(
                    round = 1,
                    fromAgent = AgentId.SENTINEL.wireId,
                    toAgent = "orchestrator",
                    kind = "observation",
                    modelUsed = "local-deterministic",
                    confidence = 0.9,
                    body = "Monitoring ${ctx.events.size} events · native=${liveNative.size} · pool=$livePool · repos=${liveRepos.size}."
                ),
                AgentEnvelope(
                    round = 2,
                    fromAgent = AgentId.MECHANIC.wireId,
                    toAgent = "orchestrator",
                    kind = "status",
                    modelUsed = "local-deterministic",
                    confidence = 0.92,
                    body = "All-in-one repair hooks active: import/refresh repos, reset circuits, flush cache, switch DNS, rescan, crash analyzer, source patch queue."
                ),
                AgentEnvelope(
                    round = 3,
                    fromAgent = AgentId.COORDINATOR.wireId,
                    toAgent = "user",
                    kind = "synthesis",
                    modelUsed = "local-deterministic",
                    confidence = 0.95,
                    body = "Ready. Toggle 'All 7 agents' above to watch every agent speak through the Orchestrator."
                )
            )
        )
        _state.update {
            it.copy(
                assistantSheetOpen = true,
                mrNovaRefreshing = true,
                mrNovaConnectionState = MrNovaConnectionState.CHECKING,
                assistantHistory = listOf("Mr. Nova" to greeting),
                mrNovaEntries = if (it.mrNovaEntries.isEmpty()) listOf(welcomeEntry) else it.mrNovaEntries
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.mrNovaOrchestrator.refreshGatewayMetadata(clearKeylessCooldowns = false) }
            _state.update { it.copy(mrNovaRefreshing = false) }
            refreshMrNovaMeta()
        }
    }

    fun closeAssistant() {
        _state.update { it.copy(assistantSheetOpen = false) }
    }

    private suspend fun executeMrNovaActions(
        rawQuery: String,
        plans: List<MrNovaPlannedAction>
    ): List<MrNovaActionOutcome> {
        val outcomes = mutableListOf<MrNovaActionOutcome>()
        for (plan in plans) {
            when (plan.type) {
                MrNovaActionType.IMPORT_DIRECT_REPO -> {
                    val url = plan.targetUrl.orEmpty()
                    if (MrNovaRedactor.containsAddonOrTorrent(url)) {
                        outcomes += MrNovaActionOutcome(plan, false, "Blocked: addons/torrents are not allowed.")
                        continue
                    }
                    val added = app.sourceOrchestrator.registries.addRegistry(url)
                    if (added == null) {
                        outcomes += MrNovaActionOutcome(plan, false, "Rejected URL (must be a public HTTPS direct-server manifest).")
                    } else {
                        val res = runCatching { app.sourceOrchestrator.registries.syncOne(added.id) }.getOrNull()
                        _state.update {
                            it.copy(
                                directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                                poolSize = app.sourceOrchestrator.pool.size
                            )
                        }
                        if (res?.ok == true) {
                            lastMrNovaUndo = "Remove ${added.label}" to { removeDirectRegistry(added.id) }
                            _state.update { it.copy(mrNovaLastUndoLabel = "Undo import") }
                            outcomes += MrNovaActionOutcome(
                                plan,
                                true,
                                "Imported & synced ${added.label}: ${res.parsedCount} entries (+${res.addedCount} new, pool=${app.sourceOrchestrator.pool.size}).",
                                undoLabel = "Undo import"
                            )
                        } else {
                            outcomes += MrNovaActionOutcome(
                                plan,
                                false,
                                "Added ${added.label} but sync failed: ${res?.error?.take(90) ?: "network error"}."
                            )
                        }
                    }
                }

                MrNovaActionType.IMPORT_WEBSITE -> {
                    val raw = plan.targetUrl.orEmpty()
                    val normalized = WebsiteInput.normaliseInput(raw)
                    if (MrNovaRedactor.containsAddonOrTorrent(normalized)) {
                        outcomes += MrNovaActionOutcome(plan, false, "Blocked: addons/torrents are not allowed.")
                        continue
                    }
                    if (!dev.nova.tv.finder.engines.SourceRegistryEngine.isAllowedRegistryUrl(normalized)) {
                        outcomes += MrNovaActionOutcome(plan, false, "Rejected URL (must be a public HTTPS website).")
                        continue
                    }
                    val label = hostOfLabel(normalized).ifBlank { normalized }
                    val templates = WebsiteRules.commonSearchTemplates(normalized).take(4)
                    val site = SavedWebsite(url = normalized, name = label, templates = templates)
                    library.addWebsite(site)
                    lastMrNovaUndo = "Remove $label" to { removeWebsite(normalized) }
                    _state.update {
                        it.copy(
                            websites = library.userWebsites(),
                            mrNovaLastUndoLabel = "Undo add"
                        )
                    }
                    outcomes += MrNovaActionOutcome(
                        plan,
                        true,
                        "Added $label to Sources -> Added by you -> Websites (${templates.size} search templates). Compatibility depends on whether the site serves a playable HTTP/HLS/DASH stream.",
                        undoLabel = "Undo add"
                    )
                }

                MrNovaActionType.REFRESH_DIRECT_REPOS -> {
                    val summary = runCatching { app.sourceOrchestrator.registries.refreshAndDiscover() }.getOrNull()
                    _state.update {
                        it.copy(
                            directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                            poolSize = app.sourceOrchestrator.pool.size
                        )
                    }
                    if (summary != null) {
                        outcomes += MrNovaActionOutcome(
                            plan,
                            true,
                            "Synced ${summary.reposSynced} direct repos (+${summary.reposDiscovered} discovered, +${summary.newlyAdded} servers, pool=${summary.poolTotal})."
                        )
                    } else {
                        outcomes += MrNovaActionOutcome(plan, false, "Direct repo discovery failed (check network/GitHub access).")
                    }
                }

                MrNovaActionType.RESET_CIRCUITS -> {
                    runCatching { app.sourceOrchestrator.health.reset() }
                    outcomes += MrNovaActionOutcome(plan, true, "Reset all provider circuit breakers.")
                }

                MrNovaActionType.CLEAR_STREAM_CACHE -> {
                    runCatching { app.sourceOrchestrator.titleCache.clear() }
                    outcomes += MrNovaActionOutcome(plan, true, "Cleared expired stream & negative 404 caches.")
                }

                MrNovaActionType.SWITCH_DNS -> {
                    val prev = _state.value.dns
                    val target = DnsProvider.entries.firstOrNull {
                        it.name.equals(plan.targetDns, ignoreCase = true)
                    } ?: DnsProvider.CLOUDFLARE
                    NovaDns.provider = target
                    NovaDns.clearCache()
                    settings.setDns(target)
                    _state.update { it.copy(dns = target) }
                    if (prev != target) {
                        lastMrNovaUndo = "Restore DNS ${prev.label}" to {
                            NovaDns.provider = prev
                            NovaDns.clearCache()
                            settings.setDns(prev)
                            _state.update { s -> s.copy(dns = prev) }
                        }
                        _state.update { it.copy(mrNovaLastUndoLabel = "Restore DNS ${prev.label}") }
                    }
                    outcomes += MrNovaActionOutcome(
                        plan,
                        true,
                        "Switched DNS ${prev.label} -> ${target.label} and flushed DNS cache.",
                        undoLabel = if (prev != target) "Restore DNS ${prev.label}" else null
                    )
                }

                MrNovaActionType.RESCAN_SOURCES -> {
                    if (_state.value.detail != null) {
                        viewModelScope.launch { resolve(refreshNative = true, serverDepth = ServerDepth.DEEP) }
                        outcomes += MrNovaActionOutcome(plan, true, "Triggered deep direct-server rescan for '${_state.value.detail?.title?.name}'.")
                    } else {
                        outcomes += MrNovaActionOutcome(plan, true, "No title open right now — open any movie/episode to trigger live rescan.")
                    }
                }

                MrNovaActionType.FULL_SELF_REPAIR -> {
                    val prevDns = _state.value.dns
                    runCatching { app.sourceOrchestrator.health.reset() }
                    runCatching { app.sourceOrchestrator.titleCache.clear() }
                    NovaDns.clearCache()
                    val dnsTarget = DnsProvider.entries.firstOrNull {
                        it.name.equals(plan.targetDns, ignoreCase = true)
                    } ?: DnsProvider.AUTO
                    val switchedDns = if (prevDns == DnsProvider.SYSTEM || plan.targetDns == "CLOUDFLARE" || plan.targetDns == "GOOGLE") {
                        NovaDns.provider = dnsTarget
                        settings.setDns(dnsTarget)
                        _state.update { it.copy(dns = dnsTarget) }
                        lastMrNovaUndo = "Restore DNS ${prevDns.label}" to {
                            NovaDns.provider = prevDns
                            NovaDns.clearCache()
                            settings.setDns(prevDns)
                            _state.update { s -> s.copy(dns = prevDns) }
                        }
                        _state.update { it.copy(mrNovaLastUndoLabel = "Restore DNS ${prevDns.label}") }
                        "DNS ${prevDns.label} -> ${dnsTarget.label}"
                    } else {
                        "DNS cache flushed (${prevDns.label})"
                    }
                    val sync = runCatching { app.sourceOrchestrator.registries.refreshAndDiscover() }.getOrNull()
                    _state.update {
                        it.copy(
                            directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                            poolSize = app.sourceOrchestrator.pool.size
                        )
                    }
                    val rescanNote = if (_state.value.detail != null) {
                        viewModelScope.launch { resolve(refreshNative = true, serverDepth = ServerDepth.DEEP) }
                        "Rescanning '${_state.value.detail?.title?.name}'."
                    } else {
                        "Pool ready (${app.sourceOrchestrator.pool.size} entries)."
                    }
                    val repoNote = sync?.let { "${it.reposSynced} repos synced (+${it.newlyAdded} servers)." } ?: "Repo refresh skipped/offline."
                    outcomes += MrNovaActionOutcome(
                        plan,
                        true,
                        "All-in-one repair done: circuits reset, stale stream cache cleared, $switchedDns, $repoNote $rescanNote"
                    )
                }

                MrNovaActionType.ANALYZE_CRASHES -> {
                    val crashes = CrashLog.reports()
                    val trace = DiagTrace.lines()
                    _state.update { it.copy(crashes = crashes, traceLines = trace) }
                    val latest = crashes.firstOrNull()
                    val detail = if (latest == null) {
                        "No persisted crashes found. Live trace has ${trace.size} lines."
                    } else {
                        val hint = when {
                            latest.summary.contains("was already used", true) -> "Duplicate Compose LazyColumn key signature."
                            latest.summary.contains("UnknownHost", true) -> "DNS resolution failure — ask me to switch DNS to Cloudflare."
                            latest.summary.contains("OutOfMemory", true) -> "Memory pressure — reduce concurrent tasks/cache."
                            else -> "Check Sources -> Diagnostics for full stack trace."
                        }
                        "Latest crash (${CrashLog.timeLabel(latest.atMs)}): ${latest.summary.take(120)}. Hint: $hint"
                    }
                    outcomes += MrNovaActionOutcome(plan, true, detail)
                }

                MrNovaActionType.OPEN_DIAGNOSTICS -> {
                    viewModelScope.launch { openDiagnosticsFromBanner() }
                    outcomes += MrNovaActionOutcome(plan, true, "Opened Sources -> Diagnostics.")
                }

                MrNovaActionType.QUEUE_SOURCE_PATCH -> {
                    val propId = runCatching {
                        app.mrNovaOrchestrator.queueSourcePatchProposal(
                            title = rawQuery.take(140),
                            rationale = "User requested code-level fix via Mr. Nova. Latest crash: ${_state.value.crashes.firstOrNull()?.summary ?: "none"}."
                        )
                    }.getOrNull()
                    val msg = if (propId != null) {
                        "Queued Source Patch proposal ($propId) in Supabase assistant_proposals for CI verification (Android APKs cannot hot-compile Kotlin on-device)."
                    } else {
                        "Could not reach Supabase to queue proposal right now — check connection and retry."
                    }
                    outcomes += MrNovaActionOutcome(plan, propId != null, msg)
                }
            }
        }
        return outcomes
    }

    fun askAssistant(question: String) {
        val q = question.trim()
        if (q.isBlank()) return
        AssistantMemory.record("ASK", "You asked Mr. Nova: $q")
        val userEntry = MrNovaChatEntry(
            id = "u-${System.currentTimeMillis()}",
            speaker = "You",
            text = q,
            isUser = true
        )
        _state.update {
            it.copy(
                mrNovaBusy = true,
                assistantHistory = (it.assistantHistory + ("You" to q)).takeLast(MrNovaConfig.MAX_HISTORY_TURNS),
                mrNovaEntries = (it.mrNovaEntries + userEntry).takeLast(MrNovaConfig.MAX_HISTORY_TURNS)
            )
        }
        val livePool = app.sourceOrchestrator.pool.size
        val liveRepos = app.sourceOrchestrator.registries.listRegistries()
        val liveNative = library.effectiveNativeProviders()
        val liveDeadNative = library.deadNativeIds().size
        val liveEmbeds = library.effectiveServers()
        val liveUserSites = library.userWebsites()
        val liveBuiltinSites = library.builtinWebsites()
        _state.update {
            it.copy(
                poolSize = livePool,
                directRegistries = liveRepos,
                nativeProviders = liveNative,
                deadNativeCount = liveDeadNative,
                embedServers = liveEmbeds,
                websites = liveUserSites,
                builtinWebsites = liveBuiltinSites
            )
        }
        val ctx = assistantContext()
        val traceTail = DiagTrace.lines().takeLast(12)
        val liveSnapshot = buildLiveAppSnapshot()

        viewModelScope.launch(Dispatchers.IO) {
            val planned = MrNovaActionPlanner.plan(q)
            val outcomes = if (planned.isNotEmpty()) executeMrNovaActions(q, planned) else emptyList()

            val actionReportText = outcomes.joinToString("\n") {
                "${if (it.ok) "OK" else "FAIL"} ${it.action.type.label}: ${it.summary}"
            }

            // Re-read snapshot after any executed action so Mr. Nova sees live state changes immediately!
            val freshPool = app.sourceOrchestrator.pool.size
            val freshRepos = app.sourceOrchestrator.registries.listRegistries().size
            val freshSnapshot = if (outcomes.isNotEmpty()) buildLiveAppSnapshot() else liveSnapshot

            val result = app.mrNovaOrchestrator.ask(
                rawQuery = q,
                context = ctx,
                poolSize = freshPool,
                directRepoCount = freshRepos,
                traceTail = traceTail,
                actionReport = actionReportText,
                liveAppSnapshot = freshSnapshot
            )

            // Feed real executed Mechanic outcomes straight into the Orchestrator mailbox thread!
            val actionEnvelopes = outcomes.map { o ->
                val env = AgentEnvelope(
                    round = 2,
                    fromAgent = AgentId.MECHANIC.wireId,
                    toAgent = "orchestrator",
                    kind = if (o.ok) "approval" else "warning",
                    modelUsed = "local-mechanic-executor",
                    confidence = if (o.ok) 0.98 else 0.7,
                    body = "[${o.action.type.label}] ${o.summary}",
                    evidenceRefs = listOf("action:${o.action.type.id}")
                )
                app.mrNovaOrchestrator.appendActionEnvelope(env)
                env
            }

            val allEnvelopes = (result.messages + actionEnvelopes).sortedBy { it.round }
            val actionSummaryBlock = if (outcomes.isNotEmpty()) {
                outcomes.joinToString("\n") { (if (it.ok) "✓ " else "✗ ") + it.summary }
            } else ""

            val unifiedText = buildString {
                if (actionSummaryBlock.isNotBlank()) {
                    append(actionSummaryBlock)
                    if (result.finalSummary.isNotBlank()) append("\n\n")
                }
                append(result.finalSummary)
            }.trim()

            val modeLabel = when {
                result.blocked -> "Policy veto"
                result.mode.startsWith("live_keyless") && result.configuredProviders.isNotEmpty() -> {
                    val m = app.mrNovaOrchestrator.lastModelUsed.substringAfterLast('/')
                    if (m.isNotBlank()) "Keyless Live · ${result.configuredProviders.joinToString(" + ")} ($m)"
                    else "Keyless Live · ${result.configuredProviders.joinToString(" + ")}"
                }
                result.configuredProviders.isNotEmpty() && result.mode != "deterministic_fallback" ->
                    "Supabase Live · ${result.configuredProviders.joinToString(" + ")}"
                outcomes.isNotEmpty() -> "Mechanic executed · ${if (result.mode == "local_deterministic") "local" else "Supabase"}"
                else -> "Local fallback (providers busy)"
            }

            val replyEntry = MrNovaChatEntry(
                id = "a-${System.currentTimeMillis()}",
                speaker = "Mr. Nova",
                text = unifiedText,
                isUser = false,
                modeLabel = modeLabel,
                agentEnvelopes = allEnvelopes,
                blocked = result.blocked
            )

            _state.update {
                it.copy(
                    mrNovaBusy = false,
                    assistantHistory = (it.assistantHistory + ("Mr. Nova" to unifiedText)).takeLast(MrNovaConfig.MAX_HISTORY_TURNS),
                    mrNovaEntries = (it.mrNovaEntries + replyEntry).takeLast(MrNovaConfig.MAX_HISTORY_TURNS)
                )
            }
            refreshMrNovaMeta()
        }
    }

    private fun narrate(line: String) {
        AssistantMemory.record("ACTIVITY", line)
        // Keep activity lines in Sources -> Activity only; never pop up over video playback.
        _state.update { it.copy(finderLog = (it.finderLog + line).takeLast(40), assistantLine = null) }
        assistantJob?.cancel()
    }

    fun closeTitle() {
        titleSessionId.incrementAndGet()
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        autoPlayJob?.cancel()
        metaJob?.cancel()
        subtitlePreloadJob?.cancel()
        playFirstResolveActive = false
        PlayFirstMetrics.clear()
        preloadedSubtitles = emptyList()
        preloadedSubtitleId = ""
        _state.update { it.copy(detail = null, playback = null, playerPanel = null, upNext = null) }
    }

    // -- playback -------------------------------------------------------------------

    /** Play the best source (or [index]); the player keeps the rest as failover. */
    /** Web-intact sources open in the in-app WebView player; true when handled. */
    fun openWebPlayerIfWeb(stream: Stream): Boolean {
        if (stream.behaviorHints?.bingeGroup?.startsWith("webpage:") != true) return false
        val url = stream.url?.takeIf { it.isNotBlank() } ?: return false
        DiagTrace.log("PLAYFIRST", "web player path — resolve cancelled on tap")
        val intent = android.content.Intent(app, dev.nova.tv.ui.player.WebPlayerActivity::class.java).apply {
            putExtra("url", url)
            putExtra("referer", stream.requestHeaders["Referer"])
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { app.startActivity(intent) }.isSuccess
        return launched
    }

    fun play(index: Int = 0, fromStart: Boolean = false) {
        val s = _state.value
        val d = s.detail ?: return
        // Cap invariant: the player never receives more than MAX_CANDIDATES
        // in play-first mode, regardless of what was seeded or cached.
        val streams = if (s.playFirst) {
            PlayFirstConfig.capQueue(d.sources.streams)
        } else d.sources.streams
        if (streams.isEmpty()) return
        PlayFirstMetrics.onPlayTap()
        // Prototype rule: nothing keeps scanning during playback — including
        // the WebView path, which previously returned before cancellation.
        if (playFirstResolveActive) {
            resolveJob?.cancel()
            fallbackJob?.cancel()
            playFirstResolveActive = false
            DiagTrace.log("PLAYFIRST", "resolve cancelled on play tap")
        }
        // Intact web pages play in the in-app WebView, never ExoPlayer.
        streams.getOrNull(index)?.let { if (openWebPlayerIfWeb(it)) return }
        val label = if (d.isSeries) "${d.title.name}  ·  S${d.season} E${d.episode}" else d.title.name
        AssistantMemory.record("PLAY", "Playing $label from source ${index + 1} of ${streams.size}.")
        streams.getOrNull(index)?.let { picked ->
            DiagTrace.log("PLAY", "pick index=" + index + " of " + streams.size + " name=" + (picked.name ?: "-") + " nativeEntry=" + picked.isNativeServerEntry + " url=" + DiagTrace.urlPreview(picked.url) + " group=" + picked.behaviorHints?.bingeGroup)
        }
        val resumeAt = if (fromStart) 0L else d.resume?.positionMs ?: 0L
        _state.update {
            it.copy(
                playback = PlaybackRequest(
                    title = label, meta = d.title, season = d.season, episode = d.episode,
                    streams = streams, startIndex = index.coerceIn(0, streams.lastIndex),
                    startPositionMs = resumeAt, bandwidthEstimate = d.sources.bandwidthEstimate
                ),
                playerPanel = null, upNext = null,
                detail = d.copy(showSources = false)
            )
        }
        chrome.clear()
        chrome.onUserActive()
        val type = if (d.isSeries) "series" else "movie"
        // Subtitles after playback starts (WuPlay SDK rule): they never delay Play.
        viewModelScope.launch {
            val addonSubs = if (preloadedSubtitleId == d.streamId && preloadedSubtitles.isNotEmpty()) {
                preloadedSubtitles
            } else {
                runCatching { repository.loadSubtitles(type, d.streamId) }.getOrDefault(emptyList())
            }
            // §58: subtitles the resolving extractor carried with the
            // picked stream (Streamflix Video) join the ranked addon list.
            val extractorSubs = streams[index.coerceIn(0, streams.lastIndex)].videoSubtitles
            val subs = dev.nova.tv.finder.rankSubtitles(addonSubs + extractorSubs)
            if (subs.isNotEmpty()) {
                _state.update { st -> st.playback?.let { pb -> st.copy(playback = pb.copy(subtitles = subs)) } ?: st }
            }
        }
    }

    /**
     * Called by [NovaPlayerHost] on the first rendered frame. Quiet, capped
     * background fill only: appends extra failover candidates to the detail
     * snapshot (which the player picks up via appendSources) without ever
     * restarting resolve, probing, or interrupting playback.
     */
    fun startPlayFirstBackgroundFill(playback: PlaybackRequest) {
        if (!settings.settings.value.playFirst) return
        if (playback.streams.size >= PlayFirstConfig.MAX_CANDIDATES) return
        backgroundFillJob?.cancel()
        val session = titleSessionId.get()
        backgroundFillJob = viewModelScope.launch {
            // Let ExoPlayer finish its opening buffer before spending any
            // bandwidth on extra candidates.
            delay(2_000L)
            if (titleSessionId.get() != session || _state.value.playback?.token != playback.token) return@launch
            val existing = _state.value.detail?.takeIf {
                it.meta.id == playback.meta.id && it.season == playback.season && it.episode == playback.episode
            }?.sources?.streams ?: playback.streams
            val slots = PlayFirstConfig.MAX_CANDIDATES - existing.size
            if (slots <= 0) return@launch
            val exclude = existing.mapNotNull { it.url }.toSet()
            val request = TitleRequest(
                playback.meta, playback.season, playback.episode,
                preferDualAudio = settings.settings.value.preferEnglishAudio,
                preferredQuality = settings.settings.value.preferredQuality,
                autoImportNative = true
            )
            val fresh = engine.playFirstFill(
                request,
                excludeUrls = exclude,
                limit = slots.coerceAtMost(PlayFirstConfig.MAX_BACKGROUND_FILL),
                titleKey = _state.value.detail?.streamId.orEmpty()
            )
            if (fresh.isEmpty() || titleSessionId.get() != session) return@launch
            _state.update { s ->
                val d = s.detail
                if (d == null || d.meta.id != playback.meta.id || d.season != playback.season || d.episode != playback.episode) {
                    s
                } else {
                    val merged = PlayFirstConfig.appendCapped(
                        d.sources.streams, fresh, { it.url }, PlayFirstConfig.MAX_CANDIDATES
                    )
                    s.copy(detail = d.copy(sources = d.sources.copy(streams = merged)))
                }
            }
        }
    }

    /** Player exhausted every play-first candidate: invoke the legacy sweep once. */
    fun onPlayFirstQueueExhausted(playback: PlaybackRequest) {
        if (!settings.settings.value.playFirst || legacyFallbackUsed) return
        val cur = _state.value.detail ?: return
        if (cur.meta.id != playback.meta.id || cur.season != playback.season || cur.episode != playback.episode) return
        legacyFallbackUsed = true
        playFirstResolveActive = false
        DiagTrace.log("PLAYFIRST", "player queue exhausted — falling back to legacy sweep title=" + cur.streamId)
        resolve(playFirstOverride = false)
    }

    /**
     * Routes isolated `dev.nova.addon` stream selections directly into the real
     * Arvio-based [NovaPlayer] (with [FragmentPreloader], [BufferingOverlay],
     * [StreamProbe], gestures, PiP, Speed, SubtitleStyle, and in-player
     * `Servers | Addons` switching).
     */
    fun playAddonStreams(
        titleLabel: String,
        addonStreams: List<dev.nova.addon.AddonStream>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L
    ): Boolean {
        if (addonStreams.isEmpty()) return false
        val s = _state.value
        val d = s.detail
        val convertedAddons = addonStreams.map { a ->
            Stream(
                name = listOfNotNull(a.addonName.ifBlank { null }, a.qualityHint.ifBlank { null })
                    .joinToString(" ").ifBlank { a.addonName },
                title = a.title,
                url = a.url,
                behaviorHints = dev.nova.tv.data.model.StreamHints(
                    proxyHeaders = if (a.headers.isNotEmpty()) {
                        dev.nova.tv.data.model.ProxyHeaders(request = a.headers)
                    } else null,
                    bingeGroup = "addon:${a.addonId.ifBlank { a.addonName.lowercase() }}"
                ),
                sourceName = a.addonName.ifBlank { "Addon" },
                sourceBase = a.addonId,
                videoSubtitles = a.subtitles.mapIndexed { idx, sub ->
                    SubtitleRef(
                        id = "addon:${a.addonId}:$idx",
                        url = sub.url,
                        lang = sub.lang,
                        label = sub.label
                    )
                }
            )
        }
        // Keep current server streams inside the SAME queue so switching
        // Servers <-> Addons inside NovaPlayer is instant with zero reload!
        val serverStreams = d?.sources?.streams?.filter { it.isWebsiteServer }.orEmpty()
        val combined = serverStreams + convertedAddons
        val targetIndex = (serverStreams.size + startIndex.coerceIn(0, convertedAddons.lastIndex))
            .coerceIn(0, combined.lastIndex)
        val meta = d?.title ?: MetaPreview(id = s.playback?.meta?.id.orEmpty(), name = titleLabel)
        val season = d?.season ?: s.playback?.season ?: 1
        val episode = d?.episode ?: s.playback?.episode ?: 1
        val label = titleLabel.ifBlank {
            if (d?.isSeries == true) "${meta.name}  ·  S$season E$episode" else meta.name
        }
        val resumeAt = when {
            startPositionMs > 0L -> startPositionMs
            else -> d?.resume?.positionMs ?: 0L
        }
        val pickedSubs = convertedAddons.getOrNull(startIndex.coerceIn(0, convertedAddons.lastIndex))
            ?.videoSubtitles.orEmpty()
        val existingSubs = s.playback?.subtitles.orEmpty()
        val mergedSubs = dev.nova.tv.finder.rankSubtitles(existingSubs + pickedSubs)
        _state.update {
            it.copy(
                playback = PlaybackRequest(
                    title = label,
                    meta = meta,
                    season = season,
                    episode = episode,
                    streams = combined,
                    startIndex = targetIndex,
                    startPositionMs = resumeAt,
                    bandwidthEstimate = d?.sources?.bandwidthEstimate ?: 0L,
                    subtitles = mergedSubs
                ),
                playerPanel = null,
                upNext = null,
                detail = d?.copy(showSources = false)
            )
        }
        chrome.clear()
        chrome.onUserActive()
        // Fetch external addon subtitles asynchronously without delaying playback.
        val streamId = d?.streamId.orEmpty()
        if (streamId.isNotBlank()) {
            val type = if (d?.isSeries == true) "series" else "movie"
            viewModelScope.launch {
                val addonSubs = if (preloadedSubtitleId == streamId && preloadedSubtitles.isNotEmpty()) {
                    preloadedSubtitles
                } else {
                    runCatching { repository.loadSubtitles(type, streamId) }.getOrDefault(emptyList())
                }
                val allSubs = dev.nova.tv.finder.rankSubtitles(addonSubs + pickedSubs)
                if (allSubs.isNotEmpty()) {
                    _state.update { st -> st.playback?.let { pb -> st.copy(playback = pb.copy(subtitles = allSubs)) } ?: st }
                }
            }
        }
        return true
    }

    /** The player reports where it is; saved for Continue Watching and resume. */
    fun saveProgress(pb: PlaybackRequest, positionMs: Long, durationMs: Long, stream: Stream?) {
        if (durationMs <= 0) return
        library.saveProgress(
            WatchProgress(
                id = pb.meta.id, type = pb.meta.type, name = pb.meta.name,
                poster = pb.meta.poster, background = pb.meta.background,
                season = pb.season, episode = pb.episode,
                positionMs = positionMs, durationMs = durationMs
            )
        )
        if (stream != null) library.saveLastSource(pb.meta.id, stream.behaviorHints?.bingeGroup, stream.sourceBase)
        // The final save arrives after the player closed: refresh what shows it.
        if (_state.value.playback?.token != pb.token) afterPlayback()
    }

    private fun afterPlayback() {
        refreshLibraryShelves()
        val d = _state.value.detail ?: return
        val resume = library.progressFor(d.meta.id, d.season, d.episode)?.takeIf { !it.finished }
        _state.update { it.copy(detail = d.copy(resume = resume)) }
    }

    fun retrySources() = resolve()

    /**
     * Details Title finder: lock in this title (name + TMDB id + episode)
     * and sweep every finder index for it \u2014 installed addons, the harvested
     * pool (verified per title; hits get installed), and the user's
     * websites searched by the locked name \u2014 plus a direct-m3u8 import
     * synthesized from the TMDB id (VidFast), persisted as a direct source
     * for exactly this title/episode. Also kicks the site-discovery
     * crawler in the background (previously the Sources Title-run's
     * second job). Imported m3u8s resolve as primary-tier sources.
     */
    fun runTitleFinder() {
        val d0 = _state.value.detail ?: return
        if (d0.titleFinding) return
        val startLine = FinderNarrator.titleFinderStart(d0.title.name)
        narrate(startLine)
        _state.update { it.copy(detail = it.detail?.copy(titleFinding = true, findStatus = startLine)) }
        viewModelScope.launch {
            val request = TitleRequest(
                meta = d0.title, season = d0.season, episode = d0.episode,
                finders = _state.value.finders + FinderKind.TITLE
            )
            launch {
                runCatching { engine.discoverSites() }.onSuccess { n ->
                    val sitesLine = FinderNarrator.titleFinderSitesLine(n)
                    _state.update { s ->
                        s.copy(
                            detail = s.detail?.copy(findStatus = sitesLine),
                            websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()
                        )
                    }
                }
            }
            val imported = runCatching { engine.importNativeProviders(request) }.getOrDefault(0)
            _state.update { it.copy(detail = it.detail?.copy(findStatus = "Native servers checked — now assembling every source…")) }
            val before = _state.value.detail?.sources?.streams?.size ?: 0
            resolve(forceTitle = true, serverDepth = ServerDepth.DEEP, refreshNative = true)
            resolveJob?.join()
            val after = _state.value.detail?.sources?.streams?.size ?: 0
            val summary = FinderNarrator.titleFinderSummary(d0.title.name, imported, after)
            narrate(summary)
            _state.update { it.copy(detail = it.detail?.copy(titleFinding = false, findStatus = summary)) }
            toast(
                when {
                    imported > 0 && after > before -> "Imported $imported direct source(s) \u00b7 ${after} sources now"
                    imported > 0 -> "Imported $imported direct source(s) for this title"
                    after > before -> "Found ${after - before} more source(s)"
                    after > 0 -> "Sources up to date ($after)"
                    else -> "No new sources found for this title"
                }
            )
        }
    }

    /** The next episode after the one playing, from the meta episode list. */
    fun nextEpisode(): UpNext? {
        val pb = _state.value.playback ?: return null
        if (!pb.meta.isSeries) return null
        val ordered = pb.meta.videos.filter { it.season > 0 }.sortedWith(compareBy({ it.season }, { it.episode }))
        val i = ordered.indexOfFirst { it.season == pb.season && it.episode == pb.episode }
        // Not in the list (partial metadata): there is no known next episode.
        // getOrNull(i + 1) on -1 used to offer the first episode as "next".
        if (i < 0) return null
        val next = ordered.getOrNull(i + 1) ?: return null
        return UpNext(next.season, next.episode, "S${next.season} E${next.episode}  ·  ${next.label}", next.thumbnail)
    }

    fun onPlaybackEnded() {
        if (!_state.value.autoplayNext) return
        _state.update { it.copy(upNext = nextEpisode()) }
    }

    fun cancelUpNext() = _state.update { it.copy(upNext = null) }

    /**
     * Autoplay next (ARVIO NextEpisodeOverlay / WuPlay bingeGroup): resolve
     * the next episode with the last source preferred, then play as soon as
     * anything is ready.
     */
    fun playNext() {
        val next = _state.value.upNext ?: nextEpisode() ?: return
        val pb = _state.value.playback ?: return
        _state.update { it.copy(upNext = null, playback = null, playerPanel = null) }
        if (_state.value.detail?.meta?.id != pb.meta.id) {
            _state.update { it.copy(detail = DetailState(meta = pb.meta, full = pb.meta, inList = library.inList(pb.meta.id))) }
        }
        selectEpisode(next.season, next.episode)
        viewModelScope.launch {
            val ready = withTimeoutOrNull(NEXT_WAIT_MS) {
                state.first { s -> s.detail?.let { it.sources.streams.isNotEmpty() && (it.sources.probes.isNotEmpty() || it.sources.done) } == true }
            }
            if (ready != null) play(0, fromStart = true) else toast("No source for the next episode yet")
        }
    }

    fun stopPlayback() {
        DiagTrace.log("PLAY", "stopPlayback()")
        menuHold?.invoke()
        menuHold = null
        chrome.clear()
        _state.update { it.copy(playback = null, playerPanel = null, upNext = null) }
        afterPlayback()
    }

    fun openPlayerPanel(panel: PlayerPanel) {
        menuHold?.invoke()
        menuHold = chrome.hold(HoldReason.MENU)
        _state.update { it.copy(playerPanel = panel) }
    }

    fun closePlayerPanel() {
        menuHold?.invoke()
        menuHold = null
        _state.update { it.copy(playerPanel = null) }
    }

    // -- search ---------------------------------------------------------------------

    fun setQuery(query: String) {
        val trimmed = query.trim()
        searchJob?.cancel()
        if (trimmed.length < 2) {
            _state.update {
                it.copy(
                    query = query,
                    results = if (query.isBlank()) emptyList() else it.results,
                    searching = false
                )
            }
            return
        }
        // Mark searching immediately so "No results" doesn't flash during debounce (§0.1 #8).
        _state.update { it.copy(query = query, searching = true) }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            val found = runCatching { repository.search(query) }.getOrDefault(emptyList())
                .filter { it.name.isNotBlank() }
                .sortedByDescending { if (it.name.equals(query.trim(), true)) 100.0 else it.rating }
            if (_state.value.query == query) _state.update { it.copy(results = found, searching = false) }
            // Server leg: playable hits from the user's own websites join the
            // catalogue results (website: row ids; openTitle plays them
            // directly). Slower than addon search, so they land second.
            val hits = runCatching { engine.searchWebsites(query) }.getOrDefault(emptyList())
            if (hits.isNotEmpty() && _state.value.query == query) {
                websiteSearchStreams.clear()
                val rows = hits.mapIndexed { i, stream ->
                    val id = "website:$i"
                    websiteSearchStreams[id] = stream
                    MetaPreview(
                        id = id,
                        type = "movie",
                        name = stream.sourceName.ifBlank { query.trim() },
                        description = "Server match"
                    )
                }
                if (_state.value.query == query) {
                    _state.update { it.copy(results = (found + rows).distinctBy { row -> row.id }) }
                }
            }
        }
    }

    fun appendQuery(character: Char) = setQuery(_state.value.query + character)
    fun backspaceQuery() = setQuery(_state.value.query.dropLast(1))

    fun startAddWebsite() = _state.update { it.copy(addingWebsite = true, websiteDraft = "") }
    fun cancelAddWebsite() = _state.update { it.copy(addingWebsite = false) }
    fun typeWebsite(c: Char) = _state.update { it.copy(websiteDraft = (it.websiteDraft + c).take(120)) }
    fun backspaceWebsite() = _state.update { it.copy(websiteDraft = it.websiteDraft.dropLast(1)) }
    /** Phones type with the system keyboard, so the whole field arrives at once. */
    fun setWebsiteDraft(text: String) = _state.update { it.copy(websiteDraft = text.trim().take(120)) }

    fun saveWebsite() {
        val draft = _state.value.websiteDraft.trim()
        if (draft.length < 4) return
        _state.update { it.copy(addingWebsite = false) }
        viewModelScope.launch {
            val target = WebsiteInput.normaliseInput(draft)
            val templates = WebsiteRules.commonSearchTemplates(target).take(8)
            val site = SavedWebsite(url = target, name = hostOfLabel(target).ifBlank { target }, templates = templates)
            library.addWebsite(site)
            _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
            toast("Added ${site.name} — testing…")
            testWebsite(site.url)
        }
    }

    /**
     * Runs Engine 9 ([dev.nova.tv.finder.engines.UniversalWebsiteEngine]) against
     * a user-added website and stores its 6-stage PASS / PARTIAL / FAIL report.
     */
    fun testWebsite(url: String) {
        val site = library.userWebsites().firstOrNull { it.url == url }
            ?: SavedWebsite(
                url = url,
                name = hostOfLabel(url).ifBlank { url },
                templates = WebsiteRules.commonSearchTemplates(url).take(8)
            )
        _state.update { it.copy(testingWebsites = it.testingWebsites + site.url) }
        viewModelScope.launch {
            val report = runCatching {
                dev.nova.tv.finder.engines.UniversalWebsiteEngine.testWebsite(site = site, http = app.http)
            }.getOrNull()
            if (report != null) {
                if (report.winningSearchTemplate.isNotBlank() && !report.winningSearchTemplate.contains("{tmdb}")) {
                    val upgraded = site.copy(
                        templates = (listOf(report.winningSearchTemplate) + site.templates).distinct().take(8)
                    )
                    library.addWebsite(upgraded)
                }
                DiagTrace.log(
                    "WEBSITE_TEST",
                    "${report.host} verdict=${report.verdict} platform=${report.platform} stuck=${report.stuckStage} summary=${report.summary}"
                )
                toast("${report.host}: ${report.verdict.name} — ${report.summary}")
            }
            _state.update { st ->
                st.copy(
                    websites = library.userWebsites(),
                    testingWebsites = st.testingWebsites - site.url,
                    websiteTestReports = if (report != null) {
                        st.websiteTestReports + (site.url to report)
                    } else {
                        st.websiteTestReports
                    }
                )
            }
        }
    }

    fun removeWebsite(url: String) {
        AssistantMemory.record("REMOVE", "You removed the website $url.")
        library.removeWebsite(url)
        _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
    }

    fun removeBuiltinWebsite(url: String) {
        AssistantMemory.record("REMOVE", "You removed the built-in site $url.")
        library.removeBuiltinWebsite(url)
        _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
    }

    fun removeNativeProvider(id: String) {
        AssistantMemory.record("REMOVE", "You removed the native server $id.")
        app.sourceOrchestrator.dynamicPool.remove(id)
        library.removeNativeProvider(id)
        _state.update { it.copy(nativeProviders = library.effectiveNativeProviders(), deadNativeCount = library.deadNativeIds().size) }
    }

    fun reviveAllDeadNative() {
        val revived = library.reviveAllDeadNative()
        _state.update { it.copy(nativeProviders = library.effectiveNativeProviders(), deadNativeCount = library.deadNativeIds().size) }
        if (revived > 0) {
            AssistantMemory.record("REVIVE", "Restored $revived paused native server(s).")
            narrate("Restored $revived paused native server(s).")
            toast("Restored $revived server(s)")
        }
    }

    fun removeDirectSource(key: String, url: String) {
        AssistantMemory.record("REMOVE", "You removed a direct source for $key.")
        library.removeDirectSource(key, url)
        _state.update { it.copy(directSources = library.directSources.value, embedServers = library.effectiveServers()) }
    }

    fun removeEmbedServer(domain: String) {
        AssistantMemory.record("REMOVE", "You removed the embed server $domain.")
        library.removeEmbedServer(domain)
        _state.update { it.copy(embedServers = library.effectiveServers()) }
    }


    // -- paste a link -------------------------------------------------------------
    // Runs the full extraction chain (static -> unpack/deobfuscate -> host
    // handshakes -> provider protocols -> hidden-WebView sniff) on one pasted
    // URL and lists every server it finds; tapping one plays it.

    fun startPaste() = _state.update {
        it.copy(showPaste = true, pasteDraft = "", pasting = false, pastedResults = emptyList(), pasteError = null)
    }

    fun cancelPaste() = _state.update { it.copy(showPaste = false) }
    fun typePaste(c: Char) = _state.update { it.copy(pasteDraft = (it.pasteDraft + c).take(600)) }
    fun backspacePaste() = _state.update { it.copy(pasteDraft = it.pasteDraft.dropLast(1)) }
    /** Phones paste/type with the system keyboard, so the field arrives at once. */
    fun setPasteDraft(text: String) = _state.update { it.copy(pasteDraft = text.trim().take(600)) }

    fun submitPaste() {
        val draft = _state.value.pasteDraft.trim()
        if (draft.length < 8 || _state.value.pasting) return
        _state.update { it.copy(pasting = true, pasteError = null, pastedResults = emptyList()) }
        narrate(FinderNarrator.pasteStart())
        viewModelScope.launch {
            val target = WebsiteInput.normaliseInput(draft)
            val results = withTimeoutOrNull(90_000L) {
                runCatching { engine.resolvePastedUrl(target) }.getOrDefault(emptyList())
                    .map { ResolvedMedia(it.url, it.referer) }
            }.orEmpty()
            narrate(FinderNarrator.pasteSummary(results.size))
            if (results.isNotEmpty()) {
                _state.update {
                    it.copy(pasting = false, pastedResults = results, pasteError = null)
                }
                // A pasted link that yielded servers is kept (see savePastedSite).
                savePastedSite(target, allowBareFallback = true)
            } else {
                // No servers on the page itself — e.g. a site's home page,
                // which has catalogue links but no embeds to extract. Saving
                // the site profile still honours the paste: from now on its
                // servers are pulled per title, until the viewer removes the
                // site in Sources. Only a successfully profiled site counts;
                // an unreachable address keeps the error.
                val site = savePastedSite(target, allowBareFallback = false)
                if (site != null) {
                    _state.update {
                        it.copy(pasting = false, pastedResults = emptyList(), pasteError = null, showPaste = false)
                    }
                    toast("Saved ${site.name.ifBlank { hostOfLabel(target) }} — open any title and Nova will find its servers there")
                } else {
                    _state.update {
                        it.copy(
                            pasting = false,
                            pastedResults = emptyList(),
                            pasteError = "No servers found in that link. Try the watch page or the embed URL."
                        )
                    }
                }
            }
        }
    }

    /**
     * Profile [target]'s site and save it (host + search templates) like a
     * manually added website, so its servers stay available for every future
     * title — across relaunches — until the viewer removes it in Sources.
     * With [allowBareFallback] a bare host entry is saved even when profiling
     * fails (used only after extraction already proved the site answers);
     * without it, only a successfully profiled site is saved.
     */
    private suspend fun savePastedSite(target: String, allowBareFallback: Boolean): SavedWebsite? {
        val site = if (allowBareFallback && hostOfLabel(target).isNotBlank()) {
            SavedWebsite(url = target, name = hostOfLabel(target), templates = emptyList())
        } else {
            return null
        }
        library.addWebsite(site)
        _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
        return site
    }

    private fun hostOfLabel(url: String): String =
        runCatching { URL(url).host }.getOrDefault("").removePrefix("www.")

    /** Play a pasted-link result; the rest stay as failover sources. */
    fun playPasted(index: Int) {
        val results = _state.value.pastedResults
        if (results.isEmpty()) return
        val streams = results.map { media ->
            // Label by media host so each server is distinguishable in the
            // player's Sources panel (stream.label prefers sourceName).
            val mediaHost = runCatching { URL(media.url).host }.getOrDefault("server")
            Stream(
                url = media.url,
                name = mediaHost,
                behaviorHints = StreamHints(
                    proxyHeaders = ProxyHeaders(
                        request = mapOf(
                            "Referer" to media.referer,
                            "User-Agent" to WebsiteRules.BROWSER_UA
                        )
                    )
                ),
                sourceName = "Pasted link \u00b7 $mediaHost",
                sourceBase = media.referer
            )
        }
        val hostLabel = runCatching { URL(results.first().url).host }.getOrDefault("server")
        _state.update {
            it.copy(
                showPaste = false,
                playback = PlaybackRequest(
                    title = "Pasted link \u00b7 $hostLabel",
                    meta = MetaPreview(id = "paste", name = "Pasted link"),
                    season = 0,
                    episode = 0,
                    streams = streams,
                    startIndex = index.coerceIn(0, streams.lastIndex),
                    startPositionMs = 0L
                ),
                playerPanel = null,
                upNext = null
            )
        }
        chrome.clear()
        chrome.onUserActive()
    }

    // -- settings ---------------------------------------------------------------------

    fun setReduceMotion(enabled: Boolean) {
        settings.setReduceMotion(enabled)
        _state.update { it.copy(reduceMotion = enabled) }
    }

    /** Speed chosen in the player; both surfaces read and write the same setting. */
    fun setPlaybackRate(rate: Float) {
        settings.setPlaybackRate(rate)
        _state.update { it.copy(playbackRate = rate) }
    }

    // -- downloads ------------------------------------------------------------

    /** Queue the best-ranked source for the open title. */
    fun downloadBest() {
        val detail = _state.value.detail ?: return
        val stream = detail.sources.streams.firstOrNull()
        val url = stream?.url
        if (stream == null || url.isNullOrBlank()) {
            toast(if (detail.resolving) "Still finding sources" else "No source to download")
            return
        }
        val label = if (detail.isSeries) "${detail.title.name}  S${detail.season} E${detail.episode}" else detail.title.name
        val id = app.downloads.start(detail.title.name, label, url, stream.requestHeaders)
        toast(if (id == null) "Already downloading" else "Download started")
    }

    fun pauseDownload(id: String) = app.downloads.pause(id)

    fun resumeDownload(id: String) = app.downloads.resume(id)

    fun removeDownload(id: String) = app.downloads.remove(id)

    /** Cycle best-available and explicit resolution targets. */
    fun cycleQuality() {
        val options = listOf("auto", "1080p", "2160p", "720p")
        val next = options[(options.indexOf(_state.value.preferredQuality).coerceAtLeast(0) + 1) % options.size]
        settings.setPreferredQuality(next)
        _state.update { it.copy(preferredQuality = next) }
        toast(if (next == "auto") "Best available" else next)
    }

    fun cycleQualityCeiling() {
        val options = listOf("auto", "1080p", "4k")
        val next = options[(options.indexOf(_state.value.qualityCeiling).coerceAtLeast(0) + 1) % options.size]
        settings.setQualityCeiling(next)
        _state.update { it.copy(qualityCeiling = next) }
        toast(if (next == "auto") "Auto quality" else "Up to $next")
    }

    fun toggleAutoplay() {
        val next = !_state.value.autoplayNext
        settings.setAutoplayNext(next)
        _state.update { it.copy(autoplayNext = next) }
    }

    /** The player's Preload button and the Settings row both land here. */
    fun setPreload(mode: PreloadMode) {
        settings.setPreload(mode)
        _state.update { it.copy(preload = mode) }
    }

    fun cyclePreload() {
        val next = _state.value.preload.next()
        setPreload(next)
        toast(next.label)
    }

    /** The Subtitles panel's style rows land here, from either surface. */
    fun setSubtitleStyle(style: SubtitleStyle) {
        settings.setSubtitleStyle(style)
        _state.update { it.copy(subtitleStyle = style) }
    }

    fun cycleDns() {
        val all = DnsProvider.entries
        val next = all[(_state.value.dns.ordinal + 1) % all.size]
        NovaDns.provider = next
        NovaDns.clearCache()
        settings.setDns(next)
        _state.update { it.copy(dns = next) }
    }

    fun togglePreferEnglishAudio() {
        val next = !_state.value.preferEnglishAudio
        settings.setPreferEnglishAudio(next)
        _state.update { it.copy(preferEnglishAudio = next) }
    }

    /** Switch between the play-first main lane and the legacy sweep fallback. */
    fun togglePlayFirst() {
        val next = !_state.value.playFirst
        settings.setPlayFirst(next)
        _state.update { it.copy(playFirst = next) }
        if (next) {
            app.serverHarvester.stop()
            dev.nova.addon.AddonContinuousHarvester.shared(app.addonManagerStore).stop()
            toast("Play-first: instant start")
        } else {
            toast("Legacy full sweep — restart for background boot engines")
        }
    }

    fun clearHistory() {
        library.progress.value.forEach { library.removeProgress(it.id) }
        refreshLibraryShelves()
        toast("Watch history cleared")
    }

    fun consumeFocusRestore() = _state.update { it.copy(restoreFocusId = null) }

    internal fun toast(message: String) {
        toastJob?.cancel()
        _state.update { it.copy(toast = message) }
        toastJob = viewModelScope.launch {
            delay(TOAST_MS)
            _state.update { it.copy(toast = null) }
        }
    }

    companion object {
        const val SEARCH_DEBOUNCE_MS = 400L
        const val ASSISTANT_VISIBLE_MS = 6_500L
        const val TOAST_MS = 2_600L
        const val INITIAL_SHELVES = 6
        const val MORE_SHELVES = 4
        const val HERO_COUNT = 6
        const val NEXT_WAIT_MS = 20_000L
        const val PLAY_FIRST_AUTOPLAY_WAIT_MS = PlayFirstConfig.FALLBACK_AFTER_MS
        const val KEY_CONTINUE = "continue"
        const val KEY_MY_LIST = "mylist"
        const val KEY_MORE = "more-shelves"
        const val KEY_MORE_DUAL = "more-dual"
        const val DUAL_FIRST = 12
        const val DUAL_MORE = 10
        const val DUAL_PAGES = 6
        val DUAL_GENRES = listOf("Drama", "Action", "Crime", "Thriller", "Romance", "Comedy", "Animation", "Horror", "Mystery", "Fantasy")
    }
}
```

### `main/java/dev/nova/tv/ui/screens/NovaPlayerHost.kt`

MODIFIED — `resolveRaw`, `maxQueueSize`, first-frame → fill, queue-exhausted → fallback

```kotlin
package dev.nova.tv.ui.screens

import dev.nova.tv.data.repo.DirectSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nova.tv.NovaApplication
import dev.nova.tv.player.NovaPlayer
import dev.nova.tv.player.PlayFirstConfig
import dev.nova.tv.ui.player.PlayerSurface
import kotlinx.coroutines.delay

/**
 * Owns the player for one playback request.
 *
 * Every ranked source goes into one [NovaPlayer] as a failover queue, and
 * sources that keep arriving from the finders are appended while it plays.
 * The player is seeded with the bandwidth the probe measured, so the first
 * segment is fetched at the right quality instead of the 1 Mbit/s default.
 *
 * Progress is saved every few seconds and on exit, which is what Continue
 * Watching and Resume read.
 */
@Composable
fun NovaPlayerHost(
    request: PlaybackRequest,
    viewModel: NovaViewModel,
    /** The chrome drawn over the video: D-pad on TV, touch on phones. */
    surface: @Composable (player: NovaPlayer, title: String) -> Unit = { player, title ->
        PlayerSurface(player = player, title = title, viewModel = viewModel)
    }
) {
    val context = LocalContext.current
    val app = context.applicationContext as NovaApplication
    val state by viewModel.state.collectAsStateWithLifecycle()

    val player = remember(request.token) {
        NovaPlayer(
            context, app.http, request.bandwidthEstimate,
            preferredAudioLanguage = if (state.preferEnglishAudio) "en" else null,
            initialPreload = state.preload,
            // §50: picked native-server entries are checked on click by the
            // server playback engine; a resolved link persists like a
            // background import so the server is instant next time.
            // Play-first skips the live validator here as well: no pre-play
            // HLS/segment check, ExoPlayer is the test.
            serverResolver = { entry ->
                if (state.playFirst) app.serverPlaybackEngine.resolveRaw(entry)
                else app.serverPlaybackEngine.resolve(entry)
            },
            // §54: real-use health for the native fleet — a picked
            // server that resolves clears its strikes; one that fails
            // three picks in a row stops being offered on titles.
            onServerOutcome = { entry, ok ->
                val pid = entry.behaviorHints?.bingeGroup
                    ?.removePrefix("website:native:")
                    ?.takeIf { it.isNotBlank() && ':' !in it }
                if (pid != null) {
                    if (ok) app.library.noteNativeResolveSuccess(pid)
                    else if (app.serverPlaybackEngine.shouldStrike(entry)) {
                        app.library.noteNativeResolveFailure(pid)
                    }
                }
            },
            // Quiet, capped background fill only AFTER first frame; resolve
            // itself was cancelled on play tap.
            onFirstFrame = {
                if (state.playFirst) viewModel.startPlayFirstBackgroundFill(request)
            },
            maxQueueSize = if (state.playFirst) PlayFirstConfig.MAX_CANDIDATES else Int.MAX_VALUE,
            onQueueExhausted = {
                if (state.playFirst) viewModel.onPlayFirstQueueExhausted(request)
            },
            onServerResolved = { resolved ->
                val url = resolved.url
                if (!url.isNullOrBlank()) {
                    val key = app.library.directKey(request.meta, request.season, request.episode)
                    app.library.addDirectSources(
                        key,
                        listOf(
                            DirectSource(
                                key, url,
                                resolved.name?.takeIf { it.isNotBlank() } ?: resolved.sourceName,
                                resolved.requestHeaders["Referer"]?.takeIf { it.isNotBlank() },
                                headers = resolved.requestHeaders,
                                subtitles = resolved.videoSubtitles
                            )
                        )
                    )
                }
            }
        )
    }

    LaunchedEffect(request.token) {
        player.load(request.streams, request.startIndex, request.startPositionMs, request.subtitles)
        // The saved speed applies to this title, not only to the one it was set on.
        player.setRate(state.playbackRate)
    }

    LaunchedEffect(request.token, state.qualityCeiling) {
        player.setQualityCeiling(state.qualityCeiling)
    }

    // Subtitles arrive after playback starts (a separate addon call).
    LaunchedEffect(request.token, request.subtitles) {
        player.setSubtitles(request.subtitles)
    }

    // Automatic OpenSubtitles v3 backup: only runs when primary streams/addons provided 0 captions.
    LaunchedEffect(request.token) {
        delay(1_500L)
        if (player.session.value.subtitles.isEmpty() && request.meta.id.startsWith("tt")) {
            val backupSubs = runCatching {
                dev.nova.tv.player.subtitle.SubtitleEnricher.fetchOpenSubtitlesV3(
                    http = app.http,
                    imdbId = request.meta.id,
                    isSeries = request.meta.type.equals("series", ignoreCase = true),
                    season = request.season,
                    episode = request.episode
                )
            }.getOrDefault(emptyList())
            if (backupSubs.isNotEmpty() && player.session.value.subtitles.isEmpty()) {
                player.setSubtitles(backupSubs)
            }
        }
    }

    // Automatic WebView Embed Fallback backup: only triggers if native ExoPlayer exhausted all streams.
    val failure by player.failure.collectAsStateWithLifecycle()
    val embedLaunched = remember(request.token) { java.util.concurrent.atomic.AtomicBoolean(false) }
    LaunchedEffect(request.token, failure) {
        if (failure != null && embedLaunched.compareAndSet(false, true)) {
            val embedCandidate = request.streams.firstNotNullOfOrNull { s ->
                val ref = s.requestHeaders["Referer"].orEmpty().trim()
                val raw = s.url.orEmpty().trim()
                when {
                    ref.startsWith("https://") && !ref.substringBefore('?').lowercase().endsWith(".m3u8") && !ref.substringBefore('?').lowercase().endsWith(".mp4") ->
                        ref to s.name.orEmpty()
                    raw.startsWith("https://") && (raw.contains("/embed") || raw.contains("vidlink") || raw.contains("vidsrc") || raw.contains("vidrock")) ->
                        raw to s.name.orEmpty()
                    else -> null
                }
            }
            if (embedCandidate != null) {
                dev.nova.tv.player.embed.EmbedFallbackActivity.launch(
                    context = context,
                    embedUrl = embedCandidate.first,
                    title = request.title,
                    serverName = embedCandidate.second
                )
            }
        }
    }

    // Late sources join the failover queue only when they match this exact title + episode.
    val live = state.detail?.takeIf {
        it.meta.id == request.meta.id &&
            it.meta.type == request.meta.type &&
            it.season == request.season &&
            it.episode == request.episode
    }?.sources?.streams
    LaunchedEffect(request.token, live) {
        if (!live.isNullOrEmpty()) player.appendSources(live)
    }

    LaunchedEffect(request.token) {
        while (true) {
            delay(PROGRESS_EVERY_MS)
            if (player.session.value.started) {
                viewModel.saveProgress(request, player.resumePosition(), player.durationMs(), player.session.value.current)
            }
        }
    }

    val session by player.session.collectAsStateWithLifecycle()
    LaunchedEffect(session.ended) {
        if (session.ended) {
            viewModel.saveProgress(request, player.durationMs(), player.durationMs(), session.current)
            viewModel.onPlaybackEnded()
        }
    }

    DisposableEffect(request.token) {
        dev.nova.tv.data.repo.DiagTrace.log("PLAY", "host mount title=${request.title} token=${request.token}")
        onDispose {
            dev.nova.tv.data.repo.DiagTrace.log("PLAY", "host dispose -> release title=${request.title} token=${request.token}")
            if (player.session.value.started && !player.session.value.ended) {
                viewModel.saveProgress(request, player.resumePosition(), player.durationMs(), player.session.value.current)
            }
            player.release()
        }
    }

    surface(player, request.title)
}

private const val PROGRESS_EVERY_MS = 10_000L
```

### `test/java/dev/nova/tv/player/PlayFirstMetricsTest.kt`

NEW — JVM tests for cap enforcement, dedupe, episode reset, counter stability, metrics

```kotlin
package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The play-first harness caps work and records the four timestamps + request count. */
class PlayFirstMetricsTest {

    @Test
    fun `config caps candidates and concurrency to the stripped harness`() {
        assertEquals(6, PlayFirstConfig.MAX_CANDIDATES)
        assertTrue(PlayFirstConfig.CONCURRENCY in 6..8)
        assertEquals(6, PlayFirstConfig.MAX_BACKGROUND_FILL)
        assertTrue(PlayFirstConfig.BACKGROUND_CONCURRENCY < PlayFirstConfig.CONCURRENCY)
        assertTrue(PlayFirstConfig.FALLBACK_AFTER_MS >= 10_000L)
    }

    @Test
    fun `capQueue enforces the six candidate invariant at every queue boundary`() {
        val ten = (1..10).toList()
        assertEquals((1..6).toList(), PlayFirstConfig.capQueue(ten))
        assertEquals(ten, PlayFirstConfig.capQueue(ten, 10))
        assertEquals(emptyList<Int>(), PlayFirstConfig.capQueue(ten, 0))
    }

    @Test
    fun `appendCapped dedupes by url and never exceeds cap`() {
        val current = listOf("a", "b")
        val incoming = listOf("b", "c", "c", "d", "e", "f")
        val merged = PlayFirstConfig.appendCapped(current, incoming, { it })
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), merged)
        assertEquals(6, merged.size)
        assertEquals(merged, PlayFirstConfig.appendCapped(merged, listOf("g", "h"), { it }))
    }

    @Test
    fun `timestamps are monotonic and logged with actual http request count`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        assertEquals("play-first", PlayFirstMetrics.snapshot().mode)
        assertNull(PlayFirstMetrics.snapshot().candidateMs)
        assertNull(PlayFirstMetrics.snapshot().tapMs)
        assertNull(PlayFirstMetrics.snapshot().firstFrameMs)

        PlayFirstMetrics.onResolveStart(playFirst = true)
        repeat(4) { PlayFirstMetrics.addHttpRequest() }
        PlayFirstMetrics.onFirstCandidate(4)
        PlayFirstMetrics.onPlayTap()
        PlayFirstMetrics.onFirstFrame()
        PlayFirstMetrics.onFailover(index = 1, errorCode = -1)

        val s = PlayFirstMetrics.snapshot()
        assertEquals(4, s.requests)
        assertEquals(4, s.candidates)
        assertEquals(1, s.failovers)
        val c = s.candidateMs!!
        val t = s.tapMs!!
        val f = s.firstFrameMs!!
        assertTrue("candidate <= tap", c <= t)
        assertTrue("tap <= firstFrame", t <= f)
        assertTrue(s.logLine().contains("mode=play-first"))
        assertTrue(s.logLine().contains("requests=4"))
        assertTrue(s.screenLine().contains("firstFrame"))
    }

    @Test
    fun `a metadata re-resolve does not reset counters or keep a stale timestamp hidden`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.onFirstCandidate(3)
        val candidateBefore = PlayFirstMetrics.snapshot().candidateMs

        PlayFirstMetrics.onResolveStart(playFirst = true)
        assertEquals(2, PlayFirstMetrics.snapshot().requests)
        assertEquals(candidateBefore, PlayFirstMetrics.snapshot().candidateMs)
        assertEquals(3, PlayFirstMetrics.snapshot().candidates)
    }

    @Test
    fun `episode change resets metrics via CAS so timestamps are never inherited`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.onFirstCandidate(6)
        PlayFirstMetrics.onPlayTap()
        PlayFirstMetrics.onFirstFrame()
        assertTrue(PlayFirstMetrics.snapshot().firstFrameMs != null)

        // selectEpisode calls onDetailOpen again.
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        val fresh = PlayFirstMetrics.snapshot()
        assertEquals(0, fresh.requests)
        assertEquals(0, fresh.candidates)
        assertEquals(0, fresh.failovers)
        assertNull(fresh.candidateMs)
        assertNull(fresh.tapMs)
        assertNull(fresh.firstFrameMs)
    }

    @Test
    fun `reopening a title marks legacy mode and clears all counters`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.onFirstCandidate(6)
        PlayFirstMetrics.onDetailOpen(playFirst = false)
        val s = PlayFirstMetrics.snapshot()
        assertEquals("legacy", s.mode)
        assertEquals(0, s.requests)
        assertNull(s.candidateMs)
        assertNull(s.firstFrameMs)
    }
}
```

## 2. TV flavour UI (`tv` source set uses `src/main` screens)

### `main/java/dev/nova/tv/ui/screens/NovaDetail.kt`

MODIFIED — on-screen play-first metrics line on TV detail screen

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.nova.tv.finder.SourceEntry
import dev.nova.tv.finder.SourceEntryState
import dev.nova.tv.finder.stateCaption
import dev.nova.tv.data.model.Stream
import dev.nova.tv.ui.components.EpisodeCard
import dev.nova.tv.ui.components.FilterChip
import dev.nova.tv.ui.components.FocusableRow
import dev.nova.tv.ui.components.PrimaryButton
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.focus.PivotScroll
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaType

/**
 * A title's page.
 *
 * Sources are found in the background the moment it opens; the viewer sees
 * one Play button that becomes live as soon as anything playable is ranked.
 * The source list exists but stays behind a button, because most people
 * just want to press Play. Series get season chips and an episode row.
 */
@Composable
fun DetailScreen(state: NovaState, viewModel: NovaViewModel) {
    val detail = state.detail ?: return
    val title = detail.title
    val primary = remember(title.id) { FocusRequester() }
    val reduced = LocalReduceMotion.current

    LaunchedEffect(title.id) {
        withFrameNanos { }
        runCatching { primary.requestFocus() }
    }
    // The sheet held focus; when it closes, give it back to Play so the remote never goes dead.
    var sheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(detail.showSources) {
        if (sheetWasOpen && !detail.showSources) {
            withFrameNanos { }
            runCatching { primary.requestFocus() }
        }
        sheetWasOpen = detail.showSources
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background)
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false)
    ) {
        // Slow push-in on the backdrop: the page feels alive without moving anything you read.
        val zoom = if (reduced) 1f else {
            val t = rememberInfiniteTransition(label = "kenburns")
            val z by t.animateFloat(1f, 1.08f, infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Reverse), label = "zoom")
            z
        }
        val art = title.background ?: title.poster
        if (!art.isNullOrBlank()) {
            AsyncImage(
                model = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom }
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to NovaPalette.background, 0.45f to NovaPalette.background.copy(alpha = 0.82f), 0.85f to Color.Transparent)
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.45f to Color.Transparent, 1f to NovaPalette.background)
            )
        )

        Column(
            Modifier
                .fillMaxSize()
                .padding(start = NovaSpace.safeHorizontal + 24.dp, top = NovaSpace.safeVertical + 36.dp)
        ) {
            Column(Modifier.fillMaxWidth(0.55f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TitleArt(title, maxHeight = 120.dp)
                InfoLine(detail)
                val overview = detail.currentVideo?.overview?.takeIf { it.isNotBlank() } ?: title.description
                if (overview.isNotBlank()) {
                    Text(overview, style = NovaType.body.copy(color = NovaPalette.textPrimary.copy(alpha = 0.85f)), maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(26.dp))
            Actions(detail, viewModel, primary, state.finderLog.lastOrNull().orEmpty(), state.deadNativeCount)
            if (state.playFirst && state.playFirstMetrics.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(state.playFirstMetrics, style = NovaType.meta.copy(color = NovaPalette.accent), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(14.dp))
            dev.nova.addon.ui.AddonLaneDetailCard(
                title = title.name,
                imdbId = detail.streamId.ifBlank { title.id },
                isSeries = detail.isSeries,
                season = detail.season,
                episode = detail.episode
            )

            if (detail.isSeries && title.videos.isNotEmpty()) {
                Spacer(Modifier.weight(1f))
                Episodes(detail, viewModel)
                Spacer(Modifier.height(NovaSpace.safeVertical))
            }
        }

        AnimatedVisibility(
            visible = detail.showSources,
            enter = if (reduced) fadeIn(tween(0)) else slideInHorizontally(tween(260)) { it } + fadeIn(),
            exit = if (reduced) fadeOut(tween(0)) else slideOutHorizontally(tween(200)) { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            SourceSheet(
                titleName = title.name,
                isSeries = detail.isSeries,
                season = detail.season,
                episode = detail.episode,
                streams = detail.sources.streams,
                resolving = detail.resolving,
                fromDualAudio = detail.fromDualAudio,
                streamId = detail.streamId.ifBlank { title.id },
                viewModel = viewModel,
                entries = detail.sources.entries,
                latestActivity = state.finderLog.lastOrNull().orEmpty(),
                deadNativeCount = state.deadNativeCount
            )
        }
    }
}

@Composable
private fun InfoLine(detail: DetailState) {
    val title = detail.title
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (detail.isSeries) {
            Text("S${detail.season} E${detail.episode}", style = NovaType.body, color = NovaPalette.textPrimary)
            detail.currentVideo?.let { Text(it.label, style = NovaType.body, color = NovaPalette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (title.shortInfo.isNotBlank()) Text(title.shortInfo, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        detail.sources.streams.firstOrNull()?.quality?.takeIf { it.isNotBlank() }?.let { Badge(it) }
    }
}

@Composable
private fun Badge(text: String) {
    Text(
        text,
        style = NovaType.meta.copy(color = NovaPalette.textPrimary),
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(
    detail: DetailState,
    viewModel: NovaViewModel,
    primary: FocusRequester,
    latestActivity: String,
    deadNativeCount: Int
) {
    val streams = detail.sources.streams
    val ready = streams.isNotEmpty()
    val resume = detail.resume
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val label = when {
            ready && resume != null -> "Resume"
            ready -> "Play"
            detail.resolving -> "Finding sources" + dots()
            else -> "Not available yet"
        }
        PrimaryButton(
            label = label,
            icon = if (ready) Icons.Filled.PlayArrow else null,
            modifier = Modifier.focusRequester(primary)
        ) {
            if (ready) viewModel.play(0) else if (!detail.resolving) viewModel.retrySources()
        }
        if (ready && resume != null) SecondaryButton("From start") { viewModel.play(0, fromStart = true) }
        if (!ready && !detail.resolving) SecondaryButton("Try again", icon = Icons.Filled.Refresh, onClick = viewModel::retrySources)
        SecondaryButton(
            if (detail.inList) "Saved" else "My List",
            icon = if (detail.inList) Icons.Filled.Check else Icons.Filled.Add,
            onClick = viewModel::toggleMyList
        )
        SecondaryButton(
            if (streams.isNotEmpty()) "Sources (${streams.size})" else "Sources",
            onClick = viewModel::toggleSourcesSheet
        )
        SecondaryButton(
            if (detail.titleFinding) "Finding…" else "Refresh",
            icon = Icons.Filled.Search,
            onClick = { if (!detail.titleFinding) viewModel.runTitleFinder() }
        )
        if (ready) SecondaryButton("Download", onClick = viewModel::downloadBest)
    }
    val statusLine = when {
        detail.titleFinding && detail.findStatus.isNotBlank() -> detail.findStatus
        detail.resolving && latestActivity.isNotBlank() -> latestActivity
        detail.sources.entries.isNotEmpty() -> {
            val readyN = detail.sources.entries.count { it.state == SourceEntryState.READY }
            val checkingN = detail.sources.entries.count { it.state == SourceEntryState.RESOLVING }
            val listedN = detail.sources.entries.count { it.state == SourceEntryState.LISTED }
            val failedN = detail.sources.entries.count { it.state == SourceEntryState.FAILED || it.state == SourceEntryState.UNAVAILABLE }
            buildList {
                if (readyN > 0) add("$readyN ready")
                if (checkingN > 0) add("$checkingN checking")
                if (listedN > 0) add("$listedN listed")
                if (failedN > 0) add("$failedN failed")
                if (deadNativeCount > 0) add("$deadNativeCount paused")
            }.joinToString(" \u00b7 ")
        }
        latestActivity.isNotBlank() -> latestActivity
        else -> ""
    }
    if (statusLine.isNotBlank()) {
        Text(
            statusLine,
            style = NovaType.meta,
            color = if (detail.resolving || detail.titleFinding) NovaPalette.accent else NovaPalette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp)
        )
    }
    if (detail.aiFallbackLoading || detail.aiFallbackSuggestions.isNotEmpty() || (detail.aiFallbackMessage.isNotBlank() && !ready)) {
        Column(
            modifier = Modifier
                .padding(top = 10.dp)
                .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (detail.aiFallbackLoading) "AI probing backup servers\u2026"
                else detail.aiFallbackMessage.ifBlank { "AI backup ready" },
                style = NovaType.meta,
                color = NovaPalette.accent
            )
            detail.aiFallbackSuggestions.take(2).forEach { srv ->
                PrimaryButton(
                    label = "Play on ${srv.name}",
                    icon = Icons.Filled.PlayArrow
                ) {
                    viewModel.playAiSuggestion(srv)
                }
            }
        }
    }
    if (resume != null && ready) {
        Box(Modifier.padding(top = 12.dp).width(160.dp).height(3.dp).background(Color.White.copy(alpha = 0.2f))) {
            Box(Modifier.fillMaxWidth(resume.fraction.coerceIn(0.02f, 1f)).fillMaxHeight().background(NovaPalette.accent))
        }
    }
}

/** Three animated dots for the one thing that waits. */
@Composable
private fun dots(): String {
    if (LocalReduceMotion.current) return "…"
    val t = rememberInfiniteTransition(label = "dots")
    val n by t.animateFloat(0f, 3.99f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "n")
    return ".".repeat(n.toInt()).padEnd(3, ' ')
}

@Composable
private fun Episodes(detail: DetailState, viewModel: NovaViewModel) {
    val title = detail.title
    val seasons = title.seasons.filter { it > 0 }.ifEmpty { title.seasons }
    val episodes = title.episodes(detail.season)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (seasons.size > 1) {
            LazyRow(modifier = Modifier.arvioDpadFocusGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(seasons, key = { it }) { s ->
                    FilterChip("Season $s", selected = s == detail.season) { viewModel.selectSeason(s) }
                }
            }
        }
        PivotScroll(parentFraction = 0.02f) {
            LazyRow(
                modifier = Modifier.arvioDpadFocusGroup(),
                contentPadding = PaddingValues(end = 120.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(episodes, key = { "${it.season}:${it.episode}" }) { v ->
                    EpisodeCard(
                        number = v.episode,
                        name = v.label,
                        thumbnail = v.thumbnail,
                        selected = v.episode == detail.episode,
                        progress = if (v.episode == detail.episode) detail.resume?.fraction ?: 0f else 0f,
                        onClick = {
                            if (v.episode == detail.episode && detail.sources.streams.isNotEmpty()) viewModel.play(0)
                            else viewModel.selectEpisode(v.season, v.episode)
                        }
                    )
                }
            }
        }
    }
}

/** Every ranked source, split cleanly into side-by-side **Servers** and **Addons** lanes. */
@Composable
private fun SourceSheet(
    titleName: String,
    isSeries: Boolean,
    season: Int,
    episode: Int,
    streams: List<Stream>,
    resolving: Boolean,
    fromDualAudio: Boolean,
    streamId: String,
    viewModel: NovaViewModel,
    entries: List<SourceEntry> = emptyList(),
    latestActivity: String = "",
    deadNativeCount: Int = 0
) {
    // Side-by-side player lanes:
    //   "servers" -> server lane (plays in NovaPlayer)
    //   "addons"  -> isolated addon lane (plays in AddonPlayerActivity)
    var selectedLane by rememberSaveable(streamId, season, episode) { mutableStateOf("servers") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    val entryByUrl = remember(entries) {
        entries.mapNotNull { e -> e.stream?.url?.let { it to e } }.toMap()
    }
    val sections = remember(streams) {
        dev.nova.tv.finder.SourceCategories.sections(streams)
    }
    val listState = rememberLazyListState()
    LaunchedEffect(fromDualAudio, sections) {
        if (fromDualAudio) {
            var pos = 0
            for ((label, laneEntries) in sections) {
                if (label.contains("Dual Audio", ignoreCase = true)) {
                    listState.scrollToItem(pos)
                    break
                }
                pos += 1 + laneEntries.size
            }
        }
    }
    val firstIndex = sections.firstOrNull()?.second?.firstOrNull()?.first ?: -1
    Column(
        Modifier
            .width(560.dp)
            .fillMaxHeight()
            .background(NovaPalette.surface.copy(alpha = 0.98f))
            .padding(horizontal = 24.dp, vertical = NovaSpace.safeVertical)
            .focusGroup()
            // Modal: D-pad stays in the sheet until Close or Back closes it.
            .focusProperties { onExit = { cancelFocusChange() } }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sources", style = NovaType.sectionTitle)
            Spacer(Modifier.weight(1f))
            if (selectedLane == "servers" && !resolving && deadNativeCount > 0) {
                SecondaryButton("Restore ($deadNativeCount)") { viewModel.reviveAllDeadNative() }
            }
            if (selectedLane == "servers" && !resolving) {
                SecondaryButton("Refresh") { viewModel.sweepServers() }
            }
            // Always focusable so the remote can never get trapped while resolving (fixes §0.1 #5).
            SecondaryButton(
                "Close",
                modifier = if (firstIndex < 0 || selectedLane == "addons") Modifier.focusRequester(first) else Modifier,
                onClick = viewModel::toggleSourcesSheet
            )
        }
        Spacer(Modifier.height(12.dp))
        // Side-by-side lane tabs: Servers | Addons
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(
                label = if (streams.isNotEmpty()) "Servers (${streams.size})" else "Servers",
                selected = selectedLane == "servers",
                onClick = { selectedLane = "servers" }
            )
            FilterChip(
                label = "Addons",
                selected = selectedLane == "addons",
                onClick = { selectedLane = "addons" }
            )
        }
        Spacer(Modifier.height(12.dp))
        if (selectedLane == "addons") {
            LaunchedEffect(streamId, season, episode, streams) {
                dev.nova.addon.player.AddonServerBridge.registerServers(
                    titleKey = "$streamId:$season:$episode",
                    servers = streams.mapIndexed { idx, s ->
                        dev.nova.addon.player.AddonServerBridge.ServerOption(
                            index = idx,
                            label = s.label,
                            detail = "Server"
                        )
                    },
                    switchAction = { targetIdx, _ ->
                        viewModel.play(targetIdx)
                    }
                )
            }
            LazyColumn(
                modifier = Modifier.arvioDpadFocusGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "tv_addons_panel") {
                    dev.nova.addon.ui.AddonLaneSourcesPanel(
                        title = titleName,
                        imdbId = streamId,
                        isSeries = isSeries,
                        season = season,
                        episode = episode,
                        autoScan = true
                    )
                }
            }
            return@Column
        }
        val summary = remember(entries, streams) {
            val readyN = entries.count { it.state == SourceEntryState.READY }
            when {
                resolving && readyN > 0 -> "$readyN ready · checking more…"
                resolving -> "Checking servers…"
                readyN > 0 -> "$readyN ready"
                streams.isNotEmpty() -> "${streams.size} available"
                else -> ""
            }
        }
        if (summary.isNotBlank()) {
            Text(
                summary,
                style = NovaType.meta,
                color = if (resolving) NovaPalette.accent else NovaPalette.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(10.dp))
        }
        if (resolving && streams.isEmpty()) {
            Text("Checking servers" + dots(), style = NovaType.meta, color = NovaPalette.accent)
            Spacer(Modifier.height(10.dp))
        }
        if (!resolving && streams.isEmpty()) {
            Text(
                if (deadNativeCount > 0) {
                    "$deadNativeCount server(s) paused from earlier failures. Tap Restore or Refresh."
                } else {
                    "No server streams yet — switch to Addons or tap Refresh."
                },
                style = NovaType.meta, color = NovaPalette.textMuted,
                modifier = Modifier.padding(bottom = 10.dp)
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.arvioDpadFocusGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            sections.forEach { (sectionLabel, entries) ->
                item(key = "sec:$sectionLabel") {
                    Text(
                        "$sectionLabel (${entries.size})",
                        style = NovaType.meta,
                        color = NovaPalette.accent,
                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                    )
                }
                itemsIndexed(entries, key = { _, e -> "s${e.first}:${e.second.url.orEmpty()}" }) { _, entry ->
                    val i = entry.first
                    val stream = entry.second
                    val metaEntry = stream.url?.let { entryByUrl[it] }
                    val rowState = metaEntry?.state
                    val isFailed = rowState == SourceEntryState.FAILED || rowState == SourceEntryState.UNAVAILABLE
                    val isReady = rowState == SourceEntryState.READY
                    val isResolving = rowState == SourceEntryState.RESOLVING
                FocusableRow(
                    onClick = { viewModel.play(i) },
                    modifier = if (i == firstIndex) Modifier.focusRequester(first) else Modifier,
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isReady) Badge("Ready")
                            else if (isResolving) Badge("Checking")
                            else if (isFailed) Badge("Failed")
                            else Badge(dev.nova.tv.finder.SourceCategories.categoryOf(stream).badge)
                            if (dev.nova.tv.finder.DualAudio.hasEnglishPlusOther(stream)) Badge("Dual")
                            stream.quality.takeIf { it.isNotBlank() }?.let { Badge(it) }
                        }
                    }
                ) {
                    Column {
                        Text(
                            stream.sourceName.ifBlank { stream.name ?: "Source ${i + 1}" },
                            style = NovaType.body,
                            color = when {
                                isFailed -> NovaPalette.textMuted.copy(alpha = 0.6f)
                                isReady -> NovaPalette.textPrimary
                                else -> NovaPalette.textPrimary.copy(alpha = 0.85f)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val size = stream.sizeBytes.takeIf { it > 0 }?.let { dev.nova.tv.finder.FinderRules.formatSize(it) }
                        if (size != null) Text(size, style = NovaType.meta)
                        metaEntry?.stateCaption()?.let { caption ->
                            Text(
                                caption,
                                style = NovaType.meta,
                                color = when {
                                    isResolving -> NovaPalette.accent
                                    isFailed -> NovaPalette.textMuted.copy(alpha = 0.7f)
                                    else -> NovaPalette.textMuted
                                }
                            )
                        }
                    }
                }
                }

            }
                // §52 outcome rows: servers that answered without media
                // (the contract caveat) — visible, explained, retry via sweep.
                val infoEntries = entries.filter { it.stream == null }
                if (infoEntries.isNotEmpty()) {
                    item(key = "lane:outcomes") {
                        Text(
                            "Unavailable / failed",
                            style = NovaType.meta,
                            color = NovaPalette.accent,
                            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                        )
                    }
                    itemsIndexed(infoEntries, key = { idx, e -> "x:$idx:${e.refId}" }) { _, e ->
                        FocusableRow(onClick = { viewModel.sweepServers() }) {
                            Column {
                                Text(e.label, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(e.stateCaption() ?: e.state.name, style = NovaType.meta)
                            }
                        }
                    }
                }
        }
    }
}
```

### `main/java/dev/nova/tv/ui/screens/NovaSources.kt`

MODIFIED — TV Settings row for Play-first toggle

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.ui.components.AssistantCard
import dev.nova.tv.ui.components.FocusableRow
import dev.nova.tv.ui.components.PrimaryButton
import dev.nova.tv.ui.components.RegisterContentEntry
import dev.nova.tv.ui.components.focusColumnRow
import dev.nova.tv.ui.components.rememberFocusColumn
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.components.StatusDot
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.ui.theme.NovaType

/**
 * Sources: the three finders, the viewer's websites, and installed addons.
 * Everything works with no setup; this screen exists to switch things off
 * or add a favourite website.
 */
@Composable
fun SourcesScreen(state: NovaState, viewModel: NovaViewModel) {
    // The website sheet held focus; when it closes, hand focus back to its button.
    val addSite = remember { FocusRequester() }
    var sheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.addingWebsite) {
        if (sheetWasOpen && !state.addingWebsite) {
            withFrameNanos { }
            runCatching { addSite.requestFocus() }
        }
        sheetWasOpen = state.addingWebsite
    }
    // The rail hands focus to the first finder (see RegisterContentEntry), and the
    // screen takes focus on its own when the route is clicked in the rail.
    val firstRow = remember { FocusRequester() }
    RegisterContentEntry(firstRow)
    var activityOpen by rememberSaveable { mutableStateOf(false) }
    var nativeOpen by rememberSaveable { mutableStateOf(true) }
    var reposOpen by rememberSaveable { mutableStateOf(true) }
    var builtinOpen by rememberSaveable { mutableStateOf(false) }
    var builtinShowAll by rememberSaveable { mutableStateOf(false) }
    var addedOpen by rememberSaveable { mutableStateOf(true) }
    var diagOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.focusDiagnostics) {
        if (state.focusDiagnostics) {
            diagOpen = true
            viewModel.consumeDiagnosticsFocus()
        }
    }
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { viewModel.refreshCrashes() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstRow.requestFocus() }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().arvioDpadFocusGroup(),
            contentPadding = PaddingValues(start = ContentStart, end = NovaSpace.safeHorizontal, top = NovaSpace.safeVertical, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(NovaSpace.listGap)
        ) {
            item { Text("Sources", style = NovaType.display) }

            item { SectionHeader("Activity", state.finderLog.size, activityOpen) { activityOpen = !activityOpen } }
            if (activityOpen) {
                if (state.finderLog.isEmpty()) {
                    item { Text("Extraction and finder runs narrate here as they happen.", style = NovaType.meta) }
                } else {
                    item(key = "log:assistant") { AssistantCard(state.finderLog.last(), onAsk = { viewModel.openAssistant() }) }
                    val logRest = state.finderLog.dropLast(1).takeLast(5).reversed()
                    itemsIndexed(logRest, key = { i, _ -> "log:$i" }) { _, line ->
                        Text(line, style = NovaType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            item { SectionLabel("Paste a link") }
            item {
                Column {
                    PrimaryButton(
                        "Paste link\u2026",
                        modifier = Modifier.focusRequester(firstRow),
                        icon = Icons.Filled.Add,
                        onClick = viewModel::startPaste
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Paste a watch or embed link and Nova extracts its servers.",
                        style = NovaType.meta
                    )
                }
            }

            item { SectionHeader("Diagnostics", state.crashes.size, diagOpen) { diagOpen = !diagOpen } }
            if (diagOpen) {
                if (state.crashes.isEmpty()) {
                    item { Text("No crashes recorded. If the app dies, the trace is kept here for the next launch.", style = NovaType.meta) }
                } else {
                    val crash = state.crashes.first()
                    item(key = "crash:last") {
                        Column {
                            Text(crash.summary, style = NovaType.body)
                            Text(CrashLog.timeLabel(crash.atMs) + " \u00b7 thread " + crash.thread, style = NovaType.meta)
                            Spacer(Modifier.height(8.dp))
                            Text(crash.stackTrace, style = NovaType.meta, maxLines = 16, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(10.dp))
                            SecondaryButton("Copy crash log") {
                                clipboard.setText(AnnotatedString(CrashLog.fullText(state.crashes)))
                            }
                            if (state.crashes.size > 1) {
                                Spacer(Modifier.height(8.dp))
                                Text("${state.crashes.size - 1} older crash(es) kept below.", style = NovaType.meta)
                            }
                        }
                    }
                    items(state.crashes.drop(1), key = { "crash:${it.atMs}" }) { older ->
                        Text("${older.summary} \u00b7 ${CrashLog.timeLabel(older.atMs)}", style = NovaType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                item {
                    val liveTrace by DiagTrace.liveLines.collectAsStateWithLifecycle()
                    val liveTotal by DiagTrace.liveCount.collectAsStateWithLifecycle()
                    Column {
                        Text("Live trace · $liveTotal events (LIVE)", style = NovaType.body)
                        if (liveTrace.isEmpty()) {
                            Text("Waiting for live events… open any title, play, pause, or navigate.", style = NovaType.meta)
                        } else {
                            Text(liveTrace.takeLast(50).joinToString("\n"), style = NovaType.meta, maxLines = 28, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SecondaryButton("Copy full trace") {
                                    clipboard.setText(AnnotatedString(DiagTrace.lines().joinToString("\n")))
                                }
                                SecondaryButton("Clear") { DiagTrace.clear() }
                            }
                        }
                    }
                }
            }

            item { SectionHeader("Extensions", state.directRegistries.size, reposOpen) { reposOpen = !reposOpen } }
            if (reposOpen) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (state.poolProbeReport.running) {
                                "Checking sources…"
                            } else if (state.poolSize > 0) {
                                "${state.poolSize} sources available"
                            } else {
                                "Add an extension URL or tap Refresh to discover sources."
                            },
                            style = NovaType.meta
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryButton(
                                if (state.poolProbeReport.running) "Stop"
                                else "Check all (${state.poolSize})"
                            ) {
                                if (state.poolProbeReport.running) viewModel.cancelPoolProbe()
                                else viewModel.probeEntirePool()
                            }
                            SecondaryButton("Add URL") {
                                val pasted = clipboard.getText()?.text.orEmpty().trim()
                                if (pasted.isBlank()) {
                                    viewModel.toast("Copy a manifest URL first.")
                                } else {
                                    viewModel.addDirectRegistry(pasted)
                                }
                            }
                            SecondaryButton("Refresh") {
                                viewModel.refreshDirectRegistries()
                            }
                        }
                    }
                }
                if (state.directRegistries.isEmpty()) {
                    item {
                        Text(
                            "No external direct repos added yet — paste a manifest.json URL or tap Refresh & discover repos.",
                            style = NovaType.meta
                        )
                    }
                }
                itemsIndexed(state.directRegistries, key = { idx, reg -> "reg:$idx:${reg.id}" }) { _, reg ->
                    FocusableRow(
                        onClick = { viewModel.removeDirectRegistry(reg.id) },
                        trailing = { Text("Remove", style = NovaType.meta) }
                    ) {
                        Column {
                            Text(
                                "${reg.label} · ${reg.entryCount} entries",
                                style = NovaType.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (reg.lastError.isNotBlank()) "Error: ${reg.lastError}" else reg.url,
                                style = NovaType.meta,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            item { SectionHeader("Native servers", state.nativeProviders.size, nativeOpen) { nativeOpen = !nativeOpen } }
            if (state.deadNativeCount > 0) {
                item {
                    SecondaryButton("Restore paused servers (${state.deadNativeCount})") {
                        viewModel.reviveAllDeadNative()
                    }
                }
            }
            if (nativeOpen) {
                if (state.nativeProviders.isEmpty()) {
                    item {
                        Text(
                            if (state.deadNativeCount > 0) {
                                "${state.deadNativeCount} native server(s) are currently paused after repeated failures."
                            } else {
                                "No native servers are active right now."
                            },
                            style = NovaType.meta
                        )
                    }
                }
                items(state.nativeProviders, key = { "n:" + it.id }) { provider ->
                    FocusableRow(onClick = { viewModel.removeNativeProvider(provider.id) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                        Column {
                            Text(provider.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(provider.homeUrl, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            item { SectionHeader("Searchable sites", state.builtinWebsites.size, builtinOpen) { builtinOpen = !builtinOpen } }
            item { Text("No built-in site directory is bundled in this build. Add your own sites below to search by title + year + episode.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (builtinOpen) {
                item { Text("Only user-added sites are searched automatically.", style = NovaType.meta) }
                if (state.builtinWebsites.isEmpty()) {
                    item { Text("No built-in sites bundled — add a site under Added by you.", style = NovaType.meta) }
                }
                val builtinShown = if (builtinShowAll) state.builtinWebsites else state.builtinWebsites.take(25)
                itemsIndexed(builtinShown, key = { idx, site -> "b:$idx:${site.url}" }) { _, site ->
                    FocusableRow(onClick = { viewModel.removeBuiltinWebsite(site.url) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                        Column {
                            Text(site.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(site.url, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (state.builtinWebsites.size > 25) {
                    item {
                        FocusableRow(onClick = { builtinShowAll = !builtinShowAll }, trailing = { Text(if (builtinShowAll) "Show less" else "Show all ${state.builtinWebsites.size}", style = NovaType.meta) }) {
                            Text(if (builtinShowAll) "Show fewer sites" else "Show all sites", style = NovaType.body)
                        }
                    }
                }
            }

            item { SectionHeader("Added by you", state.websites.size + state.directSources.size, addedOpen) { addedOpen = !addedOpen } }
            item {
                val addonCtx = androidx.compose.ui.platform.LocalContext.current
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Manage Addons", icon = Icons.Filled.Add) {
                        dev.nova.addon.ui.AddonManagerActivity.launch(addonCtx)
                    }
                    SecondaryButton("Manage Servers") {
                        dev.nova.tv.ui.screens.ServersStoreActivity.launch(addonCtx)
                    }
                }
            }
            if (addedOpen) {
                item { SectionLabel("Your Websites (test & logs)") }
                item { PrimaryButton("Add website", icon = Icons.Filled.Add, modifier = Modifier.focusRequester(addSite), onClick = viewModel::startAddWebsite) }
                if (state.websites.isEmpty()) {
                    item { Text("Nothing added yet — add a website and Nova will run a 6-stage source test with exact pass/fail logs.", style = NovaType.meta) }
                }
                itemsIndexed(state.websites, key = { idx, site -> "w:$idx:${site.url}" }) { _, site ->
                    val report = state.websiteTestReports[site.url]
                    val testing = site.url in state.testingWebsites
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FocusableRow(
                            onClick = { viewModel.testWebsite(site.url) },
                            trailing = {
                                Text(
                                    when {
                                        testing -> "Testing…"
                                        report != null -> "${report.verdict.name} · Retest"
                                        else -> "Test"
                                    },
                                    style = NovaType.meta
                                )
                            }
                        ) {
                            Column {
                                Text(site.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    when {
                                        testing -> "Testing Reach → Classify → Search → Watch → Extract…"
                                        report != null -> "${report.platform.name} · ${report.summary}"
                                        else -> site.url
                                    },
                                    style = NovaType.meta,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (report != null && report.whyNotInPool.isNotBlank()) {
                            Text("Why: ${report.whyNotInPool}", style = NovaType.meta)
                        }
                        FocusableRow(onClick = { viewModel.removeWebsite(site.url) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                            Text("Remove ${site.name}", style = NovaType.meta)
                        }
                    }
                }
                if (state.directSources.isNotEmpty()) {
                    item { SectionLabel("Imported for titles") }
                    itemsIndexed(state.directSources, key = { idx, src -> "d:$idx:${src.titleKey}|${src.url}" }) { _, src ->
                        FocusableRow(onClick = { viewModel.removeDirectSource(src.titleKey, src.url) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                            Column {
                                Text(src.label, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(src.url, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

        }

        AnimatedVisibility(visible = state.addingWebsite, enter = fadeIn(), exit = fadeOut()) {
            AddWebsiteSheet(state, viewModel)
        }
        AnimatedVisibility(visible = state.showPaste, enter = fadeIn(), exit = fadeOut()) {
            PasteLinkSheet(state, viewModel)
        }
    }
}

@Composable
private fun AddWebsiteSheet(state: NovaState, viewModel: NovaViewModel) {
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstKey.requestFocus() }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.94f))
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.width(600.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Add website", style = NovaType.display)
            QueryField(state.websiteDraft.ifEmpty { "example.com" }, placeholder = state.websiteDraft.isEmpty())
            OnScreenKeyboard(
                layout = KeyboardLayout.URL,
                onKey = viewModel::typeWebsite,
                onBackspace = viewModel::backspaceWebsite,
                onClear = { repeat(state.websiteDraft.length) { viewModel.backspaceWebsite() } },
                firstKey = firstKey,
                extra = listOf(".com" to { ".com".forEach(viewModel::typeWebsite) })
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Save", onClick = viewModel::saveWebsite)
                SecondaryButton("Cancel", onClick = viewModel::cancelAddWebsite)
            }
        }
    }
}

/**
 * Paste-a-link sheet (TV twin of the mobile dialog): type or pick a URL,
 * extract its servers, then play one — the rest stay as failover sources.
 * Written to mirror [AddWebsiteSheet]; the ViewModel side (startPaste /
 * typePaste / backspacePaste / submitPaste / playPasted) was already
 * complete, only this composable was missing.
 */
@Composable
private fun PasteLinkSheet(state: NovaState, viewModel: NovaViewModel) {
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstKey.requestFocus() }
    }
    val error = state.pasteError
    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.94f))
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.width(600.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Paste a link", style = NovaType.display)
            QueryField(state.pasteDraft.ifEmpty { "https://…" }, placeholder = state.pasteDraft.isEmpty())
            when {
                state.pasting -> Text(
                    "Extracting servers…",
                    style = NovaType.meta,
                    color = NovaPalette.accent
                )
                state.pastedResults.isNotEmpty() -> {
                    Text(
                        "${state.pastedResults.size} server(s) found — pick one to play",
                        style = NovaType.meta,
                        color = NovaPalette.accent
                    )
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 264.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(state.pastedResults, key = { index, _ -> index }) { index, media ->
                            FocusableRow(
                                onClick = { viewModel.playPasted(index) },
                                trailing = { Text("Play", style = NovaType.meta, color = NovaPalette.accent) }
                            ) {
                                // Host label, never the raw (signed, tokenised) URL.
                                Text(
                                    runCatching { java.net.URL(media.url).host }.getOrDefault("").ifBlank { "server" },
                                    style = NovaType.body,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                else -> {
                    if (error != null) {
                        Text(error, style = NovaType.meta, color = NovaPalette.accent)
                    }
                    OnScreenKeyboard(
                        layout = KeyboardLayout.URL,
                        onKey = viewModel::typePaste,
                        onBackspace = viewModel::backspacePaste,
                        onClear = { repeat(state.pasteDraft.length) { viewModel.backspacePaste() } },
                        firstKey = firstKey,
                        extra = listOf(
                            "https://" to { "https://".forEach(viewModel::typePaste) },
                            ".com" to { ".com".forEach(viewModel::typePaste) }
                        )
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Find servers", onClick = viewModel::submitPaste)
                SecondaryButton("Cancel", onClick = viewModel::cancelPaste)
            }
        }
    }
}

/** Settings: only what a viewer would actually change. */
@Composable
fun SettingsScreen(state: NovaState, viewModel: NovaViewModel) {
    // Eleven rows, wired in order: Up/Down always move exactly one row and the
    // rail's Right lands on Autoplay rather than the row level with its icon.
    val rows = rememberFocusColumn(SETTINGS_ROWS)
    RegisterContentEntry(rows.first())
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { rows.first().requestFocus() }
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = ContentStart, end = NovaSpace.safeHorizontal, top = NovaSpace.safeVertical, bottom = NovaSpace.safeVertical)
            .arvioDpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(NovaSpace.listGap)
    ) {
        Text("Settings", style = NovaType.display)
        Spacer(Modifier.height(NovaSpace.rowGap - NovaSpace.listGap))
        FocusableRow(
            onClick = viewModel::toggleAutoplay,
            modifier = Modifier.focusColumnRow(0, rows),
            trailing = { Toggle(state.autoplayNext) }
        ) { Text("Autoplay next episode", style = NovaType.body) }
        FocusableRow(
            onClick = { viewModel.setReduceMotion(!state.reduceMotion) },
            modifier = Modifier.focusColumnRow(1, rows),
            trailing = { Toggle(state.reduceMotion) }
        ) { Text("Reduce motion", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cyclePreload,
            modifier = Modifier.focusColumnRow(2, rows),
            trailing = { Text(state.preload.label, style = NovaType.meta) }
        ) { Text("Anti-buffering", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleQuality,
            modifier = Modifier.focusColumnRow(3, rows),
            trailing = { Text(if (state.preferredQuality == "auto") "Best available" else state.preferredQuality, style = NovaType.meta) }
        ) { Text("Video quality", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleQualityCeiling,
            modifier = Modifier.focusColumnRow(4, rows),
            trailing = { Text(state.qualityCeiling, style = NovaType.meta) }
        ) { Text("Quality ceiling", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleDns,
            modifier = Modifier.focusColumnRow(5, rows),
            trailing = { Text(state.dns.label, style = NovaType.meta) }
        ) { Text("DNS", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::togglePreferEnglishAudio,
            modifier = Modifier.focusColumnRow(6, rows),
            trailing = { Toggle(state.preferEnglishAudio) }
        ) { Text("Prefer English audio", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::clearHistory,
            modifier = Modifier.focusColumnRow(7, rows)
        ) { Text("Clear watch history", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::refresh,
            modifier = Modifier.focusColumnRow(8, rows),
            trailing = { Text("Nova ${BuildConfig.VERSION_NAME}", style = NovaType.meta) }
        ) { Text("Reload catalogue", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::showDiagnostics,
            modifier = Modifier.focusColumnRow(9, rows),
            trailing = { Text(if (state.crashes.isEmpty()) "None" else "${state.crashes.size} kept", style = NovaType.meta) }
        ) { Text("Crash reports", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::togglePlayFirst,
            modifier = Modifier.focusColumnRow(10, rows),
            trailing = { Toggle(state.playFirst) }
        ) { Text("Play-first (fast start)", style = NovaType.body) }
    }
}

private const val SETTINGS_ROWS = 11

@Composable
private fun SectionHeader(title: String, count: Int? = null, open: Boolean, onToggle: () -> Unit) {
    FocusableRow(onClick = onToggle, trailing = { Text(if (open) "\u25be" else "\u25b8", style = NovaType.meta) }) {
        Text(title + if (count != null) " \u00b7 $count" else "", style = NovaType.sectionTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = NovaType.sectionTitle, modifier = Modifier.padding(top = 26.dp, bottom = 4.dp))
}

/** A switch drawn to match the rest of the app. */
@Composable
internal fun Toggle(on: Boolean) {
    Box(
        Modifier
            .width(52.dp)
            .height(30.dp)
            .background(if (on) NovaPalette.accent else NovaPalette.surfaceHigh, RoundedCornerShape(50))
            .padding(4.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(Modifier.size(22.dp).background(NovaPalette.textPrimary, RoundedCornerShape(50)))
    }
}
```

## 3. Mobile flavour UI (`src/mobile`)

### `mobile/java/dev/nova/tv/mobile/MobileDetail.kt`

MODIFIED — on-screen play-first metrics line on mobile detail screen

```kotlin
package dev.nova.tv.mobile

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.Video
import dev.nova.tv.finder.DualAudio
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.SourceEntry
import dev.nova.tv.finder.SourceEntryState
import dev.nova.tv.finder.stateCaption
import dev.nova.tv.ui.screens.DetailState
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette

/**
 * A title's page. Sources are found in the background from the moment it
 * opens; Play goes live as soon as one is ranked. The full list is one tap
 * away in a bottom sheet for anyone who wants to choose.
 */
@Composable
fun MobileDetail(state: NovaState, viewModel: NovaViewModel) {
    val detail = state.detail ?: return
    val title = detail.title
    val reduced = LocalReduceMotion.current
    val headerHeight = (LocalConfiguration.current.screenHeightDp * 0.48f).dp.coerceIn(260.dp, 460.dp)

    Box(Modifier.fillMaxSize().background(NovaPalette.background)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "header") {
                Box(Modifier.fillMaxWidth().height(headerHeight)) {
                    val zoom = if (reduced) 1f else {
                        val t = rememberInfiniteTransition(label = "kenburns")
                        val z by t.animateFloat(1f, 1.07f, infiniteRepeatable(tween(22_000, easing = LinearEasing), RepeatMode.Reverse), label = "zoom")
                        z
                    }
                    val art = title.background ?: title.poster
                    if (!art.isNullOrBlank()) {
                        AsyncImage(
                            model = art,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom }
                        )
                    }
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(0f to NovaPalette.background.copy(alpha = 0.55f), 0.25f to Color.Transparent, 0.6f to Color.Transparent, 1f to NovaPalette.background)
                        )
                    )
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = ScreenPadding)) {
                        if (!title.logo.isNullOrBlank()) {
                            AsyncImage(
                                model = title.logo,
                                contentDescription = title.name,
                                contentScale = ContentScale.Fit,
                                alignment = Alignment.BottomStart,
                                modifier = Modifier.fillMaxWidth(0.7f).height(90.dp)
                            )
                        } else {
                            Text(title.name, style = MType.hero, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            item(key = "info") { InfoLine(detail) }
            item(key = "actions") { Actions(detail, viewModel, state.finderLog.lastOrNull().orEmpty(), state.deadNativeCount, state.playFirst, state.playFirstMetrics) }
            item(key = "overview") { Overview(detail) }
            if (detail.isSeries && title.videos.isNotEmpty()) {
                item(key = "seasons") { Seasons(detail, viewModel) }
                items(title.episodes(detail.season), key = { "ep:${it.season}:${it.episode}" }) { v ->
                    EpisodeRow(v, detail, viewModel)
                }
            }
        }

        IconButton(
            onClick = viewModel::closeTitle,
            colors = IconButtonDefaults.iconButtonColors(containerColor = NovaPalette.background.copy(alpha = 0.55f)),
            modifier = Modifier.statusBarsPadding().padding(8.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }

        if (detail.showSources) {
            SourcesSheet(
                titleName = title.name,
                isSeries = detail.isSeries,
                season = detail.season,
                episode = detail.episode,
                streams = detail.sources.streams,
                resolving = detail.resolving,
                fromDualAudio = detail.fromDualAudio,
                streamId = detail.streamId.ifBlank { title.id },
                viewModel = viewModel,
                entries = detail.sources.entries,
                latestActivity = state.finderLog.lastOrNull().orEmpty(),
                deadNativeCount = state.deadNativeCount
            )
        }
    }
}

@Composable
private fun InfoLine(detail: DetailState) {
    val title = detail.title
    Row(
        Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (title.rating > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFFFC94D), modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("%.1f".format(title.rating), style = MType.label)
            }
        }
        if (title.shortInfo.isNotBlank()) Text(title.shortInfo, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        detail.sources.streams.firstOrNull()?.quality?.takeIf { it.isNotBlank() }?.let { Badge(it) }
        if (detail.sources.streams.any { DualAudio.hasEnglishPlusOther(it) }) Badge("Dual", accent = true)
    }
}

@Composable
private fun Actions(
    detail: DetailState,
    viewModel: NovaViewModel,
    latestActivity: String,
    deadNativeCount: Int,
    playFirst: Boolean,
    playFirstMetrics: String
) {
    val streams = detail.sources.streams
    val ready = streams.isNotEmpty()
    val resume = detail.resume
    Column(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val label = when {
            ready && resume != null -> "Resume"
            ready && detail.isSeries -> "Play  S${detail.season} E${detail.episode}"
            ready -> "Play"
            detail.resolving -> "Finding sources"
            else -> "Not available yet"
        }
        Button(
            onClick = { if (ready) viewModel.play(0) else if (!detail.resolving) viewModel.retrySources() },
            enabled = ready || !detail.resolving,
            colors = ButtonDefaults.buttonColors(
                containerColor = NovaPalette.textPrimary,
                contentColor = NovaPalette.background,
                disabledContainerColor = NovaPalette.surfaceHigh,
                disabledContentColor = NovaPalette.textPrimary
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            when {
                ready -> Icon(Icons.Filled.PlayArrow, contentDescription = null)
                detail.resolving -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                else -> Icon(Icons.Filled.Refresh, contentDescription = null)
            }
            Spacer(Modifier.width(8.dp))
            Text(if (!ready && !detail.resolving) "Try again" else label, style = MType.section.copy(color = if (ready || !detail.resolving) NovaPalette.background else NovaPalette.textPrimary))
        }
        if (resume != null && ready) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).height(3.dp).background(Color.White.copy(alpha = 0.18f), RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxWidth(resume.fraction.coerceIn(0.02f, 1f)).fillMaxHeight().background(NovaPalette.accent, RoundedCornerShape(2.dp)))
                }
                TextButton(onClick = { viewModel.play(0, fromStart = true) }) { Text("From start", style = MType.label) }
            }
        }
        // Four clean, balanced action columns — zero vertical letter wrapping on 360dp phones.
        val sourceCount = detail.sources.streams.size
        Row(
            Modifier.fillMaxWidth().padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ActionIcon(
                label = if (detail.inList) "Saved" else "My List",
                icon = if (detail.inList) Icons.Filled.Check else Icons.Filled.Add,
                modifier = Modifier.weight(1f),
                onClick = viewModel::toggleMyList
            )
            ActionIcon(
                label = if (sourceCount > 0) "Sources ($sourceCount)" else "Sources",
                icon = Icons.AutoMirrored.Filled.List,
                modifier = Modifier.weight(1f),
                onClick = viewModel::toggleSourcesSheet
            )
            ActionIcon(
                label = "Download",
                icon = Icons.Filled.Download,
                modifier = Modifier.weight(1f),
                onClick = viewModel::downloadBest
            )
            ActionIcon(
                label = if (detail.titleFinding) "Finding…" else "Refresh",
                icon = Icons.Filled.Refresh,
                modifier = Modifier.weight(1f),
                onClick = { if (!detail.titleFinding) viewModel.runTitleFinder() }
            )
        }
        if (playFirst && playFirstMetrics.isNotBlank()) {
            Text(playFirstMetrics, style = MType.label.copy(color = NovaPalette.accent), maxLines = 2)
        }
        val statusLine = when {
            detail.titleFinding -> "Searching for more sources…"
            detail.resolving && streams.isEmpty() -> "Finding streams…"
            else -> ""
        }
        if (detail.aiFallbackLoading || detail.aiFallbackSuggestions.isNotEmpty() || (detail.aiFallbackMessage.isNotBlank() && streams.isEmpty())) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (detail.aiFallbackLoading) "AI probing backup pool\u2026"
                    else detail.aiFallbackMessage.ifBlank { "AI backup ready" },
                    style = MType.meta.copy(color = NovaPalette.accent)
                )
                detail.aiFallbackSuggestions.take(3).forEach { srv ->
                    Button(
                        onClick = { viewModel.playAiSuggestion(srv) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = NovaPalette.accent, contentColor = Color.Black),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play on ${srv.name}", style = MType.label)
                    }
                }
            }
        }
        if (statusLine.isNotBlank()) {
            Text(
                statusLine,
                style = MType.meta.copy(
                    color = if (detail.resolving || detail.titleFinding) NovaPalette.accent else NovaPalette.textMuted
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

@Composable
private fun ActionIcon(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp), tint = NovaPalette.textPrimary)
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MType.label.copy(color = NovaPalette.textMuted),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun Overview(detail: DetailState) {
    val text = detail.currentVideo?.overview?.takeIf { it.isNotBlank() } ?: detail.title.description
    if (text.isBlank()) return
    var expanded by remember(detail.streamId) { mutableStateOf(false) }
    Text(
        text,
        style = MType.body.copy(color = NovaPalette.textPrimary.copy(alpha = 0.86f)),
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
            .padding(horizontal = ScreenPadding, vertical = 12.dp)
    )
}

@Composable
private fun Seasons(detail: DetailState, viewModel: NovaViewModel) {
    val regular = detail.title.seasons.filter { it > 0 }.sorted()
    val specials = detail.title.seasons.filter { it == 0 }
    val seasons = (regular + specials).ifEmpty { detail.title.seasons }
    if (seasons.size <= 1) {
        Text("Episodes", style = MType.section, modifier = Modifier.padding(start = ScreenPadding, top = 14.dp, bottom = 6.dp))
        return
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = ScreenPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
    ) {
        items(seasons, key = { it }) { s ->
            FilterChip(
                selected = s == detail.season,
                onClick = { viewModel.selectSeason(s) },
                label = { Text(if (s == 0) "Specials" else "Season $s", style = MType.label.copy(color = Color.Unspecified)) },
                shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = NovaPalette.textPrimary,
                    selectedLabelColor = NovaPalette.background
                )
            )
        }
    }
}

@Composable
private fun EpisodeRow(v: Video, detail: DetailState, viewModel: NovaViewModel) {
    val selected = v.episode == detail.episode && v.season == detail.season
    Row(
        Modifier
            .fillMaxWidth()
            .clickable {
                if (selected && detail.sources.streams.isNotEmpty()) viewModel.play(0)
                else viewModel.selectEpisode(v.season, v.episode)
            }
            .background(if (selected) NovaPalette.surface else Color.Transparent)
            .padding(horizontal = ScreenPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.width(132.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(NovaPalette.surfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            if (!v.thumbnail.isNullOrBlank()) {
                AsyncImage(model = v.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (selected) {
                Box(Modifier.size(34.dp).background(NovaPalette.background.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
                    if (detail.sources.streams.isEmpty() && detail.resolving) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.textPrimary)
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Play", modifier = Modifier.size(20.dp))
                    }
                }
            }
            val progress = if (selected) detail.resume?.fraction ?: 0f else 0f
            if (progress > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.2f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.03f, 1f)).fillMaxHeight().background(NovaPalette.accent))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${v.episode}.  ${v.label}",
                style = MType.body.copy(color = if (selected) NovaPalette.textPrimary else NovaPalette.textPrimary.copy(alpha = 0.9f)),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            v.overview?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(2.dp))
                Text(it, style = MType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Every ranked source, best first. Tap one to play it; the rest stay as failover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesSheet(
    titleName: String,
    isSeries: Boolean,
    season: Int,
    episode: Int,
    streams: List<Stream>,
    resolving: Boolean,
    fromDualAudio: Boolean,
    streamId: String,
    viewModel: NovaViewModel,
    entries: List<SourceEntry> = emptyList(),
    latestActivity: String = "",
    deadNativeCount: Int = 0
) {
    // Side-by-side player lanes:
    //   "servers" -> main server pipeline (plays in NovaPlayer)
    //   "addons"  -> isolated addon pipeline (plays in AddonPlayerActivity)
    var selectedLane by rememberSaveable(streamId, season, episode) { mutableStateOf("servers") }
    val entryByUrl = remember(entries) {
        entries.mapNotNull { e -> e.stream?.url?.let { it to e } }.toMap()
    }
    val sections = remember(streams) {
        dev.nova.tv.finder.SourceCategories.sections(streams)
    }
    val listState = rememberLazyListState()
    LaunchedEffect(fromDualAudio, sections) {
        if (fromDualAudio) {
            var pos = 0
            for ((label, laneEntries) in sections) {
                if (label.contains("Dual Audio", ignoreCase = true)) {
                    listState.scrollToItem(pos)
                    break
                }
                pos += 1 + laneEntries.size
            }
        }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(sheet) { runCatching { sheet.expand() } }
    ModalBottomSheet(
        onDismissRequest = viewModel::toggleSourcesSheet,
        sheetState = sheet,
        containerColor = NovaPalette.surface
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Sources", style = MType.title, modifier = Modifier.weight(1f))
            if (selectedLane == "servers") {
                if (!resolving && deadNativeCount > 0) {
                    TextButton(onClick = viewModel::reviveAllDeadNative) {
                        Text("Restore ($deadNativeCount)", style = MType.label, maxLines = 1, softWrap = false)
                    }
                }
                if (!resolving) {
                    FilledTonalButton(onClick = viewModel::sweepServers) {
                        Text("Refresh", style = MType.label, maxLines = 1, softWrap = false)
                    }
                } else {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                }
            }
        }
        // Side-by-side lane selector: Servers (NovaPlayer) | Addons (AddonPlayerActivity).
        val detailCtx = LocalContext.current
        val novaApp = remember(detailCtx) { detailCtx.applicationContext as dev.nova.tv.NovaApplication }
        val addonHarv = remember(novaApp) { dev.nova.addon.AddonContinuousHarvester.shared(novaApp.addonManagerStore) }
        val srvHarv = novaApp.serverHarvester
        val addonH by addonHarv.state.collectAsState()
        val srvH by srvHarv.state.collectAsState()
        val bothRunning = addonH.running || srvH.running
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = { dev.nova.tv.ui.screens.ServersStoreActivity.launch(detailCtx) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("Servers Shop", style = MType.label, maxLines = 1, softWrap = false)
            }
            FilledTonalButton(
                onClick = { dev.nova.addon.ui.AddonManagerActivity.launch(detailCtx) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("Addons Shop", style = MType.label, maxLines = 1, softWrap = false)
            }
            Button(
                onClick = {
                    if (bothRunning) {
                        addonHarv.stop()
                        srvHarv.stop()
                    } else {
                        addonHarv.start()
                        srvHarv.start()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (bothRunning) NovaPalette.accentSecondary else NovaPalette.accent
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    if (bothRunning) "Stop (+${srvH.admitted}S/+${addonH.admitted}A)" else "Scrape All",
                    style = MType.label.copy(color = Color.White),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .background(NovaPalette.surfaceHigh, RoundedCornerShape(12.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val serversSelected = selectedLane == "servers"
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (serversSelected) NovaPalette.accent else Color.Transparent)
                    .clickable { selectedLane = "servers" }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (streams.isNotEmpty()) "Servers (${streams.size})" else "Servers",
                    style = MType.label.copy(color = if (serversSelected) Color.White else NovaPalette.textMuted),
                    maxLines = 1,
                    softWrap = false
                )
            }
            val addonsSelected = selectedLane == "addons"
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (addonsSelected) NovaPalette.accentSecondary else Color.Transparent)
                    .clickable { selectedLane = "addons" }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Addons",
                    style = MType.label.copy(color = if (addonsSelected) Color.White else NovaPalette.textMuted),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        if (selectedLane == "addons") {
            LaunchedEffect(streamId, season, episode, streams) {
                dev.nova.addon.player.AddonServerBridge.registerServers(
                    titleKey = "$streamId:$season:$episode",
                    servers = streams.mapIndexed { idx, s ->
                        dev.nova.addon.player.AddonServerBridge.ServerOption(
                            index = idx,
                            label = s.label,
                            detail = "Server"
                        )
                    },
                    switchAction = { targetIdx, _ ->
                        viewModel.play(targetIdx)
                    }
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            ) {
                item(key = "addons_panel") {
                    dev.nova.addon.ui.AddonLaneSourcesPanel(
                        title = titleName,
                        imdbId = streamId,
                        isSeries = isSeries,
                        season = season,
                        episode = episode,
                        autoScan = true
                    )
                }
            }
            return@ModalBottomSheet
        }

        val summary = remember(entries, streams) {
            val readyN = entries.count { it.state == SourceEntryState.READY }
            when {
                resolving && readyN > 0 -> "$readyN ready · checking more…"
                resolving -> "Checking servers…"
                readyN > 0 -> "$readyN ready"
                streams.isNotEmpty() -> "${streams.size} available"
                else -> ""
            }
        }
        if (summary.isNotBlank()) {
            Text(
                summary,
                style = MType.meta.copy(color = if (resolving) NovaPalette.accent else NovaPalette.textMuted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
        }
        if (streams.isEmpty()) {
            EmptyNote(
                when {
                    resolving -> "Checking servers…"
                    deadNativeCount > 0 -> "$deadNativeCount server(s) paused — tap Restore or Refresh"
                    else -> "No server streams yet — try Addons or tap Refresh"
                }
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                sections.forEach { (sectionLabel, entries) ->
                    item(key = "sec:$sectionLabel") {
                        Text(
                            "$sectionLabel (${entries.size})",
                            style = MType.meta.copy(color = NovaPalette.accent),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                        )
                    }
                    itemsIndexed(entries, key = { idx, e -> "s${e.first}:$idx:${e.second.url.orEmpty()}" }) { _, entry ->
                        val i = entry.first
                        val stream = entry.second
                        val metaEntry = stream.url?.let { entryByUrl[it] }
                        val rowState = metaEntry?.state
                        val isFailed = rowState == SourceEntryState.FAILED || rowState == SourceEntryState.UNAVAILABLE
                        val isReady = rowState == SourceEntryState.READY
                        val isResolving = rowState == SourceEntryState.RESOLVING
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.play(i) }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stream.sourceName.ifBlank { stream.name?.lineSequence()?.firstOrNull() ?: "Source ${i + 1}" },
                                style = MType.body.copy(
                                    color = when {
                                        isFailed -> NovaPalette.textMuted.copy(alpha = 0.6f)
                                        isReady -> NovaPalette.textPrimary
                                        else -> NovaPalette.textPrimary.copy(alpha = 0.85f)
                                    }
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            stream.sizeBytes.takeIf { it > 0 }?.let { Text(FinderRules.formatSize(it), style = MType.meta) }
                            metaEntry?.stateCaption()?.let { caption ->
                                Text(
                                    caption,
                                    style = MType.meta.copy(
                                        color = when {
                                            isResolving -> NovaPalette.accent
                                            isFailed -> NovaPalette.textMuted.copy(alpha = 0.7f)
                                            else -> NovaPalette.textMuted
                                        }
                                    )
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (isReady) Badge("Ready", accent = true)
                            else if (isResolving) Badge("Checking", accent = true)
                            else if (isFailed) Badge("Failed")
                            else if (i == 0) Badge("Best", accent = true)
                            if (!isReady && !isResolving && !isFailed) {
                                Badge(dev.nova.tv.finder.SourceCategories.categoryOf(stream).badge)
                            }
                            if (DualAudio.hasEnglishPlusOther(stream)) Badge("Dual")
                            stream.quality.takeIf { it.isNotBlank() }?.let { Badge(it) }
                        }
                    }
                    if (i < streams.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Color.White.copy(alpha = 0.06f))
                    }
                }
                // §52 outcome rows: servers that answered without media
                // (the contract caveat) — visible, explained, retry via sweep.
                val infoEntries = entries.filter { it.stream == null }
                if (infoEntries.isNotEmpty()) {
                    item(key = "lane:outcomes") {
                        Text(
                            "Unavailable / failed",
                            style = MType.meta.copy(color = NovaPalette.accent),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                        )
                    }
                    itemsIndexed(infoEntries, key = { idx, e -> "x:$idx:${e.refId}" }) { _, e ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.sweepServers() }
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(e.label, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(e.stateCaption() ?: e.state.name, style = MType.meta)
                            }
                        }
                    }
                }
            }
        }
    }
}
```

### `mobile/java/dev/nova/tv/mobile/MobileSources.kt`

MODIFIED — mobile Settings row for Play-first toggle

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.ui.theme.NovaPalette

/** The More tab: the pages that do not need a tab of their own. */
@Composable
fun MoreScreen(onOpen: (Route) -> Unit, onDownloads: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 12.dp)) {
        Text("NOVA", style = MType.wordmark, modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp))
        MoreRow("Downloads", Icons.Filled.Download, onDownloads)
        MoreRow("My List", Icons.Filled.Favorite) { onOpen(Route.MY_LIST) }
        MoreRow("Dual Audio", Icons.Filled.Language) { onOpen(Route.DUAL_AUDIO) }
        MoreRow("Sources & Addons", Icons.Filled.Extension) { onOpen(Route.SOURCES) }
        MoreRow("Settings", Icons.Filled.Settings) { onOpen(Route.SETTINGS) }
    }
}

@Composable
private fun MoreRow(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = ScreenPadding, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = NovaPalette.textMuted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MType.body, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = NovaPalette.textMuted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MobileSources(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { viewModel.refreshCrashes() }
    var activityOpen by rememberSaveable { mutableStateOf(false) }
    var reposOpen by rememberSaveable { mutableStateOf(true) }
    var nativeOpen by rememberSaveable { mutableStateOf(true) }
    var builtinOpen by rememberSaveable { mutableStateOf(false) }
    var builtinShowAll by rememberSaveable { mutableStateOf(false) }
    var addedOpen by rememberSaveable { mutableStateOf(true) }
    var diagOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.focusDiagnostics) {
        if (state.focusDiagnostics) {
            diagOpen = true
            viewModel.consumeDiagnosticsFocus()
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Sources", onBack = onBack)
        LazyColumn(
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = 4.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Primary user actions first: Addons & Paste link (clean, zero engineering wall).
            item {
                val addonCtx = androidx.compose.ui.platform.LocalContext.current
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { dev.nova.addon.ui.AddonManagerActivity.launch(addonCtx) },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = NovaPalette.accentSecondary,
                            contentColor = androidx.compose.ui.graphics.Color.White
                        )
                    ) {
                        Icon(Icons.Filled.Extension, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Manage Addons", style = MType.label, maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = { dev.nova.tv.ui.screens.ServersStoreActivity.launch(addonCtx) },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = NovaPalette.accent,
                            contentColor = androidx.compose.ui.graphics.Color.White
                        )
                    ) {
                        Icon(Icons.Filled.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Manage Servers", style = MType.label, maxLines = 1, softWrap = false)
                    }
                    Button(onClick = viewModel::startPaste) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add a link", style = MType.label, maxLines = 1, softWrap = false)
                    }
                }
            }
            item {
                Text(
                    "Manage addons, extensions, and custom websites in one place.",
                    style = MType.meta,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            item { SectionHeader("Extensions", state.directRegistries.size, reposOpen) { reposOpen = !reposOpen } }
            if (reposOpen) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (state.poolProbeReport.running) {
                                "Checking sources…"
                            } else if (state.poolSize > 0) {
                                "${state.poolSize} sources available"
                            } else {
                                "Add an extension URL or tap Refresh to discover sources."
                            },
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        // FlowRow so buttons never crush into vertical letters like "Re / fre / sh".
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = {
                                if (state.poolProbeReport.running) viewModel.cancelPoolProbe()
                                else viewModel.probeEntirePool()
                            }) {
                                Text(
                                    if (state.poolProbeReport.running) "Stop"
                                    else "Check all (${state.poolSize})",
                                    style = MType.label,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Button(onClick = {
                                val pasted = clipboard.getText()?.text.orEmpty().trim()
                                if (pasted.isBlank()) {
                                    viewModel.toast("Copy a manifest URL first.")
                                } else {
                                    viewModel.addDirectRegistry(pasted)
                                }
                            }) {
                                Text("Add URL", style = MType.label, maxLines = 1, softWrap = false)
                            }
                            FilledTonalButton(onClick = viewModel::refreshDirectRegistries) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Refresh", style = MType.label, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
                if (state.directRegistries.isEmpty()) {
                    item {
                        Text(
                            "No extensions added yet.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                itemsIndexed(state.directRegistries, key = { idx, reg -> "reg:$idx:${reg.id}" }) { _, reg ->
                    ItemRow(
                        "${reg.label} · ${reg.entryCount} entries",
                        if (reg.lastError.isNotBlank()) "Error: ${reg.lastError}" else reg.url
                    ) { viewModel.removeDirectRegistry(reg.id) }
                }
            }

            item { SectionHeader("Servers", state.nativeProviders.size, nativeOpen) { nativeOpen = !nativeOpen } }
            if (state.deadNativeCount > 0) {
                item {
                    Button(onClick = viewModel::reviveAllDeadNative) {
                        Text("Restore paused servers (${state.deadNativeCount})", style = MType.label, maxLines = 1, softWrap = false)
                    }
                }
            }
            if (nativeOpen) {
                if (state.nativeProviders.isEmpty()) {
                    item {
                        Text(
                            if (state.deadNativeCount > 0) {
                                "${state.deadNativeCount} server(s) paused after failures."
                            } else {
                                "No active servers right now."
                            },
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                items(state.nativeProviders, key = { "n:" + it.id }) { provider ->
                    ItemRow(provider.name, provider.homeUrl) { viewModel.removeNativeProvider(provider.id) }
                }
            }

            item { SectionHeader("Your websites", state.websites.size + state.directSources.size, addedOpen) { addedOpen = !addedOpen } }
            if (addedOpen) {
                item {
                    Button(onClick = viewModel::startAddWebsite) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add website", style = MType.label, maxLines = 1, softWrap = false)
                    }
                }
                if (state.websites.isEmpty()) {
                    item {
                        Text(
                            "Add a website URL to search and test it automatically.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                itemsIndexed(state.websites, key = { idx, site -> "w:$idx:${site.url}" }) { _, site ->
                    val report = state.websiteTestReports[site.url]
                    val testing = site.url in state.testingWebsites
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ItemRow(
                            title = if (report != null) "${site.name}  [${report.verdict.name}]" else site.name,
                            subtitle = when {
                                testing -> "Testing…"
                                report != null -> report.summary
                                else -> site.url
                            }
                        ) { viewModel.removeWebsite(site.url) }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        ) {
                            TextButton(
                                onClick = { viewModel.testWebsite(site.url) },
                                enabled = !testing
                            ) {
                                Text(if (testing) "Testing…" else if (report == null) "Test" else "Retest")
                            }
                            if (report != null && report.whyNotInPool.isNotBlank()) {
                                Text(
                                    report.whyNotInPool,
                                    style = MType.meta,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        if (report != null && report.stages.isNotEmpty()) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                report.stages.forEach { st ->
                                    Text(
                                        "${if (st.ok) "✓" else "✗"} ${st.stage}: ${st.detail}",
                                        style = MType.meta
                                    )
                                }
                            }
                        }
                    }
                }
                if (state.directSources.isNotEmpty()) {
                    item { Section("Saved links") }
                    itemsIndexed(state.directSources, key = { idx, src -> "d:$idx:${src.titleKey}|${src.url}" }) { _, src ->
                        ItemRow(src.label, src.url) { viewModel.removeDirectSource(src.titleKey, src.url) }
                    }
                }
            }

            // Advanced / troubleshooting sections live cleanly at the bottom, collapsed by default.
            item { SectionHeader("Activity", state.finderLog.size, activityOpen) { activityOpen = !activityOpen } }
            if (activityOpen) {
                if (state.finderLog.isEmpty()) {
                    item {
                        Text(
                            "Recent search activity appears here.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    val logRest = state.finderLog.takeLast(6).reversed()
                    itemsIndexed(logRest, key = { i, _ -> "log:$i" }) { _, line ->
                        Text(
                            line.replace("Timed out waiting for 30000 ms", "Timed out")
                                .replace("Timed out waiting for 15000 ms", "Timed out"),
                            style = MType.meta,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            item { SectionHeader("Diagnostics", state.crashes.size, diagOpen) { diagOpen = !diagOpen } }
            if (diagOpen) {
                if (state.crashes.isEmpty()) {
                    item { Text("No crashes recorded.", style = MType.meta, modifier = Modifier.padding(horizontal = 4.dp)) }
                } else {
                    val crash = state.crashes.first()
                    item(key = "crash:last") {
                        Column(Modifier.padding(horizontal = 4.dp)) {
                            Text(crash.summary, style = MType.body)
                            Text(CrashLog.timeLabel(crash.atMs) + " \u00b7 thread " + crash.thread, style = MType.meta)
                            Spacer(Modifier.height(8.dp))
                            Text(crash.stackTrace, style = MType.meta, maxLines = 12, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { clipboard.setText(AnnotatedString(CrashLog.fullText(state.crashes))) }) { Text("Copy crash log") }
                            if (state.crashes.size > 1) {
                                Spacer(Modifier.height(6.dp))
                                Text("${state.crashes.size - 1} older crash(es) kept below.", style = MType.meta)
                            }
                        }
                    }
                    items(state.crashes.drop(1), key = { "crash:${it.atMs}" }) { older ->
                        Text("${older.summary} \u00b7 ${CrashLog.timeLabel(older.atMs)}", style = MType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                    }
                }
                item {
                    val liveTrace by DiagTrace.liveLines.collectAsStateWithLifecycle()
                    val liveTotal by DiagTrace.liveCount.collectAsStateWithLifecycle()
                    Column(Modifier.padding(horizontal = 4.dp)) {
                        Text("Live trace · $liveTotal events", style = MType.body)
                        if (liveTrace.isEmpty()) {
                            Text("Waiting for events…", style = MType.meta)
                        } else {
                            Text(liveTrace.takeLast(50).joinToString("\n"), style = MType.meta, maxLines = 28, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { clipboard.setText(AnnotatedString(DiagTrace.lines().joinToString("\n"))) }) { Text("Copy trace") }
                                TextButton(onClick = { DiagTrace.clear() }) { Text("Clear") }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.padding(bottom = 24.dp)) }
        }
    }

    if (state.addingWebsite) {
        AlertDialog(
            onDismissRequest = viewModel::cancelAddWebsite,
            title = { Text("Add website", style = MType.title) },
            text = {
                OutlinedTextField(
                    value = state.websiteDraft,
                    onValueChange = viewModel::setWebsiteDraft,
                    singleLine = true,
                    placeholder = { Text("example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::saveWebsite, enabled = state.websiteDraft.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelAddWebsite) { Text("Cancel") } },
            containerColor = NovaPalette.surface
        )
    }

    if (state.showPaste) {
        AlertDialog(
            onDismissRequest = viewModel::cancelPaste,
            title = { Text("Paste a link", style = MType.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.pasteDraft,
                        onValueChange = viewModel::setPasteDraft,
                        singleLine = true,
                        placeholder = { Text("https://… watch or embed page") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth()
                    )
                    when {
                        state.pasting -> Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                            Text("Extracting servers…", style = MType.meta)
                        }
                        state.pasteError != null -> Text(state.pasteError, style = MType.meta)
                        state.pastedResults.isNotEmpty() -> {
                            Text("${state.pastedResults.size} server(s) found — tap to play", style = MType.meta)
                            LazyColumn(
                                Modifier.height(260.dp).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.pastedResults.size) { index ->
                                    val media = state.pastedResults[index]
                                    SettingRow(
                                        runCatching { java.net.URL(media.url).host }.getOrDefault("").ifBlank { "server" },
                                        onClick = { viewModel.playPasted(index) }
                                    ) {
                                        Text("Play", style = MType.meta.copy(color = NovaPalette.accent))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::submitPaste,
                    enabled = state.pasteDraft.isNotBlank() && !state.pasting
                ) { Text("Find servers") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelPaste) { Text("Close") } },
            containerColor = NovaPalette.surface
        )
    }
}

@Composable
fun MobileSettings(
    state: NovaState,
    viewModel: NovaViewModel,
    onBack: () -> Unit,
    onShowDiagnostics: () -> Unit = { viewModel.showDiagnostics() }
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", onBack = onBack)
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding, vertical = 8.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingRow("Autoplay next episode", onClick = viewModel::toggleAutoplay) { NovaSwitch(state.autoplayNext) { viewModel.toggleAutoplay() } }
            SettingRow("Reduce motion", onClick = { viewModel.setReduceMotion(!state.reduceMotion) }) {
                NovaSwitch(state.reduceMotion) { viewModel.setReduceMotion(it) }
            }
            SettingRow("Video quality", onClick = viewModel::cycleQuality) { Text(if (state.preferredQuality == "auto") "Best available" else state.preferredQuality, style = MType.meta) }
            SettingRow("Quality ceiling", onClick = viewModel::cycleQualityCeiling) { Text(state.qualityCeiling, style = MType.meta) }
            SettingRow("Anti-buffering", onClick = viewModel::cyclePreload) { Text(state.preload.label, style = MType.meta) }
            SettingRow("DNS", onClick = viewModel::cycleDns) { Text(state.dns.label, style = MType.meta) }
            SettingRow("Prefer English audio", onClick = viewModel::togglePreferEnglishAudio) {
                NovaSwitch(state.preferEnglishAudio) { viewModel.togglePreferEnglishAudio() }
            }
            SettingRow("Play-first (fast start)", onClick = viewModel::togglePlayFirst) {
                NovaSwitch(state.playFirst) { viewModel.togglePlayFirst() }
            }
            SettingRow("Clear watch history", onClick = viewModel::clearHistory) {}
            SettingRow("Reload catalogue", onClick = viewModel::refresh) { Text("Nova ${BuildConfig.VERSION_NAME}", style = MType.meta) }
            SettingRow("Crash reports", onClick = onShowDiagnostics) {
                Text(if (state.crashes.isEmpty()) "None" else "${state.crashes.size} kept", style = MType.meta)
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String, count: Int? = null, open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(top = 18.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text + if (count != null) " \u00b7 $count" else "", style = MType.section, modifier = Modifier.weight(1f))
        Icon(
            if (open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = NovaPalette.textMuted
        )
    }
}

@Composable
private fun Section(text: String) {
    Text(text, style = MType.section, modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
}

@Composable
private fun SettingRow(label: String, onClick: (() -> Unit)?, trailing: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(NovaPalette.surface, RoundedCornerShape(14.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

@Composable
private fun ItemRow(title: String, subtitle: String, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(NovaPalette.surface, RoundedCornerShape(14.dp)).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, contentDescription = "Remove $title", tint = NovaPalette.textMuted) }
    }
}

@Composable
private fun NovaSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(checkedTrackColor = NovaPalette.accent, checkedThumbColor = NovaPalette.textPrimary)
    )
}
```
