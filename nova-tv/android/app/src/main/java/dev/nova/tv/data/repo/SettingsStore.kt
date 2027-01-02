package dev.nova.tv.data.repo

import android.content.SharedPreferences
import dev.nova.tv.data.remote.DnsProvider
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.player.CaptionTone
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.player.preload.PreloadMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persisted preferences. Addon URLs are user data, never hard-coded. */
class SettingsStore(private val prefs: SharedPreferences) : CatalogRepository.AddonUrlStore {

    data class Settings(
        val addonUrls: List<String> = emptyList(),
        val autoplayNext: Boolean = true,
        /** Best available by default; viewers can explicitly choose 720p/1080p/4K. */
        val preferredQuality: String = "auto",
        /** Playback ceiling: auto (4K only when the link sustains it), 1080p, or 4k. */
        val qualityCeiling: String = "auto",
        val subtitleSize: Int = 100,
        /** Caption box opacity and lift off the bottom edge, see [SubtitleStyle]. */
        val subtitleBackground: Int = 55,
        val subtitleBottom: Int = 8,
        val subtitleTone: String = CaptionTone.CINEMA.name,
        /** Caption axes; null until the viewer changes them (tone presets seed them). */
        val subtitleFont: String? = null,
        val subtitleText: String? = null,
        val subtitleBorder: String? = null,
        val reduceMotion: Boolean = false,
        val volume: Float = 1f,
        val playbackRate: Float = 1f,
        val finders: Set<FinderKind> = FinderKind.entries.toSet(),
        /** FastStream-style pre-download; on by default, switched from the player. */
        val preload: PreloadMode = PreloadMode.ON,
        val dns: DnsProvider = DnsProvider.AUTO,
        /** Dual Audio picks: prefer English audio and dual/multi audio files. */
        val preferEnglishAudio: Boolean = true,
        /**
         * Main resolution path: one play-first lane, at most 6 candidates,
         * no pre-play probing or validation, resolve cancelled on play.
         * When off (or on an explicit deep sweep), the legacy multi-engine
         * sweep acts as the fallback.
         */
        val playFirst: Boolean = true,
        /** Research integrations currently on; see [dev.nova.tv.finder.ResearchOption]. */
        val researchOptions: Set<String> = dev.nova.tv.finder.ResearchOption.defaults,
        /**
         * Addons that failed repeatedly and were *paused*, not removed. They keep
         * their slot in [addonUrls] so a restore is one tap and no URL is lost.
         */
        val pausedAddonUrls: Set<String> = emptySet()
    ) {
        val subtitleStyle: SubtitleStyle
            get() = SubtitleStyle.from(
                subtitleSize, subtitleBackground, subtitleBottom, subtitleTone,
                subtitleFont, subtitleText, subtitleBorder
            )
    }

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private fun load(): Settings = Settings(
        addonUrls = prefs.getString(KEY_ADDONS, null)
            ?.split("\n")
            ?.filter { it.isNotBlank() }
            ?: emptyList(),
        autoplayNext = prefs.getBoolean(KEY_AUTOPLAY, true),
        preferredQuality = prefs.getString(KEY_QUALITY, "auto") ?: "auto",
        qualityCeiling = prefs.getString(KEY_CEILING, "auto") ?: "auto",
        subtitleSize = prefs.getInt(KEY_SUBTITLE, 100),
        subtitleBackground = prefs.getInt(KEY_SUBTITLE_BG, 55),
        subtitleBottom = prefs.getInt(KEY_SUBTITLE_BOTTOM, 8),
        subtitleTone = prefs.getString(KEY_SUBTITLE_TONE, CaptionTone.CINEMA.name) ?: CaptionTone.CINEMA.name,
        subtitleFont = prefs.getString(KEY_SUBTITLE_FONT, null),
        subtitleText = prefs.getString(KEY_SUBTITLE_TEXT, null),
        subtitleBorder = prefs.getString(KEY_SUBTITLE_BORDER, null),
        reduceMotion = prefs.getBoolean(KEY_MOTION, false),
        volume = prefs.getFloat(KEY_VOLUME, 1f),
        playbackRate = prefs.getFloat(KEY_RATE, 1f),
        finders = FinderKind.entries.filter { prefs.getBoolean(KEY_FINDER + it.name, true) }.toSet(),
        preload = PreloadMode.entries.firstOrNull { it.name == prefs.getString(KEY_PRELOAD, null) } ?: PreloadMode.ON,
        dns = DnsProvider.entries.firstOrNull { it.name == prefs.getString(KEY_DNS, null) } ?: DnsProvider.AUTO,
        preferEnglishAudio = prefs.getBoolean(KEY_ENGLISH, true),
        playFirst = prefs.getBoolean(KEY_PLAY_FIRST, true),
        researchOptions = dev.nova.tv.finder.ResearchOption.entries
            .filter { prefs.getBoolean(KEY_RESEARCH + it.id, it.defaultOn) }
            .map { it.id }
            .toSet(),
        pausedAddonUrls = prefs.getStringSet(KEY_PAUSED_ADDONS, emptySet())?.toSet().orEmpty()
    ).also { saved -> dev.nova.tv.finder.ResearchFlags.set(saved.researchOptions) }

