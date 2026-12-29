package dev.nova.tv.ui.screens

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.tv.NovaApplication
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.ServerDirectory
import dev.nova.tv.finder.website.ServerHealthResult
import dev.nova.tv.finder.website.StoreServerEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Clean, Stremio-style **Servers & Sources Store** matching `AddonManagerActivity`.
 *
 * - Two clean tabs: **Active** | **Browse**
 * - `+` icon opens a clean **Add custom server** dialog (`{tmdb}` / `{s}` / `{e}` or website URL)
 * - Shows multi-server host chips (`FlixHQ`, `YFlix`, `VidZee`, `RogFlix`, etc.)
 * - Spring bounce + emerald checkmark + row pulse animations on Add / Enable!
 */
class ServersStoreActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext as NovaApplication
        val library = app.library
        val directory = ServerDirectory()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = SrvPurple,
                    onPrimary = Color.White,
                    secondary = SrvRed,
                    onSecondary = Color.White,
                    background = SrvBgTop,
                    onBackground = SrvTextMain,
                    surface = SrvCardBg,
                    onSurface = SrvTextMain,
                    surfaceVariant = SrvSurfaceSoft,
                    onSurfaceVariant = SrvTextMuted
                )
            ) {
                ServersStoreScreen(
                    library = library,
                    directory = directory,
                    dynamicPool = app.sourceOrchestrator.dynamicPool,
                    harvester = app.serverHarvester,
                    onBack = { finish() }
                )
            }
        }
    }

    companion object {
        fun launch(context: Context) {
            val intent = Intent(context, ServersStoreActivity::class.java).apply {
                if (context !is ComponentActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

private val SrvBgTop = Color(0xFF0D0A14)
private val SrvBgBot = Color(0xFF170D1D)
private val SrvCardBg = Color(0xFF171127)
private val SrvSurfaceSoft = Color(0xFF231938)
private val SrvPurple = Color(0xFF9B5CFF)
private val SrvRed = Color(0xFFE63946)
private val SrvGreen = Color(0xFF22C55E)
private val SrvTextMain = Color(0xFFF5F7FA)
private val SrvTextMuted = Color(0xFFB8ACD0)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServersStoreScreen(
    library: LibraryStore,
    directory: ServerDirectory,
    dynamicPool: dev.nova.tv.finder.engines.DynamicServerPoolEngine,
    harvester: dev.nova.tv.finder.engines.ServerContinuousHarvester,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val harvState by harvester.state.collectAsState()

    var tab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var browseCat by remember { mutableStateOf("all") }
    var versionTick by remember { mutableIntStateOf(0) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    var checking by remember { mutableStateOf(false) }
    var healthMap by remember { mutableStateOf<Map<String, ServerHealthResult>>(emptyMap()) }

    var browseLoading by remember { mutableStateOf(false) }
    var browseLoaded by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<List<StoreServerEntry>>(emptyList()) }

    var showAddDialog by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("") }
    var customHome by remember { mutableStateOf("") }
    var customMovie by remember { mutableStateOf("") }
    var customTv by remember { mutableStateOf("") }
    var customError by remember { mutableStateOf<String?>(null) }

    fun loadCatalog() {
        if (browseLoading) return
        browseLoading = true
        scope.launch {
            catalog = directory.fetchCatalog(library)
            browseLoaded = true
            browseLoading = false
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && !browseLoaded) loadCatalog()
    }

    val activeProviders = remember(versionTick, harvState) {
        val dynamic = dynamicPool.allRecords()
            .filter { !dynamicPool.isRemoved(it.id) }
            .filter {
                it.parsedState() == dev.nova.tv.finder.engines.DynamicServerPoolEngine.State.ACTIVE ||
                    it.parsedState() == dev.nova.tv.finder.engines.DynamicServerPoolEngine.State.DEGRADED
            }
            .map { it.toNativeProvider() }
        (library.effectiveNativeProviders() + dynamic).distinctBy { it.id }
    }
    val activeIds = remember(activeProviders) { activeProviders.map { it.id }.toSet() }
    val activeSiteUrls = remember(versionTick) {
        library.userWebsites().map { it.url.lowercase().trimEnd('/') }.toSet()
    }
    val customIds = remember(versionTick) { library.customNativeRecords().map { it.id }.toSet() }
    val pausedCount = remember(versionTick, harvState) {
        (library.removedNativeIds() + library.deadNativeIds()).size +
            dynamicPool.allRecords().count { dynamicPool.isRemoved(it.id) }
    }

    val filteredActive = remember(activeProviders, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) activeProviders
        else activeProviders.filter { p ->
            p.name.lowercase().contains(q) ||
                p.family.lowercase().contains(q) ||
                p.subServers.any { it.lowercase().contains(q) }
        }
    }

    val filteredBrowse = remember(catalog, browseCat, search) {
        val q = search.trim().lowercase()
        catalog.filter { item ->
            val inCat = browseCat == "all" || item.category == browseCat
            val matchQ = q.isEmpty() ||
                item.name.lowercase().contains(q) ||
                item.description.lowercase().contains(q) ||
                item.subServers.any { it.lowercase().contains(q) }
            inCat && matchQ
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(SrvBgTop, SrvBgBot)))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = SrvTextMain)
            }
            Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                Text(
                    "Servers",
                    color = SrvTextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    "${activeProviders.size} active",
                    color = SrvTextMuted,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
            IconButton(
                onClick = {
                    if (!checking) {
                        checking = true
                        statusBanner = "Checking servers…"
                        scope.launch {
                            val targets = if (tab == 0) {
                                activeProviders.map { it.id to it.homeUrl }
                            } else {
                                catalog.map { it.id to it.homeUrl }
                            }
                            val res = directory.checkLiveBatch(targets, maxCheck = 40)
                            healthMap = healthMap + res
                            checking = false
                            val liveCount = res.values.count { it.ok }
                            statusBanner = "$liveCount of ${res.size} reachable"
                        }
                    }
                }
            ) {
                if (checking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = SrvPurple)
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = "Check live", tint = SrvTextMuted)
                }
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(SrvRed)
                    .clickable {
                        customError = null
                        showAddDialog = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add server", tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }

        statusBanner?.let { msg ->
            Spacer(Modifier.height(6.dp))
            Surface(
                color = SrvSurfaceSoft,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    msg,
                    color = Color(0xFFDDCBFF),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        // Engine 2: Rapid Continuous Server Scraper (grep.app / Sourcegraph / searchcode / crt.sh / SWH until Stop)
        Spacer(Modifier.height(8.dp))
        Surface(
            color = if (harvState.running) Color(0xFF1E2434) else SrvSurfaceSoft,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (harvState.running) "Rapid Server Scraper · Live" else "Rapid Server Scraper",
                        color = SrvTextMain,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    val rateStr = "%.1f/s".format(harvState.ratePerSec)
                    Text(
                        if (harvState.running || harvState.admitted > 0) {
                            "+${harvState.admitted} added · ${harvState.foundRaw} seen · $rateStr · ${harvState.activeFeed}"
                        } else {
                            "grep.app · Sourcegraph · searchcode · crt.sh · SWH"
                        },
                        color = SrvTextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                val srvHarvScale by animateFloatAsState(
                    targetValue = if (harvState.running) 1.05f else 1f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    label = "srvHarvBtnScale"
                )
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (harvState.running) harvester.stop() else harvester.start()
                    },
                    modifier = Modifier.graphicsLayer { scaleX = srvHarvScale; scaleY = srvHarvScale },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (harvState.running) SrvRed else SrvPurple
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        if (harvState.running) "Stop" else "Scrape",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SrvCardBg, RoundedCornerShape(12.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(0 to "Active", 1 to "Browse").forEach { (idx, label) ->
                val active = tab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (active) SrvRed else Color.Transparent)
                        .clickable { tab = idx }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        color = if (active) Color.White else SrvTextMuted,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = {
                Text(
                    if (tab == 0) "Search active servers…" else "Search multi-server, cloud, sites…",
                    color = SrvTextMuted,
                    fontSize = 13.sp
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )

        if (tab == 1) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "all" to "All",
                    "multi" to "Multi-Server",
                    "cloud" to "Cloud",
                    "standby" to "Standby",
                    "website" to "Websites"
                ).forEach { (id, label) ->
                    val active = browseCat == id
                    Surface(
                        color = if (active) SrvRed else SrvCardBg,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.clickable { browseCat = id }
                    ) {
                        Text(
                            label,
                            color = if (active) Color.White else SrvTextMuted,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        when (tab) {
            0 -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    if (filteredActive.isEmpty()) {
                        item {
                            Text(
                                "No active servers match. Tap Browse to enable servers.",
                                color = SrvTextMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp)
                            )
                        }
                    }
                    items(filteredActive, key = { it.id }) { p ->
                        val health = healthMap[p.id]
                        val isCustom = p.id in customIds
                        ServerRowCard(
                            name = p.name,
                            badge = if (p.isMultiServer) "MULTI" else p.tier.name,
                            description = if (isCustom) "Custom server" else p.delivery.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() },
                            subServers = p.subServers,
                            health = health,
                            added = true,
                            actionMode = false,
                            onAction = {
                                dynamicPool.remove(p.id)
                                if (isCustom) library.removeCustomNativeProvider(p.id)
                                else library.removeNativeProvider(p.id)
                                versionTick++
                                statusBanner = "Removed ${p.name}"
                            }
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.05f))
                    }
                    if (pausedCount > 0) {
                        item {
                            TextButton(
                                onClick = {
                                    val n = library.restoreAllRemovedNative()
                                    dynamicPool.restoreAll()
                                    versionTick++
                                    statusBanner = "Restored $n server(s)"
                                },
                                modifier = Modifier.padding(top = 8.dp)
                            ) {
                                Text("Restore paused / removed servers ($pausedCount)", color = SrvPurple, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }

            1 -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    if (browseLoading && filteredBrowse.isEmpty()) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = SrvRed)
                                Spacer(Modifier.width(12.dp))
                                Text("Loading servers…", color = SrvTextMuted, fontSize = 13.sp)
                            }
                        }
                    }
                    items(filteredBrowse, key = { it.id }) { item ->
                        val isAdded = if (item.isWebsite) {
                            item.homeUrl.lowercase().trimEnd('/') in activeSiteUrls
                        } else {
                            item.id in activeIds
                        }
                        ServerRowCard(
                            name = item.name,
                            badge = item.badge,
                            description = item.description,
                            subServers = item.subServers,
                            health = healthMap[item.id],
                            added = isAdded,
                            actionMode = true,
                            onAction = {
                                if (!isAdded) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (item.isWebsite) {
                                        library.addWebsite(SavedWebsite(url = item.homeUrl, name = item.name))
                                    } else {
                                        dynamicPool.restore(item.id)
                                        library.addCustomNativeProvider(
                                            LibraryStore.CustomNativeRecord(
                                                id = item.id,
                                                name = item.name,
                                                homeUrl = item.homeUrl,
                                                movieTemplate = item.movieTemplate,
                                                tvTemplate = item.tvTemplate,
                                                family = item.family,
                                                tier = item.tier,
                                                subServers = item.subServers
                                            )
                                        )
                                        library.enableNativeProvider(item.id)
                                    }
                                    versionTick++
                                    statusBanner = "Added ${item.name}"
                                }
                            }
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.05f))
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = SrvCardBg,
            title = { Text("Add custom server", color = SrvTextMain, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it; customError = null },
                        label = { Text("Name", color = SrvTextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customHome,
                        onValueChange = { customHome = it; customError = null },
                        label = { Text("Home URL (https://...)", color = SrvTextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customMovie,
                        onValueChange = { customMovie = it },
                        label = { Text("Movie URL (optional, {tmdb})", color = SrvTextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customTv,
                        onValueChange = { customTv = it },
                        label = { Text("TV URL (optional, {tmdb}/{s}/{e})", color = SrvTextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    customError?.let {
                        Text(it, color = Color(0xFFFF8F98), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val home = customHome.trim()
                        if (!home.startsWith("https://")) {
                            customError = "Use a valid https:// URL"
                            return@Button
                        }
                        val label = customName.trim().ifBlank { home.removePrefix("https://").substringBefore('/') }
                        val mov = customMovie.trim()
                        val tv = customTv.trim()
                        if (mov.isNotBlank() && tv.isNotBlank()) {
                            val id = "custom-" + label.lowercase().replace(Regex("[^a-z0-9]+"), "-").take(32) +
                                "-" + home.hashCode().toUInt().toString(16).take(4)
                            dynamicPool.restore(id)
                            library.addCustomNativeProvider(
                                LibraryStore.CustomNativeRecord(
                                    id = id,
                                    name = label,
                                    homeUrl = home,
                                    movieTemplate = mov,
                                    tvTemplate = tv
                                )
                            )
                        } else {
                            library.addWebsite(SavedWebsite(url = home, name = label))
                        }
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        versionTick++
                        statusBanner = "Added $label"
                        customName = ""
                        customHome = ""
                        customMovie = ""
                        customTv = ""
                        customError = null
                        showAddDialog = false
                        tab = 0
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SrvRed)
                ) { Text("Add", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("Cancel", color = SrvTextMuted) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerRowCard(
    name: String,
    badge: String,
    description: String,
    subServers: List<String>,
    health: ServerHealthResult?,
    added: Boolean,
    actionMode: Boolean,
    onAction: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var pop by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pop) 1.14f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "srvPop"
    )
    val rowTint by animateColorAsState(
        targetValue = if (pop) SrvGreen.copy(alpha = 0.14f) else Color.Transparent,
        animationSpec = tween(280),
        label = "srvRowGlow"
    )
    val btnColor by animateColorAsState(
        targetValue = when {
            !actionMode -> Color.Transparent
            added -> SrvGreen.copy(alpha = 0.22f)
            else -> SrvRed
        },
        animationSpec = tween(260),
        label = "srvBtnColor"
    )
    val btnTextColor by animateColorAsState(
        targetValue = when {
            !actionMode -> SrvTextMuted
            added -> SrvGreen
            else -> Color.White
        },
        animationSpec = tween(260),
        label = "srvBtnText"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowTint, RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    name,
                    color = SrvTextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Surface(
                    color = when (badge) {
                        "MULTI" -> Color(0xFF3E1C36)
                        "CLOUD" -> Color(0xFF1F2F4F)
                        else -> Color(0xFF281A45)
                    },
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        badge,
                        color = when (badge) {
                            "MULTI" -> Color(0xFFFFB3BA)
                            "CLOUD" -> Color(0xFF93C5FD)
                            else -> Color(0xFFD5BFFF)
                        },
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (health != null) {
                    Text(
                        if (health.ok) "${health.latencyMs}ms" else "OFF",
                        color = if (health.ok) SrvGreen else Color(0xFFFF8F98),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
            if (description.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(description, color = SrvTextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (subServers.size >= 2) {
                Spacer(Modifier.height(5.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    subServers.take(5).forEach { sub ->
                        Surface(color = SrvSurfaceSoft, shape = RoundedCornerShape(4.dp)) {
                            Text(
                                sub,
                                color = SrvTextMuted,
                                fontSize = 9.sp,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(RoundedCornerShape(50))
                .background(btnColor)
                .clickable(enabled = !actionMode || !added) {
                    pop = true
                    onAction()
                    scope.launch {
                        delay(260L)
                        pop = false
                    }
                }
                .padding(horizontal = 15.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = if (actionMode) added else false,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy), initialScale = 0.7f)) togetherWith
                        (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.8f))
                },
                label = "srvBtnLabel"
            ) { isNowAdded ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isNowAdded) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = btnTextColor, modifier = Modifier.size(14.dp))
                        Text("Added", color = btnTextColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    } else if (actionMode) {
                        Text("Add", color = btnTextColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    } else {
                        Text("Disable", color = btnTextColor, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}
