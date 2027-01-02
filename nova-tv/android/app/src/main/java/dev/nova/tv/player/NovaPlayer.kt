@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player

import dev.nova.tv.data.repo.DiagTrace

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.AssistantMemory
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.player.engine.PlayerEngine
import dev.nova.tv.player.engine.ServerEngine
import dev.nova.tv.player.engine.SeekEngine
import dev.nova.tv.player.engine.PlayerEngineFactory
import dev.nova.tv.player.engine.PlayerEngineState
import dev.nova.tv.player.engine.PlayerEngineType
import dev.nova.tv.player.engine.exoplayer.NovaExoPlayerBundle
import dev.nova.tv.player.engine.exoplayer.NovaExoPlayerFactory
import dev.nova.tv.player.engine.exoplayer.compatibleSurroundTrack
import dev.nova.tv.player.engine.MAX_AUTO_FAILOVER_OPTIONS
import dev.nova.tv.player.engine.autoFailoverAllowed
import dev.nova.tv.player.engine.nextFailoverIndex
import dev.nova.tv.player.engine.safePlaybackHeaders
import dev.nova.tv.player.preload.FragmentPreloader
import dev.nova.tv.player.preload.PreloadCache
import dev.nova.tv.player.preload.PreloadMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The single player every source feeds.
 *
 * Playback is ARVIO's engine layer (`player/engine`, Apache-2.0): an ExoPlayer
 * built with ARVIO's buffer, renderer and track-selection settings, wrapped in
 * ARVIO's [PlayerEngine] so the UI reads one [PlayerEngineState] for position,
 * audio and subtitle tracks.
 *
 * Nova owns the part ARVIO kept inside its 7,000-line PlayerScreen: the ranked
 * source queue. Every stream the addons and the source finder returned is in
 * [Session.sources]; the viewer can switch with the Sources panel, and a
 * stream that fails is replaced by the next untried one automatically.
 *
 * Fixes against the previous NovaPlayer:
 *  - request headers were put in `RequestMetadata.extras`, which ExoPlayer
 *    never sends; they now go to the OkHttp data source;
 *  - the 500 ms position loop ran on the application scope forever, one more
 *    loop per title; the player now owns a scope that [release] cancels;
 *  - `isPlaying()` returned `playWhenReady`, so a buffering or failed stream
 *    read as "Playing".
 */
