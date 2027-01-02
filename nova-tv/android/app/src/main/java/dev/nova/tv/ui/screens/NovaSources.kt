package dev.nova.tv.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.ui.components.AssistantCard
import dev.nova.tv.ui.components.FocusableRow
import dev.nova.tv.ui.components.PrimaryButton
import dev.nova.tv.ui.components.RegisterContentEntry
import dev.nova.tv.ui.components.focusColumnRow
import dev.nova.tv.ui.components.rememberFocusColumn
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.components.StatusDot
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.ui.theme.NovaType

/**
 * Sources: the three finders, the viewer's websites, and installed addons.
 * Everything works with no setup; this screen exists to switch things off
 * or add a favourite website.
 */
@Composable
fun SourcesScreen(state: NovaState, viewModel: NovaViewModel) {
    // The website sheet held focus; when it closes, hand focus back to its button.
    val addSite = remember { FocusRequester() }
    var sheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.addingWebsite) {
        if (sheetWasOpen && !state.addingWebsite) {
            withFrameNanos { }
            runCatching { addSite.requestFocus() }
        }
        sheetWasOpen = state.addingWebsite
    }
    // The rail hands focus to the first finder (see RegisterContentEntry), and the
    // screen takes focus on its own when the route is clicked in the rail.
    val firstRow = remember { FocusRequester() }
    RegisterContentEntry(firstRow)
    var activityOpen by rememberSaveable { mutableStateOf(false) }
    var nativeOpen by rememberSaveable { mutableStateOf(true) }
    var reposOpen by rememberSaveable { mutableStateOf(true) }
    var builtinOpen by rememberSaveable { mutableStateOf(false) }
    var builtinShowAll by rememberSaveable { mutableStateOf(false) }
    var addedOpen by rememberSaveable { mutableStateOf(true) }
    var diagOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.focusDiagnostics) {
        if (state.focusDiagnostics) {
            diagOpen = true
            viewModel.consumeDiagnosticsFocus()
        }
    }
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { viewModel.refreshCrashes() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstRow.requestFocus() }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().arvioDpadFocusGroup(),
            contentPadding = PaddingValues(start = ContentStart, end = NovaSpace.safeHorizontal, top = NovaSpace.safeVertical, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(NovaSpace.listGap)
        ) {
            item { Text("Sources", style = NovaType.display) }

            item { SectionHeader("Activity", state.finderLog.size, activityOpen) { activityOpen = !activityOpen } }
            if (activityOpen) {
                if (state.finderLog.isEmpty()) {
                    item { Text("Extraction and finder runs narrate here as they happen.", style = NovaType.meta) }
                } else {
                    item(key = "log:assistant") { AssistantCard(state.finderLog.last(), onAsk = { viewModel.openAssistant() }) }
                    val logRest = state.finderLog.dropLast(1).takeLast(5).reversed()
                    itemsIndexed(logRest, key = { i, _ -> "log:$i" }) { _, line ->
                        Text(line, style = NovaType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            item { SectionLabel("Paste a link") }
            item {
                Column {
                    PrimaryButton(
                        "Paste link\u2026",
                        modifier = Modifier.focusRequester(firstRow),
                        icon = Icons.Filled.Add,
                        onClick = viewModel::startPaste
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Paste a watch or embed link and Nova extracts its servers.",
                        style = NovaType.meta
                    )
                }
            }

            item { SectionHeader("Diagnostics", state.crashes.size, diagOpen) { diagOpen = !diagOpen } }
            if (diagOpen) {
                if (state.crashes.isEmpty()) {
                    item { Text("No crashes recorded. If the app dies, the trace is kept here for the next launch.", style = NovaType.meta) }
                } else {
                    val crash = state.crashes.first()
                    item(key = "crash:last") {
                        Column {
                            Text(crash.summary, style = NovaType.body)
                            Text(CrashLog.timeLabel(crash.atMs) + " \u00b7 thread " + crash.thread, style = NovaType.meta)
                            Spacer(Modifier.height(8.dp))
                            Text(crash.stackTrace, style = NovaType.meta, maxLines = 16, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(10.dp))
                            SecondaryButton("Copy crash log") {
                                clipboard.setText(AnnotatedString(CrashLog.fullText(state.crashes)))
                            }
                            if (state.crashes.size > 1) {
                                Spacer(Modifier.height(8.dp))
                                Text("${state.crashes.size - 1} older crash(es) kept below.", style = NovaType.meta)
                            }
                        }
                    }
                    items(state.crashes.drop(1), key = { "crash:${it.atMs}" }) { older ->
                        Text("${older.summary} \u00b7 ${CrashLog.timeLabel(older.atMs)}", style = NovaType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                item {
                    val liveTrace by DiagTrace.liveLines.collectAsStateWithLifecycle()
                    val liveTotal by DiagTrace.liveCount.collectAsStateWithLifecycle()
                    Column {
                        Text("Live trace · $liveTotal events (LIVE)", style = NovaType.body)
                        if (liveTrace.isEmpty()) {
                            Text("Waiting for live events… open any title, play, pause, or navigate.", style = NovaType.meta)
                        } else {
                            Text(liveTrace.takeLast(50).joinToString("\n"), style = NovaType.meta, maxLines = 28, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SecondaryButton("Copy full trace") {
                                    clipboard.setText(AnnotatedString(DiagTrace.lines().joinToString("\n")))
                                }
                                SecondaryButton("Clear") { DiagTrace.clear() }
                            }
                        }
                    }
                }
            }

            item { SectionHeader("Extensions", state.directRegistries.size, reposOpen) { reposOpen = !reposOpen } }
            if (reposOpen) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (state.poolProbeReport.running) {
                                "Checking sources…"
                            } else if (state.poolSize > 0) {
                                "${state.poolSize} sources available"
                            } else {
                                "Add an extension URL or tap Refresh to discover sources."
                            },
                            style = NovaType.meta
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryButton(
                                if (state.poolProbeReport.running) "Stop"
                                else "Check all (${state.poolSize})"
                            ) {
                                if (state.poolProbeReport.running) viewModel.cancelPoolProbe()
                                else viewModel.probeEntirePool()
                            }
                            SecondaryButton("Add URL") {
                                val pasted = clipboard.getText()?.text.orEmpty().trim()
                                if (pasted.isBlank()) {
                                    viewModel.toast("Copy a manifest URL first.")
                                } else {
                                    viewModel.addDirectRegistry(pasted)
                                }
                            }
                            SecondaryButton("Refresh") {
                                viewModel.refreshDirectRegistries()
                            }
                        }
                    }
                }
                if (state.directRegistries.isEmpty()) {
                    item {
                        Text(
                            "No external direct repos added yet — paste a manifest.json URL or tap Refresh & discover repos.",
                            style = NovaType.meta
                        )
                    }
                }
                itemsIndexed(state.directRegistries, key = { idx, reg -> "reg:$idx:${reg.id}" }) { _, reg ->
                    FocusableRow(
                        onClick = { viewModel.removeDirectRegistry(reg.id) },
                        trailing = { Text("Remove", style = NovaType.meta) }
                    ) {
                        Column {
                            Text(
                                "${reg.label} · ${reg.entryCount} entries",
                                style = NovaType.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (reg.lastError.isNotBlank()) "Error: ${reg.lastError}" else reg.url,
                                style = NovaType.meta,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            item { SectionHeader("Native servers", state.nativeProviders.size, nativeOpen) { nativeOpen = !nativeOpen } }
            if (state.deadNativeCount > 0) {
                item {
                    SecondaryButton("Restore paused servers (${state.deadNativeCount})") {
                        viewModel.reviveAllDeadNative()
                    }
                }
            }
            if (nativeOpen) {
                if (state.nativeProviders.isEmpty()) {
                    item {
                        Text(
                            if (state.deadNativeCount > 0) {
                                "${state.deadNativeCount} native server(s) are currently paused after repeated failures."
                            } else {
                                "No native servers are active right now."
                            },
                            style = NovaType.meta
                        )
                    }
                }
                items(state.nativeProviders, key = { "n:" + it.id }) { provider ->
                    FocusableRow(onClick = { viewModel.removeNativeProvider(provider.id) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                        Column {
                            Text(provider.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(provider.homeUrl, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            item { SectionHeader("Searchable sites", state.builtinWebsites.size, builtinOpen) { builtinOpen = !builtinOpen } }
            item { Text("No built-in site directory is bundled in this build. Add your own sites below to search by title + year + episode.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (builtinOpen) {
                item { Text("Only user-added sites are searched automatically.", style = NovaType.meta) }
                if (state.builtinWebsites.isEmpty()) {
                    item { Text("No built-in sites bundled — add a site under Added by you.", style = NovaType.meta) }
                }
                val builtinShown = if (builtinShowAll) state.builtinWebsites else state.builtinWebsites.take(25)
                itemsIndexed(builtinShown, key = { idx, site -> "b:$idx:${site.url}" }) { _, site ->
                    FocusableRow(onClick = { viewModel.removeBuiltinWebsite(site.url) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                        Column {
                            Text(site.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(site.url, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (state.builtinWebsites.size > 25) {
                    item {
                        FocusableRow(onClick = { builtinShowAll = !builtinShowAll }, trailing = { Text(if (builtinShowAll) "Show less" else "Show all ${state.builtinWebsites.size}", style = NovaType.meta) }) {
                            Text(if (builtinShowAll) "Show fewer sites" else "Show all sites", style = NovaType.body)
                        }
                    }
                }
            }

            item { SectionHeader("Added by you", state.websites.size + state.directSources.size, addedOpen) { addedOpen = !addedOpen } }
            item {
                val addonCtx = androidx.compose.ui.platform.LocalContext.current
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Manage Addons", icon = Icons.Filled.Add) {
                        dev.nova.addon.ui.AddonManagerActivity.launch(addonCtx)
                    }
                    SecondaryButton("Manage Servers") {
                        dev.nova.tv.ui.screens.ServersStoreActivity.launch(addonCtx)
                    }
                }
            }
            if (addedOpen) {
                item { SectionLabel("Your Websites (test & logs)") }
                item { PrimaryButton("Add website", icon = Icons.Filled.Add, modifier = Modifier.focusRequester(addSite), onClick = viewModel::startAddWebsite) }
                if (state.websites.isEmpty()) {
                    item { Text("Nothing added yet — add a website and Nova will run a 6-stage source test with exact pass/fail logs.", style = NovaType.meta) }
                }
                itemsIndexed(state.websites, key = { idx, site -> "w:$idx:${site.url}" }) { _, site ->
                    val report = state.websiteTestReports[site.url]
                    val testing = site.url in state.testingWebsites
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FocusableRow(
                            onClick = { viewModel.testWebsite(site.url) },
                            trailing = {
                                Text(
                                    when {
                                        testing -> "Testing…"
                                        report != null -> "${report.verdict.name} · Retest"
                                        else -> "Test"
                                    },
                                    style = NovaType.meta
                                )
                            }
                        ) {
                            Column {
                                Text(site.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    when {
                                        testing -> "Testing Reach → Classify → Search → Watch → Extract…"
                                        report != null -> "${report.platform.name} · ${report.summary}"
                                        else -> site.url
                                    },
                                    style = NovaType.meta,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (report != null && report.whyNotInPool.isNotBlank()) {
                            Text("Why: ${report.whyNotInPool}", style = NovaType.meta)
                        }
                        FocusableRow(onClick = { viewModel.removeWebsite(site.url) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                            Text("Remove ${site.name}", style = NovaType.meta)
                        }
                    }
                }
                if (state.directSources.isNotEmpty()) {
                    item { SectionLabel("Imported for titles") }
                    itemsIndexed(state.directSources, key = { idx, src -> "d:$idx:${src.titleKey}|${src.url}" }) { _, src ->
                        FocusableRow(onClick = { viewModel.removeDirectSource(src.titleKey, src.url) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                            Column {
                                Text(src.label, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(src.url, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

        }

        AnimatedVisibility(visible = state.addingWebsite, enter = fadeIn(), exit = fadeOut()) {
            AddWebsiteSheet(state, viewModel)
        }
        AnimatedVisibility(visible = state.showPaste, enter = fadeIn(), exit = fadeOut()) {
            PasteLinkSheet(state, viewModel)
        }
    }
}

@Composable
private fun AddWebsiteSheet(state: NovaState, viewModel: NovaViewModel) {
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstKey.requestFocus() }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.94f))
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.width(600.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Add website", style = NovaType.display)
            QueryField(state.websiteDraft.ifEmpty { "example.com" }, placeholder = state.websiteDraft.isEmpty())
            OnScreenKeyboard(
                layout = KeyboardLayout.URL,
                onKey = viewModel::typeWebsite,
                onBackspace = viewModel::backspaceWebsite,
                onClear = { repeat(state.websiteDraft.length) { viewModel.backspaceWebsite() } },
                firstKey = firstKey,
                extra = listOf(".com" to { ".com".forEach(viewModel::typeWebsite) })
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Save", onClick = viewModel::saveWebsite)
                SecondaryButton("Cancel", onClick = viewModel::cancelAddWebsite)
            }
        }
    }
}

/**
 * Paste-a-link sheet (TV twin of the mobile dialog): type or pick a URL,
 * extract its servers, then play one — the rest stay as failover sources.
 * Written to mirror [AddWebsiteSheet]; the ViewModel side (startPaste /
 * typePaste / backspacePaste / submitPaste / playPasted) was already
 * complete, only this composable was missing.
 */
@Composable
private fun PasteLinkSheet(state: NovaState, viewModel: NovaViewModel) {
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstKey.requestFocus() }
    }
    val error = state.pasteError
    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.94f))
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.width(600.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Paste a link", style = NovaType.display)
            QueryField(state.pasteDraft.ifEmpty { "https://…" }, placeholder = state.pasteDraft.isEmpty())
            when {
                state.pasting -> Text(
                    "Extracting servers…",
                    style = NovaType.meta,
                    color = NovaPalette.accent
                )
                state.pastedResults.isNotEmpty() -> {
                    Text(
                        "${state.pastedResults.size} server(s) found — pick one to play",
                        style = NovaType.meta,
                        color = NovaPalette.accent
                    )
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 264.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(state.pastedResults, key = { index, _ -> index }) { index, media ->
                            FocusableRow(
                                onClick = { viewModel.playPasted(index) },
                                trailing = { Text("Play", style = NovaType.meta, color = NovaPalette.accent) }
                            ) {
                                // Host label, never the raw (signed, tokenised) URL.
                                Text(
                                    runCatching { java.net.URL(media.url).host }.getOrDefault("").ifBlank { "server" },
                                    style = NovaType.body,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                else -> {
                    if (error != null) {
                        Text(error, style = NovaType.meta, color = NovaPalette.accent)
                    }
                    OnScreenKeyboard(
                        layout = KeyboardLayout.URL,
                        onKey = viewModel::typePaste,
                        onBackspace = viewModel::backspacePaste,
                        onClear = { repeat(state.pasteDraft.length) { viewModel.backspacePaste() } },
                        firstKey = firstKey,
                        extra = listOf(
                            "https://" to { "https://".forEach(viewModel::typePaste) },
                            ".com" to { ".com".forEach(viewModel::typePaste) }
                        )
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Find servers", onClick = viewModel::submitPaste)
                SecondaryButton("Cancel", onClick = viewModel::cancelPaste)
            }
        }
    }
}

/** Settings: only what a viewer would actually change. */
@Composable
fun SettingsScreen(state: NovaState, viewModel: NovaViewModel) {
    // Eleven rows, wired in order: Up/Down always move exactly one row and the
    // rail's Right lands on Autoplay rather than the row level with its icon.
    val rows = rememberFocusColumn(SETTINGS_ROWS)
    RegisterContentEntry(rows.first())
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { rows.first().requestFocus() }
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = ContentStart, end = NovaSpace.safeHorizontal, top = NovaSpace.safeVertical, bottom = NovaSpace.safeVertical)
            .arvioDpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(NovaSpace.listGap)
    ) {
        Text("Settings", style = NovaType.display)
        Spacer(Modifier.height(NovaSpace.rowGap - NovaSpace.listGap))
        FocusableRow(
            onClick = viewModel::toggleAutoplay,
            modifier = Modifier.focusColumnRow(0, rows),
            trailing = { Toggle(state.autoplayNext) }
        ) { Text("Autoplay next episode", style = NovaType.body) }
        FocusableRow(
            onClick = { viewModel.setReduceMotion(!state.reduceMotion) },
            modifier = Modifier.focusColumnRow(1, rows),
            trailing = { Toggle(state.reduceMotion) }
        ) { Text("Reduce motion", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cyclePreload,
            modifier = Modifier.focusColumnRow(2, rows),
            trailing = { Text(state.preload.label, style = NovaType.meta) }
        ) { Text("Anti-buffering", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleQuality,
            modifier = Modifier.focusColumnRow(3, rows),
            trailing = { Text(if (state.preferredQuality == "auto") "Best available" else state.preferredQuality, style = NovaType.meta) }
        ) { Text("Video quality", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleQualityCeiling,
            modifier = Modifier.focusColumnRow(4, rows),
            trailing = { Text(state.qualityCeiling, style = NovaType.meta) }
        ) { Text("Quality ceiling", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleDns,
            modifier = Modifier.focusColumnRow(5, rows),
            trailing = { Text(state.dns.label, style = NovaType.meta) }
        ) { Text("DNS", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::togglePreferEnglishAudio,
            modifier = Modifier.focusColumnRow(6, rows),
            trailing = { Toggle(state.preferEnglishAudio) }
        ) { Text("Prefer English audio", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::clearHistory,
            modifier = Modifier.focusColumnRow(7, rows)
        ) { Text("Clear watch history", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::refresh,
            modifier = Modifier.focusColumnRow(8, rows),
            trailing = { Text("Nova ${BuildConfig.VERSION_NAME}", style = NovaType.meta) }
        ) { Text("Reload catalogue", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::showDiagnostics,
            modifier = Modifier.focusColumnRow(9, rows),
            trailing = { Text(if (state.crashes.isEmpty()) "None" else "${state.crashes.size} kept", style = NovaType.meta) }
        ) { Text("Crash reports", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::togglePlayFirst,
            modifier = Modifier.focusColumnRow(10, rows),
            trailing = { Toggle(state.playFirst) }
        ) { Text("Play-first (fast start)", style = NovaType.body) }
        FocusableRow(
            onClick = { viewModel.restorePausedAddons() },
            modifier = Modifier.focusColumnRow(11, rows),
            trailing = { Text(if (state.pausedAddons.isEmpty()) "None" else "${state.pausedAddons.size} paused", style = NovaType.meta) }
        ) { Text("Restore paused addons", style = NovaType.body) }
        SectionLabel("Source engines")
        // The five researched integrations, each one a switch the viewer owns.
        dev.nova.tv.finder.ResearchOption.entries.forEachIndexed { index, option ->
            val on = option.id in state.researchOptions
            FocusableRow(
                onClick = { viewModel.toggleResearchOption(option) },
                modifier = Modifier.focusColumnRow(12 + index, rows),
                trailing = { Toggle(on) }
            ) {
                Text(option.label + if (on) "" else " \u00b7 off", style = NovaType.body)
            }
        }
    }
}

private const val SETTINGS_ROWS = 12 + 5

@Composable
private fun SectionHeader(title: String, count: Int? = null, open: Boolean, onToggle: () -> Unit) {
    FocusableRow(onClick = onToggle, trailing = { Text(if (open) "\u25be" else "\u25b8", style = NovaType.meta) }) {
        Text(title + if (count != null) " \u00b7 $count" else "", style = NovaType.sectionTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = NovaType.sectionTitle, modifier = Modifier.padding(top = 26.dp, bottom = 4.dp))
}

/** A switch drawn to match the rest of the app. */
@Composable
internal fun Toggle(on: Boolean) {
    Box(
        Modifier
            .width(52.dp)
            .height(30.dp)
            .background(if (on) NovaPalette.accent else NovaPalette.surfaceHigh, RoundedCornerShape(50))
            .padding(4.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(Modifier.size(22.dp).background(NovaPalette.textPrimary, RoundedCornerShape(50)))
    }
}
