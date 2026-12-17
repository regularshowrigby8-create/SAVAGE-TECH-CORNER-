package dev.nova.finder.server

/** Rebuilds a rotted URL from the page's own id and the brand's own history. */
class SiblingSwap(private val history: HostHistory, private val gate: HostGate) {

    fun candidates(page: String): List<String> {
        val u = runCatching { java.net.URI(page) }.getOrNull() ?: return emptyList()
        val host = u.host ?: return emptyList()
        val id = idOf(u) ?: return emptyList()
        val label = host.split('.').let { it[it.size - 2] }
        val out = mutableListOf<String>()

        for (tpl in PATH_TEMPLATES) out += "https://$host$tpl".replace("{id}", id)
        for (alt in history.hostsFor(label).take(6)) out += "https://$alt${currentPath(u, id)}"
        for (tld in history.tldsFor(label).take(4)) out += "https://$label.$tld${currentPath(u, id)}"

        return out.distinct().filter { gate.admit(java.net.URI(it).host.orEmpty()).pass }.take(12)
    }

    private fun idOf(u: java.net.URI): String? {
        u.query?.split('&')?.firstOrNull { it.startsWith("v=") }?.let { return it.removePrefix("v=") }
        return u.path.trimEnd('/').substringAfterLast('/').takeIf { it.length in 4..64 }
    }

    private fun currentPath(u: java.net.URI, id: String): String =
        (u.path.ifBlank { "/" }) + "?v=$id"

    private companion object {
        val PATH_TEMPLATES = listOf(
            "/embed/{id}", "/e/{id}", "/v/{id}", "/watch/{id}", "/video/{id}", "/watch?v={id}",
        )
    }
}
