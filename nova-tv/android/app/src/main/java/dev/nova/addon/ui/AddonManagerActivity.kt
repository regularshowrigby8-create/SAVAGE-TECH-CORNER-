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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.addon.AddonLaneEngine
import dev.nova.addon.AddonManagerStore
import dev.nova.addon.BundledAddon
import kotlinx.coroutines.launch

/**
 * Standalone Addons Manager UI for the isolated non-torrent Addon Lane.
 * Manages all 100 hardcoded removable addons, custom HTTPS manifests,
 * and triggers the restored purple-version `dev.nova.finder.addon.AddonFinder`.
 */
class AddonManagerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = AddonManagerStore.create(applicationContext)
        val lane = AddonLaneEngine(store, applicationContext)

        setContent {
            // Standalone dark red & purple scheme (zero imports from dev.nova.tv.*).
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF9B5CFF),
                    onPrimary = Color.White,
                    secondary = Color(0xFFE63946),
                    onSecondary = Color.White,
                    background = Color(0xFF0D0A14),
                    onBackground = Color(0xFFF5F7FA),
                    surface = Color(0xFF161024),
                    onSurface = Color(0xFFF5F7FA),
                    surfaceVariant = Color(0xFF211735),
                    onSurfaceVariant = Color(0xFFB8ACD0),
                    error = Color(0xFFFF4D5A)
                )
            ) {
                AddonManagerScreen(
                    store = store,
                    lane = lane,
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
private val Purple = Color(0xFF9B5CFF)
private val Red = Color(0xFFE63946)
private val TextMain = Color(0xFFF5F7FA)
private val TextMuted = Color(0xFFB8ACD0)

@Composable
private fun AddonManagerScreen(
    store: AddonManagerStore,
    lane: AddonLaneEngine,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val removedIds by store.removedIds.collectAsState()
    val customAddons by store.customAddons.collectAsState()

    var selectedCat by remember { mutableStateOf("all") }
    var search by remember { mutableStateOf("") }
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var discovering by remember { mutableStateOf(false) }

    val allItems = remember(customAddons) { store.allBundledAndCustom() }
    val activeCount = allItems.count { it.id !in removedIds }
    val categories = listOf(
        "all" to "All",
        "http_streams" to "HTTP Streams",
        "live_tv" to "Live TV",
        "anime" to "Anime",
        "subtitles" to "Subtitles",
        "metadata" to "Metadata",
        "community" to "Community",
        "removed" to "Removed (${removedIds.size})"
    )

    val filtered = remember(allItems, removedIds, selectedCat, search) {
        allItems.filter { a ->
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, BgBot)))
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onBack,
                colors = ButtonDefaults.buttonColors(containerColor = CardBg)
            ) { Text("Back", color = TextMain) }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Non-Torrent Addons",
                    color = TextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "$activeCount / ${allItems.size} active · Separate Addon Player · Zero torrents",
                    color = TextMuted,
                    fontSize = 12.sp
                )
            }
            Button(
                onClick = {
                    if (!discovering) {
                        discovering = true
                        statusMsg = "Running seedless AddonFinder lane…"
                        scope.launch {
                            val report = lane.runSeedlessDiscovery(budgetMs = 30_000L)
                            discovering = false
                            statusMsg = if (report != null) {
                                "AddonFinder finished: ${report.addons} addons, ${report.streamUrls} streams (audit=${report.auditOk})"
                            } else {
                                "AddonFinder completed (no new endpoints accepted)."
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Purple)
            ) { Text(if (discovering) "Scanning…" else "Scan Lane", color = Color.White) }
            Spacer(Modifier.width(8.dp))
            if (removedIds.isNotEmpty()) {
                Button(
                    onClick = {
                        store.restoreAll()
                        statusMsg = "Restored all ${store.bundledCount()} bundled non-torrent addons."
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Red)
                ) { Text("Restore All", color = Color.White) }
            }
        }

        statusMsg?.let { msg ->
            Spacer(Modifier.height(8.dp))
            Text(msg, color = Color(0xFFD5BFFF), fontSize = 12.sp)
        }

        Spacer(Modifier.height(10.dp))

        // Add custom non-torrent manifest row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = customName,
                onValueChange = { customName = it },
                placeholder = { Text("Name (optional)", color = TextMuted, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(0.32f)
            )
            OutlinedTextField(
                value = customUrl,
                onValueChange = { customUrl = it },
                placeholder = { Text("https://.../manifest.json (non-torrent)", color = TextMuted, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(0.50f)
            )
            Button(
                onClick = {
                    store.addCustom(customName, customUrl)
                        .onSuccess {
                            statusMsg = "Added custom addon: ${it.name}"
                            customName = ""
                            customUrl = ""
                        }
                        .onFailure { statusMsg = it.message ?: "Invalid manifest URL" }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Red),
                modifier = Modifier.weight(0.18f)
            ) { Text("Add", color = Color.White) }
        }

        Spacer(Modifier.height(10.dp))

        // Search + category chips
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Filter addons by name or category…", color = TextMuted, fontSize = 13.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            categories.forEach { (id, label) ->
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
            items(filtered, key = { it.id }) { addon ->
                AddonRowCard(
                    addon = addon,
                    isRemoved = addon.id in removedIds,
                    onRemove = { store.remove(addon.id) },
                    onRestore = { store.restore(addon.id) }
                )
            }
        }
    }
}

@Composable
private fun AddonRowCard(
    addon: BundledAddon,
    isRemoved: Boolean,
    onRemove: () -> Unit,
    onRestore: () -> Unit
) {
    Surface(
        color = CardBg,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        addon.name,
                        color = TextMain,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        color = if (addon.providesStreams) Color(0xFF3E1C36) else Color(0xFF281A45),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            addon.category.uppercase().replace('_', ' '),
                            color = if (addon.providesStreams) Color(0xFFFF9CA4) else Color(0xFFD5BFFF),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    addon.description.ifBlank { addon.manifestUrl },
                    color = TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    addon.manifestUrl,
                    color = Color(0xFF81749A),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            if (isRemoved) {
                Button(
                    onClick = onRestore,
                    colors = ButtonDefaults.buttonColors(containerColor = Purple)
                ) { Text("Restore", color = Color.White, fontSize = 12.sp) }
            } else {
                OutlinedButton(onClick = onRemove) {
                    Text("Remove", color = Red, fontSize = 12.sp)
                }
            }
        }
    }
}
