package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `UpZurExtractor` (§58): reversed \x/\u-escaped array -> src=. */
class UpZurExtractor(http: HttpClient) : Extractor(http) {

    override val name = "UpZur"
    override val mainUrl = "https://upzur.com"

    override suspend fun extract(link: String): Video {
        val document = http.doc(link)
        val html = document.html()

        val arrayMatch = Regex("""var uHo4sc = \[(.*?)\]""").find(html)
        val arrayData = arrayMatch?.groupValues?.get(1) ?: throw Exception("Array not found")

        val elements = arrayData.split(",").map {
            it.trim().removeSurrounding("\"").removeSurrounding("'")
        }

        val decodedString = elements.reversed().joinToString("") { part ->
            val builder = StringBuilder()
            var i = 0
            while (i < part.length) {
                if (part.startsWith("\\x", i) && i + 3 < part.length) {
                    val hex = part.substring(i + 2, i + 4)
                    builder.append(hex.toInt(16).toChar())
                    i += 4
                } else if (part.startsWith("\\u", i) && i + 5 < part.length) {
                    val hex = part.substring(i + 2, i + 6)
                    builder.append(hex.toInt(16).toChar())
                    i += 6
                } else {
                    builder.append(part[i])
                    i++
                }
            }
            builder.toString()
        }

        val streamUrl = Regex("""src\s*=\s*["']([^"']+)["']""").find(decodedString)?.groupValues?.get(1)
            ?: throw Exception("Stream URL not found in decoded script")

        return Video(
            source = streamUrl
        )
    }
}
