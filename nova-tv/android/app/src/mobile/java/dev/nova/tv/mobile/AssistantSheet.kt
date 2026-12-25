package dev.nova.tv.mobile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.tv.R
import dev.nova.tv.assistant.MrNovaChatEntry
import dev.nova.tv.ui.theme.NovaPalette

private val MOBILE_QUICK_PROMPTS = listOf(
    "Fix server communication",
    "Refresh repos & find servers",
    "Analyze crashes & logs",
    "Switch DNS to Cloudflare"
)

/**
 * Mr. Nova Orchestrator bottom sheet (mobile).
 * Shows the custom avatar, live Supabase/quota status, expandable 7-agent
 * Orchestrator feed, one-tap Undo, and quick Mechanic repair prompts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantSheet(
    entries: List<MrNovaChatEntry>,
    busy: Boolean,
    online: Boolean,
    modeLabel: String,
    quotaLabel: String,
    deviceShortId: String,
    showAllAgents: Boolean,
    lastUndoLabel: String?,
    onToggleAgents: () -> Unit,
    onUndo: () -> Unit,
    onAsk: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(sheet) { runCatching { sheet.expand() } }
    LaunchedEffect(entries.size, showAllAgents) {
        if (entries.isNotEmpty()) listState.animateScrollToItem(entries.lastIndex)
    }

    fun send(text: String) {
        val q = text.trim()
        if (q.isNotEmpty() && !busy) {
            onAsk(q)
            draft = ""
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = NovaPalette.surface
    ) {
        Column(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.ic_mr_nova_avatar),
                    contentDescription = "Mr. Nova avatar",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, Color(0xFF00E5FF), CircleShape)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Mr. Nova", style = MType.title)
                    val meta = buildString {
                        append(if (online) "● " else "○ ")
                        append(modeLabel)
                        if (quotaLabel.isNotBlank()) append(" · $quotaLabel")
                        if (deviceShortId.isNotBlank()) append(" · #$deviceShortId")
                    }
                    Text(
                        meta,
                        style = MType.meta.copy(color = if (online) Color(0xFF34D399) else NovaPalette.accent)
                    )
                }
                TextButton(onClick = onDismiss) { Text("Close") }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onToggleAgents) {
                    Text(if (showAllAgents) "Unified view" else "All 7 agents", fontSize = 12.sp)
                }
                if (lastUndoLabel != null) {
                    OutlinedButton(onClick = onUndo) {
                        Text(lastUndoLabel, fontSize = 12.sp)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(entries, key = { idx, item -> "m:$idx:${item.id}" }) { _, entry ->
                    Column(
                        Modifier.fillMaxWidth()
                            .background(
                                when {
                                    entry.isUser -> NovaPalette.surfaceHigh.copy(alpha = 0.7f)
                                    entry.blocked -> Color(0x33F59E0B)
                                    else -> Color(0xFF0E1624)
                                },
                                RoundedCornerShape(12.dp)
                            )
                            .padding(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                entry.speaker.uppercase(),
                                style = MType.meta.copy(
                                    color = when {
                                        entry.isUser -> NovaPalette.textMuted
                                        entry.blocked -> Color(0xFFFBBF24)
                                        else -> Color(0xFF00E5FF)
                                    },
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            if (entry.modeLabel.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(entry.modeLabel, fontSize = 11.sp, color = NovaPalette.textMuted)
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(entry.text, style = MType.body)

                        if (showAllAgents && entry.agentEnvelopes.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                entry.agentEnvelopes.forEach { env ->
                                    val agent = env.agent
                                    val tint = Color(agent.accentHex)
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .background(Color(0xFF090E18), RoundedCornerShape(8.dp))
                                            .border(0.8.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Text(
                                            "R${env.round} ${agent.shortBadge}",
                                            color = tint,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.width(54.dp)
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "${agent.displayName} · ${env.kind}",
                                                color = tint.copy(alpha = 0.9f),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                env.body,
                                                color = NovaPalette.textPrimary.copy(alpha = 0.92f),
                                                fontSize = 12.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(MOBILE_QUICK_PROMPTS, key = { idx, _ -> "qp:$idx" }) { _, q ->
                    OutlinedButton(onClick = { send(q) }) {
                        Text(q, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = {
                        Text(if (busy) "Agents working..." else "Fix servers, import https://..., DNS, crashes...")
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { send(draft) }, enabled = !busy) {
                    Text(if (busy) "..." else "Ask")
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
