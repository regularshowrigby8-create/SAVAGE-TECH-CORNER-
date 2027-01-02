package dev.nova.tv.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import dev.nova.tv.R
import dev.nova.tv.assistant.MrNovaChatEntry
import dev.nova.tv.assistant.MrNovaConnectionState
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaShape
import dev.nova.tv.ui.theme.NovaType

private val QUICK_PROMPTS = listOf(
    "How many servers?",
    "Fix server communication",
    "Refresh repos",
    "Switch DNS to Cloudflare"
)

private fun tvStatusColor(state: MrNovaConnectionState, online: Boolean): Color = when (state) {
    MrNovaConnectionState.LIVE_SUPABASE -> Color(0xFF10B981)
    MrNovaConnectionState.KEYLESS_ONLINE -> Color(0xFF34D399)
    MrNovaConnectionState.CHECKING -> Color(0xFF38BDF8)
    MrNovaConnectionState.LOCAL_ONLY -> Color(0xFFF59E0B)
    MrNovaConnectionState.OFFLINE -> if (online) Color(0xFF34D399) else Color(0xFFEF4444)
}

@Composable
private fun TvPulsingDot(color: Color, active: Boolean) {
    val transition = rememberInfiniteTransition(label = "tv_dot")
    val pulse by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(12.dp)) {
        if (active) {
            Box(
                Modifier.size(12.dp)
                    .scale(0.85f + pulse * 0.35f)
                    .alpha((1.15f - pulse).coerceIn(0.15f, 0.45f))
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
    }
}

@Composable
private fun TvThinkingBubble() {
    val transition = rememberInfiniteTransition(label = "tv_think")
    val d1 by transition.animateFloat(0f, -5f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "d1")
    val d2 by transition.animateFloat(0f, -5f, infiniteRepeatable(tween(420, delayMillis = 140), RepeatMode.Reverse), label = "d2")
    val d3 by transition.animateFloat(0f, -5f, infiniteRepeatable(tween(420, delayMillis = 280), RepeatMode.Reverse), label = "d3")
    Row(
        Modifier.fillMaxWidth()
            .background(Color(0xFF0E1624), RoundedCornerShape(14.dp))
            .border(1.dp, Color(0x4400E5FF), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("MR. NOVA", color = NovaPalette.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(10.dp))
        listOf(d1, d2, d3).forEach { off ->
            Box(
                Modifier.padding(horizontal = 3.dp)
                    .offset(y = off.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(NovaPalette.accent)
            )
        }
        Spacer(Modifier.width(10.dp))
        Text("7 agents reasoning & verifying...", color = NovaPalette.textMuted, fontSize = 12.sp)
    }
}

/**
 * Animated Mr. Nova Orchestrator sheet (TV).
 * Includes real-time pulsing Online/Offline status, Refresh button (re-checks Supabase
 * keys & clears keyless cooldowns), bouncing thinking bubble, smooth bubble animations,
 * and actual response.model readout inside All 7 agents.
 */
@Composable
fun AssistantSheet(
    entries: List<MrNovaChatEntry>,
    busy: Boolean,
    refreshing: Boolean,
    connectionState: MrNovaConnectionState,
    online: Boolean,
    modeLabel: String,
    quotaLabel: String,
    deviceShortId: String,
    showAllAgents: Boolean,
    lastUndoLabel: String?,
    onRefresh: () -> Unit,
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
    val dotColor = tvStatusColor(connectionState, online)

    LaunchedEffect(Unit) { runCatching { inputFocus.requestFocus() } }
    LaunchedEffect(entries.size, busy, showAllAgents) {
        val target = (entries.size + if (busy) 1 else 0) - 1
        if (target >= 0) runCatching { listState.animateScrollToItem(target) }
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
            Modifier.width(860.dp).fillMaxHeight(0.90f)
                .background(NovaPalette.surface, RoundedCornerShape(24.dp))
                .border(1.dp, dotColor.copy(alpha = 0.45f), RoundedCornerShape(24.dp))
                .clickable(interactionSource = consumeClicks, indication = null) { }
                .padding(24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    Image(
                        painter = painterResource(id = R.drawable.ic_mr_nova_avatar),
                        contentDescription = "Mr. Nova avatar",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .border(1.6.dp, dotColor, CircleShape)
                    )
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(NovaPalette.surface)
                            .padding(2.dp)
                    ) {
                        TvPulsingDot(color = dotColor, active = busy || refreshing || online)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Mr. Nova", style = NovaType.sectionTitle.copy(color = NovaPalette.textPrimary))
                        Spacer(Modifier.width(8.dp))
                        val badge = when (connectionState) {
                            MrNovaConnectionState.LIVE_SUPABASE, MrNovaConnectionState.KEYLESS_ONLINE -> "ONLINE"
                            MrNovaConnectionState.CHECKING -> "SYNCING"
                            MrNovaConnectionState.LOCAL_ONLY -> "LOCAL"
                            MrNovaConnectionState.OFFLINE -> "OFFLINE"
                        }
                        Text(
                            badge,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = dotColor,
                            modifier = Modifier
                                .background(dotColor.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    val meta = buildString {
                        append(modeLabel)
                        if (quotaLabel.isNotBlank()) append(" · Quota $quotaLabel")
                        if (deviceShortId.isNotBlank()) append(" · Dev #$deviceShortId")
                    }
                    Text(meta, style = NovaType.meta, color = dotColor.copy(alpha = 0.95f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (lastUndoLabel != null) {
                    SecondaryButton(lastUndoLabel) { onUndo() }
                    Spacer(Modifier.width(8.dp))
                }
                SecondaryButton(if (refreshing) "Checking..." else "Refresh") { onRefresh() }
                Spacer(Modifier.width(8.dp))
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
                itemsIndexed(entries, key = { idx, item -> "msg:$idx:${item.id}" }) { idx, entry ->
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 4 }
                    ) {
                        Column(
                            Modifier.fillMaxWidth()
                                .background(
                                    when {
                                        entry.isUser -> NovaPalette.surfaceHigh.copy(alpha = 0.8f)
                                        entry.blocked -> Color(0x33F59E0B)
                                        else -> Color(0xFF0E1624)
                                    },
                                    RoundedCornerShape(14.dp)
                                )
                                .border(
                                    0.8.dp,
                                    when {
                                        entry.isUser -> Color.White.copy(alpha = 0.08f)
                                        entry.blocked -> Color(0x66FBBF24)
                                        else -> Color(0x2800E5FF)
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
                                        else -> NovaPalette.accent
                                    }
                                )
                                if (entry.modeLabel.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(entry.modeLabel, color = NovaPalette.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            val isLatestAssistant = !entry.isUser && idx == entries.lastIndex
                            if (isLatestAssistant) {
                                var shownLen by remember(entry.id) { mutableStateOf(0) }
                                LaunchedEffect(entry.id, entry.text) {
                                    if (shownLen >= entry.text.length) return@LaunchedEffect
                                    val step = (entry.text.length / 45).coerceIn(2, 10)
                                    while (shownLen < entry.text.length) {
                                        shownLen = (shownLen + step).coerceAtMost(entry.text.length)
                                        kotlinx.coroutines.delay(14L)
                                    }
                                }
                                Text(entry.text.take(shownLen), style = NovaType.body, color = NovaPalette.textPrimary)
                            } else {
                                Text(entry.text, style = NovaType.body, color = NovaPalette.textPrimary)
                            }

                            AnimatedVisibility(
                                visible = showAllAgents && entry.agentEnvelopes.isNotEmpty(),
                                enter = expandVertically(tween(220)) + fadeIn(tween(220)),
                                exit = shrinkVertically(tween(180)) + fadeOut(tween(160))
                            ) {
                                Column(
                                    Modifier.padding(top = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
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
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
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
                if (busy) {
                    item(key = "tv-thinking-indicator") {
                        TvThinkingBubble()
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

            val tvInputInteraction = remember { MutableInteractionSource() }
            val tvInputFocused by tvInputInteraction.collectIsFocusedAsState()
            val tvBorderPulse by rememberInfiniteTransition(label = "tv_input_pulse").animateFloat(
                initialValue = 0.45f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "tv_border_pulse"
            )
            val tvBorderColor by animateColorAsState(
                targetValue = when {
                    busy -> Color(0xFFF59E0B).copy(alpha = 0.75f)
                    tvInputFocused && draft.isNotBlank() -> NovaPalette.accent.copy(alpha = tvBorderPulse)
                    tvInputFocused -> NovaPalette.accent.copy(alpha = 0.85f)
                    else -> Color(0x3300E5FF)
                },
                animationSpec = tween(200),
                label = "tv_border_color"
            )
            val tvBorderWidth by animateDpAsState(
                targetValue = if (tvInputFocused || busy) 1.6.dp else 1.dp,
                animationSpec = tween(180),
                label = "tv_border_width"
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.fillMaxWidth().animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
            ) {
                Box(
                    Modifier.weight(1f)
                        .background(NovaPalette.surfaceHigh, RoundedCornerShape(NovaShape.card))
                        .border(tvBorderWidth, tvBorderColor, RoundedCornerShape(NovaShape.card))
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            if (busy) "Mr. Nova is thinking..." else "Ask Mr. Nova to find/import a repo URL, fix servers, DNS, crashes...",
                            style = NovaType.body,
                            color = NovaPalette.textMuted
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        interactionSource = tvInputInteraction,
                        textStyle = NovaType.body.copy(color = NovaPalette.textPrimary),
                        cursorBrush = SolidColor(NovaPalette.accent),
                        singleLine = false,
                        maxLines = 3,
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
