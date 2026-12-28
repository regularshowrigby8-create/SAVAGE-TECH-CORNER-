package dev.nova.addon.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.nova.addon.AddonStream
import dev.nova.addon.AddonTorrentGuard
import dev.nova.addon.groupByAddonSource
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

// Local palette matching Nova's cinema theme (0 imports from `dev.nova.tv.*`).
private val PlayerBg = Color(0xFF000000)
private val PlayerSurface = Color(0xFF141020)
private val PlayerAccent = Color(0xFF9B5CFF)
private val PlayerText = Color(0xFFF5F7FA)
private val PlayerMuted = Color(0xFFB8ACD0)

private enum class AddonPanel(val label: String) {
    SOURCES("Sources"),
    QUALITY("Quality"),
    AUDIO("Audio"),
    SUBTITLES("Subtitles")
}

private data class VideoTrackOption(
    val label: String,
    val detail: String?,
    val group: TrackGroup?,
    val trackIndex: Int,
    val height: Int,
    val bitrate: Int
)

private data class SimpleTrackOption(
    val label: String,
    val detail: String?,
    val group: TrackGroup?,
    val trackIndex: Int,
    val selected: Boolean
)

/**
 * Unified, Stremio/Arvio/WuPlay-clean player for the isolated Addon Lane.
 *
 * Visually IDENTICAL to the main Server Player (`MobilePlayer.kt`):
 * - Immersive edge-to-edge fullscreen (bars hidden)
 * - Auto-hiding controls (3.5s while playing; tap video to toggle)
 * - Right-side translucent drawer for **Sources (`Servers | Addons`)**,
 *   **Quality** (current addon's mirror/quality variants + HLS adaptive tracks),
 *   **Audio**, and **Subtitles**
 * - ZERO permanent badges, ZERO `ADDON PLAYER` pill, ZERO `Non-Torrent` label,
 *   ZERO bottom stream-number strip.
 */
class AddonPlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var streams: List<AddonStream> = emptyList()
    private var mediaTitle: String = ""
    private var pendingStartPosMs: Long = 0L

    private val currentIndexState = mutableIntStateOf(0)
    private val isPlayingState = mutableStateOf(false)
    private val isBufferingState = mutableStateOf(true)
    private val errorState = mutableStateOf<String?>(null)
    private val speedState = mutableFloatStateOf(1f)
    private val autoFailovers = mutableIntStateOf(0)
    private val videoTracksState = mutableStateOf<List<VideoTrackOption>>(emptyList())
    private val selectedVideoKeyState = mutableStateOf("auto")
    private val audioTracksState = mutableStateOf<List<SimpleTrackOption>>(emptyList())
    private val subtitleTracksState = mutableStateOf<List<SimpleTrackOption>>(emptyList())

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

        mediaTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Now Playing" }
        pendingStartPosMs = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L).coerceAtLeast(0L)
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
            errorState.value = "No playable sources found."
            isBufferingState.value = false
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = PlayerAccent,
                    onPrimary = Color.White,
                    background = PlayerBg,
                    surface = PlayerSurface,
                    onSurface = PlayerText
                )
            ) {
                AddonCinemaPlayerScreen(
                    title = mediaTitle,
                    streams = streams,
                    currentIndex = currentIndexState.intValue,
                    isPlaying = isPlayingState.value,
                    isBuffering = isBufferingState.value,
                    error = errorState.value,
                    playbackSpeed = speedState.floatValue,
                    videoTracks = videoTracksState.value,
                    selectedVideoKey = selectedVideoKeyState.value,
                    audioTracks = audioTracksState.value,
                    subtitleTracks = subtitleTracksState.value,
                    playerProvider = { player },
                    onSelectStream = { idx, keepPosition ->
                        autoFailovers.intValue = 0
                        pendingStartPosMs = if (keepPosition) player?.currentPosition?.coerceAtLeast(0L) ?: 0L else 0L
                        playAt(idx)
                    },
                    onSelectServer = { serverIndex ->
                        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                        player?.pause()
                        AddonServerBridge.onSwitchToServer?.invoke(serverIndex, pos)
                        finish()
                    },
                    onSelectVideoTrack = { opt -> selectVideoTrack(opt) },
                    onSelectAudioTrack = { opt -> selectTrack(C.TRACK_TYPE_AUDIO, opt) },
                    onSelectSubtitleTrack = { opt -> selectSubtitleTrack(opt) },
                    onTogglePlay = {
                        val p = player ?: return@AddonCinemaPlayerScreen
                        if (p.isPlaying) p.pause() else p.play()
                    },
                    onSeekBy = { deltaMs ->
                        val p = player ?: return@AddonCinemaPlayerScreen
                        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
                        p.seekTo(target)
                    },
                    onSeekTo = { targetMs ->
                        player?.seekTo(targetMs.coerceAtLeast(0L))
                    },
                    onCycleSpeed = {
                        val next = when (speedState.floatValue) {
                            1f -> 1.25f
                            1.25f -> 1.5f
                            1.5f -> 2f
                            2f -> 0.75f
                            else -> 1f
                        }
                        speedState.floatValue = next
                        player?.setPlaybackSpeed(next)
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
                    refreshTracks(p.currentTracks)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTracks(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                val next = currentIndexState.intValue + 1
                if (autoFailovers.intValue < MAX_AUTO_FAILOVERS && next < streams.size) {
                    autoFailovers.intValue += 1
                    errorState.value = null
                    playAt(next)
                } else {
                    isBufferingState.value = false
                    errorState.value = "Unable to play this source. Try another in Sources."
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
        selectedVideoKeyState.value = "auto"
        videoTracksState.value = emptyList()
        audioTracksState.value = emptyList()
        subtitleTracksState.value = emptyList()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .build()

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

        p.setMediaSource(mediaSourceFactory.createMediaSource(itemBuilder.build()))
        p.prepare()
        if (pendingStartPosMs > 0L) {
            p.seekTo(pendingStartPosMs)
            pendingStartPosMs = 0L
        }
        p.setPlaybackSpeed(speedState.floatValue)
        p.playWhenReady = true
    }

    private fun refreshTracks(tracks: Tracks) {
        val vOut = mutableListOf(
            VideoTrackOption("Auto", "Adaptive", null, -1, Int.MAX_VALUE, 0)
        )
        val seenVideo = HashSet<String>()
        val aOut = mutableListOf<SimpleTrackOption>()
        val sOut = mutableListOf<SimpleTrackOption>()

        for (group in tracks.groups) {
            val mg = group.mediaTrackGroup
            when (group.type) {
                C.TRACK_TYPE_VIDEO -> {
                    for (i in 0 until mg.length) {
                        if (!group.isTrackSupported(i)) continue
                        val fmt = mg.getFormat(i)
                        val h = fmt.height.takeIf { it > 0 } ?: continue
                        val kbps = (fmt.bitrate.takeIf { it > 0 } ?: 0) / 1000
                        val key = "${h}p_${kbps / 250}"
                        if (!seenVideo.add(key)) continue
                        val detail = if (kbps >= 1000) String.format(Locale.US, "%.1f Mbps", kbps / 1000.0)
                        else if (kbps > 0) "$kbps kbps" else null
                        vOut += VideoTrackOption("${h}p", detail, mg, i, h, fmt.bitrate.coerceAtLeast(0))
                    }
                }
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until mg.length) {
                        if (!group.isTrackSupported(i)) continue
                        val fmt = mg.getFormat(i)
                        val lang = fmt.language?.uppercase(Locale.US)
                        val ch = fmt.channelCount.takeIf { it > 0 }?.let { "${it}ch" }
                        val label = fmt.label?.takeIf { it.isNotBlank() } ?: lang ?: "Track ${aOut.size + 1}"
                        val detail = listOfNotNull(lang, ch).joinToString(" · ").ifBlank { null }
                        aOut += SimpleTrackOption(label, detail, mg, i, group.isTrackSelected(i))
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until mg.length) {
                        if (!group.isTrackSupported(i)) continue
                        val fmt = mg.getFormat(i)
                        val lang = fmt.language?.uppercase(Locale.US)
                        val label = fmt.label?.takeIf { it.isNotBlank() } ?: lang ?: "Subtitle ${sOut.size + 1}"
                        sOut += SimpleTrackOption(label, lang, mg, i, group.isTrackSelected(i))
                    }
                }
            }
        }
        videoTracksState.value = vOut.sortedWith(
            compareByDescending<VideoTrackOption> { it.group == null }
                .thenByDescending { it.height }
                .thenByDescending { it.bitrate }
        )
        audioTracksState.value = aOut
        subtitleTracksState.value = sOut
    }

    private fun selectVideoTrack(opt: VideoTrackOption) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (opt.group != null && opt.trackIndex >= 0) {
            b.addOverride(TrackSelectionOverride(opt.group, listOf(opt.trackIndex)))
            selectedVideoKeyState.value = "${opt.height}p_${opt.bitrate}"
        } else {
            selectedVideoKeyState.value = "auto"
        }
        p.trackSelectionParameters = b.build()
    }

    private fun selectTrack(type: Int, opt: SimpleTrackOption) {
        val p = player ?: return
        val g = opt.group ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type)
            .addOverride(TrackSelectionOverride(g, listOf(opt.trackIndex)))
            .build()
    }

    private fun selectSubtitleTrack(opt: SimpleTrackOption?) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (opt?.group != null && opt.trackIndex >= 0) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            b.addOverride(TrackSelectionOverride(opt.group, listOf(opt.trackIndex)))
        } else {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        }
        p.trackSelectionParameters = b.build()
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
        private const val EXTRA_START_POSITION_MS = "addon_start_position_ms"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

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

        fun launch(
            context: Context,
            title: String,
            streams: List<AddonStream>,
            startIndex: Int = 0,
            startPositionMs: Long = 0L
        ) {
            val safe = streams.filter { AddonTorrentGuard.isPlayableNonTorrentUrl(it.url) }
            if (safe.isEmpty()) return
            val intent = Intent(context, AddonPlayerActivity::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STREAMS_JSON, json.encodeToString(safe))
                putExtra(EXTRA_START_INDEX, startIndex.coerceIn(0, safe.lastIndex))
                putExtra(EXTRA_START_POSITION_MS, startPositionMs.coerceAtLeast(0L))
                if (context !is ComponentActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

@Composable
private fun AddonCinemaPlayerScreen(
    title: String,
    streams: List<AddonStream>,
    currentIndex: Int,
    isPlaying: Boolean,
    isBuffering: Boolean,
    error: String?,
    playbackSpeed: Float,
    videoTracks: List<VideoTrackOption>,
    selectedVideoKey: String,
    audioTracks: List<SimpleTrackOption>,
    subtitleTracks: List<SimpleTrackOption>,
    playerProvider: () -> ExoPlayer?,
    onSelectStream: (Int, Boolean) -> Unit,
    onSelectServer: (Int) -> Unit,
    onSelectVideoTrack: (VideoTrackOption) -> Unit,
    onSelectAudioTrack: (SimpleTrackOption) -> Unit,
    onSelectSubtitleTrack: (SimpleTrackOption?) -> Unit,
    onTogglePlay: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    onBack: () -> Unit
) {
    // Full immersive bars-hidden mode matching MobilePlayer.kt
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? ComponentActivity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    var chromeVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var openPanel by remember { mutableStateOf<AddonPanel?>(null) }
    var posMs by remember { mutableLongStateOf(0L) }
    var durMs by remember { mutableLongStateOf(0L) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubFrac by remember { mutableFloatStateOf(0f) }

    val activeStream = streams.getOrNull(currentIndex)
    val groups = remember(streams) { streams.groupByAddonSource() }

    // Auto-hide controls after 3.5s while playing (exact Stremio / Arvio / WuPlay feel)
    LaunchedEffect(chromeVisible, isPlaying, openPanel, error, interactionTick) {
        if (chromeVisible && isPlaying && openPanel == null && error == null) {
            delay(3_500L)
            chromeVisible = false
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val p = playerProvider()
            if (p != null && !scrubbing) {
                posMs = p.currentPosition.coerceAtLeast(0L)
                durMs = p.duration.coerceAtLeast(0L)
            }
            delay(500L)
        }
    }

    val showChrome = chromeVisible && openPanel == null && error == null

    Box(modifier = Modifier.fillMaxSize().background(PlayerBg)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    player = playerProvider()
                }
            },
            update = { pv ->
                val p = playerProvider()
                if (pv.player !== p) pv.player = p
            }
        )

        // Tap anywhere to toggle controls
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (openPanel != null) {
                        openPanel = null
                    } else {
                        chromeVisible = !chromeVisible
                        interactionTick++
                    }
                }
        )

        // Clean center spinner when buffering with controls hidden
        if (isBuffering && !showChrome && error == null && openPanel == null) {
            CircularProgressIndicator(
                color = PlayerAccent,
                strokeWidth = 3.dp,
                modifier = Modifier.size(44.dp).align(Alignment.Center)
            )
        }

        // Clean error card with instant Sources button
        if (error != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(PlayerSurface.copy(alpha = 0.94f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(error, color = PlayerText, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { openPanel = AddonPanel.SOURCES },
                        colors = ButtonDefaults.buttonColors(containerColor = PlayerAccent)
                    ) { Text("Sources", color = Color.White) }
                    FilledTonalButton(onClick = onBack) { Text("Close") }
                }
            }
        }

        // Auto-hiding cinema controls — IDENTICAL layout to MobilePlayer.kt
        AnimatedVisibility(visible = showChrome, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)))
                )
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(160.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))))
                )

                // Top bar: Back + Title + clean source subtitle (ZERO badges/tags)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .safeDrawingPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        activeStream?.let {
                            val sub = listOfNotNull(
                                it.addonName.takeIf { n -> n.isNotBlank() },
                                it.qualityHint.takeIf { q -> q.isNotBlank() }
                            ).joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Text(sub, color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp, maxLines = 1)
                            }
                        }
                    }
                }

                // Center playback controls: -10s | Play/Pause | +10s
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(44.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CinemaSkipButton(back = true) { onSeekBy(-10_000L); interactionTick++ }
                    Box(
                        Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.35f))
                            .clickable { onTogglePlay(); interactionTick++ },
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            isBuffering -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(32.dp))
                            isPlaying -> Icon(CinemaPauseIcon, contentDescription = "Pause", tint = Color.White, modifier = Modifier.size(40.dp))
                            else -> Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(44.dp))
                        }
                    }
                    CinemaSkipButton(back = false) { onSeekBy(10_000L); interactionTick++ }
                }

                // Bottom bar: sleek seek slider + timestamps + matching pill buttons
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .safeDrawingPadding()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    val fraction = if (scrubbing) scrubFrac else if (durMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f
                    Slider(
                        value = fraction,
                        onValueChange = {
                            scrubbing = true
                            scrubFrac = it
                            interactionTick++
                        },
                        onValueChangeFinished = {
                            scrubbing = false
                            if (durMs > 0L) onSeekTo((scrubFrac * durMs).toLong())
                            interactionTick++
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = PlayerAccent,
                            activeTrackColor = PlayerAccent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${formatClock(posMs)} / ${if (durMs > 0L) formatClock(durMs) else "--:--"}",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                        CinemaPill("Sources") { openPanel = AddonPanel.SOURCES }
                        CinemaPill("Quality") { openPanel = AddonPanel.QUALITY }
                        CinemaPill("Audio") { openPanel = AddonPanel.AUDIO }
                        CinemaPill("Subtitles") { openPanel = AddonPanel.SUBTITLES }
                        CinemaPill(
                            label = if (playbackSpeed == 1f) "Speed" else "${trimRate(playbackSpeed)}x",
                            active = playbackSpeed != 1f
                        ) { onCycleSpeed(); interactionTick++ }
                    }
                }
            }
        }

        // Scrim behind right-side drawer
        AnimatedVisibility(
            visible = openPanel != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { openPanel = null }
            )
        }

        // Right-side drawer — IDENTICAL 340.dp drawer to MobilePlayer.kt (Screenshot 2)
        AnimatedVisibility(
            visible = openPanel != null,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            val panel = openPanel ?: AddonPanel.SOURCES
            AddonSideDrawer(
                panel = panel,
                streams = streams,
                groups = groups.map { it },
                currentIndex = currentIndex,
                videoTracks = videoTracks,
                selectedVideoKey = selectedVideoKey,
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
                onPickAddon = { idx -> onSelectStream(idx, true); openPanel = null },
                onPickQualityStream = { idx -> onSelectStream(idx, true); openPanel = null },
                onPickServer = { idx -> onSelectServer(idx); openPanel = null },
                onPickVideoTrack = { opt -> onSelectVideoTrack(opt); openPanel = null },
                onPickAudioTrack = { opt -> onSelectAudioTrack(opt); openPanel = null },
                onPickSubtitle = { opt -> onSelectSubtitleTrack(opt); openPanel = null }
            )
        }
    }
}

