package dev.nova.tv.finder

/**
 * Non-English findings filter.
 *
 * The 14:41 trace had rows labelled `[Multi-Lang]`, `VidRock RU`, `VidSrc.ru`,
 * `VOSTFR`, `LAT`, `Hindi`, `Tamil` mixed into the same list as English
 * sources, and the viewer had no way to tell them apart before playing one.
 * This is a *label* filter, not a dub detector: it reads the text a provider
 * itself printed and refuses the rows that announce another language.
 *
 * Two rules keep it from being destructive:
 *  - it only runs when the caller asks for English (`englishOnly`);
 *  - a title whose own name is not Latin-script (or whose flag says otherwise)
 *    disables it, because a Hindi film is not a mis-labelled English one.
 */
object LanguageFilter {

    /**
     * Markers a provider prints when it is not English. Kept as whole tokens —
     * `it` and `es` are not here on purpose, they appear inside English words.
     */
    private val NON_ENGLISH = listOf(
        "vostfr", "vf", "vfq", "truefrench", "francais", "français", "subfrench",
        "latino", "lat", "español", "espanol", "castellano", "subtitulado",
        "português", "portugues", "dublado", "legendado", "brazil",
        "deutsch", "german", "ger-sub", "arabic", "العربية", "turkish", "türkçe",
        "hindi", "tamil", "telugu", "malayalam", "kannada", "bengali", "urdu",
        "punjabi", "marathi", "indonesia", "indonesian", "sub indo", "filipino",
        "tagalog", "thai", "viet", "vietsub", "thuyết minh", "russian", "русский",
        "ru", "rus", "ukrainian", "polish", "polski", "czech", "hungarian", "magyar",
        "romanian", "bulgarian", "greek", "greek subs", "hebrew", "עברית",
        "dutch", "nederlands", "swedish", "svenska", "norwegian", "danish",
        "finnish", "korean", "한국어", "japanese", "日本語", "chinese", "中文",
        "mandarin", "cantonese", "multi-lang", "multilang", "multi lang",
        "multi-audio", "multi audio", "dual audio"
    )

    private val CYRILLIC = Regex("[\\u0400-\\u04FF]")
    private val CJK = Regex("[\\u3040-\\u30FF\\u3400-\\u9FFF\\uAC00-\\uD7AF]")
    private val ARABIC = Regex("[\\u0600-\\u06FF]")
    private val DEVANAGARI = Regex("[\\u0900-\\u097F]")

    /** True when the title itself is not an English-language title. */
    fun titleDisablesFilter(title: String): Boolean =
        CYRILLIC.containsMatchIn(title) || CJK.containsMatchIn(title) ||
            ARABIC.containsMatchIn(title) || DEVANAGARI.containsMatchIn(title)

    /** True when [text] announces a language other than English. */
    fun announcesOtherLanguage(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        if (CYRILLIC.containsMatchIn(lower) || CJK.containsMatchIn(lower) ||
            DEVANAGARI.containsMatchIn(lower)
        ) {
            return true
        }
        for (marker in NON_ENGLISH) {
            val idx = lower.indexOf(marker)
            if (idx < 0) continue
            // Whole-token match: "rus" must not fire inside "russia"-free English
            // words like "trust" or "brush".
            val before = lower.getOrNull(idx - 1)
            val after = lower.getOrNull(idx + marker.length)
            val startsClean = before == null || !before.isLetterOrDigit()
            val endsClean = after == null || !after.isLetterOrDigit()
            if (startsClean && endsClean) return true
        }
        return false
    }

    /**
     * Decides a candidate from the label a provider printed ([name] + [title] +
     * [description]). Providers that print nothing are accepted — absence of a
     * label is not evidence of another language.
     */
    fun accepts(
        name: String?,
        title: String?,
        description: String?,
        titleName: String,
        englishOnly: Boolean
    ): Boolean {
        if (!englishOnly) return true
        if (titleDisablesFilter(titleName)) return true
        return !(announcesOtherLanguage(name.orEmpty()) ||
            announcesOtherLanguage(title.orEmpty()) ||
            announcesOtherLanguage(description.orEmpty()))
    }
}
