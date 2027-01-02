package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.ui.theme.NovaPalette

/** The More tab: the pages that do not need a tab of their own. */
@Composable
fun MoreScreen(onOpen: (Route) -> Unit, onDownloads: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 12.dp)) {
        Text("NOVA", style = MType.wordmark, modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp))
        MoreRow("Downloads", Icons.Filled.Download, onDownloads)
        MoreRow("My List", Icons.Filled.Favorite) { onOpen(Route.MY_LIST) }
        MoreRow("Dual Audio", Icons.Filled.Language) { onOpen(Route.DUAL_AUDIO) }
        MoreRow("Sources & Addons", Icons.Filled.Extension) { onOpen(Route.SOURCES) }
        MoreRow("Settings", Icons.Filled.Settings) { onOpen(Route.SETTINGS) }
    }
}

@Composable
private fun MoreRow(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = ScreenPadding, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = NovaPalette.textMuted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MType.body, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = NovaPalette.textMuted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MobileSources(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { viewModel.refreshCrashes() }
    var activityOpen by rememberSaveable { mutableStateOf(false) }
    var reposOpen by rememberSaveable { mutableStateOf(true) }
    var nativeOpen by rememberSaveable { mutableStateOf(true) }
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
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Sources", onBack = onBack)
        LazyColumn(
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = 4.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Primary user actions first: Addons & Paste link (clean, zero engineering wall).
            item {
                val addonCtx = androidx.compose.ui.platform.LocalContext.current
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { dev.nova.addon.ui.AddonManagerActivity.launch(addonCtx) },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = NovaPalette.accentSecondary,
                            contentColor = androidx.compose.ui.graphics.Color.White
                        )
                    ) {
                        Icon(Icons.Filled.Extension, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Manage Addons", style = MType.label, maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = { dev.nova.tv.ui.screens.ServersStoreActivity.launch(addonCtx) },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = NovaPalette.accent,
                            contentColor = androidx.compose.ui.graphics.Color.White
                        )
                    ) {
                        Icon(Icons.Filled.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Manage Servers", style = MType.label, maxLines = 1, softWrap = false)
                    }
                    Button(onClick = viewModel::startPaste) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add a link", style = MType.label, maxLines = 1, softWrap = false)
                    }
                }
            }
            item {
                Text(
                    "Manage addons, extensions, and custom websites in one place.",
                    style = MType.meta,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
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
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        // FlowRow so buttons never crush into vertical letters like "Re / fre / sh".
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = {
                                if (state.poolProbeReport.running) viewModel.cancelPoolProbe()
                                else viewModel.probeEntirePool()
                            }) {
                                Text(
                                    if (state.poolProbeReport.running) "Stop"
                                    else "Check all (${state.poolSize})",
                                    style = MType.label,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Button(onClick = {
                                val pasted = clipboard.getText()?.text.orEmpty().trim()
                                if (pasted.isBlank()) {
                                    viewModel.toast("Copy a manifest URL first.")
                                } else {
                                    viewModel.addDirectRegistry(pasted)
                                }
                            }) {
                                Text("Add URL", style = MType.label, maxLines = 1, softWrap = false)
                            }
                            FilledTonalButton(onClick = viewModel::refreshDirectRegistries) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Refresh", style = MType.label, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
                if (state.directRegistries.isEmpty()) {
                    item {
                        Text(
                            "No extensions added yet.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                itemsIndexed(state.directRegistries, key = { idx, reg -> "reg:$idx:${reg.id}" }) { _, reg ->
                    ItemRow(
                        "${reg.label} · ${reg.entryCount} entries",
                        if (reg.lastError.isNotBlank()) "Error: ${reg.lastError}" else reg.url
                    ) { viewModel.removeDirectRegistry(reg.id) }
                }
            }

            item { SectionHeader("Servers", state.nativeProviders.size, nativeOpen) { nativeOpen = !nativeOpen } }
            if (state.deadNativeCount > 0) {
                item {
                    Button(onClick = viewModel::reviveAllDeadNative) {
                        Text("Restore paused servers (${state.deadNativeCount})", style = MType.label, maxLines = 1, softWrap = false)
                    }
                }
            }
            if (nativeOpen) {
                if (state.nativeProviders.isEmpty()) {
                    item {
                        Text(
                            if (state.deadNativeCount > 0) {
                                "${state.deadNativeCount} server(s) paused after failures."
                            } else {
                                "No active servers right now."
                            },
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                items(state.nativeProviders, key = { "n:" + it.id }) { provider ->
                    ItemRow(provider.name, provider.homeUrl) { viewModel.removeNativeProvider(provider.id) }
                }
            }

            item { SectionHeader("Your websites", state.websites.size + state.directSources.size, addedOpen) { addedOpen = !addedOpen } }
            if (addedOpen) {
                item {
                    Button(onClick = viewModel::startAddWebsite) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add website", style = MType.label, maxLines = 1, softWrap = false)
                    }
                }
                if (state.websites.isEmpty()) {
                    item {
                        Text(
                            "Add a website URL to search and test it automatically.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                itemsIndexed(state.websites, key = { idx, site -> "w:$idx:${site.url}" }) { _, site ->
                    val report = state.websiteTestReports[site.url]
                    val testing = site.url in state.testingWebsites
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ItemRow(
                            title = if (report != null) "${site.name}  [${report.verdict.name}]" else site.name,
                            subtitle = when {
                                testing -> "Testing…"
                                report != null -> report.summary
                                else -> site.url
                            }
                        ) { viewModel.removeWebsite(site.url) }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        ) {
                            TextButton(
                                onClick = { viewModel.testWebsite(site.url) },
                                enabled = !testing
                            ) {
                                Text(if (testing) "Testing…" else if (report == null) "Test" else "Retest")
                            }
                            if (report != null && report.whyNotInPool.isNotBlank()) {
                                Text(
                                    report.whyNotInPool,
                                    style = MType.meta,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        if (report != null && report.stages.isNotEmpty()) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                report.stages.forEach { st ->
                                    Text(
                                        "${if (st.ok) "✓" else "✗"} ${st.stage}: ${st.detail}",
                                        style = MType.meta
                                    )
                                }
                            }
                        }
                    }
                }
                if (state.directSources.isNotEmpty()) {
                    item { Section("Saved links") }
                    itemsIndexed(state.directSources, key = { idx, src -> "d:$idx:${src.titleKey}|${src.url}" }) { _, src ->
                        ItemRow(src.label, src.url) { viewModel.removeDirectSource(src.titleKey, src.url) }
                    }
                }
            }

            // Advanced / troubleshooting sections live cleanly at the bottom, collapsed by default.
            item { SectionHeader("Activity", state.finderLog.size, activityOpen) { activityOpen = !activityOpen } }
            if (activityOpen) {
                if (state.finderLog.isEmpty()) {
                    item {
                        Text(
                            "Recent search activity appears here.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    val logRest = state.finderLog.takeLast(6).reversed()
                    itemsIndexed(logRest, key = { i, _ -> "log:$i" }) { _, line ->
                        Text(
                            line.replace("Timed out waiting for 30000 ms", "Timed out")
                                .replace("Timed out waiting for 15000 ms", "Timed out"),
                            style = MType.meta,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            item { SectionHeader("Diagnostics", state.crashes.size, diagOpen) { diagOpen = !diagOpen } }
            if (diagOpen) {
                if (state.crashes.isEmpty()) {
                    item { Text("No crashes recorded.", style = MType.meta, modifier = Modifier.padding(horizontal = 4.dp)) }
                } else {
                    val crash = state.crashes.first()
                    item(key = "crash:last") {
                        Column(Modifier.padding(horizontal = 4.dp)) {
                            Text(crash.summary, style = MType.body)
                            Text(CrashLog.timeLabel(crash.atMs) + " \u00b7 thread " + crash.thread, style = MType.meta)
                            Spacer(Modifier.height(8.dp))
                            Text(crash.stackTrace, style = MType.meta, maxLines = 12, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { clipboard.setText(AnnotatedString(CrashLog.fullText(state.crashes))) }) { Text("Copy crash log") }
                            if (state.crashes.size > 1) {
                                Spacer(Modifier.height(6.dp))
                                Text("${state.crashes.size - 1} older crash(es) kept below.", style = MType.meta)
                            }
                        }
                    }
                    items(state.crashes.drop(1), key = { "crash:${it.atMs}" }) { older ->
                        Text("${older.summary} \u00b7 ${CrashLog.timeLabel(older.atMs)}", style = MType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                    }
                }
                item {
                    val liveTrace by DiagTrace.liveLines.collectAsStateWithLifecycle()
                    val liveTotal by DiagTrace.liveCount.collectAsStateWithLifecycle()
                    Column(Modifier.padding(horizontal = 4.dp)) {
                        Text("Live trace · $liveTotal events", style = MType.body)
                        if (liveTrace.isEmpty()) {
                            Text("Waiting for events…", style = MType.meta)
                        } else {
                            Text(liveTrace.takeLast(50).joinToString("\n"), style = MType.meta, maxLines = 28, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { clipboard.setText(AnnotatedString(DiagTrace.lines().joinToString("\n"))) }) { Text("Copy trace") }
                                TextButton(onClick = { DiagTrace.clear() }) { Text("Clear") }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.padding(bottom = 24.dp)) }
        }
    }

    if (state.addingWebsite) {
        AlertDialog(
            onDismissRequest = viewModel::cancelAddWebsite,
            title = { Text("Add website", style = MType.title) },
            text = {
                OutlinedTextField(
                    value = state.websiteDraft,
                    onValueChange = viewModel::setWebsiteDraft,
                    singleLine = true,
                    placeholder = { Text("example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::saveWebsite, enabled = state.websiteDraft.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelAddWebsite) { Text("Cancel") } },
            containerColor = NovaPalette.surface
        )
    }

    if (state.showPaste) {
        AlertDialog(
            onDismissRequest = viewModel::cancelPaste,
            title = { Text("Paste a link", style = MType.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.pasteDraft,
                        onValueChange = viewModel::setPasteDraft,
                        singleLine = true,
                        placeholder = { Text("https://… watch or embed page") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth()
                    )
                    when {
                        state.pasting -> Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                            Text("Extracting servers…", style = MType.meta)
                        }
                        state.pasteError != null -> Text(state.pasteError, style = MType.meta)
                        state.pastedResults.isNotEmpty() -> {
                            Text("${state.pastedResults.size} server(s) found — tap to play", style = MType.meta)
                            LazyColumn(
                                Modifier.height(260.dp).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.pastedResults.size) { index ->
                                    val media = state.pastedResults[index]
                                    SettingRow(
                                        runCatching { java.net.URL(media.url).host }.getOrDefault("").ifBlank { "server" },
                                        onClick = { viewModel.playPasted(index) }
                                    ) {
                                        Text("Play", style = MType.meta.copy(color = NovaPalette.accent))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::submitPaste,
                    enabled = state.pasteDraft.isNotBlank() && !state.pasting
                ) { Text("Find servers") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelPaste) { Text("Close") } },
            containerColor = NovaPalette.surface
        )
    }
}

@Composable
fun MobileSettings(
    state: NovaState,
    viewModel: NovaViewModel,
    onBack: () -> Unit,
    onShowDiagnostics: () -> Unit = { viewModel.showDiagnostics() }
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", onBack = onBack)
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding, vertical = 8.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingRow("Autoplay next episode", onClick = viewModel::toggleAutoplay) { NovaSwitch(state.autoplayNext) { viewModel.toggleAutoplay() } }
            SettingRow("Reduce motion", onClick = { viewModel.setReduceMotion(!state.reduceMotion) }) {
                NovaSwitch(state.reduceMotion) { viewModel.setReduceMotion(it) }
            }
            SettingRow("Video quality", onClick = viewModel::cycleQuality) { Text(if (state.preferredQuality == "auto") "Best available" else state.preferredQuality, style = MType.meta) }
            SettingRow("Quality ceiling", onClick = viewModel::cycleQualityCeiling) { Text(state.qualityCeiling, style = MType.meta) }
            SettingRow("Anti-buffering", onClick = viewModel::cyclePreload) { Text(state.preload.label, style = MType.meta) }
            SettingRow("DNS", onClick = viewModel::cycleDns) { Text(state.dns.label, style = MType.meta) }
            SettingRow("Prefer English audio", onClick = viewModel::togglePreferEnglishAudio) {
                NovaSwitch(state.preferEnglishAudio) { viewModel.togglePreferEnglishAudio() }
            }
            SettingRow("Play-first (fast start)", onClick = viewModel::togglePlayFirst) {
                NovaSwitch(state.playFirst) { viewModel.togglePlayFirst() }
            }
            SettingRow("Clear watch history", onClick = viewModel::clearHistory) {}
            SettingRow("Reload catalogue", onClick = viewModel::refresh) { Text("Nova ${BuildConfig.VERSION_NAME}", style = MType.meta) }
            SettingRow("Crash reports", onClick = onShowDiagnostics) {
                Text(if (state.crashes.isEmpty()) "None" else "${state.crashes.size} kept", style = MType.meta)
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String, count: Int? = null, open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(top = 18.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text + if (count != null) " \u00b7 $count" else "", style = MType.section, modifier = Modifier.weight(1f))
        Icon(
            if (open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = NovaPalette.textMuted
        )
    }
}

@Composable
private fun Section(text: String) {
    Text(text, style = MType.section, modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
}

@Composable
private fun SettingRow(label: String, onClick: (() -> Unit)?, trailing: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(NovaPalette.surface, RoundedCornerShape(14.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

@Composable
private fun ItemRow(title: String, subtitle: String, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(NovaPalette.surface, RoundedCornerShape(14.dp)).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, contentDescription = "Remove $title", tint = NovaPalette.textMuted) }
    }
}

@Composable
private fun NovaSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(checkedTrackColor = NovaPalette.accent, checkedThumbColor = NovaPalette.textPrimary)
    )
}
