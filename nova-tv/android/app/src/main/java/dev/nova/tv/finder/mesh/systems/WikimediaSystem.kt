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
 * S26 — Wikimedia Commons (`action=query` + `generator=search` over file pages).
 *
 * Mechanic: MediaWiki search restricted to video file types, then the
 * `imageinfo` derivative ladder. Freely licensed only — Commons rejects
 * anything else at upload time, so this system cannot produce a grey source.
 */
class WikimediaSystem : SourceSystem {
    override val id = SystemId("S26-commons")
    override val tier = Tier.PRIMARY
    override val weight = 2

    override fun supports(request: TitleRequest): Boolean = request.meta.name.isNotBlank()

    override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) {
        val term = URLEncoder.encode(request.meta.name, "UTF-8")
        val base = "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search" +
            "&gsrsearch=" + URLEncoder.encode("filetype:video $term", "UTF-8") +
            "&gsrnamespace=6&gsrlimit=6&prop=imageinfo&iiprop=url%7Cmime%7Csize"
        val body = gate.fetch(base, cap = 300_000) ?: return
        sink.checked(id)
        val pages = runCatching { JSONObject(body).getJSONObject("query").getJSONObject("pages") }.getOrNull() ?: return
        val out = ArrayList<MeshCandidate>()
        for (key in pages.keys()) {
            val page = pages.optJSONObject(key) ?: continue
            val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            val url = info.optString("url")
            val mime = info.optString("mime")
            if (url.isBlank() || !mime.startsWith("video/")) continue
            out += MeshCandidate(
                url = url,
                system = id,
                familyKey = "wikimedia.org",
                label = "Wikimedia · " + page.optString("title").removePrefix("File:"),
                qualityHint = info.optString("size")
            )
        }
        sink.emit(id, out.take(5))
    }
}
