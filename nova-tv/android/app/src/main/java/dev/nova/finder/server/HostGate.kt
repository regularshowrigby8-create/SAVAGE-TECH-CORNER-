package dev.nova.finder.server

class HostGate {

    data class Verdict(val pass: Boolean, val reason: String = "")

    fun admit(host: String): Verdict = score(host)

    fun parked(host: String): Boolean = runCatching {
        val body = Http.get("https://$host/", maxBody = 16 * 1024).body.lowercase()
        listOf("domain for sale", "buy this domain", "sedo", "afternic", "parkingcrew", "hugedomains")
            .any(body::contains)
    }.getOrDefault(true)

    private val assetPath = Regex("\\.(png|jpe?g|gif|webp|svg|ico|css|js|woff2?|ttf|map|json|jpg)(\\?|$)")
    private val subHostJunk = Regex(
        "^([a-z0-9-]+\\.)*(cdn|cdn\\d|static|assets?|img|images?|media|js|css|fonts?|ads?|analytics|" +
        "tracker|pixel|stats?|api|beacon|player-cdn|streamtape-cdn)\\."
    )
    private val knownJunk = setOf(
        "google.com", "gstatic.com", "googleapis.com", "cloudflare.com", "jsdelivr.net",
        "imgur.com", "redditmedia.com", "redd.it", "twitter.com", "x.com", "facebook.com",
        "disqus.com", "gravatar.com", "youtube.com", "ytimg.com", "ggpht.com", "wikimedia.org",
    )
    private val badTld = setOf("gov", "edu", "mil", "int", "arpa", "local", "lan", "test")
    private val softTld = setOf("com", "net", "org", "info", "biz", "co", "io", "app", "site")

    fun score(host: String): Verdict {
        val h = host.lowercase().trim().removePrefix("www.")
        if (h.isBlank() || !h.contains('.')) return Verdict(false, "shape")
        if (assetPath.containsMatchIn(h)) return Verdict(false, "asset")
        if (knownJunk.any { h == it || h.endsWith(".$it") }) return Verdict(false, "junk")
        if (subHostJunk.containsMatchIn(h)) return Verdict(false, "junk")
        val tld = h.substringAfterLast('.')
        if (tld in badTld) return Verdict(false, "tld")
        if (tld.length < 2) return Verdict(false, "shape")
        if (tld in softTld && h.count { it == '.' } > 2) return Verdict(false, "shape")
        return Verdict(true)
    }
}
