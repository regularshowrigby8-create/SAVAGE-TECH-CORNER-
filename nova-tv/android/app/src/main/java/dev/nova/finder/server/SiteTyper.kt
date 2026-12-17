package dev.nova.finder.server

import java.net.URI

class SiteTyper {

    data class Typed(val label: String, val watchUrls: List<String>)

    private val watchPath = Regex(
        "/(watch|movie|tv|series?|serie|episode|ep|embed|play|player|stream|video|anime|film|ver|v)/",
        RegexOption.IGNORE_CASE,
    )
    private val watchWords = Regex(
        "(watch|stream|full (movie|episode)|sub|dub|episode \\d+|season \\d+|player)",
        RegexOption.IGNORE_CASE,
    )
    private val linkHref = Regex("""href\s*=\s*["']([^"'#]+)["']""", RegexOption.IGNORE_CASE)

    fun classify(host: String, transport: Transport): Typed {
        val base = "https://$host/"
        val html = transport.text(base) ?: return Typed("site.unknown", emptyList())
        val lower = html.lowercase()

        val homeIsWatch = watchWords.containsMatchIn(lower.take(4_000)) && !watchPath.containsMatchIn(base)

        val links = linkHref.findAll(html).mapNotNull { m ->
            val raw = m.groupValues[1].trim()
            when {
                raw.startsWith("http") && runCatching { URI(raw).host }.getOrNull()?.removePrefix("www.") == host -> raw
                raw.startsWith("/") -> "https://$host$raw"
                else -> null
            }
        }.filter { watchPath.containsMatchIn(it) }.distinct().take(6).toList()

        if (links.isNotEmpty()) return Typed("site.catalog", links.take(3))

        val guesses = listOf("/watch", "/movies", "/tv", "/trending", "/home")
            .map { "https://$host$it" }
            .filter { (transport.code(it) ?: 0) in 200..299 }

        return when {
            homeIsWatch -> Typed("site.watch", listOf(base))
            guesses.isNotEmpty() -> Typed("site.catalog", guesses.take(3))
            else -> Typed("site.watch", listOf(base))
        }
    }
}
