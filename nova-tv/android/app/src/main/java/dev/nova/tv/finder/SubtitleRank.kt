package dev.nova.tv.finder

import dev.nova.tv.data.model.SubtitleRef

/**
 * Subtitle ranking (§53, hybrid doc's SubtitleEngine.rank adapted):
 * preferred-language match first (en/eng by default, prefix-tolerant
 * both ways), then format quality (ASS/SSA > WebVTT > SRT > TTML).
 * Nova's [SubtitleRef] carries no forced/hearing-impaired flags, so
 * those doc keys are skipped rather than faked. Identical URLs are
 * deduped before ranking (same file from two addons is one subtitle).
 */
fun rankSubtitles(
    subs: List<SubtitleRef>,
    preferredLanguages: List<String> = listOf("en", "eng")
): List<SubtitleRef> {
    val prefs = preferredLanguages.map { it.lowercase() }
    return subs
        .distinctBy { it.url.substringBefore('#').trim().lowercase() }
        .sortedWith(
            compareBy<SubtitleRef> { languageRank(it.lang, prefs) }
                .thenByDescending { subtitleFormatScore(it) }
        )
}

private fun languageRank(language: String, prefs: List<String>): Int {
    val lang = language.lowercase()
    val index = prefs.indexOfFirst { pref ->
        lang == pref || lang.startsWith(pref) || pref.startsWith(lang)
    }
    return if (index >= 0) index else prefs.size + 1
}

private fun subtitleFormatScore(ref: SubtitleRef): Int {
    val ext = ref.url.substringBefore('?').substringAfterLast('.', "").lowercase()
    return when (ext) {
        "ass", "ssa" -> 50
        "vtt", "webvtt" -> 40
        "srt" -> 30
        "ttml", "dfxp", "xml" -> 20
        else -> 0
    }
}
