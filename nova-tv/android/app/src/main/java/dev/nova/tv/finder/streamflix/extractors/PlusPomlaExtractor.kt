package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `PlusPomlaExtractor` (§58): $.ajax url scrape -> JSON sources[0].file. */
class PlusPomlaExtractor(http: HttpClient) : Extractor(http) {

    override val name = "PlusPomla"
    override val mainUrl = "https://apu.animemovil2.com"

    override suspend fun extract(link: String): Video {
        // Follow redirect
        val document = http.doc(link)

        // Find script with $.ajax({url:"//
        val scriptMatch = Regex("""\$\.ajax\s*\(\s*\{\s*url\s*:\s*["']([^"']+)["']""").find(document.toString())
        val ajaxUrl = scriptMatch?.groupValues?.get(1)
            ?: throw Exception("Ajax URL not found")

        // Add https: because the URL starts with //
        val fullUrl = "https:$ajaxUrl"

        // Make request with referer
        val body = http.get(fullUrl, mapOf("Referer" to link))
        val root = JSONObject(body)

        // Extract sources from response
        val sourcesArr = root.optJSONArray("sources")
        val sources = if (sourcesArr == null) emptyList() else (0 until sourcesArr.length()).mapNotNull { i ->
            sourcesArr.optJSONObject(i)?.optString("file")?.takeIf { it.isNotEmpty() }
        }

        if (sources.isEmpty()) {
            throw Exception("No sources found")
        }

        return Video(
            source = sources.first()
        )
    }
}
