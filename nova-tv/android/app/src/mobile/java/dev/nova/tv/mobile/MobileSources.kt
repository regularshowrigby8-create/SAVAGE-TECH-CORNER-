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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.finder.website.ServerRegistry
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.ui.theme.NovaPalette

/** The More tab: the pages that do not need a tab of their own. */
@Composable
fun MoreScreen(onOpen: (Route) -> Unit, onDownloads: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 12.dp)) {
        Text("NOVA", style = MType.wordmark, modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp))
        MoreRow("Downloads", Icons.Filled.KeyboardArrowDown, onDownloads)
        MoreRow("My List", Icons.Filled.Favorite) { onOpen(Route.MY_LIST) }
        MoreRow("Dual Audio", Icons.Filled.Star) { onOpen(Route.DUAL_AUDIO) }
        MoreRow("Sources", Icons.Filled.Search) { onOpen(Route.SOURCES) }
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
    var activityOpen by rememberSaveable { mutableStateOf(true) }
    var nativeOpen by rememberSaveable { mutableStateOf(true) }
    var builtinOpen by rememberSaveable { mutableStateOf(false) }
    var builtinShowAll by rememberSaveable { mutableStateOf(false) }
    var addedOpen by rememberSaveable { mutableStateOf(true) }
    var findersOpen by rememberSaveable { mutableStateOf(true) }
    var poolOpen by rememberSaveable { mutableStateOf(false) }
    var addonsOpen by rememberSaveable { mutableStateOf(false) }
    var diagOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.focusDiagnostics) {
        if (state.focusDiagnostics) {
            diagOpen = true
            viewModel.consumeDiagnosticsFocus()
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Sources", onBack = onBack)
        LazyColumn(contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { SectionHeader("Activity", state.finderLog.size, activityOpen) { activityOpen = !activityOpen } }
            if (activityOpen) {
                if (state.finderLog.isEmpty()) {
                    item {
                        Text(
                            "Extraction and finder runs narrate here as they happen.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    item(key = "log:assistant") {
                        AssistantCard(state.finderLog.last(), Modifier.padding(horizontal = 4.dp, vertical = 4.dp), onAsk = { viewModel.openAssistant() })
                    }
                    val logRest = state.finderLog.dropLast(1).takeLast(5).reversed()
                    itemsIndexed(logRest, key = { i, _ -> "log:$i" }) { _, line ->
                        Text(
                            line,
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            item { SectionHeader("Diagnostics", state.crashes.size, diagOpen) { diagOpen = !diagOpen } }
            if (diagOpen) {
                if (state.crashes.isEmpty()) {
                    item { Text("No crashes recorded. If the app dies, the trace is kept here for the next launch.", style = MType.meta, modifier = Modifier.padding(horizontal = 4.dp)) }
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
            }

            item { Section("Paste a link") }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = viewModel::startPaste) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste a link", style = MType.label)
                    }
                    Text(
                        "Paste a watch or embed link and Nova extracts its servers.",
                        style = MType.meta,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            item { SectionHeader("Native servers", state.nativeProviders.size, nativeOpen) { nativeOpen = !nativeOpen } }
            if (nativeOpen) {
                if (state.nativeProviders.isEmpty()) {
                    item {
                        Text(
                            "No native servers enabled. They are built in — reinstall Nova to restore them.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                items(state.nativeProviders, key = { "n:" + it.id }) { provider ->
                    ItemRow(provider.name, provider.homeUrl) { viewModel.removeNativeProvider(provider.id) }
                }
            }

            item { SectionHeader("Built-in sites", state.builtinWebsites.size, builtinOpen) { builtinOpen = !builtinOpen } }
            if (builtinOpen) {
                item { Text("Streaming sites from the FMHY directory, searched automatically for every title. Dead sites drop off on their own after health sweeps. Remove any you don't want.", style = MType.meta) }
                if (state.builtinWebsites.isEmpty()) {
                    item { Text("None active - every built-in site has been removed.", style = MType.meta) }
                }
                val builtinShown = if (builtinShowAll) state.builtinWebsites else state.builtinWebsites.take(25)
                items(builtinShown, key = { "b:" + it.url }) { site ->
                    ItemRow(site.name, site.url) { viewModel.removeBuiltinWebsite(site.url) }
                }
                if (state.builtinWebsites.size > 25) {
                    item {
                        SettingRow(if (builtinShowAll) "Show fewer sites" else "Show all ${state.builtinWebsites.size} sites", onClick = { builtinShowAll = !builtinShowAll }) {
                            Text(if (builtinShowAll) "Less" else "All", style = MType.meta)
                        }
                    }
                }
            }

            item { SectionHeader("Added by you", state.websites.size + state.directSources.size, addedOpen) { addedOpen = !addedOpen } }
            if (addedOpen) {
                item { Section("Websites") }
                item {
                    Button(onClick = viewModel::startAddWebsite) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add website", style = MType.label)
                    }
                }
                if (state.websites.isEmpty()) {
                    item {
                        Text(
                            "Nothing added yet — paste a link above or add a site Nova should pull servers from.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                items(state.websites, key = { "w:" + it.url }) { site ->
                    ItemRow(site.name, site.url) { viewModel.removeWebsite(site.url) }
                }
                if (state.directSources.isNotEmpty()) {
                    item { Section("Imported for titles") }
                    items(state.directSources, key = { "d:" + it.titleKey + "|" + it.url }) { src ->
                        ItemRow(src.label, src.url) { viewModel.removeDirectSource(src.titleKey, src.url) }
                    }
                }
            }

            item { SectionHeader("Finders", null, findersOpen) { findersOpen = !findersOpen } }
            if (findersOpen) {
                items(FinderKind.entries.filter { it != FinderKind.TITLE }, key = { it.name }) { kind ->
                    val running = kind in state.finderRunning
                    val found = state.finderReports[kind]?.candidates?.size
                    SettingRow(kind.label, onClick = { viewModel.toggleFinder(kind) }) {
                        when {
                            running -> Text("Searching", style = MType.meta.copy(color = NovaPalette.accent))
                            found != null -> Text("$found found", style = MType.meta)
                        }
                        Spacer(Modifier.width(10.dp))
                        NovaSwitch(kind in state.finders) { viewModel.toggleFinder(kind) }
                    }
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FinderKind.entries.filter { it in state.finders && it != FinderKind.TITLE }.forEach { kind ->
                            FilledTonalButton(onClick = { viewModel.runFinder(kind) }) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Run ${kind.label.substringBefore(' ')}", style = MType.label)
                            }
                        }
                    }
                }
            }

            item { SectionHeader("Server pool", null, poolOpen) { poolOpen = !poolOpen } }
            if (poolOpen) {
                item {
                    SettingRow("Working servers", onClick = viewModel::fillServers) {
                        if (state.poolBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                        else Text("${state.workingServers.size}", style = MType.meta)
                    }
                }
                item {
                    SettingRow("Server slots", onClick = null) {
                        Text("${state.pool.size} / ${state.pool.capacity}", style = MType.meta)
                    }
                }
                items(state.workingServers.take(8), key = { "srv:" + it }) { name ->
                    SettingRow(name, onClick = null) { Text("Working", style = MType.meta.copy(color = NovaPalette.accent)) }
                }
                if (state.workingServers.isEmpty()) {
                    item {
                        Text(
                            "No server has answered yet. Fill or scramble to find new ones.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = viewModel::fillServers, enabled = !state.poolBusy) { Text("Fill", style = MType.label) }
                        FilledTonalButton(onClick = viewModel::scrambleServers, enabled = !state.poolBusy) { Text("Scramble", style = MType.label) }
                        if (state.pool.canRevert) {
                            FilledTonalButton(onClick = viewModel::revertServers, enabled = !state.poolBusy) { Text("Revert", style = MType.label) }
                        }
                    }
                }
            }

            item { SectionHeader("Addons", state.addons.size, addonsOpen) { addonsOpen = !addonsOpen } }
            if (addonsOpen) {
                items(state.addons, key = { "a:" + it.baseUrl }) { addon ->
                    if (addon.isBuiltIn) {
                        SettingRow(addon.name, onClick = null) { Text("Built in", style = MType.meta) }
                    } else {
                        ItemRow(addon.name, addon.baseUrl) { viewModel.removeAddon(addon.baseUrl) }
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
        Column(Modifier.padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
