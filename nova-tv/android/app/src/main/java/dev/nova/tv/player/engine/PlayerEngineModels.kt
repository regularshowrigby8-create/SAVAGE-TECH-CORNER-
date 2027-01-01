// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/PlayerEngineModels.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine

import androidx.compose.runtime.Immutable

enum class ResizeMode(val label: String) {
    AUTO("Auto"),
    FIT("Fit"),
    CROP("Crop"),
    STRETCH("Stretch"),
    FIT_16_9("16:9"),
    FIT_4_3("4:3");

    companion object {
        fun fromString(str: String?): ResizeMode {
            if (str.isNullOrBlank()) return AUTO
            return when (str.trim().lowercase()) {
                "auto" -> AUTO
                "fit", "fit to screen" -> FIT
                "fill", "stretch" -> STRETCH
                "zoom", "crop" -> CROP
                "16:9", "fit_16_9" -> FIT_16_9
                "4:3", "fit_4_3" -> FIT_4_3
                else -> entries.firstOrNull { it.name.equals(str, ignoreCase = true) || it.label.equals(str, ignoreCase = true) } ?: AUTO
            }
        }
    }
}

enum class PlayerPlaybackState {
    IDLE,
    BUFFERING,
    READY,
    ENDED
}

@Immutable
data class AudioTrackItem(
    val id: String,
    val index: Int,
    val label: String? = null,
    val language: String? = null,
    val isDefault: Boolean = false,
    val mimeType: String? = null,
    val channelCount: Int = 0,
    val sampleRate: Int = 0
) {
    fun displayLabel(): String {
        return label?.takeIf { it.isNotBlank() }
            ?: language?.takeIf { it.isNotBlank() }
            ?: "Audio ${index + 1}"
    }
}

@Immutable
data class VideoTrackItem(
    val id: String,
    val index: Int,
    val width: Int = 0,
    val height: Int = 0,
    val bitrate: Int = 0,
    val frameRate: Float = 0f,
    val codecs: String? = null,
    val isSupported: Boolean = true
) {
    /** "1080p · 8.0 Mbps" — the label the quality menu shows. */
    fun displayLabel(): String {
        val res = when {
            height >= 2000 || width >= 3800 -> "4K"
            height >= 1400 || width >= 2500 -> "1440p"
            height >= 1000 || width >= 1900 -> "1080p"
            height >= 700 || width >= 1200 -> "720p"
            height > 0 -> "${height}p"
            width > 0 -> "${width}w"
            else -> ""
        }
        val fps = if (frameRate >= 48f) " ${frameRate.toInt()}fps" else ""
        val br = when {
            bitrate >= 1_000_000 -> "${bitrate / 1_000_000}.${(bitrate % 1_000_000) / 100_000} Mbps"
            bitrate >= 1_000 -> "${bitrate / 1_000} kbps"
            else -> ""
        }
        return when {
            res.isNotEmpty() && br.isNotEmpty() -> "$res$fps · $br"
            res.isNotEmpty() -> "$res$fps"
            br.isNotEmpty() -> "Video · $br"
            else -> "Video ${index + 1}"
        }
    }
}

data class SubtitleTrackItem(
    val id: String,
    val label: String? = null,
    val language: String? = null,
    val isDefault: Boolean = false,
    val isExternal: Boolean = false
) {
    fun displayLabel(): String {
        return label?.takeIf { it.isNotBlank() }
            ?: language?.takeIf { it.isNotBlank() }
            ?: "Track"
    }
}

@Immutable
data class PlayerEngineState(
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasPlaybackStarted: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val resizeMode: ResizeMode = ResizeMode.AUTO,
    val audioTracks: List<AudioTrackItem> = emptyList(),
    val selectedAudioIndex: Int = 0,
    val subtitleTracks: List<SubtitleTrackItem> = emptyList(),
    val selectedSubtitleTrack: SubtitleTrackItem? = null,
    val videoTracks: List<VideoTrackItem> = emptyList(),
    /** -1 = auto (engine chooses). */
    val selectedVideoIndex: Int = -1,
    /** True when ABR is choosing automatically (no manual track override). */
    val isAutoQuality: Boolean = true,
    /** Active adaptive video height ceiling (`Int.MAX_VALUE` = uncapped). */
    val maxVideoHeight: Int = Int.MAX_VALUE,
    /** Currently active rendition height in pixels (0 if unknown). */
    val currentVideoHeight: Int = 0,
    /** Currently active rendition bitrate in bps (0 if unknown). */
    val currentVideoBitrate: Int = 0,
    /** Reported decoded video dimensions and pixel aspect ratio (from ExoPlayer onVideoSizeChanged). */
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val pixelWidthHeightRatio: Float = 1.0f,
    val volume: Float = 1.0f,
    val isMuted: Boolean = false,
    val audioDelayMs: Long = 0L,
    val errorMessage: String? = null
)
