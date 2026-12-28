package dev.nova.addon.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.addon.AddonLaneEngine
import dev.nova.addon.AddonManagerStore
import dev.nova.addon.BundledAddon
import dev.nova.addon.StremioAddonDirectory
import kotlinx.coroutines.launch

/**
 * Standalone Addons Manager UI for the isolated non-torrent Addon Lane.
 * - Installed tab: active watchable stream addons (synced with `finder-addon/addon-pool.json`),
 *   with `Check Live` and `Prune Dead`.
 * - Discover tab: old purple-app harvester (`stremio-addons.net/api/v0` + `instances[]`
 *   + Stremio `addon_catalog` BFS graph + GitHub READMEs), filtered strictly to
 *   **watchable non-torrent stream addons**.
 * - Add URL tab: paste any HTTPS non-torrent `/manifest.json` URL.
 *
 * ZERO imports from `dev.nova.tv.*`.
 */
class AddonManagerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = AddonManagerStore.create(applicationContext)
        val lane = AddonLaneEngine(store, applicationContext)
        val directory = StremioAddonDirectory()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Purple,
                    onPrimary = Color.White,
                    secondary = Red,
                    onSecondary = Color.White,
                    background = BgTop,
                    onBackground = TextMain,
                    surface = CardBg,
                    onSurface = TextMain,
                    surfaceVariant = Color(0xFF211735),
                    onSurfaceVariant = TextMuted,
                    error = Color(0xFFFF4D5A)
                )
            ) {
                AddonManagerScreen(
                    store = store,
                    lane = lane,
                    directory = directory,
                    onBack = { finish() }
                )
            }
        }
    }

    companion object {
        fun launch(context: Context) {
            val intent = Intent(context, AddonManagerActivity::class.java).apply {
                if (context !is ComponentActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

private val BgTop = Color(0xFF0D0A14)
private val BgBot = Color(0xFF1A0D1C)
private val CardBg = Color(0xFF171127)
private val SurfaceSoft = Color(0xFF231938)
private val Purple = Color(0xFF9B5CFF)
private val Red = Color(0xFFE63946)
private val LiveGreen = Color(0xFF2ECC71)
private val TextMain = Color(0xFFF5F7FA)
private val TextMuted = Color(0xFFB8ACD0)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddonManagerScreen(
    store: AddonManagerStore,
    lane: AddonLaneEngine,
    directory: StremioAddonDirectory,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val removedIds by store.removedIds.collectAsState()
    val customAddons by store.customAddons.collectAsState()

    // 0 = Installed, 1 = Discover (Stremio + GitHub), 2 = Add URL
    var tab by remember { mutableIntStateOf(0) }
    var selectedCat by remember { mutableStateOf("all") }
    var search by remember { mutableStateOf("") }
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var discovering by remember { mutableStateOf(false) }

    // Live health check state for Installed tab
    var checkingInstalled by remember { mutableStateOf(false) }
    var installedHealthChecked by remember { mutableStateOf(false) }
    var liveInstalledUrls by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Discover directory state (stremio-addons.net v0 + Stremio Graph + GitHub)
    var dirLoading by remember { mutableStateOf(false) }
    var dirLoaded by remember { mutableStateOf(false) }
    var dirChecking by remember { mutableStateOf(false) }
    var dirLabel by remember { mutableStateOf("Tap Refresh to scan stremio-addons.net, Stremio Graph & GitHub") }
    var dirAddons by remember { mutableStateOf<List<BundledAddon>>(emptyList()) }
    var dirLiveUrls by remember { mutableStateOf<Set<String>>(emptySet()) }
    var dirHealthChecked by remember { mutableStateOf(false) }
    var dirBlocked by remember { mutableIntStateOf(0) }
    var dirSearch by remember { mutableStateOf("") }
    var dirCat by remember { mutableStateOf("all") }

    fun loadDirectory() {
        if (dirLoading) return
        dirLoading = true
        dirHealthChecked = false
        dirLiveUrls = emptySet()
        scope.launch {
            val res = directory.fetchCatalog(includeGithub = true)
            dirAddons = res.addons
            dirLabel = res.sourceLabel
            dirBlocked = res.blockedCount
            dirLoaded = true
            dirLoading = false
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && !dirLoaded) loadDirectory()
    }

    val allInstalled = remember(customAddons) { store.allBundledAndCustom() }
    val activeInstalled = remember(allInstalled, removedIds) { allInstalled.filter { it.id !in removedIds } }
    val deadInstalledIds = remember(activeInstalled, installedHealthChecked, liveInstalledUrls) {
        if (!installedHealthChecked) emptySet()
        else activeInstalled.filter { it.providesStreams && it.manifestUrl !in liveInstalledUrls }.map { it.id }.toSet()
    }

    val installedCats = listOf(
        "all" to "All (${activeInstalled.size})",
        "http_streams" to "Movies & TV",
        "anime" to "Anime",
        "live_tv" to "Live TV",
        "subtitles" to "Subtitles",
        "removed" to "Removed (${removedIds.size})"
    )

    val filteredInstalled = remember(allInstalled, removedIds, selectedCat, search) {
        allInstalled.filter { a ->
            val inCat = when (selectedCat) {
                "all" -> a.id !in removedIds
                "removed" -> a.id in removedIds
                else -> a.id !in removedIds && a.category.equals(selectedCat, ignoreCase = true)
            }
            val q = search.trim().lowercase()
            val matchQ = q.isEmpty() ||
                a.name.lowercase().contains(q) ||
                a.category.lowercase().contains(q) ||
                a.description.lowercase().contains(q)
            inCat && matchQ
        }
    }

    // Strict watchable-only categories in Discover
    val dirCats = listOf(
        "all" to "All Streams",
        "http_streams" to "Movies & TV",
        "anime" to "Anime",
        "live_tv" to "Live TV",
        "live_only" to if (dirHealthChecked) "Verified Live (${dirLiveUrls.size})" else "Verified Live"
    )

    val filteredDir = remember(dirAddons, dirCat, dirSearch, dirLiveUrls, dirHealthChecked) {
        dirAddons.filter { a ->
            val inCat = when (dirCat) {
                "all" -> true
                "live_only" -> dirHealthChecked && a.manifestUrl in dirLiveUrls
                else -> a.category.equals(dirCat, ignoreCase = true)
            }
            val q = dirSearch.trim().lowercase()
            val matchQ = q.isEmpty() ||
                a.name.lowercase().contains(q) ||
                a.description.lowercase().contains(q) ||
                a.source.lowercase().contains(q)
            inCat && matchQ
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, BgBot)))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Row 1: Responsive header (never wraps title vertically)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onBack,
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceSoft),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text("Back", color = TextMain, maxLines = 1, softWrap = false)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Watch Addons",
                    color = TextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${activeInstalled.count { it.providesStreams }} stream sources active · Non-torrent only",
                    color = TextMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Row 2: Wrapping action buttons
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (!discovering) {
                        discovering = true
                        statusMsg = "Running full AddonFinder (stremio-addons.net v0, Stremio Graph, GitHub, CT logs)…"
                        scope.launch {
                            val report = lane.runSeedlessDiscovery(budgetMs = 45_000L)
                            discovering = false
                            statusMsg = if (report != null) {
                                "AddonFinder synced ${report.addons} addon(s), ${report.streamUrls} live stream(s)."
                            } else {
                                "Scan finished. Open Discover to browse & install live stream addons."
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Purple),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    if (discovering) "Scanning…" else "Auto-Scan Pool",
                    color = Color.White,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
            OutlinedButton(
                onClick = {
                    if (!checkingInstalled) {
                        checkingInstalled = true
                        statusMsg = "Checking which installed stream addons respond live…"
                        scope.launch {
                            val targets = activeInstalled.filter { it.providesStreams }
                            val live = directory.checkLiveBatch(targets, maxCheck = 60)
                            liveInstalledUrls = live
                            installedHealthChecked = true
                            checkingInstalled = false
                            statusMsg = "${live.size} / ${targets.size} stream addons are live right now."
                        }
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    if (checkingInstalled) "Checking…" else "Check Live",
                    color = TextMain,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (deadInstalledIds.isNotEmpty()) {
                Button(
                    onClick = {
                        store.removeAll(deadInstalledIds)
                        statusMsg = "Removed ${deadInstalledIds.size} dead addon(s)."
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Red),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        "Prune Dead (${deadInstalledIds.size})",
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            if (removedIds.isNotEmpty()) {
                OutlinedButton(
                    onClick = {
                        store.restoreAll()
                        statusMsg = "Restored ${store.bundledCount()} default addons."
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        "Restore (${removedIds.size})",
                        color = TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        statusMsg?.let { msg ->
            Spacer(Modifier.height(8.dp))
            Surface(
                color = Color(0xFF21153A),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    msg,
                    color = Color(0xFFD9C7FF),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Top 3 tabs: Installed | Discover | Add URL
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                0 to "Installed",
                1 to "Discover",
                2 to "Add URL"
            ).forEach { (idx, label) ->
                val active = tab == idx
                Surface(
                    color = if (active) Purple else CardBg,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clickable { tab = idx }
                ) {
                    Text(
                        label,
                        color = if (active) Color.White else TextMuted,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        when (tab) {
            0 -> {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Filter installed addons…", color = TextMuted, fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    installedCats.forEach { (id, label) ->
                        val active = id == selectedCat
                        Surface(
                            color = if (active) (if (id == "removed") Red else Purple) else CardBg,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.clickable { selectedCat = id }
                        ) {
                            Text(
                                label,
                                color = if (active) Color.White else TextMuted,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (filteredInstalled.isEmpty()) {
                        item {
                            Text(
                                "No addons here. Tap Auto-Scan Pool or open Discover to pull live stream addons from stremio-addons.net & GitHub.",
                                color = TextMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        }
                    }
                    items(filteredInstalled, key = { it.id }) { addon ->
                        val health = when {
                            !installedHealthChecked || !addon.providesStreams -> null
                            addon.manifestUrl in liveInstalledUrls -> true
                            else -> false
                        }
                        AddonRowCard(
                            addon = addon,
                            isLive = health,
                            actionLabel = if (addon.id in removedIds) "Restore" else "Remove",
                            isPrimaryAction = addon.id in removedIds,
                            onAction = {
                                if (addon.id in removedIds) store.restore(addon.id)
                                else store.remove(addon.id)
                            }
                        )
                    }
                }
            }

            1 -> {
                // Full old-architecture directory: stremio-addons.net v0 + Stremio Graph + GitHub READMEs
                Text(
                    if (dirLoading) "Scanning stremio-addons.net v0, Stremio Graph & GitHub…" else dirLabel,
                    color = TextMuted,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (dirBlocked > 0) {
                    Text(
                        "Filtered out $dirBlocked torrent/debrid or non-watchable Stremio entries.",
                        color = Color(0xFF9E8FBF),
                        fontSize = 11.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { loadDirectory() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(if (dirLoading) "Scanning…" else "Refresh", color = TextMain, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = {
                            if (!dirChecking && dirAddons.isNotEmpty()) {
                                dirChecking = true
                                statusMsg = "Probing top ${minOf(dirAddons.size, 60)} discovered stream addons…"
                                scope.launch {
                                    val live = directory.checkLiveBatch(dirAddons, maxCheck = 60)
                                    dirLiveUrls = live
                                    dirHealthChecked = true
                                    dirChecking = false
                                    if (live.isNotEmpty()) dirCat = "live_only"
                                    statusMsg = "Found ${live.size} live watchable stream addon(s)."
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(if (dirChecking) "Checking…" else "Check Live", color = TextMain, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                    if (dirHealthChecked && dirLiveUrls.isNotEmpty()) {
                        Button(
                            onClick = {
                                val toAdd = dirAddons.filter { it.manifestUrl in dirLiveUrls }
                                val added = store.installBatch(toAdd)
                                statusMsg = "Installed $added live stream addon(s) into your Sources."
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Purple),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Install Live (${dirLiveUrls.size})", color = Color.White, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = dirSearch,
                    onValueChange = { dirSearch = it },
                    placeholder = { Text("Search stream addons (stremio-addons.net + GitHub)…", color = TextMuted, fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    dirCats.forEach { (id, label) ->
                        val active = id == dirCat
                        Surface(
                            color = if (active) Purple else CardBg,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.clickable { dirCat = id }
                        ) {
                            Text(
                                label,
                                color = if (active) Color.White else TextMuted,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (dirLoading && filteredDir.isEmpty()) {
                        item {
                            Text(
                                "Harvesting watchable stream addons from stremio-addons.net/api/v0, api.strem.io, Cinemeta graph & GitHub…",
                                color = TextMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        }
                    }
                    items(filteredDir, key = { it.manifestUrl }) { addon ->
                        val installed = store.isInstalled(addon.manifestUrl)
                        val health = if (!dirHealthChecked) null else (addon.manifestUrl in dirLiveUrls)
                        AddonRowCard(
                            addon = addon,
                            isLive = health,
                            actionLabel = if (installed) "Added" else "Install",
                            isPrimaryAction = !installed,
                            enabled = !installed,
                            onAction = {
                                store.installFromDirectory(addon)
                                    .onSuccess { statusMsg = "Installed ${it.name}." }
                                    .onFailure { statusMsg = it.message ?: "Could not install addon." }
                            }
                        )
                    }
                }
            }

            2 -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Add any HTTPS Stremio stream addon manifest URL (torrent & debrid addons are blocked automatically).",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        label = { Text("Name (optional)", color = TextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customUrl,
                        onValueChange = { customUrl = it },
                        label = { Text("https://example.com/manifest.json", color = TextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            store.addCustom(customName, customUrl)
                                .onSuccess {
                                    statusMsg = "Added addon: ${it.name}"
                                    customName = ""
                                    customUrl = ""
                                    tab = 0
                                }
                                .onFailure { statusMsg = it.message ?: "Invalid manifest URL" }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Red),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Add Addon", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddonRowCard(
    addon: BundledAddon,
    isLive: Boolean? = null,
    actionLabel: String,
    isPrimaryAction: Boolean,
    enabled: Boolean = true,
    onAction: () -> Unit
) {
    Surface(
        color = CardBg,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        addon.name,
                        color = TextMain,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isLive != null) {
                        Surface(
                            color = if (isLive) Color(0xFF153624) else Color(0xFF3E1820),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                if (isLive) "LIVE" else "DEAD",
                                color = if (isLive) LiveGreen else Color(0xFFFF8F98),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Surface(
                        color = if (addon.providesStreams) Color(0xFF3E1C36) else Color(0xFF281A45),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            addon.category.uppercase().replace('_', ' '),
                            color = if (addon.providesStreams) Color(0xFFFF9CA4) else Color(0xFFD5BFFF),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (addon.description.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        addon.description,
                        color = TextMuted,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "${addon.source} · ${addon.manifestUrl.removePrefix("https://")}",
                    color = Color(0xFF81749A),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            if (isPrimaryAction) {
                Button(
                    onClick = onAction,
                    enabled = enabled,
                    colors = ButtonDefaults.buttonColors(containerColor = Purple),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(actionLabel, color = Color.White, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            } else {
                OutlinedButton(
                    onClick = onAction,
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        actionLabel,
                        color = if (enabled) Red else TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
