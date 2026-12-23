package dev.nova.tv.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import dev.nova.tv.finder.AssistantBrain
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaShape
import dev.nova.tv.ui.theme.NovaType

/**
 * The Nova Assistant Q&A sheet (TV). The assistant reads the whole event
 * log (AssistantMemory, fed by the engine and the player through the
 * ViewModel) and answers locally. Quick questions keep D-pad users one
 * press from an answer; the text field is for keyboards.
 */
@Composable
fun AssistantSheet(
    history: List<Pair<String, String>>,
    onAsk: (String) -> Unit,
    onClose: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val inputFocus = remember { FocusRequester() }
    val consumeClicks = remember { MutableInteractionSource() }
    val scrimClicks = remember { MutableInteractionSource() }

    LaunchedEffect(Unit) { runCatching { inputFocus.requestFocus() } }
    LaunchedEffect(history.size) {
        if (history.isNotEmpty()) listState.animateScrollToItem(history.lastIndex)
    }
    fun send(text: String) {
        val q = text.trim()
        if (q.isNotEmpty()) {
            onAsk(q)
            draft = ""
        }
    }

    Box(
        Modifier.fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.72f))
            .clickable(interactionSource = scrimClicks, indication = null) { onClose() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(700.dp).fillMaxHeight(0.88f)
                .background(NovaPalette.surface, RoundedCornerShape(24.dp))
                .clickable(interactionSource = consumeClicks, indication = null) { }
                .padding(28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).background(NovaPalette.accent, RoundedCornerShape(50)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(11.dp).background(NovaPalette.background, RoundedCornerShape(50)))
                }
                Spacer(Modifier.width(14.dp))
                Text("Nova Assistant", style = NovaType.meta, color = NovaPalette.accent)
                Spacer(Modifier.weight(1f))
                SecondaryButton("Close") { onClose() }
            }
            Spacer(Modifier.height(18.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(history.size) { i ->
                    val (who, text) = history[i]
                    val mine = who == "You"
                    Column {
                        Text(
                            who.uppercase(),
                            style = NovaType.meta,
                            color = if (mine) NovaPalette.textMuted else NovaPalette.accent
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(text, style = NovaType.body, color = NovaPalette.textPrimary)
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            AssistantBrain.QUESTIONS.chunked(3).forEach { rowItems ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(bottom = 10.dp)
                ) {
                    rowItems.forEach { q -> SecondaryButton(q) { send(q) } }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f)
                        .background(NovaPalette.surfaceHigh, RoundedCornerShape(NovaShape.card))
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            "Ask about sources, buffering, the plot...",
                            style = NovaType.body,
                            color = NovaPalette.textMuted
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = NovaType.body.copy(color = NovaPalette.textPrimary),
                        cursorBrush = SolidColor(NovaPalette.accent),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send(draft) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(inputFocus)
                    )
                }
                Spacer(Modifier.width(12.dp))
                PrimaryButton("Ask") { send(draft) }
            }
        }
    }
}
