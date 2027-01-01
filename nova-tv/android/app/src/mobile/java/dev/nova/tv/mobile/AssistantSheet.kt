package dev.nova.tv.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.tv.R
import dev.nova.tv.assistant.MrNovaChatEntry
import dev.nova.tv.assistant.MrNovaConnectionState
import dev.nova.tv.ui.theme.NovaPalette

private val MOBILE_QUICK_PROMPTS = listOf(
    "How many servers?",
    "Fix server communication",
    "Refresh repos",
    "Analyze crashes",
    "Switch DNS"
)

private fun statusColor(state: MrNovaConnectionState, online: Boolean): Color = when (state) {
    MrNovaConnectionState.LIVE_SUPABASE -> Color(0xFF10B981)
    MrNovaConnectionState.KEYLESS_ONLINE -> Color(0xFF34D399)
    MrNovaConnectionState.CHECKING -> Color(0xFF38BDF8)
    MrNovaConnectionState.LOCAL_ONLY -> Color(0xFFF59E0B)
    MrNovaConnectionState.OFFLINE -> if (online) Color(0xFF34D399) else Color(0xFFEF4444)
}

@Composable
private fun PulsingStatusDot(color: Color, active: Boolean) {
    val transition = rememberInfiniteTransition(label = "nova_dot")
    val pulse by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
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
private fun AgentsThinkingBubble() {
    val transition = rememberInfiniteTransition(label = "thinking")
    val d1 by transition.animateFloat(
        0f, -5f, infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "d1"
    )
    val d2 by transition.animateFloat(
        0f, -5f, infiniteRepeatable(tween(420, delayMillis = 140, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "d2"
    )
    val d3 by transition.animateFloat(
        0f, -5f, infiniteRepeatable(tween(420, delayMillis = 280, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "d3"
    )
    Row(
        Modifier.fillMaxWidth()
            .background(Color(0xFF0E1624), RoundedCornerShape(14.dp))
            .border(1.dp, Color(0x4400E5FF), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "MR. NOVA",
            color = Color(0xFF00E5FF),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.width(10.dp))
        listOf(d1, d2, d3).forEach { offset ->
            Box(
                Modifier.padding(horizontal = 2.5.dp)
                    .offset(y = offset.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF00E5FF))
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "7 agents reasoning & verifying...",
            color = NovaPalette.textMuted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Animated, optimized Mr. Nova Orchestrator bottom sheet (mobile).
 * Includes real-time online/offline pulsing badge, live Refresh button (re-checks
 * Supabase secrets & clears cooldowns), bouncing thinking bubble, animated message
 * entries, expandable 7-agent drawer with actual response.model, and pill quick actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantSheet(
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
    onDismiss: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val spinTransition = rememberInfiniteTransition(label = "refresh_spin")
    val spinDeg by spinTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "spin"
    )
    val dotColor = statusColor(connectionState, online)

    LaunchedEffect(sheet) { runCatching { sheet.expand() } }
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = NovaPalette.surface
    ) {
        Column(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            // Header with avatar + pulsing online/offline status + Refresh + Close
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    Image(
                        painter = painterResource(id = R.drawable.ic_mr_nova_avatar),
                        contentDescription = "Mr. Nova avatar",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .border(1.6.dp, dotColor, CircleShape)
                    )
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .size(13.dp)
                            .clip(CircleShape)
                            .background(NovaPalette.surface)
                            .padding(2.dp)
                    ) {
                        PulsingStatusDot(
                            color = dotColor,
                            active = busy || refreshing || connectionState == MrNovaConnectionState.CHECKING || online
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Mr. Nova", style = MType.title)
                        Spacer(Modifier.width(6.dp))
                        val badgeText = when (connectionState) {
                            MrNovaConnectionState.LIVE_SUPABASE -> "ONLINE"
                            MrNovaConnectionState.KEYLESS_ONLINE -> "ONLINE"
                            MrNovaConnectionState.CHECKING -> "SYNCING"
                            MrNovaConnectionState.LOCAL_ONLY -> "LOCAL"
                            MrNovaConnectionState.OFFLINE -> "OFFLINE"
                        }
                        Text(
                            badgeText,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = dotColor,
                            modifier = Modifier
                                .background(dotColor.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    val meta = buildString {
                        append(modeLabel)
                        if (quotaLabel.isNotBlank()) append(" · $quotaLabel")
                        if (deviceShortId.isNotBlank()) append(" · #$deviceShortId")
                    }
                    Text(
                        meta,
                        style = MType.meta.copy(color = dotColor.copy(alpha = 0.95f)),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF131D2E))
                        .border(0.8.dp, dotColor.copy(alpha = 0.35f), CircleShape)
                        .clickable(enabled = !refreshing) { onRefresh() }
                ) {
                    Text(
                        "↻",
                        color = Color(0xFF00E5FF),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.rotate(if (refreshing) spinDeg else 0f)
                    )
                }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Close", color = Color(0xFF38BDF8))
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onToggleAgents,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text(if (showAllAgents) "Unified view" else "All 7 agents", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !refreshing,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text(if (refreshing) "Checking..." else "Refresh keys", fontSize = 11.sp)
                }
                if (lastUndoLabel != null) {
                    OutlinedButton(
                        onClick = onUndo,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(lastUndoLabel, fontSize = 11.sp)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(entries, key = { idx, item -> "m:$idx:${item.id}" }) { idx, entry ->
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn(tween(240)) + slideInVertically(tween(240)) { it / 4 }
                    ) {
                        Column(
                            Modifier.fillMaxWidth()
                                .background(
                                    when {
                                        entry.isUser -> NovaPalette.surfaceHigh.copy(alpha = 0.85f)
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
                                    Text(
                                        entry.modeLabel,
                                        fontSize = 10.sp,
                                        color = NovaPalette.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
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
                                Text(entry.text.take(shownLen), style = MType.body)
                            } else {
                                Text(entry.text, style = MType.body)
                            }

                            AnimatedVisibility(
                                visible = showAllAgents && entry.agentEnvelopes.isNotEmpty(),
                                enter = expandVertically(tween(220)) + fadeIn(tween(220)),
                                exit = shrinkVertically(tween(180)) + fadeOut(tween(160))
                            ) {
                                Column(
                                    Modifier.padding(top = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    entry.agentEnvelopes.forEach { env ->
                                        val agent = env.agent
                                        val tint = Color(agent.accentHex)
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .background(Color(0xFF090E18), RoundedCornerShape(10.dp))
                                                .border(0.8.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Text(
                                                "R${env.round} ${agent.shortBadge}",
                                                color = tint,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.width(52.dp)
                                            )
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    "${agent.displayName} · ${env.kind} · ${env.modelUsed}",
                                                    color = tint.copy(alpha = 0.9f),
                                                    fontSize = 10.sp,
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
                    item(key = "thinking-indicator") {
                        AgentsThinkingBubble()
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(MOBILE_QUICK_PROMPTS, key = { idx, _ -> "qp:$idx" }) { _, q ->
                    OutlinedButton(
                        onClick = { send(q) },
                        enabled = !busy,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(q, fontSize = 11.sp, maxLines = 1)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            val inputInteraction = remember { MutableInteractionSource() }
            val inputFocused by inputInteraction.collectIsFocusedAsState()
            val typingPulse by rememberInfiniteTransition(label = "input_pulse").animateFloat(
                initialValue = 0.45f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "border_pulse"
            )
            val inputBorderColor by animateColorAsState(
                targetValue = when {
                    busy -> Color(0xFFF59E0B).copy(alpha = 0.7f)
                    inputFocused && draft.isNotBlank() -> Color(0xFF00E5FF).copy(alpha = typingPulse)
                    inputFocused -> Color(0xFF00E5FF).copy(alpha = 0.85f)
                    draft.isNotBlank() -> Color(0xFF38BDF8).copy(alpha = 0.65f)
                    else -> Color.White.copy(alpha = 0.16f)
                },
                animationSpec = tween(220),
                label = "input_border_color"
            )
            val inputBorderWidth by animateDpAsState(
                targetValue = if (inputFocused || busy) 1.5.dp else 1.dp,
                animationSpec = tween(180),
                label = "input_border_width"
            )
            val askScale by animateFloatAsState(
                targetValue = if (draft.isNotBlank() && !busy) 1.03f else 0.97f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "ask_scale"
            )

            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.fillMaxWidth().animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
            ) {
                Box(
                    Modifier.weight(1f)
                        .heightIn(min = 44.dp)
                        .border(inputBorderWidth, inputBorderColor, RoundedCornerShape(16.dp))
                        .background(
                            if (inputFocused) Color(0xFF101929) else NovaPalette.surfaceHigh.copy(alpha = 0.65f),
                            RoundedCornerShape(16.dp)
                        )
                        .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (draft.isEmpty()) {
                                Text(
                                    if (busy) "Mr. Nova is thinking..." else "Ask Mr. Nova anything...",
                                    fontSize = 14.sp,
                                    color = NovaPalette.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                textStyle = TextStyle(
                                    color = NovaPalette.textPrimary,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp
                                ),
                                cursorBrush = SolidColor(Color(0xFF00E5FF)),
                                singleLine = false,
                                minLines = 1,
                                maxLines = 4,
                                interactionSource = inputInteraction,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { send(draft) }),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (draft.isNotEmpty() && !busy) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "×",
                                color = NovaPalette.textMuted,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { draft = "" }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { send(draft) },
                    enabled = !busy && draft.isNotBlank(),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF00B8D4),
                        contentColor = Color(0xFF041016)
                    ),
                    modifier = Modifier.height(50.dp).scale(askScale)
                ) {
                    Text(if (busy) "..." else "Ask", fontWeight = FontWeight.Bold)
                }
            }
            AnimatedVisibility(visible = draft.length >= 60) {
                Text(
                    "${draft.length} chars · Tap Ask or Send",
                    fontSize = 10.sp,
                    color = NovaPalette.textMuted,
                    modifier = Modifier.padding(start = 8.dp, top = 4.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}
