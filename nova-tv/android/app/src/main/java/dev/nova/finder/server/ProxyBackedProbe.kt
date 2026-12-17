package dev.nova.finder.server

class ProxyBackedProbe(private val proxy: ReplayProxy) {

    /** True only when the proxied playlist and its first child both survive. */
    fun run(c: RawCandidate): Boolean {
        val root = proxy.ticket(c)
        val playlist = Http.head(root, emptyMap(), 4_096)
        if (!playlist.trimStart().startsWith("#EXTM3U")) return false
        val child = playlist.lines()
            .map { it.trim() }
            .firstOrNull { it.startsWith("http") && it.contains("/s/") } ?: return false
        val seg = Http.head(child, emptyMap(), 1_024)
        return seg.isNotEmpty() && !seg.trimStart().startsWith("<")
    }
}
