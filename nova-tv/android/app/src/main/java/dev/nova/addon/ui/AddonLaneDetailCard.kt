package dev.nova.addon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.addon.AddonLaneEngine
import dev.nova.addon.AddonManagerStore
import dev.nova.addon.AddonStream
import dev.nova.addon.player.AddonPlayerActivity
import kotlinx.coroutines.launch

/**
 * Drop-in isolated Addon Lane card for TV & Mobile detail screens.
 * Resolves streams across the 100 non-torrent addons via a completely separate
 * [AddonLaneEngine] and launches [AddonPlayerActivity] (zero shared wiring or
 * player with the server lane).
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { AddonManagerStore.create(context.applicationContext) }
    val engine = remember(context, store) { AddonLaneEngine(store, context.applicationContext) }

    var loading by remember(imdbId, season, episode) { mutableStateOf(false) }
    var streams by remember(imdbId, season, episode) { mutableStateOf<List<AddonStream>>(emptyList()) }
    var status by remember(imdbId, season, episode) { mutableStateOf<String?>(null) }

    Surface(
        color = Color(0xFF1A102A),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Addons Lane · Separate Player",
                        color = Color(0xFFD5BFFF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        status ?: "${store.activeStreamAddons().size} non-torrent stream addons ready",
                        color = Color(0xFFB8ACD0),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { AddonManagerActivity.launch(context) }) {
                        Text("Manage", color = Color(0xFFD5BFFF), fontSize = 12.sp)
                    }
                    Button(
                        enabled = !loading,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE63946)),
                        onClick = {
                            if (streams.isNotEmpty()) {
                                AddonPlayerActivity.launch(context, title, streams, 0)
                            } else {
                                loading = true
                                status = "Checking non-torrent addons…"
                                scope.launch {
                                    val res = engine.resolveStreams(
                                        imdbId = imdbId,
                                        isSeries = isSeries,
                                        season = season,
                                        episode = episode,
                                        onPartial = { partial ->
                                            if (partial.streams.isNotEmpty()) {
                                                streams = partial.streams
                                                status = "Streaming ${partial.streams.size} found so far (${partial.respondingAddons}/${partial.queriedAddons} addons)…"
                                            }
                                        }
                                    )
                                    loading = false
                                    streams = res.streams
                                    status = if (res.streams.isNotEmpty()) {
                                        "Found ${res.streams.size} stream(s) from ${res.respondingAddons}/${res.queriedAddons} addons (blocked ${res.blockedTorrentCount} torrent)"
                                    } else {
                                        "No HTTP streams found (${res.queriedAddons} checked, ${res.blockedTorrentCount} torrent blocked)"
                                    }
                                }
                            }
                        }
                    ) {
                        Text(
                            when {
                                loading -> "Scanning…"
                                streams.isNotEmpty() -> "Play Addon"
                                else -> "Find Addons"
                            },
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            if (streams.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    streams.take(4).forEachIndexed { idx, s ->
                        Button(
                            onClick = { AddonPlayerActivity.launch(context, title, streams, idx) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9B5CFF)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Play · ${s.addonName}${if (s.qualityHint.isNotBlank()) " [${s.qualityHint}]" else ""}",
                                color = Color.White,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