@Composable
private fun AddonSideDrawer(
    panel: AddonPanel,
    streams: List<AddonStream>,
    groups: List<dev.nova.addon.AddonSourceGroup>,
    currentIndex: Int,
    videoTracks: List<VideoTrackOption>,
    selectedVideoKey: String,
    audioTracks: List<SimpleTrackOption>,
    subtitleTracks: List<SimpleTrackOption>,
    onPickAddon: (Int) -> Unit,
    onPickQualityStream: (Int) -> Unit,
    onPickServer: (Int) -> Unit,
    onPickVideoTrack: (VideoTrackOption) -> Unit,
    onPickAudioTrack: (SimpleTrackOption) -> Unit,
    onPickSubtitle: (SimpleTrackOption?) -> Unit
) {
    val activeStream = streams.getOrNull(currentIndex)
    val serverOptions = AddonServerBridge.serverOptions
    val canSwitchToServer = serverOptions.isNotEmpty() && AddonServerBridge.onSwitchToServer != null
    var sourceTab by remember(panel) { mutableStateOf("addons") }

    // Same-addon quality/mirror options (so users pick 1080p/720p/mirrors HERE, not in Sources!)
    val sameAddonStreams = remember(streams, currentIndex) {
        val activeId = activeStream?.addonId
        if (activeId.isNullOrBlank()) emptyList()
        else streams.withIndex().filter { it.value.addonId == activeId }
    }

    Column(
        Modifier
            .width(340.dp)
            .fillMaxHeight()
            .background(PlayerSurface.copy(alpha = 0.98f))
            .safeDrawingPadding()
            .padding(vertical = 12.dp)
    ) {
        Text(
            panel.label,
            color = PlayerText,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )

        if (panel == AddonPanel.SOURCES) {
            // ALWAYS show BOTH tabs: Servers | Addons
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val serversSelected = sourceTab == "servers"
                val addonsSelected = sourceTab == "addons"
                if (serversSelected) {
                    Button(
                        onClick = { sourceTab = "servers" },
                        colors = ButtonDefaults.buttonColors(containerColor = PlayerAccent)
                    ) { Text(if (serverOptions.isNotEmpty()) "Servers · ${serverOptions.size}" else "Servers", fontSize = 12.sp) }
                } else {
                    FilledTonalButton(onClick = { sourceTab = "servers" }) {
                        Text(if (serverOptions.isNotEmpty()) "Servers · ${serverOptions.size}" else "Servers", fontSize = 12.sp)
                    }
                }
                if (addonsSelected) {
                    Button(
                        onClick = { sourceTab = "addons" },
                        colors = ButtonDefaults.buttonColors(containerColor = PlayerAccent)
                    ) { Text("Addons · ${groups.size}", fontSize = 12.sp) }
                } else {
                    FilledTonalButton(onClick = { sourceTab = "addons" }) {
                        Text("Addons · ${groups.size}", fontSize = 12.sp)
                    }
                }
            }
        }

        LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
            when (panel) {
                AddonPanel.SOURCES -> {
                    if (sourceTab == "servers") {
                        if (!canSwitchToServer) {
                            item {
                                Text(
                                    "Open this title from the main page to switch directly to servers.",
                                    color = PlayerMuted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(20.dp)
                                )
                            }
                        } else {
                            itemsIndexed(serverOptions) { _, srv ->
                                DrawerRow(
                                    label = srv.label,
                                    detail = srv.detail,
                                    selected = false
                                ) { onPickServer(srv.index) }
                            }
                        }
                    } else {
                        itemsIndexed(groups) { _, grp ->
                            val isPlaying = activeStream?.addonId == grp.addonId
                            DrawerRow(
                                label = grp.addonName,
                                detail = if (isPlaying) "Playing" else grp.bestQuality.ifBlank { null },
                                selected = isPlaying
                            ) { onPickAddon(grp.bestStreamIndex) }
                        }
                    }
                }

                AddonPanel.QUALITY -> {
                    // 1. Adaptive / HLS resolution tracks inside current stream
                    if (videoTracks.size > 1) {
                        itemsIndexed(videoTracks) { _, opt ->
                            val key = if (opt.group == null) "auto" else "${opt.height}p_${opt.bitrate}"
                            DrawerRow(
                                label = opt.label,
                                detail = opt.detail,
                                selected = selectedVideoKey == key
                            ) { onPickVideoTrack(opt) }
                        }
                    }
                    // 2. All quality/mirror options offered by the CURRENT addon source
                    if (sameAddonStreams.size > 1) {
                        itemsIndexed(sameAddonStreams) { pos, indexed ->
                            val s = indexed.value
                            val label = s.qualityHint.ifBlank { "Option ${pos + 1}" }
                            val cleanDetail = s.title
                                .replace(s.addonName, "", ignoreCase = true)
                                .trim(' ', '·', '-', ':')
                                .take(36)
                                .ifBlank { "Mirror ${pos + 1}" }
                            DrawerRow(
                                label = label,
                                detail = if (indexed.index == currentIndex) "Playing" else cleanDetail,
                                selected = indexed.index == currentIndex
                            ) { onPickQualityStream(indexed.index) }
                        }
                    }
                    if (videoTracks.size <= 1 && sameAddonStreams.size <= 1) {
                        item {
                            DrawerRow(
                                label = activeStream?.qualityHint?.ifBlank { "Auto" } ?: "Auto",
                                detail = "Playing",
                                selected = true
                            ) {}
                        }
                    }
                }

                AddonPanel.AUDIO -> {
                    if (audioTracks.isEmpty()) {
                        item {
                            Text("One audio track", color = PlayerMuted, fontSize = 13.sp, modifier = Modifier.padding(20.dp))
                        }
                    } else {
                        itemsIndexed(audioTracks) { _, tr ->
                            DrawerRow(tr.label, tr.detail, tr.selected) { onPickAudioTrack(tr) }
                        }
                    }
                }

                AddonPanel.SUBTITLES -> {
                    item {
                        DrawerRow("Off", null, subtitleTracks.none { it.selected }) { onPickSubtitle(null) }
                    }
                    itemsIndexed(subtitleTracks) { _, tr ->
                        DrawerRow(tr.label, tr.detail, tr.selected) { onPickSubtitle(tr) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerRow(label: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = if (selected) PlayerAccent else PlayerText,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (!detail.isNullOrBlank()) {
            Text(detail, color = PlayerMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
        }
        if (selected) {
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                tint = PlayerAccent,
                modifier = Modifier.padding(start = 8.dp).size(18.dp)
            )
        }
    }
}

@Composable
private fun CinemaPill(label: String, active: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = if (active) Color.White else PlayerText,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) PlayerAccent else Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}

@Composable
private fun CinemaSkipButton(back: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Filled.Refresh,
            contentDescription = if (back) "Back 10 seconds" else "Forward 10 seconds",
            tint = Color.White,
            modifier = Modifier.size(40.dp).graphicsLayer { if (back) scaleX = -1f }
        )
        Text("10", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

private val CinemaPauseIcon: ImageVector by lazy {
    ImageVector.Builder("CinemaPause", 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes("M6,19h4V5H6v14zM14,5v14h4V5h-4z"), fill = SolidColor(Color.White))
        .build()
}

private fun formatClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

private fun trimRate(r: Float): String =
    if (r == r.toInt().toFloat()) r.toInt().toString() else String.format(Locale.US, "%.2f", r).trimEnd('0')
