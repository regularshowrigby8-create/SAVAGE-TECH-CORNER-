package dev.nova.tv.finder.mesh.systems

import dev.nova.tv.finder.TitleRequest
import dev.nova.tv.finder.mesh.DynamicGate
import dev.nova.tv.finder.mesh.MeshCandidate
import dev.nova.tv.finder.mesh.MeshSink
import dev.nova.tv.finder.mesh.SourceSystem
import dev.nova.tv.finder.mesh.SystemId
import dev.nova.tv.finder.mesh.Tier
import org.json.JSONObject
import java.net.URLEncoder

/**
 * S30 — LibriVox / public-domain audio (catalogue API, then the book's feed).
 *
 * Mechanic: the LibriVox catalogue API answers by title, and the book's RSS
 * feed carries one enclosure per chapter. Public domain by definition (all
 * LibriVox recordings are), so this is the only system that can serve an
 * audiobook the viewer already owns elsewhere in their head.
 *
 * Only used when the title is not a series episode: chapter-level mapping from
 * a novel to an episode is a guess, and guesses are how the old lanes produced
 * `probe-dead` on 200s.
 */
class LibriVoxSystem : SourceSystem {
    override val id = SystemId("S30-librivox")
    override val tier = Tier.BACKGROUND
    override val weight = 1

    override fun supports(request: TitleRequest): Boolean =
        request.meta.name.isNotBlank() && request.season == 0 && request.episode == 0

    override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) {
        val title = URLEncoder.encode(request.meta.name, "UTF-8")
        val body = gate.fetch(
            "https://librivox.org/api/feed/audiobooks/?title=%5E$title&format=json&limit=3&extended=1",
            cap = 300_000
        ) ?: return
        sink.checked(id)
        val books = runCatching { JSONObject(body).optJSONArray("books") }.getOrNull() ?: return
        for (i in 0 until books.length().coerceAtMost(2)) {
            val book = books.optJSONObject(i) ?: continue
            val rss = book.optString("url_rss")
            if (rss.isBlank()) continue
            val feed = gate.fetch(rss, cap = 400_000) ?: continue
            sink.checked(id)
            val enclosures = Regex("""<enclosure[^>]+url="([^"]+)"""")
                .findAll(feed)
                .map { it.groupValues[1] }
                .filter { it.startsWith("http") }
                .distinct()
                .take(3)
                .toList()
            if (enclosures.isEmpty()) continue
            val titleText = book.optString("title").ifBlank { request.meta.name }
            sink.emit(
                id,
                enclosures.mapIndexed { idx, url ->
                    MeshCandidate(
                        url = url,
                        system = id,
                        familyKey = "librivox.org",
                        label = "LibriVox · $titleText" + if (idx == 0) "" else " ch.${idx + 1}",
                        qualityHint = book.optString("totaltime")
                    )
                }
            )
            return
        }
    }
}
