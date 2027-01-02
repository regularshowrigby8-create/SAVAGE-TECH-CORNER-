package dev.nova.tv.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.nova.tv.R
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette

/**
 * Corner floating launcher for Mr. Nova using the custom generated avatar icon.
 *  - [MrNovaTvCornerButton]: D-pad focusable badge for the top-right TV corner.
 *  - [MrNovaMobileCornerButton]: Touch-friendly floating pill/avatar for the bottom-right Mobile corner.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun MrNovaTvCornerButton(
    online: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(percent = 50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0xEB161024),
            contentColor = NovaPalette.textPrimary,
            focusedContainerColor = Color(0xFF211735),
            focusedContentColor = Color.White
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = if (LocalReduceMotion.current) 1f else 1.07f)
    ) {
        MrNovaChipContent(online = online, busy = busy, compact = false)
    }
}

@Composable
fun MrNovaMobileCornerButton(
    online: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .shadow(10.dp, RoundedCornerShape(50), clip = false)
            .clip(RoundedCornerShape(50))
            .background(Color(0xEB161024))
            .border(1.2.dp, if (busy) NovaPalette.accentSecondary else NovaPalette.accent.copy(alpha = 0.85f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
    ) {
        MrNovaChipContent(online = online, busy = busy, compact = false)
    }
}

@Composable
private fun MrNovaChipContent(online: Boolean, busy: Boolean, compact: Boolean) {
    Row(
        modifier = Modifier.padding(start = 6.dp, end = if (compact) 6.dp else 14.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            Image(
                painter = painterResource(id = R.drawable.ic_mr_nova_avatar),
                contentDescription = "Mr. Nova",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .border(1.2.dp, NovaPalette.accent, CircleShape)
            )
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF161024))
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            busy -> NovaPalette.accentSecondary
                            online -> Color(0xFF22C55E)
                            else -> NovaPalette.accent
                        }
                    )
            )
        }
        if (!compact) {
            Text(
                text = if (busy) "Mr. Nova..." else "Mr. Nova",
                color = NovaPalette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp
            )
        }
    }
}
