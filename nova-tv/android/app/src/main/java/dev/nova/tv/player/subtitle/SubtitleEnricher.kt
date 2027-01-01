package dev.nova.tv.player.subtitle

import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.remote.HttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Subtitle enrichment helpers combining best practices from:
 * - DarkFlix-TV (`StreamMedia.kt`): extension-first MIME detection.
 * - NextPlayer (`SubtitleCharset.kt`): BOM + charset normalization to UTF-8.
 * - SkyStream: keyless IMDb-ID lookup against OpenSubtitles v3 Stremio addon.
 */
object SubtitleEnricher {

    const val MIME_VTT = "text/vtt"
    const val MIME_SRT = "application/x-subrip"
    const val MIME_SSA = "text/x-ssa"
    const val MIME_TTML = "application/ttml+xml"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Extension wins over provider hints (many hosts return `"text/vtt"` for `.srt`). */
    fun subtitleMimeFor(url: String, hint: String = ""): String {
        val path = runCatching { URI(url.trim()).path.orEmpty() }
            .getOrDefault(url.substringBefore('?').substringBefore('#'))
            .lowercase()
        return when {
            path.endsWith(".srt") -> MIME_SRT
            path.endsWith(".vtt") || path.endsWith(".webvtt") -> MIME_VTT
            path.endsWith(".ass") || path.endsWith(".ssa") -> MIME_SSA
            path.endsWith(".ttml") || path.endsWith(".dfxp") || path.endsWith(".xml") -> MIME_TTML
            else -> when (hint.trim().lowercase()) {
                "srt", "subrip", "application/x-subrip", "text/srt" -> MIME_SRT
                "ass", "ssa", "text/x-ssa", "text/x-ass" -> MIME_SSA
                "ttml", "application/ttml+xml", "dfxp" -> MIME_TTML
                else -> MIME_VTT
            }
        }
    }

    /**
     * Normalizes BOM-prefixed UTF-16 / UTF-8 or legacy Latin-1 / Windows-1252
     * subtitle bytes into clean UTF-8 bytes so Media3 never shows mojibake.
     */
    fun normalizeToUtf8(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) return bytes
        // UTF-8 BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return bytes.copyOfRange(3, bytes.size)
        }
        // UTF-16LE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE).toByteArray(StandardCharsets.UTF_8)
        }
        // UTF-16BE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE).toByteArray(StandardCharsets.UTF_8)
        }
        // If valid strict UTF-8, return as-is; otherwise decode as Windows-1252 / ISO-8859-1.
        if (isValidUtf8(bytes)) return bytes
        val fallbackCharset = runCatching { Charset.forName("windows-1252") }
            .getOrElse { StandardCharsets.ISO_8859_1 }
        return String(bytes, fallbackCharset).toByteArray(StandardCharsets.UTF_8)
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return runCatching {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes))
            true
        }.getOrDefault(false)
    }

    /**
     * Keyless OpenSubtitles v3 Stremio endpoint lookup by IMDb ID.
     * Used as a clean subtitle fallback when a server stream carries 0 captions.
     */
    suspend fun fetchOpenSubtitlesV3(
        http: HttpClient,
        imdbId: String,
        isSeries: Boolean,
        season: Int = 1,
        episode: Int = 1,
        maxResults: Int = 12
    ): List<SubtitleRef> {
        val clean = imdbId.trim().substringBefore(':')
        if (!clean.startsWith("tt")) return emptyList()
        val type = if (isSeries) "series" else "movie"
        val id = if (isSeries) "$clean:$season:$episode" else clean
        val url = "https://opensubtitles-v3.strem.io/subtitles/$type/$id.json"
        return runCatching {
            val raw = http.get(url, attempts = 1, limitBytes = 256L * 1024)
            val root = json.parseToJsonElement(raw).jsonObject
            val arr = root["subtitles"]?.jsonArray ?: return emptyList()
            arr.mapIndexedNotNull { idx, el ->
                val obj = el.jsonObject
                val subUrl = obj["url"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (!subUrl.startsWith("https://") && !subUrl.startsWith("http://")) return@mapIndexedNotNull null
                val lang = obj["lang"]?.jsonPrimitive?.content?.trim().orEmpty()
                val subId = obj["id"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { "osv3:$idx" }
                SubtitleRef(id = subId, url = subUrl, lang = lang.ifBlank { "eng" })
            }.distinctBy { it.url }.take(maxResults)
        }.getOrDefault(emptyList())
    }
}
