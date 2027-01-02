package dev.nova.finder.addon

class BaseGate {

    data class Verdict(val pass: Boolean, val reason: String = "")

    private val asset = Regex("\\.(png|jpe?g|gif|svg|css|js|map)(\\?|$)")

    fun check(base: String): Verdict {
        val b = base.trim()
        if (!b.startsWith("https://") && !b.startsWith("http://")) return Verdict(false, "scheme")
        if (asset.containsMatchIn(b)) return Verdict(false, "asset")
        val host = b.substringAfter("://").substringBefore('/').lowercase()
        if (!host.contains('.')) return Verdict(false, "host")
        // Hosted Stremio instances use nested subdomains (e.g.
        // addon.foo.bar.example.com); 4+ dots is normal, not a bad host.
        if (host.count { it == '.' } > 6) return Verdict(false, "host")
        if (b.length > 300) return Verdict(false, "long")
        return Verdict(true)
    }
}
