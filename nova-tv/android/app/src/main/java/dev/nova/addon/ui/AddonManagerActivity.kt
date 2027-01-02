package dev.nova.addon.ui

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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.delay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
 * Clean, Stremio-style Addons Store for everyday users.
 *
 * - Two simple tabs: **My Addons** | **Browse**
 * - `+` icon opens a clean **Add by link** dialog
 * - Quiet background discovery powered by the old purple-app `AddonFinder`
 * - Zero raw URLs, zero technical jargon, zero cluttered button walls
 * - ZERO imports from `dev.nova.tv.*`.
 */
class AddonManagerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = AddonManagerStore.shared(applicationContext)
        val lane = AddonLaneEngine(store, applicationContext)
        val directory = StremioAddonDirectory()
        val harvester = dev.nova.addon.AddonContinuousHarvester.shared(store)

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
                    surfaceVariant = SurfaceSoft,
                    onSurfaceVariant = TextMuted
                )
            ) {
                SimpleAddonStoreScreen(
                    store = store,
                    lane = lane,
                    directory = directory,
                    harvester = harvester,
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
private val BgBot = Color(0xFF170D1D)
private val CardBg = Color(0xFF171127)
private val SurfaceSoft = Color(0xFF231938)
private val Purple = Color(0xFF9B5CFF)
private val Red = Color(0xFFE63946)
private val TextMain = Color(0xFFF5F7FA)
private val TextMuted = Color(0xFFB8ACD0)

@Composable
private fun SimpleAddonStoreScreen(
    store: AddonManagerStore,
    lane: AddonLaneEngine,
    directory: StremioAddonDirectory,
    harvester: dev.nova.addon.AddonContinuousHarvester,
    onBack: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val harvState by harvester.state.collectAsState()
    val scope = rememberCoroutineScope()
    val removedIds by store.removedIds.collectAsState()
    val customAddons by store.customAddons.collectAsState()

    // 0 = My Addons, 1 = Browse
    var tab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var browseCat by remember { mutableStateOf("all") }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    var showAddDialog by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("") }
    var customUrl by remember { mutableStateOf("") }
    var customError by remember { mutableStateOf<String?>(null) }

    var findingMore by remember { mutableStateOf(false) }
    var dirLoading by remember { mutableStateOf(false) }
    var dirLoaded by remember { mutableStateOf(false) }
    var dirAddons by remember { mutableStateOf<List<BundledAddon>>(emptyList()) }

    fun loadBrowse() {
        if (dirLoading) return
        dirLoading = true
        scope.launch {
            val res = directory.fetchCatalog(includeGithub = true)
            dirAddons = res.addons
            dirLoaded = true
            dirLoading = false
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && !dirLoaded) loadBrowse()
    }

    val allInstalled = remember(customAddons) { store.allBundledAndCustom() }
    val activeInstalled = remember(allInstalled, removedIds) { allInstalled.filter { it.id !in removedIds } }

    val filteredInstalled = remember(activeInstalled, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) activeInstalled
        else activeInstalled.filter {
            it.name.lowercase().contains(q) || it.description.lowercase().contains(q) ||
                categoryLabel(it.category).lowercase().contains(q)
        }
    }

    val filteredBrowse = remember(dirAddons, browseCat, search) {
        val q = search.trim().lowercase()
        dirAddons.filter { a ->
            val inCat = browseCat == "all" || a.category.equals(browseCat, ignoreCase = true)
            val matchQ = q.isEmpty() || a.name.lowercase().contains(q) || a.description.lowercase().contains(q)
            inCat && matchQ
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, BgBot)))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        // Minimal Stremio-style header: Back · Title · Add (+)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextMain)
            }
            Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                Text(
                    "Addons",
                    color = TextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    "${activeInstalled.count { it.providesStreams }} installed · ${activeInstalled.count { store.isPinned(it) }} pinned",
                    color = TextMuted,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
            if (tab == 0) {
                IconButton(
                    onClick = {
                        if (!findingMore) {
                            findingMore = true
                            statusBanner = "Finding live addons…"
                            scope.launch {
                                val report = lane.runSeedlessDiscovery(budgetMs = 30_000L)
                                findingMore = false
                                statusBanner = if (report != null && report.addons > 0) {
                                    "Added ${report.addons} new addon${if (report.addons == 1) "" else "s"}"
                                } else {
                                    "Your addons are up to date"
                                }
                            }
                        }
                    }
                ) {
                    if (findingMore) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Purple)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "Find more", tint = TextMuted)
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Purple)
                    .clickable {
                        customError = null
                        showAddDialog = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add URL", tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }

        statusBanner?.let { msg ->
            Spacer(Modifier.height(6.dp))
            Surface(
                color = SurfaceSoft,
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

        // Engine 1: Rapid Continuous Addon Scraper (runs mirror-first feeds until Stop)
        Spacer(Modifier.height(8.dp))
        Surface(
            color = if (harvState.running) Color(0xFF23183A) else SurfaceSoft,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (harvState.running) "Rapid Addon Scraper · Live" else "Rapid Addon Scraper",
                        color = TextMain,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    val rateStr = "%.1f/s".format(harvState.ratePerSec)
                    Text(
                        if (harvState.running || harvState.admitted > 0) {
                            "+${harvState.admitted} added · ${harvState.foundRaw} seen · $rateStr · ${harvState.activeFeed}"
                        } else {
                            "grep.app · Sourcegraph · searchcode · npm · SWH"
                        },
                        color = TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                val harvScale by animateFloatAsState(
                    targetValue = if (harvState.running) 1.05f else 1f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    label = "harvBtnScale"
                )
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (harvState.running) harvester.stop() else harvester.start()
                    },
                    modifier = Modifier.graphicsLayer { scaleX = harvScale; scaleY = harvScale },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (harvState.running) Red else Purple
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

        // Clean 2-tab pill: My Addons | Browse
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CardBg, RoundedCornerShape(12.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(0 to "My Addons", 1 to "Browse").forEach { (idx, label) ->
                val active = tab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (active) Purple else Color.Transparent)
                        .clickable { tab = idx }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        color = if (active) Color.White else TextMuted,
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
                    if (tab == 0) "Search installed addons…" else "Search movies, anime, TV…",
                    color = TextMuted,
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
                    "http_streams" to "Movies & TV",
                    "anime" to "Anime",
                    "live_tv" to "Live TV"
                ).forEach { (id, label) ->
                    val active = browseCat == id
                    Surface(
                        color = if (active) Purple else CardBg,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.clickable { browseCat = id }
                    ) {
                        Text(
                            label,
                            color = if (active) Color.White else TextMuted,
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
                    if (filteredInstalled.isEmpty()) {
                        item {
                            Text(
                                "No addons installed. Tap Browse to add some.",
                                color = TextMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp)
                            )
                        }
                    }
                    items(filteredInstalled, key = { it.id }) { addon ->
                        // The hardcoded primaries answer for the whole app: they are
                        // listed, but they have no Remove button. A button that
                        // silently does nothing reads like a bug ("I removed it and
                        // it is still here"), so the row says Pinned instead.
                        val pinned = store.isPinned(addon)
                        SimpleAddonRow(
                            name = addon.name,
                            badge = categoryLabel(addon.category),
                            description = addon.description,
                            actionLabel = if (pinned) "Pinned" else "Remove",
                            enabled = !pinned,
                            primary = false,
                            onAction = { if (!pinned) store.remove(addon.id) }
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.05f))
                    }
                    if (removedIds.isNotEmpty()) {
                        item {
                            TextButton(
                                onClick = {
                                    store.restoreAll()
                                    statusBanner = "Restored default addons"
                                },
                                modifier = Modifier.padding(top = 8.dp)
                            ) {
                                Text("Restore removed defaults (${removedIds.size})", color = Purple, fontSize = 13.sp)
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
                    if (dirLoading && filteredBrowse.isEmpty()) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Purple)
                                Spacer(Modifier.width(12.dp))
                                Text("Loading addons…", color = TextMuted, fontSize = 13.sp)
                            }
                        }
                    } else if (filteredBrowse.isEmpty()) {
                        item {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("No matching addons found.", color = TextMuted, fontSize = 13.sp)
                                OutlinedButton(onClick = { loadBrowse() }) { Text("Try again", color = TextMain) }
                            }
                        }
                    }
                    items(filteredBrowse, key = { it.manifestUrl }) { addon ->
                        // Pass the collected snapshots explicitly. Reading only the
                        // store's StateFlow.value here would not invalidate LazyColumn
                        // items when an install or removal changes.
                        val installed = store.isInstalled(
                            addon.manifestUrl,
                            custom = customAddons,
                            removed = removedIds
                        )
                        SimpleAddonRow(
                            name = addon.name,
                            badge = categoryLabel(addon.category),
                            description = addon.description,
                            actionLabel = if (installed) "Added" else "Add",
                            primary = !installed,
                            enabled = !installed,
                            onAction = {
                                store.installFromDirectory(addon)
                                    .onSuccess { statusBanner = "Added ${it.name}" }
                                    .onFailure { statusBanner = it.message ?: "Couldn't add addon" }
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
            containerColor = CardBg,
            title = { Text("Add addon link", color = TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        label = { Text("Name (optional)", color = TextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customUrl,
                        onValueChange = { customUrl = it; customError = null },
                        label = { Text("https://…/manifest.json", color = TextMuted, fontSize = 12.sp) },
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
                        store.addCustom(customName, customUrl)
                            .onSuccess {
                                statusBanner = "Added ${it.name}"
                                customName = ""
                                customUrl = ""
                                customError = null
                                showAddDialog = false
                                tab = 0
                            }
                            .onFailure { customError = it.message ?: "Invalid link" }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Purple)
                ) { Text("Add", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("Cancel", color = TextMuted) }
            }
        )
    }
}

private fun categoryLabel(category: String): String = when (category.lowercase()) {
    "anime" -> "ANIME"
    "live_tv" -> "LIVE"
    "subtitles" -> "SUBS"
    else -> "MOVIES & TV"
}

@Composable
private fun SimpleAddonRow(
    name: String,
    badge: String,
    description: String,
    actionLabel: String,
    primary: Boolean,
    enabled: Boolean = true,
    onAction: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val isAddedState = actionLabel == "Added"
    var pop by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (pop) 1.15f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "addonPop"
    )
    val rowGlow by animateColorAsState(
        targetValue = if (pop) Color(0xFF22C55E).copy(alpha = 0.14f) else Color.Transparent,
        animationSpec = tween(280),
        label = "addonRowGlow"
    )
    val pillBg by animateColorAsState(
        targetValue = when {
            isAddedState -> Color(0xFF22C55E).copy(alpha = 0.22f)
            primary -> Purple
            else -> Color.Transparent
        },
        animationSpec = tween(260),
        label = "addonPillBg"
    )
    val pillFg by animateColorAsState(
        targetValue = when {
            isAddedState -> Color(0xFF22C55E)
            primary -> Color.White
            else -> TextMuted
        },
        animationSpec = tween(260),
        label = "addonPillFg"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowGlow, RoundedCornerShape(10.dp))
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
                    color = TextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Surface(
                    color = if (badge == "SUBS") Color(0xFF281A45) else Color(0xFF3E1C36),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        badge,
                        color = if (badge == "SUBS") Color(0xFFD5BFFF) else Color(0xFFFFB3BA),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            if (description.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    description,
                    color = TextMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(RoundedCornerShape(50))
                .background(pillBg)
                .clickable(enabled = enabled) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    pop = true
                    onAction()
                    scope.launch {
                        delay(260L)
                        pop = false
                    }
                }
                .padding(horizontal = if (primary || isAddedState) 15.dp else 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = actionLabel,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(
                        spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                        initialScale = 0.72f
                    )) togetherWith (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.8f))
                },
                label = "addonBtnLabel"
            ) { label ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (label == "Added") {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            tint = pillFg,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        label,
                        color = pillFg,
                        fontSize = 12.sp,
                        fontWeight = if (primary || label == "Added") FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
