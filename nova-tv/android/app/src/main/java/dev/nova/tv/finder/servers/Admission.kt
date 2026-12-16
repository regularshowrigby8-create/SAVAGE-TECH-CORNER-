package dev.nova.tv.finder.servers

import dev.nova.tv.data.remote.UrlSafety
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Offline candidate admission. Search/index adapters are not candidate sites. */
object Admission {
    private val assetExtension = Regex(
        """\.(png|jpe?g|gif|webp|svg|ico|bmp|css|js|mjs|woff2?|ttf|txt|xml|map|pdf|zip|apk|m3u8|mpd|mp4|mkv|webm)$"""
    )
    private val assetSegment = Regex("""/(logo|icon|favicon|badge|sprite|static|assets|img|images|fonts?|css|js)(/|\.|$)""")

    /** These are excluded as discovered sites, not as HTTP/media destinations. */
    private val infrastructure = setOf(
        "google.com", "gstatic.com", "googleapis.com", "googleusercontent.com",
        "googletagmanager.com", "google-analytics.com", "doubleclick.net",
        "netflix.com", "nflxext.com", "nflxso.net", "nflximg.net", "nflxvideo.net",
        "amazon.com", "amazonaws.com", "cloudfront.net", "facebook.com", "fbcdn.net",
        "twitter.com", "x.com", "instagram.com", "youtube.com", "ytimg.com",
        "imgur.com", "files.catbox.moe", "redditmedia.com", "redd.it", "reddit.com",
        "postimg.cc", "raw.githubusercontent.com", "github.com", "cdn.jsdelivr.net",
        "unpkg.com", "gravatar.com", "cloudflare.com", "w3.org", "schema.org"
    )
    private val perHost = ConcurrentHashMap<String, Int>()
    private const val MAX_PER_HOST = 3

    fun key(raw: String): String? = hostKey(hostOf(raw))

    fun matchesDomain(host: String, domain: String): Boolean =
        host == domain || host.endsWith(".$domain")

    /** null means worth verification; no DNS lookup or socket occurs here. */
    fun classify(raw: String): Outcome? {
        val url = candidateUrl(raw) ?: return Outcome.NOT_A_SITE
        val parsed = UrlSafety.parse(url) ?: return Outcome.NOT_A_SITE
        val host = parsed.host.lowercase(Locale.ROOT).trimEnd('.')
        if (infrastructure.any { matchesDomain(host, it) }) return Outcome.STATIC_ASSET
        val path = parsed.path.orEmpty().lowercase(Locale.ROOT)
        if (assetExtension.containsMatchIn(path) || assetSegment.containsMatchIn(path)) {
            return Outcome.STATIC_ASSET
        }
        val depth = path.split('/').count { it.isNotEmpty() }
        // A configured addon may legitimately have a deeper manifest path.
        if (depth > 3 && !path.endsWith("/manifest.json")) return Outcome.BAD_PATH
        return null
    }

    fun claim(url: String): Outcome? {
        val host = key(url) ?: return Outcome.NOT_A_SITE
        val count = perHost.merge(host, 1, Int::plus) ?: 1
        return if (count > MAX_PER_HOST) Outcome.DUPLICATE_HOST else null
    }

    /** Called only while the owning finder round is serialized. */
    fun reset() = perHost.clear()
}
