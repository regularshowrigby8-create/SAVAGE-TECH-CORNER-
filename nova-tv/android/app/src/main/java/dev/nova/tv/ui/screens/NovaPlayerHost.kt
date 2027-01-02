package dev.nova.tv.ui.screens

import dev.nova.tv.data.repo.DirectSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nova.tv.NovaApplication
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.player.NovaPlayer
import dev.nova.tv.player.PlayFirstConfig
import dev.nova.tv.player.embedCandidate
import dev.nova.tv.ui.player.PlayerSurface
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns the player for one playback request.
 *
 * Every ranked source goes into one [NovaPlayer] as a failover queue, and
 * sources that keep arriving from the finders are appended while it plays.
 * The player is seeded with the bandwidth the probe measured, so the first
 * segment is fetched at the right quality instead of the 1 Mbit/s default.
 *
 * Progress is saved every few seconds and on exit, which is what Continue
 * Watching and Resume read.
 */
@Composable
fun NovaPlayerHost(
    request: PlaybackRequest,
    viewModel: NovaViewModel,
    /** The chrome drawn over the video: D-pad on TV, touch on phones. */
    surface: @Composable (player: NovaPlayer, title: String) -> Unit = { player, title ->
        PlayerSurface(player = player, title = title, viewModel = viewModel)
    }
) {
    val context = LocalContext.current
    val app = context.applicationContext as NovaApplication
    val state by viewModel.state.collectAsStateWithLifecycle()

    val player = remember(request.token) {
        NovaPlayer(
            context, app.http, request.bandwidthEstimate,
            preferredAudioLanguage = if (state.preferEnglishAudio) "en" else null,
            initialPreload = state.preload,
            // §50: picked native-server entries are checked on click by the
            // server playback engine; a resolved link persists like a
            // background import so the server is instant next time.
            // Play-first skips the live validator here as well: no pre-play
            // HLS/segment check, ExoPlayer is the test.
            serverResolver = { entry ->
                if (state.playFirst) app.serverPlaybackEngine.resolveRaw(entry)
                else app.serverPlaybackEngine.resolve(entry)
            },
            // §54: real-use health for the native fleet — a picked
            // server that resolves clears its strikes; one that fails
            // three picks in a row stops being offered on titles.
            onServerOutcome = { entry, ok ->
                val pid = entry.behaviorHints?.bingeGroup
                    ?.removePrefix("website:native:")
                    ?.takeIf { it.isNotBlank() && ':' !in it }
                if (pid != null) {
                    if (ok) app.library.noteNativeResolveSuccess(pid)
                    else if (app.serverPlaybackEngine.shouldStrike(entry)) {
                        app.library.noteNativeResolveFailure(pid)
                    }
                }
            },
            // Quiet, capped background fill only AFTER first frame; resolve
            // itself was cancelled on play tap.
            onFirstFrame = {
                if (state.playFirst) viewModel.startPlayFirstBackgroundFill(request)
            },
            maxQueueSize = if (state.playFirst) PlayFirstConfig.MAX_CANDIDATES else Int.MAX_VALUE,
            onQueueExhausted = {
                // True exhaustion before the first frame only: the ViewModel
                // re-checks playFirst, playback token and title identity, so a
                // stale closure can never start a producer for the wrong title.
                if (state.playFirst) viewModel.startPlayFirstFailureFill(request)
            },
            // Every abandoned source teaches the fill one family to skip. The
            // queue stays intact — this only stops recovery from re-serving the
            // mirrors that just failed.
            onSourceFailed = { failed -> viewModel.noteSourceFailure(failed) },
            onServerResolved = { resolved ->
                val url = resolved.url
                if (!url.isNullOrBlank()) {
                    val key = app.library.directKey(request.meta, request.season, request.episode)
                    app.library.addDirectSources(
                        key,
                        listOf(
                            DirectSource(
                                key, url,
                                resolved.name?.takeIf { it.isNotBlank() } ?: resolved.sourceName,
                                resolved.requestHeaders["Referer"]?.takeIf { it.isNotBlank() },
                                headers = resolved.requestHeaders,
                                subtitles = resolved.videoSubtitles
                            )
                        )
                    )
                }
            }
        )
    }

    LaunchedEffect(request.token) {
        player.load(request.streams, request.startIndex, request.startPositionMs, request.subtitles)
        // The saved speed applies to this title, not only to the one it was set on.
        player.setRate(state.playbackRate)
    }

    LaunchedEffect(request.token, state.qualityCeiling) {
        player.setQualityCeiling(state.qualityCeiling)
    }

    // Subtitles arrive after playback starts (a separate addon call).
    LaunchedEffect(request.token, request.subtitles) {
        player.setSubtitles(request.subtitles)
    }

    // Automatic OpenSubtitles v3 backup: only runs when primary streams/addons provided 0 captions.
    LaunchedEffect(request.token) {
        delay(1_500L)
        if (player.session.value.subtitles.isEmpty() && request.meta.id.startsWith("tt")) {
            val backupSubs = runCatching {
                dev.nova.tv.player.subtitle.SubtitleEnricher.fetchOpenSubtitlesV3(
                    http = app.http,
                    imdbId = request.meta.id,
                    isSeries = request.meta.type.equals("series", ignoreCase = true),
                    season = request.season,
                    episode = request.episode
                )
            }.getOrDefault(emptyList())
            if (backupSubs.isNotEmpty() && player.session.value.subtitles.isEmpty()) {
                player.setSubtitles(backupSubs)
            }
        }
    }

    // Late sources join the failover queue only when they match this exact
    // title + episode. Declared before the embed effect: its candidate pool is
    // the live queue plus everything that arrived after Play.
    val live = state.detail?.takeIf {
        it.meta.id == request.meta.id &&
            it.meta.type == request.meta.type &&
            it.season == request.season &&
            it.episode == request.episode
    }?.sources?.streams

    // Automatic WebView Embed Fallback: last resort, after the recovery
    // producer (failure fill, then legacy escalation) has had its turn.
    val failure by player.failure.collectAsStateWithLifecycle()
    val embedLaunched = remember(request.token) { java.util.concurrent.atomic.AtomicBoolean(false) }
    LaunchedEffect(request.token, failure) {
        if (failure == null) return@LaunchedEffect
        if (state.playFirst) {
            // A fixed grace timer is wrong in both directions: fill latency *is*
            // extractor latency, so a short timer steals titles the fill was
            // about to save and a long one waits after the fill already failed.
            // Join the producer instead, under one deadline spent inside the
            // §49 budget rather than added after it.
            val joined = withTimeoutOrNull(PlayFirstConfig.FAILURE_FILL_JOIN_MS) {
                viewModel.awaitPlayFirstRecovery(request.token)
                true
            }
            DiagTrace.log("PLAYFIRST", "embed grace join=" + if (joined == true) "complete" else "timeout")
        }
        val session = player.session.value
        // The `failure` that triggered this effect is stale by construction.
        if (session.failure == null || session.started) return@LaunchedEffect
        if (player.hasUntriedSource()) return@LaunchedEffect
        // Identity, not headers: the old rule matched a Referer or a provider
        // name inside a direct URL, which opened the VidRock *docs* page.
        val pool = (session.sources + live.orEmpty()).distinctBy { it.url }
        val candidate = embedCandidate(pool, session.tried, session.sources) ?: return@LaunchedEffect
        // Consume the one-shot at launch, not at the first failure: a failure
        // with no candidate used to disarm the fallback for the whole token.
        if (!embedLaunched.compareAndSet(false, true)) return@LaunchedEffect
        player.markEmbedLaunched()
        dev.nova.tv.player.embed.EmbedFallbackActivity.launch(
            context = context,
            embedUrl = candidate.url.orEmpty(),
            title = request.title,
            serverName = candidate.name.orEmpty()
        )
    }

    LaunchedEffect(request.token, live) {
        // Play-first: a queue full of already-tried rows must not lock the
        // recovered winners out. Post-first-frame fill never reclaims.
        if (!live.isNullOrEmpty()) player.appendSources(live, reclaimExhausted = state.playFirst)
    }

    LaunchedEffect(request.token) {
        while (true) {
            delay(PROGRESS_EVERY_MS)
            if (player.session.value.started) {
                viewModel.saveProgress(request, player.resumePosition(), player.durationMs(), player.session.value.current)
            }
        }
    }

    val session by player.session.collectAsStateWithLifecycle()
    LaunchedEffect(session.ended) {
        if (session.ended) {
            viewModel.saveProgress(request, player.durationMs(), player.durationMs(), session.current)
            viewModel.onPlaybackEnded()
        }
    }

    DisposableEffect(request.token) {
        dev.nova.tv.data.repo.DiagTrace.log("PLAY", "host mount title=${request.title} token=${request.token}")
        onDispose {
            dev.nova.tv.data.repo.DiagTrace.log("PLAY", "host dispose -> release title=${request.title} token=${request.token}")
            if (player.session.value.started && !player.session.value.ended) {
                viewModel.saveProgress(request, player.resumePosition(), player.durationMs(), player.session.value.current)
            }
            player.release()
        }
    }

    surface(player, request.title)
}

private const val PROGRESS_EVERY_MS = 10_000L