    override fun savedAddonUrls(): List<String> = _settings.value.addonUrls

    override fun saveAddonUrls(urls: List<String>) = saveAddons(urls)

    fun saveAddons(urls: List<String>) {
        prefs.edit().putString(KEY_ADDONS, urls.distinct().joinToString("\n")).apply()
        _settings.value = _settings.value.copy(addonUrls = urls.distinct())
    }

    fun setAutoplayNext(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTOPLAY, enabled).apply()
        _settings.value = _settings.value.copy(autoplayNext = enabled)
    }

    fun setPreferredQuality(quality: String) {
        val normalised = quality.ifBlank { "auto" }
        prefs.edit().putString(KEY_QUALITY, normalised).apply()
        _settings.value = _settings.value.copy(preferredQuality = normalised)
    }

    fun setReduceMotion(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MOTION, enabled).apply()
        _settings.value = _settings.value.copy(reduceMotion = enabled)
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        prefs.edit().putFloat(KEY_VOLUME, clamped).apply()
        _settings.value = _settings.value.copy(volume = clamped)
    }

    fun setPlaybackRate(rate: Float) {
        val clamped = rate.coerceIn(0.25f, 3f)
        prefs.edit().putFloat(KEY_RATE, clamped).apply()
        _settings.value = _settings.value.copy(playbackRate = clamped)
    }

    fun setFinders(kinds: Set<FinderKind>) {
        val edit = prefs.edit()
        FinderKind.entries.forEach { edit.putBoolean(KEY_FINDER + it.name, it in kinds) }
        edit.apply()
        _settings.value = _settings.value.copy(finders = kinds)
    }

    fun setPreload(mode: PreloadMode) {
        prefs.edit().putString(KEY_PRELOAD, mode.name).apply()
        _settings.value = _settings.value.copy(preload = mode)
    }

    fun setQualityCeiling(ceiling: String) {
        val normalised = when (ceiling) {
            "1080p" -> "1080p"
            "4k" -> "4k"
            else -> "auto"
        }
        prefs.edit().putString(KEY_CEILING, normalised).apply()
        _settings.value = _settings.value.copy(qualityCeiling = normalised)
    }

    fun setSubtitleStyle(style: SubtitleStyle) {
        prefs.edit()
            .putInt(KEY_SUBTITLE, style.sizePercent)
            .putInt(KEY_SUBTITLE_BG, style.backgroundPercent)
            .putInt(KEY_SUBTITLE_BOTTOM, style.bottomPercent)
            .putString(KEY_SUBTITLE_TONE, style.tone.name)
            .putString(KEY_SUBTITLE_FONT, style.font.name)
            .putString(KEY_SUBTITLE_TEXT, style.textColor.name)
            .putString(KEY_SUBTITLE_BORDER, style.border.name)
            .apply()
        _settings.value = _settings.value.copy(
            subtitleSize = style.sizePercent,
            subtitleBackground = style.backgroundPercent,
            subtitleBottom = style.bottomPercent,
            subtitleTone = style.tone.name,
            subtitleFont = style.font.name,
            subtitleText = style.textColor.name,
            subtitleBorder = style.border.name
        )
    }

    fun setDns(provider: DnsProvider) {
        prefs.edit().putString(KEY_DNS, provider.name).apply()
        _settings.value = _settings.value.copy(dns = provider)
    }

    fun setPreferEnglishAudio(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENGLISH, enabled).apply()
        _settings.value = _settings.value.copy(preferEnglishAudio = enabled)
    }

    /** One research integration on or off; persisted and pushed to the finder. */
    fun setResearchOption(id: String, enabled: Boolean) {
        val option = dev.nova.tv.finder.ResearchOption.of(id) ?: return
        prefs.edit().putBoolean(KEY_RESEARCH + option.id, enabled).apply()
        // Every entry is always written, so a later default change cannot
        // silently re-enable something the viewer turned off.
        val current = _settings.value.researchOptions
        val next: Set<String> = if (enabled) current + option.id else current - option.id
        dev.nova.tv.finder.ResearchFlags.set(next)
        _settings.value = _settings.value.copy(researchOptions = next)
    }

    /**
     * A paused addon keeps its URL: it is only switched off. Removing it stays an
     * explicit choice, so a bad network can never delete what the viewer added.
     */
    override fun pausedAddonUrls(): Set<String> = _settings.value.pausedAddonUrls

    override fun pauseAddon(baseUrl: String) {
        val url = baseUrl.trim()
        if (url.isEmpty()) return
        val next = _settings.value.pausedAddonUrls + url
        prefs.edit().putStringSet(KEY_PAUSED_ADDONS, next).apply()
        _settings.value = _settings.value.copy(pausedAddonUrls = next)
    }

    override fun resumeAddons(urls: Collection<String>) {
        if (urls.isEmpty()) return
        val next = _settings.value.pausedAddonUrls - urls.map { it.trim() }.toSet()
        prefs.edit().putStringSet(KEY_PAUSED_ADDONS, next).apply()
        _settings.value = _settings.value.copy(pausedAddonUrls = next)
    }

    fun resumeAllAddons() {
        prefs.edit().remove(KEY_PAUSED_ADDONS).apply()
        _settings.value = _settings.value.copy(pausedAddonUrls = emptySet())
    }

    fun setPlayFirst(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PLAY_FIRST, enabled).apply()
        _settings.value = _settings.value.copy(playFirst = enabled)
    }

    fun clear() {
        prefs.edit().clear().apply()
        _settings.value = Settings()
    }

    companion object {
        private const val KEY_ADDONS = "addon_urls"
        private const val KEY_AUTOPLAY = "autoplay_next"
        private const val KEY_QUALITY = "preferred_quality"
        private const val KEY_CEILING = "quality_ceiling"
        private const val KEY_SUBTITLE = "subtitle_size"
        private const val KEY_SUBTITLE_BG = "subtitle_background"
        private const val KEY_SUBTITLE_BOTTOM = "subtitle_bottom"
        private const val KEY_SUBTITLE_TONE = "subtitle_tone"
        private const val KEY_SUBTITLE_FONT = "subtitle_font"
        private const val KEY_SUBTITLE_TEXT = "subtitle_text_color"
        private const val KEY_SUBTITLE_BORDER = "subtitle_border"
        private const val KEY_MOTION = "reduce_motion"
        private const val KEY_VOLUME = "volume"
        private const val KEY_RATE = "playback_rate"
        private const val KEY_FINDER = "finder_"
        private const val KEY_PRELOAD = "preload_mode"
        private const val KEY_DNS = "dns_provider"
        private const val KEY_ENGLISH = "prefer_english_audio"
        private const val KEY_PLAY_FIRST = "play_first_mode"
        private const val KEY_RESEARCH = "research_"
        private const val KEY_PAUSED_ADDONS = "paused_addon_urls"
    }
}