class NovaPlayer(
    context: Context,
    http: HttpClient,
    initialBitrateEstimate: Long = 0L,
    preferredAudioLanguage: String? = null,
    initialPreload: PreloadMode = PreloadMode.OFF,
    /** §50 check-on-click resolver for unchecked native-server entries. */
    private val serverResolver: (suspend (Stream) -> Stream?)? = null,
    /** Notified when a server entry resolved, so the link can persist. */
    private val onServerResolved: ((Stream) -> Unit)? = null,
    /**
     * §54: notified with the ORIGINAL server entry and whether its
     * check-on-click resolved (true) or failed (false), so real-use
     * outcomes feed provider health. The resolved stream's group is
     * rewritten on success, so the provider id must come from here.
     */
    private val onServerOutcome: ((Stream, Boolean) -> Unit)? = null,
    /** Play-first harness: fired once on the first rendered frame of a session. */
    private val onFirstFrame: (() -> Unit)? = null,
    /** Hard cap on the failover queue (PlayFirstConfig.MAX_CANDIDATES in play-first). */
    private val maxQueueSize: Int = Int.MAX_VALUE,
    /**
     * Fired once per session when the queue is truly exhausted before the
     * first frame, so play-first can run its recovery producer (failure fill,
     * then legacy escalation). Locked sources and a spent §49 budget never
     * fire it.
     */
    private val onQueueExhausted: ((PlaybackFailure) -> Unit)? = null,
    /**
     * Fired with every source the player abandons (error, timeout, probe
     * verdict), so the failure fill can exclude a whole provider family
     * instead of re-serving the same dead mirrors.
     */
    private val onSourceFailed: ((Stream) -> Unit)? = null
) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val cache = PreloadCache.get(context)

    // Always wear the browser UA for playback segments so CDN requests match
    // the UA that resolved the playlist (even if a caller built an HttpClient
    // with a custom addon UA).
    private val playbackUserAgent: String = WebsiteRules.BROWSER_UA

    private val bundle: NovaExoPlayerBundle = NovaExoPlayerFactory.create(
        context, http.playbackHttp, playbackUserAgent,
        preferredAudioLanguage = preferredAudioLanguage,
        initialBitrateEstimate = initialBitrateEstimate,
        cache = cache
    )

    /** FastStream-style pre-download into the cache the player reads. */
    private val preloader = FragmentPreloader(cache, http.playbackHttp, playbackUserAgent)
    val preloadStatus: StateFlow<FragmentPreloader.Status> get() = preloader.status
    private var preloadMode: PreloadMode = initialPreload
    private var preloadTicker: Job? = null

    private val probe = StreamProbe(http.playbackHttp)
    private val httpPlaybackClient = http.playbackHttp
    private val exo: ExoPlayer = bundle.player
    @Volatile private var released: Boolean = false

    /** ARVIO's engine abstraction; ExoPlayer is the only linked engine. */
    val engine: PlayerEngine =
        PlayerEngineFactory.createEngine(PlayerEngineType.EXOPLAYER, context, exo, scope)

    val engineState: StateFlow<PlayerEngineState> get() = engine.state

    /** The percentage ring both players draw while waiting; null when playing. */
    private val _buffering = MutableStateFlow<BufferingStatus?>(null)
    val buffering: StateFlow<BufferingStatus?> = _buffering.asStateFlow()
    private var bufferJob: Job? = null

    /**
     * Probed `#EXT-X-STREAM-INF` quality renditions for the active stream.
     * Populated asynchronously whenever an HLS master playlist prepares so the
     * Quality panel offers real choices even when ExoPlayer surfaces < 2 tracks.
     */
    private val _probedVariants = MutableStateFlow<List<HlsVariant>>(emptyList())
    val probedVariants: StateFlow<List<HlsVariant>> = _probedVariants.asStateFlow()
    private var variantProbeJob: Job? = null
    private var lastMasterStreamKey: String? = null

    /** The source queue and what happened to it. */
    data class Session(
        val sources: List<Stream> = emptyList(),
        val index: Int = -1,
        val tried: Set<Int> = emptySet(),
        /** Short failure reason per tried index so the Sources sheet shows why it failed. */
        val triedReasons: Map<Int, String> = emptyMap(),
        val subtitles: List<SubtitleRef> = emptyList(),
        val failure: PlaybackFailure? = null,
        /** Keep-or-change card is showing (stall escalation, see ServerEngine). */
        val stallPrompt: Boolean = false,
        /** "Source 2 failed (timeout) — trying source 3", shown for a few seconds. */
        val notice: String? = null,
        val started: Boolean = false,
        val ended: Boolean = false,
        /** Automatic hard-failure failovers already used for this title (§49). */
        val autoFailovers: Int = 0
    ) {
        val current: Stream? get() = sources.getOrNull(index)
    }

    private val _session = MutableStateFlow(Session())
    val session: StateFlow<Session> = _session.asStateFlow()

    /** Kept for the existing failure surface and tests. */
    private val _failure = MutableStateFlow<PlaybackFailure?>(null)
    val failure: StateFlow<PlaybackFailure?> = _failure.asStateFlow()

    private var startupJob: Job? = null
    private var noticeJob: Job? = null
    private var stallJob: Job? = null
    private var resolveJob: Job? = null
    private val recoveredOnce = mutableSetOf<String>()
    /** Extensionless URLs (e.g. addon /proxy/bound?...) promoted to HLS after NoDeclaredBrand. */
    private val forcedHlsUrls = mutableSetOf<String>()
    /** Sources whose bitrate was already capped after a stall. */
    private val downshifted = mutableSetOf<String>()
    private val stalls = StallTracker()
    private var firstFrameReported = false
    /**
     * Source indices that already reached a terminal state in this session.
     *
     * The trace shows index 2 failing three times (`probe-dead`, then two more
     * player errors with header retries) *after* the queue was exhausted, and
     * the failover counter climbing to 5 on a three-source queue. Stale
     * callbacks from a dead attempt must never mutate the next one.
     */
    private val terminalIndices = mutableSetOf<Int>()
    /** One header-mode retry per source index (hdr-add and hdr-strip are the same retry). */
    private val retriedIndices = mutableSetOf<Int>()
    /** True once the queue is exhausted for this session (late errors ignored). */
    private var queueExhausted = false
    /** A subtitle list arrived before the first frame; apply it after start. */
    private var subtitlesPendingApply = false
    /** Sources that already paid the one post-start subtitle re-prepare. */
    private val subtitlesReapplied = mutableSetOf<String>()
    /** One recovery producer per session (see [classifyExhaustion]). */
    private var exhaustionNotified = false
    /** Set when the host launched the WebView embed; late appends never auto-select behind it. */
    private var embedLaunched = false
    private var lastErrorCode: Int = -1
    private val serverEngine = ServerEngine()
    private val seekEngine = SeekEngine()
    private var ffJob: Job? = null
    private var currentRate = 1f
    private var ffPrevRate = 1f
    private var preloadRunning = false
    private var preloadPausedByBuffer = false
    private var lastSeekAt = 0L
    private var autoFailoverStartedAt = 0L

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        startupJob?.cancel()
                        stallJob?.cancel()
                        endBuffering()
                        val firstStart = !_session.value.started
                        val durMs = exo.duration.takeIf { it > 0 } ?: 0L
                        DiagTrace.log("PLAY", "STATE_READY firstStart=" + firstStart + " pos=" + exo.currentPosition + " dur=" + durMs + "ms")
                        if (firstStart && !exo.isCurrentMediaItemLive && durMs in 1L until MIN_FEATURE_DURATION_MS) {
                            DiagTrace.log("PLAY", "rejecting short clip/ad dur=" + durMs + "ms url=" + DiagTrace.urlPreview(_session.value.current?.url))
                            exo.stop()
                            fail(PlaybackFailure("clip-too-short", "Skipped a short clip or ad (${durMs / 1000}s).", retryable = false))
                            return
                        }
                        // Recovery dismisses the keep-or-change prompt silently.
                        _session.update { it.copy(started = true, stallPrompt = false) }
                        if (firstStart) {
                            HostHealth.noteSuccess(_session.value.current?.url)
                            serverEngine.noteSuccess(_session.value.current)
                            applyPendingSubtitlesIfAny()
                            prewarmNext()
                        }
                        if (preloadPausedByBuffer) {
                            preloadPausedByBuffer = false
                            restartPreload(exo.currentPosition.coerceAtLeast(0L))
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        beginBuffering()
                        // Preloading pauses the moment the video buffers so it
                        // never competes with the stream being watched; the
                        // READY branch resumes it.
                        if (preloadRunning) {
                            preloader.stop()
                            preloadPausedByBuffer = true
                            preloadRunning = false
                        }
                        if (_session.value.started) onRebuffer()
                    }
                    Player.STATE_ENDED -> {
                        stallJob?.cancel()
                        endBuffering()
                        _session.update { it.copy(ended = true) }
                    }
                    else -> Unit
                }
            }

            override fun onRenderedFirstFrame() {
                if (!firstFrameReported) {
                    firstFrameReported = true
                    PlayFirstMetrics.onFirstFrame()
                    onFirstFrame?.invoke()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                lastErrorCode = error.errorCode
                val cause = error.cause
                val root = generateSequence<Throwable>(cause) { it.cause }.lastOrNull()
                DiagTrace.log(
                    "PLAY",
                    "playerError code=" + error.errorCodeName +
                        " msg=" + error.message +
                        (if (cause != null) " cause=" + cause.javaClass.simpleName + ":" + cause.message else "") +
                        (if (root != null && root !== cause) " root=" + root.javaClass.simpleName + ":" + root.message else "")
                )
                if (tryRecoverSameSource(error)) {
                    DiagTrace.log("PLAY", "playerError recovered same-source")
                    return
                }
                // Extensionless addon/proxy URLs (e.g. CNCVerse /proxy/bound?d=...) are
                // classified as DIRECT progressive media by FinderRules and fail with
                // ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED / NoDeclaredBrand. Retry once
                // forcing HlsMediaSource before burning a failover slot!
                val curUrl = _session.value.current?.url
                val errText = buildString {
                    append(error.message.orEmpty()).append(' ')
                    append(cause?.message.orEmpty()).append(' ')
                    append(root?.message.orEmpty())
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
                    !curUrl.isNullOrBlank() &&
                    !curUrl.substringBefore('?').substringBefore('#').lowercase().let { p ->
                        p.endsWith(".mp4") || p.endsWith(".mkv") || p.endsWith(".webm") || p.endsWith(".avi")
                    } &&
                    recoveredOnce.add("hls-retry:$curUrl")
                ) {
                    forcedHlsUrls.add(curUrl)
                    val resumeAt = if (_session.value.started) exo.currentPosition.coerceAtLeast(0L) else 0L
                    DiagTrace.log("PLAY", "NoDeclaredBrand/unsupported container -> one-shot HLS retry url=" + DiagTrace.urlPreview(curUrl))
                    prepareCurrent(resumeAt)
                    return
                }
                val problem = if (errText.contains("ContentCompAlgo", ignoreCase = true)) {
                    PlaybackFailure("container", "Unsupported MKV compression.", retryable = false)
                } else {
                    classify(error)
                }
                DiagTrace.log("PLAY", "playerError classified " + problem)
                fail(problem)
            }
        })
    }

    // -- source queue -------------------------------------------------------

    /** Load the whole ranked list and start at [index]. */
    fun load(
        sources: List<Stream>,
        index: Int,
        startPositionMs: Long = 0L,
        subtitles: List<SubtitleRef> = emptyList()
    ) {
        val playable = PlayFirstConfig.capQueue(sources.filter { it.isPlayable }, maxQueueSize)
        if (playable.isEmpty()) {
            fail(PlaybackFailure("no-source", "None of these sources can be played here.", retryable = false))
            return
        }
        // One viewer is watching: discovery may fill the queue, but no sync
        // poll, catalog refresh or addon lane may run until release().
        PlaybackGate.enter()
        val start = index.coerceIn(0, playable.lastIndex)
        firstFrameReported = false
        subtitlesPendingApply = false
        subtitlesReapplied.clear()
        terminalIndices.clear()
        retriedIndices.clear()
        queueExhausted = false
        exhaustionNotified = false
        embedLaunched = false
        stalls.reset()
        downshifted.clear()
        clearQualityCeiling()
        serverEngine.resetForTitle()
        autoFailoverStartedAt = System.currentTimeMillis()
        val first = playable[start]
        val initialSubs = if (first.videoSubtitles.isEmpty()) subtitles
            else dev.nova.tv.finder.rankSubtitles((subtitles + first.videoSubtitles).distinctBy { it.url })
        _session.value = Session(sources = playable, index = start, tried = setOf(start), subtitles = initialSubs)
        DiagTrace.log("PLAY", "load sources=" + playable.size + " start=" + start + " first=" + (first.name ?: "-") + " nativeEntry=" + first.isNativeServerEntry + " subs=" + initialSubs.size + " url=" + DiagTrace.urlPreview(first.url) + " group=" + first.behaviorHints?.bingeGroup)
        if (first.isNativeServerEntry && serverResolver != null) {
            resolveAndPlay(start, first, startPositionMs)
        } else {
            prepareCurrent(startPositionMs)
        }
    }

    /**
     * Sources keep arriving after Play (slow addons, the finders). Add the
     * new ones to the failover queue without touching playback.
     *
     * [reclaimExhausted] is the play-first recovery path: when the queue is
     * full of sources that were already tried and every one of them failed,
     * "no free slot" must not mean "the winners cannot land". Tried rows other
     * than the anchor are reclaimed, oldest first — the From trace filled 3 -> 6
     * through this function and then had `slots == 0`, so a producer that
     * finished after the queue filled had nowhere to put a working source.
     */
    fun appendSources(more: List<Stream>, reclaimExhausted: Boolean = false) {
        val current = _session.value
        val knownUrls = current.sources.mapNotNull { it.url }.toHashSet()
        val incoming = PlayFirstConfig.appendCapped(
            emptyList(), more.filter { it.isPlayable }, { it.url }, Int.MAX_VALUE
        ).filter { it.url == null || it.url !in knownUrls }
        if (incoming.isEmpty()) return
        // Sources can arrive before there is a session to append to (Play was
        // pressed with nothing playable yet). Dropping them left the viewer on
        // the "no source" screen until another Play press.
        if (current.sources.isEmpty()) {
            _failure.value = null
            val limited = PlayFirstConfig.capQueue(incoming, maxQueueSize)
            if (limited.isEmpty()) return
            val mergedSubs = if (limited.first().videoSubtitles.isEmpty()) current.subtitles
            else dev.nova.tv.finder.rankSubtitles((current.subtitles + limited.first().videoSubtitles).distinctBy { it.url })
            _session.value = Session(sources = limited, index = 0, tried = setOf(0), subtitles = mergedSubs)
            val first = limited[0]
            if (first.isNativeServerEntry && serverResolver != null) resolveAndPlay(0, first, 0L)
            else prepareCurrent(0L)
            return
        }

        val cap = maxQueueSize
        val unlimited = cap == Int.MAX_VALUE
        val available = if (unlimited) Int.MAX_VALUE else (cap - current.sources.size).coerceAtLeast(0)
        val reclaimAllowed = reclaimExhausted && !unlimited && current.failure != null &&
            !current.started && !embedLaunched
        var dropped: Set<Int> = emptySet()
        val accepted: List<Stream> = when {
            available >= incoming.size -> incoming
            reclaimAllowed -> {
                val room = (cap - incoming.size).coerceAtLeast(0)
                // Never the anchor (the row the viewer is looking at) and never
                // an untried backup: only tried-and-failed rows are reclaimable.
                val droppable = current.tried.filter { it != current.index }.sorted()
                val excess = (current.sources.size - room).coerceAtLeast(0)
                dropped = droppable.take(excess).toSet()
                val remaining = current.sources.size - dropped.size
                incoming.take((cap - remaining).coerceAtLeast(0))
            }
            else -> incoming.take(available)
        }
        if (accepted.isEmpty()) return

        // Rows carry their old index so every index-keyed field can be remapped
        // once, after drops AND after the server-first insertion: `tried` holds
        // indices, and a drop without a remap points at the wrong stream.
        val rows = ArrayList<Pair<Int?, Stream>>(current.sources.size + accepted.size)
        current.sources.forEachIndexed { i, stream -> if (i !in dropped) rows += i to stream }
        val anchorRow = rows.indexOfFirst { it.first == current.index }.coerceAtLeast(0)
        val serverFresh = accepted.filter { it.isWebsiteServer }
        val restFresh = accepted.filter { !it.isWebsiteServer }
        val insertAt = if (serverFresh.isEmpty()) rows.size else (anchorRow + 1).coerceAtMost(rows.size)
        rows.addAll(insertAt, serverFresh.map { null to it })
        rows.addAll(restFresh.map { null to it })
        val finalRows = if (unlimited) rows else rows.take(cap.coerceAtLeast(0))

        val indexMap = HashMap<Int, Int>()
        finalRows.forEachIndexed { newIndex, row -> row.first?.let { indexMap[it] = newIndex } }
        val newSources = finalRows.map { it.second }
        val newIndex = indexMap[current.index] ?: current.index.coerceIn(0, newSources.lastIndex)
        val remappedTried = current.tried.mapNotNull { indexMap[it] }.toSet()
        val remappedReasons = current.triedReasons
            .mapNotNull { (i, reason) -> indexMap[i]?.let { it to reason } }
            .toMap()
        val firstFresh = finalRows.indexOfFirst { it.first == null }
        _session.value = current.copy(
            sources = newSources,
            index = newIndex,
            tried = remappedTried,
            triedReasons = remappedReasons
        )
        if (dropped.isNotEmpty()) {
            DiagTrace.log(
                "PLAY",
                "append reclaim dropped=" + dropped.size + " kept=" + newSources.size +
                    " fresh=" + accepted.size + " index=" + newIndex
            )
        }
        // Every source had failed; the first new one gets its turn — as a
        // recovery select, so the §49 budget is not refunded.
        if (current.failure != null && !current.started && firstFresh >= 0 && !embedLaunched) {
            _failure.value = null
            selectSourceInternal(firstFresh, recovery = true)
        }
    }

    /** True while an untried source remains (§49 or the viewer owns the next move). */
    fun hasUntriedSource(): Boolean {
        val current = _session.value
        return nextFailoverIndex(current.sources, current.index, current.tried) >= 0
    }

    /** The host launched the WebView embed for this token: never auto-select behind it. */
    fun markEmbedLaunched() {
        embedLaunched = true
    }

    fun durationMs(): Long = exo.duration.takeIf { it > 0 } ?: 0L

    /** The viewer picked another source; keep their place in the film. */
    fun selectSource(index: Int) = selectSourceInternal(index, recovery = false)

    /**
     * [recovery] marks the auto-select of a source a recovery producer just
     * delivered. It must not refund the §49 budget: the time the viewer already
     * spent on the failure screen sits inside that budget, not before it, so the
     * next failure is terminal immediately instead of restarting a 45 s walk.
     */
    private fun selectSourceInternal(index: Int, recovery: Boolean) {
        val current = _session.value
        if (index !in current.sources.indices) return
        // A fresh attempt clears the terminal bookkeeping: the guard exists to
        // stop a *previous* attempt's callbacks, not to mute the new one.
        queueExhausted = false
        val resumeAt = if (current.started) exo.currentPosition.coerceAtLeast(0L) else 0L
        // §50: an unchecked native-server entry is checked first — the
        // title check (does this server carry it?) runs now, on click.
        val picked = current.sources[index]
        if (picked.isNativeServerEntry && serverResolver != null) {
            resolveAndPlay(index, picked, resumeAt, autoFailover = recovery)
            return
        }
        _session.value = current.copy(
            index = index,
            tried = current.tried + index,
            failure = null,
            stallPrompt = false,
            notice = null,
            ended = false,
            autoFailovers = if (recovery) current.autoFailovers + 1 else 0
        )
        if (!recovery) autoFailoverStartedAt = System.currentTimeMillis()
        stalls.reset()
        resetQualityForSourceChange()
        prepareCurrent(resumeAt)
    }

    /**
     * §50 check-on-click: resolve an unchecked native-server entry through
     * the server playback engine, swap the resolved media into the queue,
     * then play it from the same spot. No media found means this server
     * does not carry the title — the normal failure ladder takes over
     * (automatic options walk the remaining servers, §49/§50).
     */
    private fun resolveAndPlay(
        index: Int,
        entry: Stream,
        resumeAt: Long,
        autoFailover: Boolean = false,
        notice: String? = null
    ) {
        val resolver = serverResolver ?: return
        resolveJob?.cancel()
        val prev = _session.value
        _session.value = prev.copy(
            index = index,
            tried = prev.tried + index,
            failure = null,
            stallPrompt = false,
            notice = notice ?: "Checking ${entry.name ?: "server"} - does it have this title?",
            ended = false,
            autoFailovers = if (autoFailover) prev.autoFailovers + 1 else 0
        )
        if (!autoFailover) autoFailoverStartedAt = System.currentTimeMillis()
        stalls.reset()
        beginBuffering()
        AssistantMemory.record("PLAY", "Checking server source ${index + 1} (${entry.name}) for this title.")
        resolveJob = scope.launch {
            val resolved = try {
                resolver(entry)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            DiagTrace.log("PLAY", "check source " + (index + 1) + " (" + (entry.name ?: "-") + ") -> " + (resolved?.url?.let { DiagTrace.urlPreview(it) } ?: "null"))
            endBuffering()
            val s = _session.value
            // Viewer moved on (or the session was replaced) while checking.
            if (s.index != index || s.sources.getOrNull(index) !== entry) return@launch
            if (resolved?.url != null) {
                onServerOutcome?.invoke(entry, true)
                onServerResolved?.invoke(resolved)
                val mergedSubs = if (resolved.videoSubtitles.isEmpty()) s.subtitles
                    else dev.nova.tv.finder.rankSubtitles(s.subtitles + resolved.videoSubtitles)
                _session.value = s.copy(
                    sources = s.sources.mapIndexed { i, st -> if (i == index) resolved else st },
                    subtitles = mergedSubs,
                    notice = "${entry.name} has this title - playing"
                )
                showNoticeBriefly()
                resetQualityForSourceChange()
                prepareCurrent(resumeAt)
            } else {
                onServerOutcome?.invoke(entry, false)
                AssistantMemory.record("FAIL", "Server ${entry.name} doesn't carry this title.")
                fail(PlaybackFailure("server-unavailable", "This server doesn't have the title.", retryable = true))
            }
        }
    }

    // -- anti-buffering -------------------------------------------------------

    /** The player's Preload button: Off → Preload → Multi-thread → Off. */
    fun setPreload(mode: PreloadMode) {
        preloadMode = mode
        restartPreload()
    }

    fun preloadMode(): PreloadMode = preloadMode

    /**
     * Start preloading as soon as a source is prepared, not at READY: the
     * opening fragments land on disk while ExoPlayer is still opening the
     * container, which is the difference between an instant start and a
     * spinner. The head window needs no duration, so nothing waits here.
     */
    private fun restartPreload(startPositionMs: Long = 0L) {
        preloadTicker?.cancel()
        preloadPausedByBuffer = false
        preloader.stop()
        preloader.playheadMs = startPositionMs
        preloader.durationMs = 0
        val stream = _session.value.current ?: return
        val url = stream.url ?: return
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        when {
            preloadMode == PreloadMode.OFF -> { preloadRunning = false; preloader.waiting(PreloadMode.OFF); return }
            // HLS / DASH fetch their own segments ahead, and the cache data
            // source still serves them; pre-warm the playlist + first chunk so
            // addon & server HLS streams start faster when Preload is enabled.
            kind != FinderRules.StreamKind.DIRECT -> {
                preloadRunning = false
                preloader.unavailable(preloadMode)
                if (kind == FinderRules.StreamKind.HLS) {
                    val reqHeaders = stream.requestHeaders.safePlaybackHeaders()
                    preloadTicker = scope.launch(Dispatchers.IO) {
                        runCatching {
                            val req = okhttp3.Request.Builder().url(url).apply {
                                header("User-Agent", playbackUserAgent)
                                reqHeaders.forEach { (k, v) -> header(k, v) }
                            }.build()
                            val body = httpPlaybackClient.newCall(req).execute().use { r ->
                                if (r.isSuccessful) {
                                    r.body?.byteStream()?.bufferedReader()?.use { br ->
                                        val sb = StringBuilder()
                                        val buf = CharArray(4096)
                                        while (sb.length < 32 * 1024) {
                                            val n = br.read(buf)
                                            if (n <= 0) break
                                            sb.append(buf, 0, n)
                                        }
                                        sb.toString()
                                    }
                                } else null
                            }
                            if (!body.isNullOrBlank()) {
                                val firstSeg = body.lineSequence()
                                    .map { it.trim() }
                                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                                if (!firstSeg.isNullOrBlank()) {
                                    val resolved = runCatching { java.net.URI(url).resolve(firstSeg).toString() }.getOrNull()
                                    if (!resolved.isNullOrBlank() && resolved.startsWith("http")) {
                                        val segReq = okhttp3.Request.Builder().url(resolved).apply {
                                            header("User-Agent", playbackUserAgent)
                                            header("Range", "bytes=0-524287")
                                            reqHeaders.forEach { (k, v) -> header(k, v) }
                                        }.build()
                                        httpPlaybackClient.newCall(segReq).execute().use { segRes ->
                                            // Drain up to 512 KiB max so HTTP keep-alive & TLS stay hot without OOM on 200 responses.
                                            val streamIn = segRes.body?.byteStream()
                                            if (streamIn != null) {
                                                val buf = ByteArray(16 * 1024)
                                                var total = 0
                                                while (total < 512 * 1024) {
                                                    val n = streamIn.read(buf)
                                                    if (n <= 0) break
                                                    total += n
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                return
            }
        }
        preloader.start(preloadMode, url, stream.requestHeaders.safePlaybackHeaders(), 0)
        preloadRunning = true
        // The workers run off the main thread; ExoPlayer may only be read on it.
        preloadTicker = scope.launch {
            while (true) {
                preloader.playheadMs = exo.currentPosition.coerceAtLeast(0)
                preloader.durationMs = exo.duration.takeIf { it > 0 } ?: 0
                delay(PRELOAD_TICK_MS)
            }
        }
    }

    // -- buffering meter ------------------------------------------------------

    private fun beginBuffering() {
        if (bufferJob?.isActive == true) return
        val startedAt = System.currentTimeMillis()
        _buffering.value = BufferingStatus(percent = 1, label = "Starting playback")
        bufferJob = scope.launch {
            while (true) {
                val ahead = (exo.bufferedPosition - exo.currentPosition).coerceAtLeast(0L)
                val elapsedMs = System.currentTimeMillis() - startedAt
                val raw = BufferingMeter.percent(ahead, elapsedMs = elapsedMs)
                val shown = BufferingMeter.monotonic(_buffering.value?.percent, raw)
                val session = _session.value
                val pre = preloader.status.value
                _buffering.value = BufferingStatus(
                    percent = shown,
                    label = when {
                        session.notice != null -> session.notice!!
                        !session.started && elapsedMs >= STILL_CONNECTING_MS -> "Still connecting…"
                        !session.started -> "Starting playback"
                        pre.sequential -> "Buffering · caching file"
                        pre.active -> "Buffering · ${pre.workers} ${if (pre.workers == 1) "connection" else "connections"}"
                        else -> "Buffering"
                    }
                )
                delay(BUFFER_TICK_MS)
            }
        }
    }

    private fun endBuffering() {
        bufferJob?.cancel()
        bufferJob = null
        _buffering.value = null
    }

    /**
     * Watchdog: a single rebuffer longer than [StallTracker.LONG_STALL_MS], or
     * [StallTracker.MAX_STALLS] rebuffers inside a minute, means this host
     * cannot keep up. Switch to the next healthy source at the same position
     * instead of letting the viewer watch a spinner.
     */
    private fun onRebuffer() {
        val now = System.currentTimeMillis()
        // A seek always buffers; that is the viewer's doing, not the host's.
        if (now - lastSeekAt < SEEK_GRACE_MS) return
        if (stalls.note(now)) {
            switchForStall()
            return
        }
        stallJob?.cancel()
        stallJob = scope.launch {
            delay(StallTracker.LONG_STALL_MS)
            if (exo.playbackState == Player.STATE_BUFFERING) switchForStall()
        }
    }

    private fun switchForStall() {
        stallJob?.cancel()
        val current = _session.value
        val stream = current.current
        // Blame the source only when the measured link could have carried
        // it; a slow link is answered with lower quality, not abandonment.
        val neededBps = runCatching { exo.videoFormat?.bitrate ?: 0 }.getOrDefault(0)
        if (serverEngine.blameStall(bundle.bandwidthMeter.bitrateEstimate, neededBps.toLong())) {
            HostHealth.noteStall(stream?.url)
            serverEngine.noteStall(stream)
        }
        // Fallback ladder, cheapest fix first: ask the same source for a lower
        // bitrate (ExoPlayer re-selects without re-preparing), and only move to
        // another host when even that keeps stalling.
        if (serverEngine.isLocked(stream)) {
            // Locked: never abandoned automatically. Lower quality and say so.
            if (downshiftQuality(stream?.url)) stalls.reset()
            _session.update { it.copy(notice = "Source locked — staying on it") }
            showNoticeBriefly()
            return
        }
        if (downshiftQuality(stream?.url)) {
            stalls.reset()
            _session.update { it.copy(notice = "Lowering quality to keep playing") }
            showNoticeBriefly()
            return
        }
        val next = nextFailoverIndex(current.sources, current.index, current.tried)
        if (next < 0) return // nothing better to go to; keep buffering
        if (!current.stallPrompt) {
            // Ask before abandoning the chosen source: keep (locks it for
            // this title) or change (resumes at the same spot). Nothing
            // changes on its own if the viewer does nothing.
            AssistantMemory.record("STALL", "Playback stalled on source ${current.index + 1} of ${current.sources.size}; waiting for your keep/change choice.")
            DiagTrace.log("PLAY", "stall prompt shown pos=" + exo.currentPosition)
            _session.update { it.copy(stallPrompt = true) }
            return
        }
        // Prompt already on screen and still stalling: the decision
        // belongs to the card (keep / change).
    }

    /** Viewer chose to stay: lock this source for the rest of the title. */
    fun keepCurrentSource() {
        AssistantMemory.record("LOCK", "You locked source ${_session.value.index + 1} after a stall.")
        serverEngine.lock(_session.value.current)
        stalls.reset()
        _session.update { it.copy(stallPrompt = false, notice = "Source locked for this title") }
        showNoticeBriefly()
    }

    /** Viewer chose to move: switch to the next source at the same spot. */
    fun changeSourceAfterStall() {
        val current = _session.value
        if (!current.stallPrompt) return
        _session.update { it.copy(stallPrompt = false) }
        val next = nextFailoverIndex(current.sources, current.index, current.tried)
        if (next < 0) return
        performSwitch(next, exo.currentPosition.coerceAtLeast(0L), "Switching to a faster source")
    }

    private fun performSwitch(next: Int, resumeAt: Long, notice: String, autoFailover: Boolean = false) {
        DiagTrace.log("PLAY", "switch -> source " + (next + 1) + " auto=" + autoFailover + " notice=" + notice)
        val current = _session.value
        val nextStream = current.sources.getOrNull(next) ?: return
        AssistantMemory.record("SWITCH", "Player switched to source ${next + 1} of ${current.sources.size} ($notice).")
        if (nextStream.isNativeServerEntry && serverResolver != null) {
            resetQualityForSourceChange()
            resolveAndPlay(next, nextStream, resumeAt, autoFailover = autoFailover, notice = notice)
            return
        }
        stalls.reset()
        _session.value = current.copy(
            index = next,
            tried = current.tried + next,
            failure = null,
            stallPrompt = false,
            notice = notice,
            autoFailovers = if (autoFailover) current.autoFailovers + 1 else current.autoFailovers
        )
        showNoticeBriefly()
        resetQualityForSourceChange()
        prepareCurrent(resumeAt)
    }

    /** Open connections to the next two failover sources while this one plays. */
    /**
     * Second anti-buffering fallback: cap the video bitrate the measured link
     * can actually sustain. Adaptive streams switch down by themselves, but a
     * progressive file has no switch — the track selector has to be told.
     */
    private fun downshiftQuality(url: String?): Boolean {
        if (url == null || url in downshifted) return false
        // A single-track file has nothing to switch down to. Capping there would
        // only delay the source switch and promise a fix that cannot happen.
        if (videoTrackCount() <= 1) return false
        val estimate = bundle.bandwidthMeter.bitrateEstimate.takeIf { it > 0 } ?: return false
        val cap = (estimate * BITRATE_MARGIN).toInt().coerceAtLeast(MIN_BITRATE_CAP)
        val currentCap = exo.trackSelectionParameters.maxVideoBitrate
        downshifted += url
        if (currentCap <= cap) return false
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setMaxVideoBitrate(cap)
            .build()
        return true
    }

    private fun videoTrackCount(): Int {
        val tracks = exo.currentTracks
        return tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }.sumOf { it.length }
    }

    /**
     * A source switch starts uncapped: a bitrate ceiling chosen for the host
     * that kept stalling must not follow the viewer onto a faster one.
     */
    private fun resetQualityForSourceChange() {
        downshifted.clear()
        clearQualityCeiling()
    }

    private fun clearQualityCeiling() {
        runCatching {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setMaxVideoBitrate(Integer.MAX_VALUE)
                .build()
        }
    }

    private fun prewarmNext() {
        val s = _session.value
        val upcoming = generateSequence(s.index) { i ->
            nextFailoverIndex(s.sources, i, s.tried + i).takeIf { it >= 0 && it != s.index }
        }.drop(1).take(PREWARM_COUNT).mapNotNull { s.sources.getOrNull(it) }.filter { !serverEngine.isKnownBad(it) }.toList()
        scope.launch { upcoming.forEach { probe.prewarm(it) } }
    }

    /** Retry the current source from where it stopped. */
    fun retry() {
        val current = _session.value
        _session.value = current.copy(failure = null)
        prepareCurrent(exo.currentPosition.coerceAtLeast(0L))
    }

    fun setSubtitles(subtitles: List<SubtitleRef>) {
        if (subtitles.isEmpty()) return
        val merged = dev.nova.tv.finder.rankSubtitles(_session.value.subtitles + subtitles)
        if (merged == _session.value.subtitles) return
        _session.update { it.copy(subtitles = merged) }
        // Sideloaded files are part of the MediaItem, so new subtitles only
        // appear after a prepare -- but that prepare must never be paid for
        // with the first frame. Before this, an addon subtitle list arriving
        // 1.6 s after prepare rebuilt the media source and discarded the
        // buffer that was about to render (trace: same source prepared twice,
        // opensubtitles fetched three times, 0 first frames).
        val current = _session.value.current ?: return
        if (current.isNativeServerEntry) return
        val key = current.url.orEmpty()
        if (!_session.value.started) {
            subtitlesPendingApply = true
            DiagTrace.log("PLAY", "subtitles stored for post-start apply count=" + merged.size)
            return
        }
        if (!subtitlesReapplied.add(key)) {
            DiagTrace.log("PLAY", "subtitles already re-applied for this source count=" + merged.size)
            return
        }
        prepareCurrent(exo.currentPosition.coerceAtLeast(0L), keepPlaying = exo.playWhenReady, restartPreload = false)
    }

    /**
     * Picture first, subtitles second: apply a subtitle list that arrived
     * before the first frame once playback is actually up, and never more than
     * once per source.
     */
    private fun applyPendingSubtitlesIfAny() {
        if (!subtitlesPendingApply) return
        subtitlesPendingApply = false
        val url = _session.value.current?.url ?: return
        if (!subtitlesReapplied.add(url)) return
        scope.launch {
            delay(SUBTITLE_APPLY_DELAY_MS)
            val live = _session.value
            if (live.current?.url == url && live.started && live.failure == null) {
                DiagTrace.log("PLAY", "post-start subtitle apply url=" + DiagTrace.urlPreview(url))
                prepareCurrent(exo.currentPosition.coerceAtLeast(0L), keepPlaying = exo.playWhenReady, restartPreload = false)
            }
        }
    }

    private fun prepareCurrent(startPositionMs: Long, keepPlaying: Boolean = true, restartPreload: Boolean = true) {
        if (released) {
            DiagTrace.log("PLAY", "prepareCurrent ignored (player released)")
            return
        }
        val stream = _session.value.current ?: return
        val rawUrl = stream.url ?: return
        // Hard invariant: never feed an unresolved native-server embed/API URL
        // directly to ExoPlayer (covers retry, late arrival, and any future path).
        if (stream.isNativeServerEntry && serverResolver != null) {
            resolveAndPlay(_session.value.index, stream, startPositionMs)
            return
        }
        val isInlineHls = rawUrl.startsWith("data:application/vnd.apple.mpegurl", ignoreCase = true)
        val playbackUri = if (isInlineHls) {
            materializeInlineHls(rawUrl) ?: run {
                fail(PlaybackFailure("container", "Inline HLS playlist could not be decoded.", retryable = false))
                return
            }
        } else {
            Uri.parse(rawUrl)
        }
        // A new source restarts the preloader once it is READY.
        preloadTicker?.cancel()
        preloader.waiting(preloadMode)
        _failure.value = null
        _session.update { it.copy(failure = null, started = false, ended = false) }

        val safeHeaders = stream.requestHeaders.safePlaybackHeaders()
        val bareForCdn = safeHeaders.isEmpty() && rawUrl.lowercase().contains("hakunaymatata.com")
        bundle.setRequestHeaders(safeHeaders, bare = bareForCdn)
        val kind = if (isInlineHls || rawUrl in forcedHlsUrls) {
            FinderRules.StreamKind.HLS
        } else {
            (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        }
        DiagTrace.log("PLAY", "prepare kind=" + kind + " url=" + DiagTrace.urlPreview(rawUrl) + " uriScheme=" + playbackUri.scheme + " bare=" + bareForCdn + " headers=" + safeHeaders.keys.joinToString(","))
        val item = MediaItem.Builder()
            .setUri(playbackUri)
            .apply {
                when (kind) {
                    FinderRules.StreamKind.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    FinderRules.StreamKind.DASH -> setMimeType(MimeTypes.APPLICATION_MPD)
                    else -> Unit
                }
                val langCounts = HashMap<String, Int>()
                val subs = _session.value.subtitles.mapIndexed { i, sub ->
                    val baseLabel = sub.displayLabel
                    val n = (langCounts[baseLabel] ?: 0) + 1
                    langCounts[baseLabel] = n
                    val label = if (n > 1) "$baseLabel #$n" else baseLabel
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                        .setId("ext:$i")
                        .setMimeType(subtitleMime(sub.url))
                        .setLanguage(sub.lang.ifBlank { null })
                        .setLabel(label)
                        .build()
                }
                if (subs.isNotEmpty()) setSubtitleConfigurations(subs)
            }
            .build()
        exo.setMediaSource(bundle.mediaSource(item, progressive = kind == FinderRules.StreamKind.DIRECT), startPositionMs)
        exo.prepare()
        exo.playWhenReady = keepPlaying
        // A new prepare is a new buffering episode: without this the ring would
        // hold the previous episode's 97% through a failover.
        endBuffering()
        beginBuffering()
        if (restartPreload && !isInlineHls) restartPreload(startPositionMs)
        // Probe HLS master playlist variants in the background so multi-quality
        // options populate even before ExoPlayer emits all video track groups.
        val isVariantOfCurrentMaster = lastMasterStreamKey != null &&
            _probedVariants.value.any { it.url == rawUrl }
        if (!isVariantOfCurrentMaster) {
            variantProbeJob?.cancel()
            _probedVariants.value = emptyList()
            lastMasterStreamKey = null
            if (kind == FinderRules.StreamKind.HLS || kind == FinderRules.StreamKind.DASH || isInlineHls) {
                lastMasterStreamKey = rawUrl
                variantProbeJob = scope.launch {
                    val startedAt = System.currentTimeMillis()
                    val result = runCatching { probe.probe(stream) }.getOrNull()
                    val tookMs = System.currentTimeMillis() - startedAt
                    DiagTrace.log(
                        "QUALITY_PROBE",
                        "kind=$kind ok=" + (result?.ok) + " status=" + (result?.status ?: 0) +
                            " variants=" + (result?.variants?.size ?: 0) + " took=" + tookMs + "ms url=" + rawUrl.take(80)
                    )
                    if (_session.value.current?.url != rawUrl) return@launch
                    val variants = result?.variants.orEmpty()
                    if (variants.isNotEmpty()) _probedVariants.value = variants
                    // One verdict, not two. The probe already fetched this
                    // manifest; when it comes back definitively dead the player
                    // must abandon the source now instead of waiting out the
                    // 8 s startup timeout and rediscovering the same failure
                    // (trace: 5 sources / 46.3 s / 0 first frames, every probe
                    // said ok=false status=0 while playback sat on the timeout).
                    if (result == null || result.ok) return@launch
                    if (_session.value.started || _session.value.failure != null) return@launch
                    if (!definitivelyDead(result, tookMs)) return@launch
                    DiagTrace.log(
                        "PLAY",
                        "probe-dead abandon status=" + result.status + " took=" + tookMs + "ms url=" + DiagTrace.urlPreview(rawUrl)
                    )
                    PlayFirstMetrics.onProbeDead()
                    fail(
                        PlaybackFailure(
                            "probe-dead",
                            "The source did not serve media (HTTP " + result.status + ").",
                            retryable = false
                        )
                    )
                }
            }
        }
        armStartupTimeout()
    }

    /**
     * Switch playback directly to a specific probed HLS rendition at the
     * current playback timestamp, preserving headers and subtitles.
     */
    fun selectProbedVariant(variant: HlsVariant) {
        val current = _session.value
        val curStream = current.current ?: return
        // DASH representations can share one MPD URL. In that case there is
        // no new media source to prepare; apply the selected rendition cap to
        // the existing adaptive track set instead of reloading the same URL.
        if (variant.url == curStream.url && variant.height > 0) {
            engine.setQualityCap(variant.height)
            _session.update { it.copy(notice = "Quality cap: ${variant.displayLabel()}") }
            showNoticeBriefly()
            return
        }
        val resumeAt = exo.currentPosition.coerceAtLeast(0L)
        val variantStream = curStream.copy(
            url = variant.url,
            name = listOfNotNull(curStream.name, variant.resolutionLabel().ifEmpty { null }).joinToString(" · ")
        )
        val updated = current.sources.toMutableList()
        if (current.index in updated.indices) {
            updated[current.index] = variantStream
        }
        _session.update {
            it.copy(
                sources = updated,
                failure = null,
                stallPrompt = false,
                notice = "Switching to ${variant.displayLabel()}"
            )
        }
        showNoticeBriefly()
        engine.selectVideoTrack(-1)
        prepareCurrent(resumeAt, keepPlaying = exo.playWhenReady, restartPreload = false)
    }

    /** Decode a base64/plain data:application/vnd.apple.mpegurl playlist to a local .m3u8 file. */
    private fun materializeInlineHls(dataUri: String): Uri? = runCatching {
        val comma = dataUri.indexOf(',')
        if (comma < 0) return@runCatching null
        val meta = dataUri.substring(0, comma)
        val payload = dataUri.substring(comma + 1)
        val bytes = if (meta.contains(";base64", ignoreCase = true)) {
            android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
        } else {
            java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
        }
        val text = bytes.toString(Charsets.UTF_8)
        if (!text.trimStart().startsWith("#EXTM3U")) {
            DiagTrace.log("PLAY", "inline HLS did not start with #EXTM3U (len=${bytes.size})")
            return@runCatching null
        }
        // Content-addressed filename so distinct titles/episodes never collide
        // on disk or in any URI-keyed player cache.
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .take(8)
            .joinToString("") { "%02x".format(it) }
        val dir = java.io.File(appContext.cacheDir, "nova_inline_playlists").apply { mkdirs() }
        // Remove legacy fixed-name playlist if present so it can never be reused.
        java.io.File(appContext.cacheDir, "nova_inline_playlist.m3u8").takeIf { it.exists() }?.delete()
        val out = java.io.File(dir, "inline_$hash.m3u8")
        if (!out.exists() || out.length() != bytes.size.toLong()) {
            out.writeBytes(bytes)
        } else {
            out.setLastModified(System.currentTimeMillis())
        }
        // Keep the cache folder bounded to the 8 most recently played playlists.
        dir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(8)
            ?.forEach { stale -> runCatching { stale.delete() } }
        Uri.fromFile(out)
    }.onFailure {
        DiagTrace.log("PLAY", "inline HLS decode failed: ${it.message}")
    }.getOrNull()

    /**
     * A dead CDN link often never errors, it just never answers. ARVIO times
     * out the first frame and moves on; so does Nova.
     */
    private fun armStartupTimeout() {
        startupJob?.cancel()
        startupJob = scope.launch {
            delay(STARTUP_TIMEOUT_MS)
            if (!_session.value.started && _session.value.failure == null) {
                fail(PlaybackFailure("timeout", "The stream did not start.", retryable = true))
            }
        }
    }

    /** Move to the next untried source, or surface the failure if none is left. */
    private fun fail(problem: PlaybackFailure) {
        AssistantMemory.record("FAIL", "Playback failure: ${problem.reason}.")
        startupJob?.cancel()
        stallJob?.cancel()
        endBuffering()
        val current = _session.value
        val curStream = current.current
        val curUrl = curStream?.url
        // Tell the producer which family just failed. The queue the viewer can
        // pick from is untouched; only the recovery fill stops re-buying it.
        runCatching { curStream?.let { failed -> onSourceFailed?.invoke(failed) } }
        val resumeAt = if (current.started) exo.currentPosition.coerceAtLeast(0L) else 0L
        // One-shot retry for header-caused 403/bad-http before blaming the
        // host or burning an automatic failover:
        //   - if the failing request already carried Referer/Origin, retry
        //     with those stripped (CDNs like hakunaymatata.com 403 on foreign
        //     Referer or spoofed browser User-Agent);
        //   - otherwise, retry with browser UA and matching origin Referer.
        val headerRetryAllowed = current.index >= 0 && retriedIndices.add(current.index)
        if (problem.reason == "bad-http" && !curUrl.isNullOrBlank() && headerRetryAllowed) {
            val currentHeaders = curStream.requestHeaders.safePlaybackHeaders()
            val hasRefOrOrigin = currentHeaders.keys.any {
                it.equals("Referer", ignoreCase = true) || it.equals("Origin", ignoreCase = true)
            }
            if (hasRefOrOrigin && recoveredOnce.add("hdr-strip:$curUrl")) {
                val stripped = currentHeaders.filterKeys { k ->
                    !k.equals("Referer", ignoreCase = true) &&
                        !k.equals("Origin", ignoreCase = true) &&
                        !k.equals("User-Agent", ignoreCase = true)
                }
                DiagTrace.log("PLAY", "bad-http one-shot retry with stripped headers url=" + DiagTrace.urlPreview(curUrl))
                val updatedStream = curStream.copy(
                    behaviorHints = (curStream.behaviorHints ?: dev.nova.tv.data.model.StreamHints()).copy(
                        proxyHeaders = dev.nova.tv.data.model.ProxyHeaders(request = stripped)
                    )
                )
                _session.update { s ->
                    s.copy(sources = s.sources.mapIndexed { idx, st -> if (idx == s.index) updatedStream else st })
                }
                prepareCurrent(resumeAt)
                return
            }
            if (!hasRefOrOrigin && recoveredOnce.add("hdr-add:$curUrl")) {
                val baseHeaders = currentHeaders.toMutableMap()
                if (baseHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    baseHeaders["User-Agent"] = playbackUserAgent
                }
                if (baseHeaders.keys.none { it.equals("Referer", ignoreCase = true) }) {
                    val origin = runCatching {
                        val u = java.net.URI(curUrl)
                        if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}/" else null
                    }.getOrNull()
                    if (origin != null) baseHeaders["Referer"] = origin
                }
                DiagTrace.log("PLAY", "bad-http one-shot retry with browser headers url=" + DiagTrace.urlPreview(curUrl))
                val updatedStream = curStream.copy(
                    behaviorHints = (curStream.behaviorHints ?: dev.nova.tv.data.model.StreamHints()).copy(
                        proxyHeaders = dev.nova.tv.data.model.ProxyHeaders(request = baseHeaders.safePlaybackHeaders())
                    )
                )
                _session.update { s ->
                    s.copy(sources = s.sources.mapIndexed { idx, st -> if (idx == s.index) updatedStream else st })
                }
                prepareCurrent(resumeAt)
                return
            }
        }
        DiagTrace.log("PLAY", "fail reason=" + problem.reason + " index=" + current.index + " source=" + (curStream?.name ?: "-") + " url=" + DiagTrace.urlPreview(curUrl))
        val updatedReasons = current.triedReasons + (current.index to problem.reason)
        if (current.index >= 0) {
            _session.update { it.copy(triedReasons = it.triedReasons + (current.index to problem.reason)) }
        }
        // Only genuine network problems count against a host; codec and
        // container failures say nothing about the server.
        if (serverEngine.isNetworkFailure(problem.reason)) {
            HostHealth.noteFailure(curUrl)
            serverEngine.noteNetworkFailure(curStream)
        }
        // Automatic options (§49): a hard failure usually means this
        // server does not carry the title (or its link is dead), so the
        // player moves on by itself — up to MAX_AUTO_FAILOVER_OPTIONS
        // automatic servers or MAX_AUTO_FAILOVER_TIME_MS elapsed, each
        // announced, resuming at the same spot.
        // One terminal decision per source index. The retry ladder above may
        // re-prepare the same index once; after that, a repeat failure for an
        // index that already moved on (or a queue that is already exhausted) is
        // a stale callback and must not touch the new attempt.
        if (current.index >= 0 && !terminalIndices.add(current.index)) {
            DiagTrace.log("PLAY", "failover ignored (index " + current.index + " already terminal) reason=" + problem.reason)
            return
        }
        if (queueExhausted) {
            DiagTrace.log("PLAY", "failover ignored (queue already exhausted) reason=" + problem.reason)
            return
        }
        val locked = serverEngine.isLocked(curStream)
        val next = if (locked) -1
            else nextFailoverIndex(current.sources, current.index, current.tried)
        val elapsedFailoverMs = if (autoFailoverStartedAt > 0L) System.currentTimeMillis() - autoFailoverStartedAt else 0L
        val timeBudgetLeft = elapsedFailoverMs < MAX_AUTO_FAILOVER_TIME_MS
        DiagTrace.log("PLAY", "failover decision locked=" + locked + " next=" + next + " auto=" + current.autoFailovers + "/" + MAX_AUTO_FAILOVER_OPTIONS + " elapsedMs=" + elapsedFailoverMs + " sources=" + current.sources.size)
        if (!locked && next >= 0 && autoFailoverAllowed(current.autoFailovers) && timeBudgetLeft) {
            PlayFirstMetrics.onFailover(next, lastErrorCode)
            performSwitch(
                next, resumeAt,
                "Source ${current.index + 1} failed (${problem.reason}) — trying source ${next + 1} of ${current.sources.size} (auto ${current.autoFailovers + 1}/$MAX_AUTO_FAILOVER_OPTIONS)",
                autoFailover = true
            )
        } else {
            // Three different states used to look identical here. Only true
            // exhaustion may start a recovery producer: a locked source is the
            // viewer's choice, and a spent §49 budget is the documented stop
            // rule, not permission to keep extracting behind the failure screen.
            val kind = classifyExhaustion(locked, next)
            val producer = producerEligible(kind, firstFrameReported, exhaustionNotified, onQueueExhausted != null)
            if (producer) {
                exhaustionNotified = true
                // Nothing else may mutate this session's queue from a stale
                // callback once recovery owns it.
                queueExhausted = true
            }
            // Publication order is load-bearing:
            //   1. session — appendSources sees failure != null and auto-selects
            //      whatever the producer delivers;
            //   2. callback — the ViewModel recovery job exists before any
            //      collector resumes and the host can join it;
            //   3. _failure — the host embed effect is gated on joining that job.
            _session.value = current.copy(
                triedReasons = updatedReasons,
                failure = problem,
                stallPrompt = false,
                notice = when {
                    producer -> "Checking more servers…"
                    kind == ExhaustionKind.AUTO_BUDGET && !timeBudgetLeft ->
                        "Stopped auto-switching after ${MAX_AUTO_FAILOVER_TIME_MS / 1000}s — pick another source"
                    kind == ExhaustionKind.AUTO_BUDGET ->
                        "$MAX_AUTO_FAILOVER_OPTIONS automatic servers tried — pick another source"
                    else -> null
                }
            )
            if (producer) {
                DiagTrace.log(
                    "PLAYFIRST",
                    "queue exhausted pre-first-frame index=" + current.index +
                        " sources=" + current.sources.size + " reason=" + problem.reason
                )
                onQueueExhausted?.invoke(problem)
            }
            _failure.value = problem
        }
    }

    private fun showNoticeBriefly() {
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(NOTICE_MS)
            _session.update { it.copy(notice = null) }
        }
    }

    /**
     * ARVIO's audio recovery ladder, in order: block a crashed audio decoder
     * and use the software one; pick a compatible AC-3 track when surround
     * output fails; fall back from passthrough to PCM. Each runs once per
     * source and keeps the viewer's position.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun tryRecoverSameSource(error: PlaybackException): Boolean {
        val source = _session.value.current?.url ?: return false
        val exoError = error as? ExoPlaybackException
        val decoderName = (exoError?.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException)
            ?.codecInfo?.name
            ?: (exoError?.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException)?.codecInfo?.name
        val audioRenderer = exoError?.type == ExoPlaybackException.TYPE_RENDERER &&
            exoError.rendererFormat?.sampleMimeType?.let { MimeTypes.isAudio(it) } == true
        if (audioRenderer && decoderName != null && bundle.renderers.blockAudioDecoder(decoderName, exoError?.rendererFormat)) {
            return restartInPlace()
        }
        val outputFailure = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
        val failedFormat = exoError?.rendererFormat ?: exo.audioFormat
        if (outputFailure && recoveredOnce.add("surround:$source")) {
            val alternate = compatibleSurroundTrack(failedFormat, exo.currentTracks)
            if (alternate != null) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setOverrideForType(alternate).build()
                return restartInPlace()
            }
        }
        if (outputFailure && bundle.renderers.blockAudioPassthrough(failedFormat)) {
            return restartInPlace()
        }
        return false
    }

    private fun restartInPlace(): Boolean {
        val resumeAt = exo.currentPosition.coerceAtLeast(0L)
        val keepPlaying = exo.playWhenReady
        exo.stop()
        exo.prepare()
        exo.seekTo(resumeAt)
        exo.playWhenReady = keepPlaying
        return true
    }

    // -- transport ----------------------------------------------------------

    /** The engine, for the one thing Compose cannot do: attach a Surface. */
    val player: ExoPlayer get() = exo

    /** True only while frames are actually advancing. */
    fun isPlaying(): Boolean = exo.isPlaying

    fun play() {
        if (released) return
        DiagTrace.log("PLAY", "play()")
        engine.play()
    }

    fun pause() {
        if (released) return
        DiagTrace.log("PLAY", "pause()")
        exo.playWhenReady = false
        engine.pause()
    }

    fun togglePlay() {
        if (released) return
        DiagTrace.log("PLAY", "togglePlay wasPlaying=${exo.isPlaying}")
        engine.togglePlayPause()
    }

    fun seekBy(deltaMs: Long) {
        lastSeekAt = System.currentTimeMillis()
        cancelFastForward()
        val stream = _session.value.current
        val target = when (val result = seekBy(exo.currentPosition, deltaMs, exo.duration)) {
            is SeekResult.SeekedTo -> result.targetMs
            is SeekResult.Clamped -> result.targetMs
            is SeekResult.Ignored -> return
        }
        val sessionNow = _session.value
        when (val d = seekEngine.decide(stream, target, deltaMs, exo.bufferedPosition, sessionNow.sources, sessionNow.index, sessionNow.tried)) {
            is SeekEngine.Decision.SeekTo -> {
                engine.seekTo(d.targetMs)
                if (stream != null) scheduleSeekCheck(stream, d.targetMs)
            }
            is SeekEngine.Decision.SwitchTo -> performSwitch(d.index, d.targetMs, "Switching source to skip")
            is SeekEngine.Decision.FastForward -> fastForwardTo(d.targetMs)
            is SeekEngine.Decision.Notice -> {
                _session.update { it.copy(notice = d.message) }
                showNoticeBriefly()
            }
            SeekEngine.Decision.Ignore -> Unit
        }
    }

    /** Short forward hop at double speed on a source that cannot jump. */
    private fun fastForwardTo(targetMs: Long) {
        ffPrevRate = currentRate
        engine.setPlaybackSpeed(2f)
        ffJob = scope.launch {
            while (true) {
                delay(FF_CHECK_MS)
                if (exo.currentPosition >= targetMs || !exo.isPlaying) break
            }
            ffJob = null
            engine.setPlaybackSpeed(ffPrevRate)
        }
    }

    private fun cancelFastForward() {
        if (ffJob != null) {
            ffJob?.cancel()
            ffJob = null
            engine.setPlaybackSpeed(ffPrevRate)
        }
    }

    /**
     * Learn whether this host honoured the seek. Polls until the player
     * is actually ready and playing (a seek into unbuffered territory
     * buffers for seconds — judging then would miss every verdict, and
     * the next skip would restart again). If the playhead restarted
     * from the beginning, recover at the target on a source that can
     * skip instead of leaving the viewer at zero.
     */
    private fun scheduleSeekCheck(stream: Stream, targetMs: Long) {
        scope.launch {
            val startedAt = System.currentTimeMillis()
            var waitedMs = 0L
            while (waitedMs <= SEEK_LEARN_WINDOW_MS) {
                delay(SEEK_CHECK_POLL_MS)
                waitedMs += SEEK_CHECK_POLL_MS
                val now = _session.value.current ?: return@launch
                if (now.url != stream.url) return@launch
                if (exo.playbackState != Player.STATE_READY || !exo.isPlaying) continue
                val elapsedSec = (System.currentTimeMillis() - startedAt) / 1000.0
                val expected = targetMs + (elapsedSec * currentRate * 1000).toLong()
                val pos = exo.currentPosition
                val honoured = seekEngine.adjudicate(pos, targetMs, expected)
                seekEngine.noteSeek(stream, honoured)
                if (!honoured) {
                    val sessionNow = _session.value
                    val alt = seekEngine.recoveryIndex(pos, targetMs, sessionNow.sources, sessionNow.index, sessionNow.tried)
                    if (alt >= 0) performSwitch(alt, targetMs, "Switching source to skip")
                }
                return@launch
            }
            // Never became ready+playing inside the window: leave the
            // host unjudged — a buffering (or paused) seek proves nothing.
        }
    }

    fun setRate(rate: Float) {
        currentRate = rate.coerceIn(0.25f, 3f)
        engine.setPlaybackSpeed(currentRate)
    }

    fun setResizeMode(mode: dev.nova.tv.player.engine.ResizeMode) {
        engine.setResizeMode(mode)
    }

    fun cycleResizeMode(): dev.nova.tv.player.engine.ResizeMode {
        engine.cycleResizeMode()
        return engine.state.value.resizeMode
    }

    /**
     * Global playback ceiling: auto allows 4K only when the measured
     * connection can sustain it; 1080p / 4k cap the rendition size.
     * Independent of the stall-downshift bitrate cap, and survives
     * source switches (only the bitrate cap resets per source).
     */
    fun setQualityCeiling(ceiling: String) {
        val (maxW, maxH) = when (ceiling) {
            "1080p" -> 1920 to 1080
            "720p" -> 1280 to 720
            "480p" -> 854 to 480
            "4k" -> 3840 to 2160
            // Never silently cap "auto" to 1080p on fresh sessions before ABR
            // throughput ramps up — that hid 1440p/4K options completely.
            else -> Int.MAX_VALUE to Int.MAX_VALUE
        }
        runCatching {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(maxW, maxH)
                .build()
        }
    }

    fun resumePosition(): Long = exo.currentPosition.coerceAtLeast(0L)

    fun release() {
        if (released) return
        released = true
        // Playback is over: deferred discovery/sync work may resume.
        PlaybackGate.exit()
        DiagTrace.log("PLAY", "release() stop+clear+release url=${DiagTrace.urlPreview(_session.value.current?.url)}")
        preloadTicker?.cancel()
        variantProbeJob?.cancel()
        preloader.release()
        startupJob?.cancel()
        stallJob?.cancel()
        noticeJob?.cancel()
        ffJob?.cancel()
        endBuffering()
        runCatching {
            exo.playWhenReady = false
            exo.pause()
            exo.stop()
            exo.clearMediaItems()
        }
        runCatching { engine.release() }
        runCatching { exo.release() }
        scope.cancel()
    }

    /** Turn an engine error into a reason the caller can act on. */
    private fun classify(error: PlaybackException): PlaybackFailure = classifyError(error.errorCode, error.message)

    companion object {
        /**
         * With probed sources a dead start is obvious sooner than ARVIO's
         * 20 s: drop it after 8 s, and say "still connecting" from 4 s so
         * the screen never looks frozen.
         */
        const val STARTUP_TIMEOUT_MS = 8_000L
        /**
         * How long playback gets with picture before a subtitle list that
         * arrived mid-buffer is applied (one re-prepare per source).
         */
        private const val SUBTITLE_APPLY_DELAY_MS = 2_500L
        const val MAX_AUTO_FAILOVER_TIME_MS = 45_000L
        private const val AUTO_4K_MIN_BPS = 25_000_000L
        private const val FF_CHECK_MS = 250L
        private const val SEEK_CHECK_POLL_MS = 700L
        private const val SEEK_LEARN_WINDOW_MS = 9_000L
        private const val STILL_CONNECTING_MS = 4_000L
        private const val PREWARM_COUNT = 2
        private const val SEEK_GRACE_MS = 4_000L
        private const val NOTICE_MS = 4_000L
        private const val PRELOAD_TICK_MS = 500L
        private const val BUFFER_TICK_MS = 150L
        private const val BITRATE_MARGIN = 0.7
        private const val MIN_BITRATE_CAP = 600_000
        /** Clips shorter than 60s on non-live playback are pre-roll/popup ads or bumpers. */
        private const val MIN_FEATURE_DURATION_MS = 60_000L

        internal fun classifyError(code: Int, message: String?): PlaybackFailure = when (code) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                PlaybackFailure("bad-http", "The server refused this stream.", retryable = false)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                PlaybackFailure("network", "Network unreachable.", retryable = true)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT ->
                PlaybackFailure("timeout", "The stream timed out.", retryable = true)
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                PlaybackFailure("container", "This format cannot be decoded.", retryable = false)
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                PlaybackFailure("decoder", "The device decoder rejected this stream.", retryable = false)
            else -> PlaybackFailure("unknown", message ?: "Playback failed.", retryable = true)
        }

        /** ARVIO defaults unknown subtitle files to SubRip; so does Nova. */
        internal fun subtitleMime(url: String): String =
            dev.nova.tv.player.subtitle.SubtitleEnricher.subtitleMimeFor(url)
    }
}

/**
 * Counts rebuffers in a sliding minute. Pure, so the thresholds are tested.
 */
class StallTracker {
    private val times = ArrayDeque<Long>()

    /** Record a rebuffer; true when the source should be abandoned. */
    fun note(now: Long): Boolean {
        times.addLast(now)
        while (times.isNotEmpty() && now - times.first() > WINDOW_MS) times.removeFirst()
        return times.size >= MAX_STALLS
    }

    fun reset() = times.clear()

    companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_STALLS = 3
        const val LONG_STALL_MS = 8_000L
    }
}

data class PlaybackFailure(
    val reason: String,
    val message: String,
    val retryable: Boolean
)

/**
 * Shared quality-panel option built from ExoPlayer live tracks, probed HLS
 * master variants (`#EXT-X-STREAM-INF`), adaptive height caps, and alternate
 * quality sources for the same title.
 */
data class QualityPanelItem(
    val label: String,
    val detail: String?,
    val selected: Boolean,
    val onClick: () -> Unit
)

/**
 * Assemble quality options for both TV and Mobile player panels so viewers
 * never hit an almost-empty Quality menu when a stream or title has multiple
 * renditions or sources available.
 */
fun buildQualityPanelItems(
    player: NovaPlayer,
    engine: PlayerEngineState,
    session: NovaPlayer.Session,
    probedVariants: List<HlsVariant>,
    onDone: () -> Unit
): List<QualityPanelItem> {
    val items = ArrayList<QualityPanelItem>()
    val activeRes = when {
        engine.currentVideoHeight >= 2000 -> "4K"
        engine.currentVideoHeight >= 1400 -> "1440p"
        engine.currentVideoHeight > 0 -> "${engine.currentVideoHeight}p"
        else -> null
    }
    val autoSelected = engine.isAutoQuality && engine.maxVideoHeight == Int.MAX_VALUE
    items.add(
        QualityPanelItem(
            label = "Auto",
            detail = if (autoSelected && activeRes != null) "Now $activeRes · Adaptive" else "Adaptive",
            selected = autoSelected,
            onClick = {
                player.engine.selectVideoTrack(-1)
                onDone()
            }
        )
    )

    // 1. Live ExoPlayer ABR video tracks (sorted highest-to-lowest by ExoPlayerEngine).
    val liveTracks = engine.videoTracks
    if (liveTracks.size >= 2) {
        liveTracks.forEach { track ->
            val unsupportedNote = if (!track.isSupported) " · Unsupported" else ""
            items.add(
                QualityPanelItem(
                    label = track.displayLabel(),
                    detail = if (track.index == engine.selectedVideoIndex && !engine.isAutoQuality) {
                        "Locked$unsupportedNote"
                    } else if (!track.isSupported) {
                        "Device may not decode"
                    } else {
                        "In-stream rendition"
                    },
                    selected = !engine.isAutoQuality && track.index == engine.selectedVideoIndex,
                    onClick = {
                        player.engine.selectVideoTrack(track.index)
                        onDone()
                    }
                )
            )
        }
    } else if (probedVariants.size >= 2) {
        // 2. Fallback: ExoPlayer exposed < 2 video tracks, but StreamProbe parsed
        // real #EXT-X-STREAM-INF renditions directly from the HLS master playlist.
        val currentUrl = session.current?.url
        probedVariants.forEach { variant ->
            val isCurrent = currentUrl == variant.url
            items.add(
                QualityPanelItem(
                    label = variant.displayLabel(),
                    detail = if (isCurrent) "Playing · HLS variant" else "HLS master variant",
                    selected = isCurrent,
                    onClick = {
                        player.selectProbedVariant(variant)
                        onDone()
                    }
                )
            )
        }
    } else if (liveTracks.size == 1) {
        val only = liveTracks.first()
        items.add(
            QualityPanelItem(
                label = only.displayLabel(),
                detail = "Only rendition in this source",
                selected = !engine.isAutoQuality && only.index == engine.selectedVideoIndex,
                onClick = {
                    player.engine.selectVideoTrack(only.index)
                    onDone()
                }
            )
        )
    }

    // 3. Adaptive resolution ceiling caps whenever the source supports adaptation.
    val canCap = liveTracks.size >= 2 || probedVariants.size >= 2
    if (canCap) {
        val caps = listOf(2160 to "Cap at 4K", 1080 to "Cap at 1080p", 720 to "Cap at 720p", 480 to "Cap at 480p")
        caps.forEach { (maxH, label) ->
            val selected = engine.isAutoQuality && engine.maxVideoHeight == maxH
            items.add(
                QualityPanelItem(
                    label = label,
                    detail = "Data saver / stability cap",
                    selected = selected,
                    onClick = {
                        player.engine.setQualityCap(maxH)
                        onDone()
                    }
                )
            )
        }
    }

    // 4. Same-addon quality / mirror options FIRST (so users switch 1080p/720p/mirrors
    // inside Quality at the current timestamp instead of flooding the Sources list).
    val currentIdx = session.index
    val currentGroup = session.current?.behaviorHints?.bingeGroup
    val isAddonGroup = currentGroup?.startsWith("addon:") == true
    val rankOf: (Stream) -> Int = { s ->
        val q = s.quality.lowercase()
        when {
            "4k" in q || "2160" in q -> 2160
            "1440" in q -> 1440
            "1080" in q -> 1080
            "720" in q -> 720
            "480" in q -> 480
            "360" in q -> 360
            else -> 0
        }
    }
    if (isAddonGroup) {
        val siblings = session.sources.withIndex()
            .filter { (_, s) -> s.behaviorHints?.bingeGroup == currentGroup }
            .sortedByDescending { (_, s) -> rankOf(s) }
        if (siblings.size > 1) {
            siblings.forEachIndexed { pos, (i, s) ->
                val isPlaying = i == currentIdx
                val qLabel = s.quality.takeIf { it.isNotBlank() } ?: "Option ${pos + 1}"
                val mirrorDetail = s.title
                    ?.replace(s.sourceName, "", ignoreCase = true)
                    ?.replace('\n', ' ')
                    ?.trim(' ', '·', '-', ':')
                    ?.take(34)
                    ?.ifBlank { "Mirror ${pos + 1}" }
                    ?: "Mirror ${pos + 1}"
                items.add(
                    QualityPanelItem(
                        label = qLabel,
                        detail = if (isPlaying) "Playing" else mirrorDetail,
                        selected = isPlaying,
                        onClick = {
                            if (!isPlaying) player.selectSource(i)
                            onDone()
                        }
                    )
                )
            }
            return items
        }
    }

    // 5. Other quality sources for this exact title (especially useful for MP4
    // or single-variant HLS where only 1 rendition exists inside the stream).
    val altSources = session.sources.withIndex()
        .filter { (i, s) -> i != currentIdx && s.isPlayable && i !in session.tried }
        .sortedByDescending { (_, s) -> rankOf(s) }
        .take(6)
    altSources.forEach { (i, s) ->
        val qLabel = s.quality.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
        items.add(
            QualityPanelItem(
                label = "${qLabel}${s.label}".take(46),
                detail = "Switch source at current time",
                selected = false,
                onClick = {
                    player.selectSource(i)
                    onDone()
                }
            )
        )
    }
    return items
}

/** One deduplicated addon row inside NovaPlayer's `Sources -> Addons` tab. */
data class GroupedAddonOption(
    val index: Int,
    val label: String,
    val detail: String,
    val selected: Boolean
)

/**
 * Collapses multiple mirror/quality entries from the same addon (`bingeGroup = "addon:<id>"`)
 * into a single clean source row (e.g. `Addon Latam` · `1080P` · `3 options`).
 * All mirror/quality variants remain accessible inside `Quality`.
 */
fun groupedAddonOptions(session: NovaPlayer.Session): List<GroupedAddonOption> {
    val rankOf: (Stream) -> Int = { s ->
        val q = s.quality.lowercase()
        when {
            "4k" in q || "2160" in q -> 2160
            "1440" in q -> 1440
            "1080" in q -> 1080
            "720" in q -> 720
            "480" in q -> 480
            else -> 0
        }
    }
    return session.sources.withIndex()
        .filter { !it.value.isWebsiteServer }
        .groupBy { (_, s) ->
            s.behaviorHints?.bingeGroup?.takeIf { it.isNotBlank() }
                ?: "addon:${s.sourceName.ifBlank { s.label }.lowercase()}"
        }
        .mapNotNull { (_, pairs) ->
            val active = pairs.firstOrNull { it.index == session.index }
            val best = active ?: pairs.maxByOrNull { (_, s) -> rankOf(s) } ?: return@mapNotNull null
            val isSelected = active != null
            val tried = best.index in session.tried && !isSelected
            val failReason = session.triedReasons[best.index]
            val name = best.value.sourceName.ifBlank {
                best.value.name?.substringBefore("·")?.trim().orEmpty()
            }.ifBlank { best.value.label }
            val detail = when {
                isSelected -> "Playing"
                tried && !failReason.isNullOrBlank() -> "Failed ($failReason)"
                tried -> "Failed"
                best.value.quality.isNotBlank() && pairs.size > 1 -> "${best.value.quality} · ${pairs.size} options"
                best.value.quality.isNotBlank() -> best.value.quality
                pairs.size > 1 -> "${pairs.size} options"
                else -> "Addon"
            }
            GroupedAddonOption(
                index = best.index,
                label = name,
                detail = detail,
                selected = isSelected
            )
        }
}
