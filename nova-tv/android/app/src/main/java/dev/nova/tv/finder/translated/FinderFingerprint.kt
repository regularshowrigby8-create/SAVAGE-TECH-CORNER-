package dev.nova.tv.finder.translated

import kotlin.random.Random

/**
 * Request headers used by discovery fetches.
 *
 * User-Agent, language and client-hint values are selected once per finder
 * session. Forwarded-IP headers are intentionally not fabricated: they do not
 * change the peer address and can be trusted only from an authorized proxy.
 */
class FinderFingerprint(
    private val uas: List<String> = UAS_SERVER,
    private val langs: List<String> = LANGS_SERVER,
    private val timezones: List<String> = TZ_SERVER,
    private val random: Random = Random.Default
) {
    var ua: String = ""
        private set
    var lang: String = ""
        private set
    var tz: String = ""
        private set
    var chrome: String? = null
        private set

    init {
        chooseHeaders()
    }

    private fun chooseHeaders() {
        ua = uas.random(random)
        lang = langs.random(random)
        tz = timezones.random(random)
        val m = Regex("(?:Chrome|Edg)/(\\d+)").find(ua)
        chrome = if (m != null && "Firefox" !in ua) m.groupValues[1] else null
    }

    /**
     * servers.py `Fingerprint.headers`: full document header set with a
     * matching referer / origin.
     */
    fun headersDocument(url: String, referer: String?): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = ua
        h["Accept"] = "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8"
        h["Accept-Language"] = lang
        h["Accept-Encoding"] = "gzip, deflate, br"
        h["Referer"] = referer ?: FinderHelpers.originOf(url) + "/"
        h["Origin"] = FinderHelpers.originOf(url)
        h["DNT"] = "1"
        h["Upgrade-Insecure-Requests"] = "1"
        h["Sec-Fetch-Dest"] = "document"
        h["Sec-Fetch-Mode"] = "navigate"
        h["Sec-Fetch-User"] = "?1"
        h["Sec-Fetch-Site"] = if (referer != null && FinderHelpers.hostOf(referer) == FinderHelpers.hostOf(url)) "same-origin" else "cross-site"
        h["Priority"] = "u=0, i"
        h["Connection"] = "keep-alive"
        chrome?.let { c ->
            h["sec-ch-ua"] = "\"Chromium\";v=\"$c\", \"Google Chrome\";v=\"$c\", \"Not?A_Brand\";v=\"24\""
            h["sec-ch-ua-mobile"] = if ("Mobile" in ua) "?1" else "?0"
            h["sec-ch-ua-platform"] = when {
                "Android" in ua -> "\"Android\""
                "iPhone" in ua -> "\"iOS\""
                else -> "\"Windows\""
            }
        }
        return h
    }

    /**
     * addons.py `Fingerprint.headers`: CORS-shaped header set matching the
     * rotated identity.
     */
    fun headersCors(url: String, referer: String?): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = ua
        h["Accept"] = "application/json,text/html;q=0.9,*/*;q=0.8"
        h["Accept-Language"] = lang
        h["Accept-Encoding"] = "gzip, deflate, br"
        h["Referer"] = referer ?: FinderHelpers.originOf(url) + "/"
        h["Origin"] = FinderHelpers.originOf(url)
        h["DNT"] = "1"
        h["Sec-Fetch-Dest"] = "empty"
        h["Sec-Fetch-Mode"] = "cors"
        h["Sec-Fetch-Site"] = "cross-site"
        chrome?.let { c ->
            h["sec-ch-ua"] = "\"Chromium\";v=\"$c\", \"Google Chrome\";v=\"$c\", \"Not?A_Brand\";v=\"24\""
            h["sec-ch-ua-mobile"] = if ("Mobile" in ua) "?1" else "?0"
            h["sec-ch-ua-platform"] = when {
                "Android" in ua -> "\"Android\""
                "iPhone" in ua -> "\"iOS\""
                else -> "\"Windows\""
            }
        }
        return h
    }

    companion object {
        /** servers.py `UAS` (10 entries). */
        val UAS_SERVER = listOf(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0",
            "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        )

        /** addons.py `UAS` (7 entries). */
        val UAS_ADDON = listOf(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15",
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1"
        )

        /** servers.py `LANGS`. */
        val LANGS_SERVER = listOf(
            "en-US,en;q=0.9",
            "en-GB,en;q=0.8",
            "en-US,en;q=0.9,es;q=0.6",
            "de-DE,de;q=0.9,en;q=0.8"
        )

        /** addons.py `LANGS`. */
        val LANGS_ADDON = listOf(
            "en-US,en;q=0.9",
            "en-GB,en;q=0.8",
            "en-US,en;q=0.9,de;q=0.5"
        )

        /** servers.py `TZ`. */
        val TZ_SERVER = listOf("America/New_York", "Europe/London", "Europe/Berlin", "Asia/Tokyo", "America/Los_Angeles")
    }
}
