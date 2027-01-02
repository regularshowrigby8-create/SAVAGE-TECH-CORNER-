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
 * S27 — PeerTube federated search (Sepia index, then the hosting instance).
 *
 * Mechanic: the federation-wide search index gives a video page; the instance's
 * own `/api/v1/videos/<uuid>` gives its file ladder. Two hops, two different
 * protocols, no scraping. Only instances that publish direct files answer —
 * anything else is dropped rather than guessed at.
 */
class PeerTubeSystem : SourceSystem {
    override val id = SystemId("S27-peertube")
    override val tier = Tier.RAMP
    override val weight = 2

    override fun supports(request: TitleRequest): Boolean = request.meta.name.isNotBlank()

    override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) {
        val q = URLEncoder.encode(request.meta.name, "UTF-8")
        val body = gate.fetch(
            "https://sepiasearch.org/api/v1/search/videos?search=$q&count=5&isLocal=false",
            cap = 300_000
        ) ?: return
        sink.checked(id)
        val data = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull() ?: return
        val targets = ArrayList<Pair<String, String>>()
        for (i in 0 until data.length().coerceAtMost(5)) {
            val v = data.optJSONObject(i) ?: continue
            val uuid = v.optString("uuid")
            val host = runCatching { java.net.URI(v.optString("url")).host }.getOrNull()
            if (uuid.isBlank() || host.isNullOrBlank()) continue
            targets += host to uuid
        }
        for ((host, uuid) in targets.take(2)) {
            val detail = gate.fetch("https://$host/api/v1/videos/$uuid", cap = 300_000) ?: continue
            sink.checked(id)
            val files = runCatching { JSONObject(detail).optJSONArray("files") }.getOrNull() ?: continue
            val out = ArrayList<MeshCandidate>()
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val url = f.optString("fileUrl")
                if (url.isBlank()) continue
                val label = f.optJSONObject("resolution")?.optString("label").orEmpty()
                out += MeshCandidate(
                    url = url,
                    system = id,
                    familyKey = "peertube:$host",
                    label = "PeerTube · $host",
                    qualityHint = label
                )
            }
            sink.emit(id, out.take(3))
        }
    }
}
