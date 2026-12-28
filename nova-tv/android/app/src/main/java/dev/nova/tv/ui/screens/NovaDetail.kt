package dev.nova.tv.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.nova.tv.finder.SourceEntry
import dev.nova.tv.finder.SourceEntryState
import dev.nova.tv.finder.stateCaption
import dev.nova.tv.data.model.Stream
import dev.nova.tv.ui.components.EpisodeCard
import dev.nova.tv.ui.components.FilterChip
import dev.nova.tv.ui.components.FocusableRow
import dev.nova.tv.ui.components.PrimaryButton
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.focus.PivotScroll
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaType

/**
 * A title's page.
 *
 * Sources are found in the background the moment it opens; the viewer sees
 * one Play button that becomes live as soon as anything playable is ranked.
 * The source list exists but stays behind a button, because most people
 * just want to press Play. Series get season chips and an episode row.
 */
@Composable
fun DetailScreen(state: NovaState, viewModel: NovaViewModel) {
    val detail = state.detail ?: return
    val title = detail.title
    val primary = remember(title.id) { FocusRequester() }
    val reduced = LocalReduceMotion.current

    LaunchedEffect(title.id) {
        withFrameNanos { }
        runCatching { primary.requestFocus() }
    }
    // The sheet held focus; when it closes, give it back to Play so the remote never goes dead.
    var sheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(detail.showSources) {
        if (sheetWasOpen && !detail.showSources) {
            withFrameNanos { }
            runCatching { primary.requestFocus() }
        }
        sheetWasOpen = detail.showSources
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background)
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false)
    ) {
        // Slow push-in on the backdrop: the page feels alive without moving anything you read.
        val zoom = if (reduced) 1f else {
            val t = rememberInfiniteTransition(label = "kenburns")
            val z by t.animateFloat(1f, 1.08f, infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Reverse), label = "zoom")
            z
        }
        val art = title.background ?: title.poster
        if (!art.isNullOrBlank()) {
            AsyncImage(
                model = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom }
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to NovaPalette.background, 0.45f to NovaPalette.background.copy(alpha = 0.82f), 0.85f to Color.Transparent)
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.45f to Color.Transparent, 1f to NovaPalette.background)
            )
        )

        Column(
            Modifier
                .fillMaxSize()
                .padding(start = NovaSpace.safeHorizontal + 24.dp, top = NovaSpace.safeVertical + 36.dp)
        ) {
            Column(Modifier.fillMaxWidth(0.55f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TitleArt(title, maxHeight = 120.dp)
                InfoLine(detail)
                val overview = detail.currentVideo?.overview?.takeIf { it.isNotBlank() } ?: title.description
                if (overview.isNotBlank()) {
                    Text(overview, style = NovaType.body.copy(color = NovaPalette.textPrimary.copy(alpha = 0.85f)), maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(26.dp))
            Actions(detail, viewModel, primary, state.finderLog.lastOrNull().orEmpty(), state.deadNativeCount)
            Spacer(Modifier.height(14.dp))
            dev.nova.addon.ui.AddonLaneDetailCard(
                title = title.name,
                imdbId = detail.streamId.ifBlank { title.id },
                isSeries = detail.isSeries,
                season = detail.season,
                episode = detail.episode
            )

            if (detail.isSeries && title.videos.isNotEmpty()) {
                Spacer(Modifier.weight(1f))
                Episodes(detail, viewModel)
                Spacer(Modifier.height(NovaSpace.safeVertical))
            }
        }

        AnimatedVisibility(
            visible = detail.showSources,
            enter = if (reduced) fadeIn(tween(0)) else slideInHorizontally(tween(260)) { it } + fadeIn(),
            exit = if (reduced) fadeOut(tween(0)) else slideOutHorizontally(tween(200)) { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            SourceSheet(
                detail.sources.streams,
                detail.resolving,
                detail.fromDualAudio,
                detail.streamId,
                viewModel,
                detail.sources.entries,
                state.finderLog.lastOrNull().orEmpty(),
                state.deadNativeCount
            )
        }
    }
}

@Composable
private fun InfoLine(detail: DetailState) {
    val title = detail.title
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (detail.isSeries) {
            Text("S${detail.season} E${detail.episode}", style = NovaType.body, color = NovaPalette.textPrimary)
            detail.currentVideo?.let { Text(it.label, style = NovaType.body, color = NovaPalette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (title.shortInfo.isNotBlank()) Text(title.shortInfo, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        detail.sources.streams.firstOrNull()?.quality?.takeIf { it.isNotBlank() }?.let { Badge(it) }
    }
}

@Composable
private fun Badge(text: String) {
    Text(
        text,
        style = NovaType.meta.copy(color = NovaPalette.textPrimary),
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    )
}

@Composable
private fun Actions(
    detail: DetailState,
    viewModel: NovaViewModel,
    primary: FocusRequester,
    latestActivity: String,
    deadNativeCount: Int
) {
    val streams = detail.sources.streams
    val ready = streams.isNotEmpty()
    val resume = detail.resume
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        val label = when {
            ready && resume != null -> "Resume"
            ready -> "Play"
            detail.resolving -> "Finding sources" + dots()
            else -> "Not available yet"
        }
        PrimaryButton(
            label = label,
            icon = if (ready) Icons.Filled.PlayArrow else null,
            modifier = Modifier.focusRequester(primary)
        ) {
            if (ready) viewModel.play(0) else if (!detail.resolving) viewModel.retrySources()
        }
        if (ready && resume != null) SecondaryButton("From start") { viewModel.play(0, fromStart = true) }
        if (!ready && !detail.resolving) SecondaryButton("Try again", icon = Icons.Filled.Refresh, onClick = viewModel::retrySources)
        SecondaryButton(
            if (detail.inList) "In My List" else "My List",
            icon = if (detail.inList) Icons.Filled.Check else Icons.Filled.Add,
            onClick = viewModel::toggleMyList
        )
        if (streams.size > 1 || detail.sources.entries.size > 1) SecondaryButton(
            if (detail.sources.entries.isNotEmpty()) {
                "Sources  ${detail.sources.readyCount} ready \u00b7 ${detail.sources.entries.size}"
            } else {
                "Sources  ${streams.size}"
            },
            onClick = viewModel::toggleSourcesSheet
        )
        SecondaryButton(
            if (detail.titleFinding) detail.findStatus.ifBlank { "Finding sources\u2026" } else "Find sources",
            icon = Icons.Filled.Search,
            onClick = { if (!detail.titleFinding) viewModel.runTitleFinder() }
        )
        if (ready) SecondaryButton("Download", onClick = viewModel::downloadBest)
    }
    val statusLine = when {
        detail.titleFinding && detail.findStatus.isNotBlank() -> detail.findStatus
        detail.resolving && latestActivity.isNotBlank() -> latestActivity
        detail.sources.entries.isNotEmpty() -> {
            val readyN = detail.sources.entries.count { it.state == SourceEntryState.READY }
            val checkingN = detail.sources.entries.count { it.state == SourceEntryState.RESOLVING }
            val listedN = detail.sources.entries.count { it.state == SourceEntryState.LISTED }
            val failedN = detail.sources.entries.count { it.state == SourceEntryState.FAILED || it.state == SourceEntryState.UNAVAILABLE }
            buildList {
                if (readyN > 0) add("$readyN ready")
                if (checkingN > 0) add("$checkingN checking")
                if (listedN > 0) add("$listedN listed")
                if (failedN > 0) add("$failedN failed")
                if (deadNativeCount > 0) add("$deadNativeCount paused")
            }.joinToString(" \u00b7 ")
        }
        latestActivity.isNotBlank() -> latestActivity
        else -> ""
    }
    if (statusLine.isNotBlank()) {
        Text(
            statusLine,
            style = NovaType.meta,
            color = if (detail.resolving || detail.titleFinding) NovaPalette.accent else NovaPalette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp)
        )
    }
    if (detail.aiFallbackLoading || detail.aiFallbackSuggestions.isNotEmpty() || (detail.aiFallbackMessage.isNotBlank() && !ready)) {
        Column(
            modifier = Modifier
                .padding(top = 10.dp)
                .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (detail.aiFallbackLoading) "AI probing backup servers\u2026"
                else detail.aiFallbackMessage.ifBlank { "AI backup ready" },
                style = NovaType.meta,
                color = NovaPalette.accent
            )
            detail.aiFallbackSuggestions.take(2).forEach { srv ->
                PrimaryButton(
                    label = "Play on ${srv.name}",
                    icon = Icons.Filled.PlayArrow
                ) {
                    viewModel.playAiSuggestion(srv)
                }
            }
        }
    }
    if (resume != null && ready) {
        Box(Modifier.padding(top = 12.dp).width(160.dp).height(3.dp).background(Color.White.copy(alpha = 0.2f))) {
            Box(Modifier.fillMaxWidth(resume.fraction.coerceIn(0.02f, 1f)).fillMaxHeight().background(NovaPalette.accent))
        }
    }
}

/** Three animated dots for the one thing that waits. */
@Composable
private fun dots(): String {
    if (LocalReduceMotion.current) return "…"
    val t = rememberInfiniteTransition(label = "dots")
    val n by t.animateFloat(0f, 3.99f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "n")
    return ".".repeat(n.toInt()).padEnd(3, ' ')
}

@Composable
private fun Episodes(detail: DetailState, viewModel: NovaViewModel) {
    val title = detail.title
    val seasons = title.seasons.filter { it > 0 }.ifEmpty { title.seasons }
    val episodes = title.episodes(detail.season)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (seasons.size > 1) {
            LazyRow(modifier = Modifier.arvioDpadFocusGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(seasons, key = { it }) { s ->
                    FilterChip("Season $s", selected = s == detail.season) { viewModel.selectSeason(s) }
                }
            }
        }
        PivotScroll(parentFraction = 0.02f) {
            LazyRow(
                modifier = Modifier.arvioDpadFocusGroup(),
                contentPadding = PaddingValues(end = 120.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(episodes, key = { "${it.season}:${it.episode}" }) { v ->
                    EpisodeCard(
                        number = v.episode,
                        name = v.label,
                        thumbnail = v.thumbnail,
                        selected = v.episode == detail.episode,
                        progress = if (v.episode == detail.episode) detail.resume?.fraction ?: 0f else 0f,
                        onClick = {
                            if (v.episode == detail.episode && detail.sources.streams.isNotEmpty()) viewModel.play(0)
                            else viewModel.selectEpisode(v.season, v.episode)
                        }
                    )
                }
            }
        }
    }
}

/** Every ranked source, best first. Hidden until asked for. */
@Composable
private fun SourceSheet(
    streams: List<Stream>,
    resolving: Boolean,
    fromDualAudio: Boolean,
    streamId: String,
    viewModel: NovaViewModel,
    entries: List<SourceEntry> = emptyList(),
    latestActivity: String = "",
    deadNativeCount: Int = 0
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    // Separate Added websites, Imported links, and Servers into distinct sections
    // while keeping every entry's original ranked index intact for play() & failover.
    val entryByUrl = remember(entries) {
        entries.mapNotNull { e -> e.stream?.url?.let { it to e } }.toMap()
    }
    val sections = remember(streams) {
        dev.nova.tv.finder.SourceCategories.sections(streams)
    }
    val listState = rememberLazyListState()
    LaunchedEffect(fromDualAudio, sections) {
        if (fromDualAudio) {
            var pos = 0
            for ((label, laneEntries) in sections) {
                if (label.contains("Dual Audio", ignoreCase = true)) {
                    listState.scrollToItem(pos)
                    break
                }
                pos += 1 + laneEntries.size
            }
        }
    }
    val firstIndex = sections.firstOrNull()?.second?.firstOrNull()?.first ?: -1
    Column(
        Modifier
            .width(560.dp)
            .fillMaxHeight()
            .background(NovaPalette.surface.copy(alpha = 0.98f))
            .padding(horizontal = 24.dp, vertical = NovaSpace.safeVertical)
            .focusGroup()
            // Modal: D-pad stays in the sheet until Back closes it.
            .focusProperties { onExit = { cancelFocusChange() } }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sources", style = NovaType.sectionTitle)
            Spacer(Modifier.weight(1f))
            if (!resolving && deadNativeCount > 0) {
                SecondaryButton("Restore ($deadNativeCount)") { viewModel.reviveAllDeadNative() }
                Spacer(Modifier.width(8.dp))
            }
            if (!resolving) SecondaryButton("Sweep servers") { viewModel.sweepServers() }
        }
        val summary = remember(entries) {
            val readyN = entries.count { it.state == SourceEntryState.READY }
            val checkingN = entries.count { it.state == SourceEntryState.RESOLVING }
            val listedN = entries.count { it.state == SourceEntryState.LISTED }
            val failedN = entries.count { it.state == SourceEntryState.FAILED || it.state == SourceEntryState.UNAVAILABLE }
            buildList {
                if (readyN > 0) add("$readyN ready")
                if (checkingN > 0) add("$checkingN checking")
                if (listedN > 0) add("$listedN listed")
                if (failedN > 0) add("$failedN failed")
            }.joinToString(" \u00b7 ")
        }
        if (summary.isNotBlank() || latestActivity.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    resolving && latestActivity.isNotBlank() -> latestActivity
                    summary.isNotBlank() && latestActivity.isNotBlank() -> "$summary \u00b7 $latestActivity"
                    summary.isNotBlank() -> summary
                    else -> latestActivity
                },
                style = NovaType.meta,
                color = if (resolving) NovaPalette.accent else NovaPalette.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(10.dp))
        if (resolving && streams.isEmpty()) {
            Text(latestActivity.ifBlank { "Checking servers" } + dots(), style = NovaType.meta, color = NovaPalette.accent)
            Spacer(Modifier.height(10.dp))
        }
        if (!resolving && streams.isEmpty()) {
            Text(
                if (deadNativeCount > 0) {
                    "$deadNativeCount server(s) paused from earlier failures. Restore them above or tap Sweep servers."
                } else {
                    "No playable streams yet — tap Sweep servers to probe listed hosts or paste a link under Sources."
                },
                style = NovaType.meta, color = NovaPalette.textMuted,
                modifier = Modifier.padding(bottom = 10.dp)
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.arvioDpadFocusGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            sections.forEach { (sectionLabel, entries) ->
                item(key = "sec:$sectionLabel") {
                    Text(
                        "$sectionLabel (${entries.size})",
                        style = NovaType.meta,
                        color = NovaPalette.accent,
                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                    )
                }
                itemsIndexed(entries, key = { _, e -> "s${e.first}:${e.second.url.orEmpty()}" }) { _, entry ->
                    val i = entry.first
                    val stream = entry.second
                    val metaEntry = stream.url?.let { entryByUrl[it] }
                    val rowState = metaEntry?.state
                    val isFailed = rowState == SourceEntryState.FAILED || rowState == SourceEntryState.UNAVAILABLE
                    val isReady = rowState == SourceEntryState.READY
                    val isResolving = rowState == SourceEntryState.RESOLVING
                FocusableRow(
                    onClick = { viewModel.play(i) },
                    modifier = if (i == firstIndex) Modifier.focusRequester(first) else Modifier,
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isReady) Badge("Ready")
                            else if (isResolving) Badge("Checking")
                            else if (isFailed) Badge("Failed")
                            else Badge(dev.nova.tv.finder.SourceCategories.categoryOf(stream).badge)
                            if (dev.nova.tv.finder.DualAudio.hasEnglishPlusOther(stream)) Badge("Dual")
                            stream.quality.takeIf { it.isNotBlank() }?.let { Badge(it) }
                        }
                    }
                ) {
                    Column {
                        Text(
                            stream.sourceName.ifBlank { stream.name ?: "Source ${i + 1}" },
                            style = NovaType.body,
                            color = when {
                                isFailed -> NovaPalette.textMuted.copy(alpha = 0.6f)
                                isReady -> NovaPalette.textPrimary
                                else -> NovaPalette.textPrimary.copy(alpha = 0.85f)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val size = stream.sizeBytes.takeIf { it > 0 }?.let { dev.nova.tv.finder.FinderRules.formatSize(it) }
                        if (size != null) Text(size, style = NovaType.meta)
                        metaEntry?.stateCaption()?.let { caption ->
                            Text(
                                caption,
                                style = NovaType.meta,
                                color = when {
                                    isResolving -> NovaPalette.accent
                                    isFailed -> NovaPalette.textMuted.copy(alpha = 0.7f)
                                    else -> NovaPalette.textMuted
                                }
                            )
                        }
                    }
                }
                }

            }
                // §52 outcome rows: servers that answered without media
                // (the contract caveat) — visible, explained, retry via sweep.
                val infoEntries = entries.filter { it.stream == null }
                if (infoEntries.isNotEmpty()) {
                    item(key = "lane:outcomes") {
                        Text(
                            "Unavailable / failed",
                            style = NovaType.meta,
                            color = NovaPalette.accent,
                            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                        )
                    }
                    itemsIndexed(infoEntries, key = { idx, e -> "x:$idx:${e.refId}" }) { _, e ->
                        FocusableRow(onClick = { viewModel.sweepServers() }) {
                            Column {
                                Text(e.label, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(e.stateCaption() ?: e.state.name, style = NovaType.meta)
                            }
                        }
                    }
                }
        }
    }
}
