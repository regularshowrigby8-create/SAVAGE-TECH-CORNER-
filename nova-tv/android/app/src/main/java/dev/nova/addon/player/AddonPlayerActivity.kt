package dev.nova.addon.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.nova.addon.AddonStream
import dev.nova.addon.AddonTorrentGuard
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Thin launcher shim that routes ALL addon playback straight into the main
 * app's Arvio-based `NovaPlayer` (with `FragmentPreloader`, `BufferingOverlay`,
 * `StreamProbe` HLS quality probing, gestures, PiP, Speed, and SubtitleStyle).
 *
 * The old bare standalone ExoPlayer screen has been scrapped so Servers and
 * Addons share the exact same player engine and UI — while keeping
 * `dev.nova.addon` 100% isolated (ZERO `dev.nova.tv.*` imports).
 */
class AddonPlayerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Now Playing" }
        val startPos = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L).coerceAtLeast(0L)
        val rawStreams = intent.getStringExtra(EXTRA_STREAMS_JSON).orEmpty()
        val streams = runCatching {
            json.decodeFromString<List<AddonStream>>(rawStreams)
                .filter { AddonTorrentGuard.isPlayableNonTorrentUrl(it.url) }
        }.getOrDefault(emptyList())
        val startIndex = intent.getIntExtra(EXTRA_START_INDEX, 0)
            .coerceIn(0, (streams.size - 1).coerceAtLeast(0))

        if (streams.isNotEmpty() && AddonServerBridge.onPlayAddonStreams?.invoke(title, streams, startIndex, startPos) == true) {
            finish()
            return
        }

        // Minimal fallback if somehow invoked without the main shell bound.
        setContent {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xFF0D0A14)),
                contentAlignment = Alignment.Center
            ) {
                Text("Return to Nova to play this source.", color = Color.White)
            }
        }
    }

    companion object {
        private const val EXTRA_TITLE = "addon_title"
        private const val EXTRA_STREAMS_JSON = "addon_streams_json"
        private const val EXTRA_START_INDEX = "addon_start_index"
        private const val EXTRA_START_POSITION_MS = "addon_start_position_ms"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun launch(
            context: Context,
            title: String,
            streams: List<AddonStream>,
            startIndex: Int = 0,
            startPositionMs: Long = 0L
        ) {
            val safe = streams.filter { AddonTorrentGuard.isPlayableNonTorrentUrl(it.url) }
            if (safe.isEmpty()) return
            val clampedIndex = startIndex.coerceIn(0, safe.lastIndex)
            // Primary path: launch directly in the real Arvio-based NovaPlayer (with FragmentPreloader).
            if (AddonServerBridge.onPlayAddonStreams?.invoke(title, safe, clampedIndex, startPositionMs.coerceAtLeast(0L)) == true) {
                return
            }
            val intent = Intent(context, AddonPlayerActivity::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STREAMS_JSON, json.encodeToString(safe))
                putExtra(EXTRA_START_INDEX, clampedIndex)
                putExtra(EXTRA_START_POSITION_MS, startPositionMs.coerceAtLeast(0L))
                if (context !is ComponentActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
