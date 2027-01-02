package dev.nova.tv.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Boot warm-up, and the launch animation that covers it.
 *
 * The app used to draw its first frame and *then* start looking for sources, so
 * the viewer watched an empty detail screen while the finder warmed up. The
 * animation is therefore not decoration: it is a bounded window in which the
 * local producers are already running (anchor promotion, FMHY seed, addon
 * roster, native fleet), so sources exist by the time a title is opened.
 *
 * The window is bounded in both directions: [MIN_SHOW_MS] so the animation is
 * actually seen, [MAX_SHOW_MS] so a slow catalogue can never hold the app on a
 * splash and make it look broken.
 */
object WarmUp {
    const val MIN_SHOW_MS = 1_800L
    const val MAX_SHOW_MS = 4_500L

    const val STEP_ROSTER = "roster"
    const val STEP_ADDONS = "addons"
    const val STEP_ANCHORS = "anchors"
    const val STEP_FMHY = "fmhy"

    /** Local, offline steps: no network, so they complete on any device. */
    val REQUIRED = setOf(STEP_ROSTER, STEP_ADDONS, STEP_ANCHORS)

    private val _steps = MutableStateFlow<Set<String>>(emptySet())
    val steps: StateFlow<Set<String>> = _steps.asStateFlow()

    private val _sourceCount = MutableStateFlow(0)
    val sourceCount: StateFlow<Int> = _sourceCount.asStateFlow()

    private val _catalogueReady = MutableStateFlow(false)
    val catalogueReady: StateFlow<Boolean> = _catalogueReady.asStateFlow()

    fun mark(step: String) {
        _steps.update { if (step in it) it else it + step }
        DiagTrace.log("WARMUP", "step=$step done=" + _steps.value.joinToString(","))
    }

    fun localDone(done: Set<String> = _steps.value): Boolean = done.containsAll(REQUIRED)

    fun noteSources(count: Int) {
        if (count > _sourceCount.value) _sourceCount.value = count
    }

    /** First catalogue rows are on screen: the app is usable. */
    fun catalogueLoaded() {
        if (_catalogueReady.value) return
        _catalogueReady.value = true
        DiagTrace.log("WARMUP", "catalogue ready steps=" + _steps.value.joinToString(","))
    }

    /** Test/reset hook: nothing in the app calls this. */
    fun reset() {
        _steps.value = emptySet()
        _sourceCount.value = 0
        _catalogueReady.value = false
    }
}

/**
 * Shows the launch animation until warm-up is done, the catalogue answers, or
 * the window closes — whichever comes first, never longer than [WarmUp.MAX_SHOW_MS].
 */
@Composable
fun NovaLaunchGate(
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit
) {
    val steps by WarmUp.steps.collectAsState()
    val catalogue by WarmUp.catalogueReady.collectAsState()
    val sources by WarmUp.sourceCount.collectAsState()
    var minElapsed by remember { mutableStateOf(false) }
    var windowClosed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(WarmUp.MIN_SHOW_MS)
        minElapsed = true
        delay((WarmUp.MAX_SHOW_MS - WarmUp.MIN_SHOW_MS).coerceAtLeast(0L))
        windowClosed = true
    }

    val ready = windowClosed || (minElapsed && (catalogue || WarmUp.localDone(steps)))
    if (ready) {
        content()
        return
    }
    NovaLaunchScreen(stepsDone = steps.size, sources = sources, reduceMotion = reduceMotion)
}

/**
 * The animation — credit: Emperor Savage.
 *
 * Three rings counter-rotate, a sweep fills as warm-up steps complete, and the
 * source counter climbs as the fleet is promoted. Flat colours only, no
 * photography, no logos borrowed from anywhere: it is drawn with the canvas so
 * it cannot go stale against a bundled asset.
 */
@Composable
fun NovaLaunchScreen(
    stepsDone: Int,
    sources: Int,
    reduceMotion: Boolean = false
) {
    val total = WarmUp.REQUIRED.size.coerceAtLeast(1)
    val progress = (stepsDone.toFloat() / total).coerceIn(0f, 1f)
    val transition = rememberInfiniteTransition(label = "nova-launch")
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (reduceMotion) 9_000 else 3_200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spin"
    )
    val counterSpin by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (reduceMotion) 12_000 else 5_100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "counter-spin"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.86f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (reduceMotion) 2_400 else 1_150, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    val accent = Color(0xFF58E1C1)
    val deep = Color(0xFF0B0F14)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(deep, Color(0xFF101820), deep))),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(32.dp)
        ) {
            Box(modifier = Modifier.size(210.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.size(210.dp)) {
                    val ring = size.minDimension
                    val centre = Offset(size.width / 2f, size.height / 2f)
                    // Outer sweep: warm-up progress, drawn as an arc.
                    drawArc(
                        color = accent.copy(alpha = 0.35f),
                        startAngle = -90f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(0f, 0f),
                        size = Size(ring, ring),
                        style = Stroke(width = 3f)
                    )
                    drawArc(
                        color = accent,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = Offset(0f, 0f),
                        size = Size(ring, ring),
                        style = Stroke(width = 6f)
                    )
                    // Counter-rotating inner arcs: the two independent producers
                    // (finder + catalogue) running at their own speed.
                    val inner = ring * 0.72f
                    drawArc(
                        color = accent.copy(alpha = 0.55f),
                        startAngle = spin,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset((size.width - inner) / 2f, (size.height - inner) / 2f),
                        size = Size(inner, inner),
                        style = Stroke(width = 4f)
                    )
                    val inner2 = ring * 0.52f
                    drawArc(
                        color = Color.White.copy(alpha = 0.35f),
                        startAngle = counterSpin,
                        sweepAngle = 70f,
                        useCenter = false,
                        topLeft = Offset((size.width - inner2) / 2f, (size.height - inner2) / 2f),
                        size = Size(inner2, inner2),
                        style = Stroke(width = 2f)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "NOVA",
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.alpha(0.55f + 0.45f * pulse)
                    )
                    Text(
                        text = if (sources > 0) "$sources sources" else "warming up",
                        color = accent,
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(Modifier.height(28.dp))

            Text(
                text = "FINDING YOUR SOURCES",
                color = Color.White.copy(alpha = 0.88f),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = listOf(
                    "Anchor fleet" to WarmUp.STEP_ANCHORS,
                    "FMHY catalogue" to WarmUp.STEP_FMHY,
                    "Addons" to WarmUp.STEP_ADDONS,
                    "Servers" to WarmUp.STEP_ROSTER
                ).joinToString("  ·  ") { (label, _) -> label },
                color = Color.White.copy(alpha = 0.42f),
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(22.dp))
            Box(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth(0.7f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.12f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceAtLeast(0.04f))
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(accent)
                )
            }

            Spacer(Modifier.height(26.dp))
            Text(
                text = "animation by EMPEROR SAVAGE",
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.5.sp
            )
        }
    }
}
