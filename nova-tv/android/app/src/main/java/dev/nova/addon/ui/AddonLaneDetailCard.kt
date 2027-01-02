package dev.nova.addon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.addon.AddonLaneEngine
import dev.nova.addon.AddonManagerStore
import dev.nova.addon.AddonStream
import dev.nova.addon.groupByAddonSource
import dev.nova.addon.player.AddonPlayerActivity
import kotlinx.coroutines.launch

// Local palette constants matching Nova's red & purple theme so this package
// keeps zero imports from `dev.nova.tv.*` (fully isolated addon lane).
private val AddonSurface = Color(0xFF161024)
private val AddonSurfaceHigh = Color(0xFF211735)
private val AddonPurple = Color(0xFF9B5CFF)
private val AddonRed = Color(0xFFE63946)
private val AddonText = Color(0xFFF5F7FA)
private val AddonMuted = Color(0xFFB8ACD0)

/**
 * Clean, deduplicated Addons source list for the **Addons** tab inside both TV
 * and Mobile source selectors.
 *
 * - Shows **ONE clean row per addon source** (qualities live inside the player's
 *   `Quality` panel instead of flooding the list with 6 duplicate rows).
 * - Uses [AddonLaneEngine.resolveStreamsWithAutoDiscovery] so the old purple-app
 *   `AddonFinder` continuously discovers playable addons for the current title.
 */
@Composable
fun AddonLaneSourcesPanel(
    title: String,
    imdbId: String,
    isSeries: Boolean,
    season: Int = 1,
    episode: Int = 1,
    autoScan: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { AddonManagerStore.shared(context.applicationContext) }
    val engine = remember(context, store) { AddonLaneEngine(store, context.applicationContext) }

    var loading by remember(imdbId, season, episode) { mutableStateOf(false) }
    var scannedOnce by remember(imdbId, season, episode) { mutableStateOf(false) }
    var streams by remember(imdbId, season, episode) { mutableStateOf<List<AddonStream>>(emptyList()) }
    var status by remember(imdbId, season, episode) { mutableStateOf("") }

    val groups = remember(streams) { streams.groupByAddonSource() }

    fun scan(forceRefresh: Boolean = false) {
        if (loading) return
        loading = true
        scannedOnce = true
        status = if (forceRefresh) "Finding sources…" else "Checking addons…"
        scope.launch {
            val res = engine.resolveStreamsWithAutoDiscovery(
                imdbId = imdbId,
                isSeries = isSeries,
                season = season,
                episode = episode,
                forceRefresh = forceRefresh,
                discoverIfSparse = true,
                onPartial = { partial ->
                    if (partial.streams.isNotEmpty()) {
                        streams = partial.streams
                        val n = partial.streams.groupByAddonSource().size
                        status = "$n source${if (n == 1) "" else "s"} ready…"
                    }
                }
            )
            loading = false
            streams = res.streams
            val count = res.streams.groupByAddonSource().size
            status = when {
                count > 0 -> "$count source${if (count == 1) "" else "s"} ready"
                else -> "No addon sources for this title"
            }
        }
    }

    LaunchedEffect(imdbId, season, episode, autoScan) {
        if (autoScan && !scannedOnce && !loading && imdbId.isNotBlank()) {
            scan(forceRefresh = false)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = when {
                    loading && groups.isEmpty() -> "Finding sources…"
                    status.isNotBlank() -> status
                    else -> "${store.activeStreamAddons().size} addons active"
                },
                color = if (loading) AddonPurple else AddonMuted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = AddonPurple
                )
            } else {
                OutlinedButton(
                    onClick = { scan(forceRefresh = true) },
                    shape = RoundedCornerShape(50)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp), tint = AddonText)
                    Spacer(Modifier.width(4.dp))
                    Text("Scan", color = AddonText, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }
            OutlinedButton(
                onClick = { AddonManagerActivity.launch(context) },
                shape = RoundedCornerShape(50)
            ) {
                Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(15.dp), tint = AddonMuted)
                Spacer(Modifier.width(4.dp))
                Text("Addons", color = AddonText, fontSize = 12.sp, maxLines = 1, softWrap = false)
            }
        }

        if (groups.isEmpty() && !loading) {
            Surface(
                color = AddonSurfaceHigh,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        if (scannedOnce) "No addon sources found yet" else "Tap Scan to find addon sources",
                        color = AddonText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "Nova can search for new addons automatically or you can browse Addons.",
                        color = AddonMuted,
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { scan(forceRefresh = true) },
                            colors = ButtonDefaults.buttonColors(containerColor = AddonPurple),
                            shape = RoundedCornerShape(50)
                        ) {
                            Text("Find sources", color = Color.White, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = { AddonManagerActivity.launch(context) },
                            shape = RoundedCornerShape(50)
                        ) {
                            Text("Browse addons", color = AddonText, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                groups.forEachIndexed { idx, group ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                AddonPlayerActivity.launch(
                                    context = context,
                                    title = title,
                                    streams = streams,
                                    startIndex = group.bestStreamIndex
                                )
                            }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(AddonPurple.copy(alpha = 0.2f), RoundedCornerShape(50)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = "Play",
                                tint = AddonPurple,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                group.addonName,
                                color = AddonText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                group.qualitySummary,
                                color = AddonMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (group.bestQuality.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .background(AddonRed.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    group.bestQuality,
                                    color = Color(0xFFFFB3BA),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    if (idx < groups.lastIndex) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                    }
                }
            }
        }
    }
}

/**
 * Legacy card entry point kept for compatibility; delegates cleanly to
 * [AddonLaneSourcesPanel].
 */
@Composable
fun AddonLaneDetailCard(
    title: String,
    imdbId: String,
    isSeries: Boolean,
    season: Int = 1,
    episode: Int = 1,
    modifier: Modifier = Modifier
) {
    Surface(
        color = AddonSurface,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        AddonLaneSourcesPanel(
            title = title,
            imdbId = imdbId,
            isSeries = isSeries,
            season = season,
            episode = episode,
            autoScan = false,
            modifier = Modifier.padding(12.dp)
        )
    }
}
