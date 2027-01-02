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
 * S25 — Internet Archive (`advancedsearch` + item file metadata).
 *
 * Mechanic: an indexed catalogue query for `mediatype:movies`, then one
 * `/metadata/<identifier>` read to get the actual playable files. Legal by
 * construction: the archive only serves what it is allowed to serve, and the
 * system emits nothing that is not in its own metadata.
 */
class InternetArchiveSystem : SourceSystem {
    override val id = SystemId("S25-archive")
    override val tier = Tier.PRIMARY
    override val weight = 3

    override fun supports(request: TitleRequest): Boolean = request.meta.name.isNotBlank()

    override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) {
        val q = URLEncoder.encode("\"${request.meta.name}\" AND mediatype:(movies)", "UTF-8")
        val search = gate.fetch(
            "https://archive.org/advancedsearch.php?q=$q&fl%5B%5D=identifier&fl%5B%5D=title" +
                "&rows=6&page=1&output=json",
            cap = 200_000
        ) ?: return
        sink.checked(id)
        val docs = runCatching {
            JSONObject(search).getJSONObject("response").getJSONArray("docs")
        }.getOrNull() ?: return
        val ids = ArrayList<String>()
        for (i in 0 until docs.length().coerceAtMost(6)) {
            val d = docs.optJSONObject(i) ?: continue
            val ident = d.optString("identifier")
            if (ident.isNotBlank()) ids += ident
        }
        for (ident in ids.take(3)) {
            val meta = gate.fetch("https://archive.org/metadata/$ident", cap = 300_000) ?: continue
            sink.checked(id)
            val files = runCatching { JSONObject(meta).optJSONArray("files") }.getOrNull() ?: continue
            val out = ArrayList<MeshCandidate>()
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val name = f.optString("name")
                val lower = name.lowercase()
                if (!(lower.endsWith(".mp4") || lower.endsWith(".m4v") || lower.endsWith(".webm") ||
                        lower.endsWith(".ogv") || lower.endsWith(".mkv"))
                ) {
                    continue
                }
                if (f.optString("private").equals("true", true)) continue
                // Title check: the 21:15 trace merged a Vietnamese Emmy-awards
                // recording and a trailer into "A Knight of the Seven Kingdoms"
                // because nothing compared the label to the query.
                if (!TitleMatch.shares(request.meta.name, ident + " " + name)) continue
                val url = "https://archive.org/download/$ident/" +
                    name.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8") }
                out += MeshCandidate(
                    url = url,
                    system = id,
                    familyKey = "archive.org",
                    label = "Internet Archive · $ident",
                    qualityHint = name,
                    headers = mapOf("Referer" to "https://archive.org/")
                )
            }
            sink.emit(id, out.take(4))
            if (sink.families() >= 1 && out.isNotEmpty()) return
        }
    }
}
