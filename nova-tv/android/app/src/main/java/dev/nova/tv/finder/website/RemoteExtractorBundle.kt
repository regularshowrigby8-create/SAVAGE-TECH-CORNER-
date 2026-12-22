package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Rotating extraction knowledge that must be able to change without an app
 * release: protocol key locations (VidCloud/VidPlay keys rotate upstream) and
 * embed-host domain aliases (mirrors drift constantly).
 *
 * The bundle is fetched from [BUNDLE_URL] (this repository) on launch and
 * cached in memory; every consumer falls back to the built-in defaults when
 * the fetch fails, so a dead bundle URL degrades to today's behavior.
 * Pattern follows MoonGetter's server bundle and Consumet's GitHub-hosted
 * VidCloud key file.
 */
data class ExtractorBundle(
    /** Domain substring -> HosterExtractors.Host kind name (e.g. "dood.watch" -> "DOODSTREAM"). */
    val hostKinds: Map<String, String> = emptyMap(),
    val vidcloudKeyUrl: String = DEFAULT_VIDCLOUD_KEY_URL,
    val vidplayKeysUrl: String = DEFAULT_VIDPLAY_KEYS_URL
) {
    companion object {
        const val DEFAULT_VIDCLOUD_KEY_URL =
            "https://raw.githubusercontent.com/enimax-anime/key/e4/key.txt"
        const val DEFAULT_VIDPLAY_KEYS_URL =
            "https://raw.githubusercontent.com/Ciarands/vidsrc-keys/main/keys.json"

        fun builtIn() = ExtractorBundle(
            hostKinds = mapOf(
                "sfastwish" to "STREAMWISH",
                "flaswish" to "STREAMWISH",
                "bysedikamoum" to "FILEMOON",
                "n1mwq" to "FILEMOON"
            )
        )
    }
}

class RemoteExtractorBundle(private val http: HttpClient) {

    @Volatile
    var current: ExtractorBundle = ExtractorBundle.builtIn()
        private set

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Fetch the remote bundle once; failures keep the last good (or built-in) copy. */
    suspend fun refresh() {
        val parsed = runCatching {
            val text = http.get(BUNDLE_URL, attempts = 1, limitBytes = MAX_BUNDLE_BYTES)
            val root = json.parseToJsonElement(text) as? JsonObject ?: return@runCatching null
            val kinds = (root["hostKinds"] as? JsonObject)?.mapNotNull { (domain, value) ->
                val kind = (value as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                domain.lowercase() to kind.uppercase()
            }?.toMap().orEmpty()
            ExtractorBundle(
                hostKinds = kinds.ifEmpty { ExtractorBundle.builtIn().hostKinds },
                vidcloudKeyUrl = root.str("vidcloudKeyUrl") ?: ExtractorBundle.DEFAULT_VIDCLOUD_KEY_URL,
                vidplayKeysUrl = root.str("vidplayKeysUrl") ?: ExtractorBundle.DEFAULT_VIDPLAY_KEYS_URL
            )
        }.onFailure { runCatching { android.util.Log.w("NovaFinder", "remote extractor bundle refresh failed; keeping built-in bundle", it) } }
            .getOrNull() ?: return
        current = parsed
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    companion object {
        const val BUNDLE_URL =
            "https://raw.githubusercontent.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/arena/d8921aa9-savage-tech-corner/extractor-bundle.json"
        private const val MAX_BUNDLE_BYTES = 200_000L
    }
}
