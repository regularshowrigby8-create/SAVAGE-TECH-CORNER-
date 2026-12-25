package dev.nova.tv.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import dev.nova.tv.R
import dev.nova.tv.assistant.MrNovaChatEntry
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaShape
import dev.nova.tv.ui.theme.NovaType

private val QUICK_PROMPTS = listOf(
    "Fix server communication",
    "Refresh repos & find servers",
    "Analyze crashes & logs",
    "Switch DNS to Cloudflare"
)

/**
 * Mr. Nova Orchestrator sheet (TV).
 * Displays the custom Mr. Nova avatar, live Supabase/free-route status,
 * an expandable "All 7 agents" mailbox feed where every agent speaks through
 * the Orchestrator, one-tap Undo for reversible Mechanic actions, and D-pad quick prompts.
 */
@Composable
fun AssistantSheet(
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
    onClose: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val inputFocus = remember { FocusRequester() }
    val consumeClicks = remember { MutableInteractionSource() }
    val scrimClicks = remember { MutableInteractionSource() }

    LaunchedEffect(Unit) { runCatching { inputFocus.requestFocus() } }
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

    Box(
        Modifier.fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.78f))
            .clickable(interactionSource = scrimClicks, indication = null) { onClose() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(820.dp).fillMaxHeight(0.90f)
                .background(NovaPalette.surface, RoundedCornerShape(24.dp))
                .border(1.dp, Color(0x4400E5FF), RoundedCornerShape(24.dp))
                .clickable(interactionSource = consumeClicks, indication = null) { }
                .padding(24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.ic_mr_nova_avatar),
                    contentDescription = "Mr. Nova avatar",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, Color(0xFF00E5FF), CircleShape)
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Mr. Nova",
                        style = NovaType.sectionTitle.copy(color = NovaPalette.textPrimary)
                    )
                    val meta = buildString {
                        append(if (online) "● " else "○ ")
                        append(modeLabel)
                        if (quotaLabel.isNotBlank()) append(" · Quota $quotaLabel")
                        if (deviceShortId.isNotBlank()) append(" · Dev #$deviceShortId")
                    }
                    Text(meta, style = NovaType.meta, color = if (online) Color(0xFF34D399) else NovaPalette.accent)
                }
                if (lastUndoLabel != null) {
                    SecondaryButton(lastUndoLabel) { onUndo() }
                    Spacer(Modifier.width(8.dp))
                }
                SecondaryButton(if (showAllAgents) "Unified view" else "All 7 agents") { onToggleAgents() }
                Spacer(Modifier.width(8.dp))
                SecondaryButton("Close") { onClose() }
            }

            Spacer(Modifier.height(14.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(entries, key = { idx, item -> "msg:$idx:${item.id}" }) { _, entry ->
                    Column(
                        Modifier.fillMaxWidth()
                            .background(
                                when {
                                    entry.isUser -> NovaPalette.surfaceHigh.copy(alpha = 0.7f)
                                    entry.blocked -> Color(0x33F59E0B)
                                    else -> Color(0xFF0E1624)
                                },
                                RoundedCornerShape(14.dp)
                            )
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                entry.speaker.uppercase(),
                                style = NovaType.meta.copy(fontWeight = FontWeight.Bold),
                                color = when {
                                    entry.isUser -> NovaPalette.textMuted
                                    entry.blocked -> Color(0xFFFBBF24)
                                    else -> Color(0xFF00E5FF)
                                }
                            )
                            if (entry.modeLabel.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    entry.modeLabel,
                                    color = NovaPalette.textMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(entry.text, style = NovaType.body, color = NovaPalette.textPrimary)

                        if (showAllAgents && entry.agentEnvelopes.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                entry.agentEnvelopes.forEach { env ->
                                    val agent = env.agent
                                    val tint = Color(agent.accentHex)
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .background(Color(0xFF090E18), RoundedCornerShape(10.dp))
                                            .border(0.8.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Text(
                                            "R${env.round} ${agent.shortBadge}",
                                            color = tint,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.width(62.dp)
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "${agent.displayName} · ${env.kind} · ${env.modelUsed}",
                                                color = tint.copy(alpha = 0.9f),
                                                fontSize = 11.sp,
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

            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp)
            ) {
                QUICK_PROMPTS.forEach { q -> SecondaryButton(q) { send(q) } }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f)
                        .background(NovaPalette.surfaceHigh, RoundedCornerShape(NovaShape.card))
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            if (busy) "Mr. Nova agents are working..." else "Ask Mr. Nova to find/import a repo URL, fix servers, DNS, crashes...",
                            style = NovaType.body,
                            color = NovaPalette.textMuted
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = NovaType.body.copy(color = NovaPalette.textPrimary),
                        cursorBrush = SolidColor(Color(0xFF00E5FF)),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send(draft) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(inputFocus)
                    )
                }
                Spacer(Modifier.width(12.dp))
                PrimaryButton(if (busy) "..." else "Ask") { send(draft) }
            }
        }
    }
}
