package dev.nova.addon.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.nova.addon.AddonStream
import dev.nova.addon.AddonTorrentGuard
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Completely standalone player Activity for the non-torrent Addon Lane.
 *
 * ZERO shared wiring or player components with `dev.nova.tv.player.NovaPlayer`,
 * `ServerPlaybackEngine`, `ExoPlayerEngine`, or `DynamicServerPoolEngine`.
 */
class AddonPlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var streams: List<AddonStream> = emptyList()
    private var mediaTitle: String = "Addon Stream"

    private val currentIndexState = mutableIntStateOf(0)
    private val isPlayingState = mutableStateOf(false)
    private val isBufferingState = mutableStateOf(true)
    private val errorState = mutableStateOf<String?>(null)
    private val positionMsState = mutableLongStateOf(0L)
    private val durationMsState = mutableLongStateOf(0L)
    private val autoFailovers = mutableIntStateOf(0)

    private val addonHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        mediaTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Addon Stream" }
        val rawStreams = intent.getStringExtra(EXTRA_STREAMS_JSON).orEmpty()
        streams = runCatching {
            json.decodeFromString<List<AddonStream>>(rawStreams)
                .filter { AddonTorrentGuard.isPlayableNonTorrentUrl(it.url) }
        }.getOrDefault(emptyList())
        val startIndex = intent.getIntExtra(EXTRA_START_INDEX, 0)
            .coerceIn(0, (streams.size - 1).coerceAtLeast(0))
        currentIndexState.intValue = startIndex

        if (streams.isNotEmpty()) {
            initPlayer(startIndex)
        } else {
            errorState.value = "No playable non-torrent addon streams."
            isBufferingState.value = false
        }

        setContent {
            MaterialTheme {
                AddonPlayerScreen(
                    title = mediaTitle,
                    streams = streams,
                    currentIndex = currentIndexState.intValue,
                    isPlaying = isPlayingState.value,
                    isBuffering = isBufferingState.value,
                    error = errorState.value,
                    positionMs = positionMsState.longValue,
                    durationMs = durationMsState.longValue,
                    playerProvider = { player },
                    onSelectStream = { idx ->
                        autoFailovers.intValue = 0
                        playAt(idx)
                    },
                    onTogglePlay = {
                        val p = player ?: return@AddonPlayerScreen
                        if (p.isPlaying) p.pause() else p.play()
                    },
                    onSeekBy = { deltaMs ->
                        val p = player ?: return@AddonPlayerScreen
                        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
                        p.seekTo(target)
                    },
                    onBack = { finish() }
                )
            }
        }
    }

    private fun initPlayer(startIndex: Int) {
        releasePlayer()
        val p = ExoPlayer.Builder(this).build()
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlayingState.value = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                isBufferingState.value = (state == Player.STATE_BUFFERING)
                if (state == Player.STATE_READY) {
                    errorState.value = null
                    durationMsState.longValue = p.duration.coerceAtLeast(0L)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val next = currentIndexState.intValue + 1
                if (autoFailovers.intValue < MAX_AUTO_FAILOVERS && next < streams.size) {
                    autoFailovers.intValue += 1
                    errorState.value = "Stream failed (${error.errorCodeName}) — switching to backup addon…"
                    playAt(next)
                } else {
                    isBufferingState.value = false
                    errorState.value = "Playback failed: ${error.message ?: error.errorCodeName}"
                }
            }
        })
        player = p
        playAt(startIndex)
    }

    private fun playAt(index: Int) {
        val p = player ?: return
        val stream = streams.getOrNull(index) ?: return
        currentIndexState.intValue = index
        errorState.value = null
        isBufferingState.value = true

        val dsFactory = OkHttpDataSource.Factory(addonHttp).apply {
            val ua = stream.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                ?: "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            setUserAgent(ua)
            if (stream.headers.isNotEmpty()) setDefaultRequestProperties(stream.headers)
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(dsFactory)

        val subs = stream.subtitles.map { sub ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                .setMimeType(addonSubtitleMimeFor(sub.url))
                .setLanguage(sub.lang)
                .setLabel(sub.label.ifBlank { sub.lang.uppercase() })
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
        }
        val itemBuilder = MediaItem.Builder()
            .setUri(Uri.parse(stream.url))
            .setSubtitleConfigurations(subs)
        val pathLow = stream.url.substringBefore('?').lowercase()
        if (pathLow.endsWith(".m3u8") || "/hls/" in pathLow) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        } else if (pathLow.endsWith(".mpd")) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        val item = itemBuilder.build()

        p.setMediaSource(mediaSourceFactory.createMediaSource(item))
        p.prepare()
        p.playWhenReady = true
    }

    private fun releasePlayer() {
        player?.stop()
        player?.release()
        player = null
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    companion object {
        private const val MAX_AUTO_FAILOVERS = 8
        private const val EXTRA_TITLE = "addon_title"
        private const val EXTRA_STREAMS_JSON = "addon_streams_json"
        private const val EXTRA_START_INDEX = "addon_start_index"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** Extension-first MIME type for addon subtitles (keeps `dev.nova.addon` fully isolated). */
        internal fun addonSubtitleMimeFor(url: String): String {
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            return when {
                path.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
                path.endsWith(".vtt") || path.endsWith(".webvtt") -> MimeTypes.TEXT_VTT
                path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
                path.endsWith(".ttml") || path.endsWith(".dfxp") || path.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.TEXT_VTT
            }
        }

        fun launch(context: Context, title: String, streams: List<AddonStream>, startIndex: Int = 0) {
            val safe = streams.filter { AddonTorrentGuard.isPlayableNonTorrentUrl(it.url) }
            if (safe.isEmpty()) return
            val intent = Intent(context, AddonPlayerActivity::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STREAMS_JSON, json.encodeToString(safe))
                putExtra(EXTRA_START_INDEX, startIndex.coerceIn(0, safe.lastIndex))
                if (context !is ComponentActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

@Composable
private fun AddonPlayerScreen(
    title: String,
    streams: List<AddonStream>,
    currentIndex: Int,
    isPlaying: Boolean,
    isBuffering: Boolean,
    error: String?,
    positionMs: Long,
    durationMs: Long,
    playerProvider: () -> ExoPlayer?,
    onSelectStream: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onBack: () -> Unit
) {
    val activeStream = streams.getOrNull(currentIndex)
    var localPos by remember { mutableLongStateOf(positionMs) }
    var localDur by remember { mutableLongStateOf(durationMs) }
    LaunchedEffect(Unit) {
        while (true) {
            val p = playerProvider()
            if (p != null) {
                localPos = p.currentPosition.coerceAtLeast(0L)
                localDur = p.duration.coerceAtLeast(0L)
            }
            delay(500L)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0A0710))) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    player = playerProvider()
                }
            },
            update = { pv ->
                val p = playerProvider()
                if (pv.player !== p) pv.player = p
            }
        )

        // Top bar — distinct red/purple Addon Player identity badge
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(listOf(Color(0xCC0D0A14), Color.Transparent))
                )
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onBack,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF231833))
            ) {
                Text("Back", color = Color(0xFFF5F7FA))
            }
            Spacer(Modifier.width(12.dp))
            Surface(
                color = Color(0xFFE63946),
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    "ADDON PLAYER",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    color = Color(0xFFF5F7FA),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                activeStream?.let {
                    Text(
                        "${it.addonName}${if (it.qualityHint.isNotBlank()) " · ${it.qualityHint}" else ""} · Non-Torrent",
                        color = Color(0xFFC4A1FF),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (isBuffering && error == null) {
            Text(
                "Buffering addon stream…",
                color = Color(0xFFF5F7FA),
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color(0xAA170F26), RoundedCornerShape(10.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            )
        }

        if (error != null) {
            Text(
                error,
                color = Color(0xFFFFB4B8),
                fontSize = 14.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color(0xDD2B0F1A), RoundedCornerShape(10.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            )
        }

        // Bottom controls & stream switcher
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color(0xE60D0A14)))
                )
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onSeekBy(-10_000L) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF231833))
                ) { Text("-10s", color = Color.White) }
                Button(
                    onClick = onTogglePlay,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9B5CFF))
                ) { Text(if (isPlaying) "Pause" else "Play", color = Color.White, fontWeight = FontWeight.Bold) }
                Button(
                    onClick = { onSeekBy(10_000L) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF231833))
                ) { Text("+10s", color = Color.White) }
                Spacer(Modifier.width(8.dp))
                Text(
                    "${fmtTime(localPos)} / ${fmtTime(localDur)}",
                    color = Color(0xFFCBBFE0),
                    fontSize = 13.sp
                )
            }
            if (streams.size > 1) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    streams.forEachIndexed { idx, s ->
                        val active = idx == currentIndex
                        Surface(
                            color = if (active) Color(0xFFE63946) else Color(0xFF231833),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.clickable { onSelectStream(idx) }
                        ) {
                            Text(
                                "${idx + 1}. ${s.addonName}${if (s.qualityHint.isNotBlank()) " ${s.qualityHint}" else ""}",
                                color = Color.White,
                                fontSize = 12.sp,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun fmtTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
