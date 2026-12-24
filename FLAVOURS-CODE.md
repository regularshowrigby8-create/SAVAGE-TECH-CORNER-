# Nova — full Kotlin code of both flavours (TV + Mobile)

Verbatim from branch `arena/d8921aa9-savage-tech-corner` (`nova-tv/android/app/src/tv` + `src/mobile`).

---

# TV flavour

## `src/tv/java/dev/nova/tv/ui/NovaActivity.kt` (24 lines)

```kotlin
package dev.nova.tv.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.nova.tv.ui.screens.NovaApp

/**
 * The single activity. Compose owns everything above it.
 *
 * The theme is applied inside [NovaApp] rather than here, because the
 * `reduceMotion` setting has to be read before the theme can honour it, and that
 * value lives in the view model. Wrapping the app in a theme here meant the
 * setting existed but could never reach the animations it controls -- one of the
 * write-only properties the audit script reports.
 */
class NovaActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NovaApp()
        }
    }
}
```

---

# Mobile flavour

## `src/mobile/java/dev/nova/tv/mobile/AssistantSheet.kt` (123 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.unit.dp
import dev.nova.tv.finder.AssistantBrain
import dev.nova.tv.ui.theme.NovaPalette

/**
 * The Nova Assistant Q&A sheet (mobile). Same brain as TV: reads the
 * full event memory and the live board, answers locally.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantSheet(
    history: List<Pair<String, String>>,
    onAsk: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(sheet) { runCatching { sheet.expand() } }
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = NovaPalette.surface
    ) {
        Column(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Nova Assistant",
                    style = MType.title,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            Spacer(Modifier.height(8.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(history.size) { i ->
                    val (who, text) = history[i]
                    val mine = who == "You"
                    Column {
                        Text(
                            who.uppercase(),
                            style = MType.meta.copy(color = if (mine) NovaPalette.textMuted else NovaPalette.accent)
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(text, style = MType.body)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AssistantBrain.QUESTIONS.size) { i ->
                    val q = AssistantBrain.QUESTIONS[i]
                    TextButton(onClick = { send(q) }) { Text(q) }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Ask about sources, buffering, the plot...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(10.dp))
                Button(onClick = { send(draft) }) { Text("Ask") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileActivity.kt` (91 lines)

```kotlin
package dev.nova.tv.mobile

import android.app.PictureInPictureParams
import android.os.Build
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The phone and tablet entry point. Same view model, finders and player as
 * the TV build; only the shell is touch-first.
 *
 * Picture-in-picture: leaving the app while a film plays shrinks it into a
 * floating window instead of stopping it.
 */
class MobileActivity : ComponentActivity() {

    private var inPip by mutableStateOf(false)
    private val pipListener: (Boolean) -> Unit = { onPlaybackChanged(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        MobilePlayback.listener = pipListener
        setContent {
            CompositionLocalProvider(LocalPip provides PipState(inPip, ::enterPip)) {
                MobileApp()
            }
        }
    }

    override fun onDestroy() {
        if (MobilePlayback.listener === pipListener) MobilePlayback.listener = null
        super.onDestroy()
    }

    private fun pipParams(autoEnter: Boolean): PictureInPictureParams =
        PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).apply {
            // Android 12+: the system animates straight into PiP on Home.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(autoEnter).setSeamlessResizeEnabled(true)
        }.build()

    private fun onPlaybackChanged(active: Boolean) {
        runCatching { setPictureInPictureParams(pipParams(active)) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Older versions have no auto-enter, so enter by hand.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && MobilePlayback.active) enterPip()
    }

    /** Float the player over other apps. Returns false when the device refuses. */
    fun enterPip(): Boolean = runCatching {
        enterPictureInPictureMode(pipParams(MobilePlayback.active))
    }.getOrDefault(false)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }
}

/** Set by the player while a film is on screen; read when the user leaves the app. */
object MobilePlayback {
    /** The activity listens so Android 12+ can auto-enter PiP only while playing. */
    var listener: ((Boolean) -> Unit)? = null

    var active: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            listener?.invoke(value)
        }
}

data class PipState(val active: Boolean = false, val enter: () -> Boolean = { false })

val LocalPip = staticCompositionLocalOf { PipState() }
```

## `src/mobile/java/dev/nova/tv/mobile/MobileApp.kt` (284 lines)

```kotlin
package dev.nova.tv.mobile

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.nova.tv.ui.screens.NovaPlayerHost
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.ui.theme.NovaPalette

/** Bottom tabs. Five is the most a phone bar holds; the rest live under More. */
enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    MOVIES("Movies", Icons.Filled.PlayArrow),
    SERIES("Series", Icons.AutoMirrored.Filled.List),
    SEARCH("Search", Icons.Filled.Search),
    MORE("More", Icons.Filled.Menu)
}

/** Destinations reached from the More tab. */
internal val MoreRoutes = setOf(Route.DUAL_AUDIO, Route.MY_LIST, Route.SOURCES, Route.SETTINGS)

internal fun tabFor(route: Route): Tab = when (route) {
    Route.HOME -> Tab.HOME
    Route.MOVIES -> Tab.MOVIES
    Route.SERIES -> Tab.SERIES
    Route.SEARCH -> Tab.SEARCH
    Route.DUAL_AUDIO, Route.MY_LIST, Route.SOURCES, Route.SETTINGS, Route.DOWNLOADS -> Tab.MORE
}

internal fun routeFor(tab: Tab): Route? = when (tab) {
    Tab.HOME -> Route.HOME
    Tab.MOVIES -> Route.MOVIES
    Tab.SERIES -> Route.SERIES
    Tab.SEARCH -> Route.SEARCH
    Tab.MORE -> null
}

/**
 * The phone shell: bottom tabs over full-bleed screens, a detail page that
 * rises over them, and the player over everything.
 *
 * Back on a phone peels one layer: player panel, player, source sheet,
 * detail, More page (back to the More menu), then the Home tab, then exit.
 */
@Composable
fun MobileApp(viewModel: NovaViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current as? Activity
    var moreMenu by rememberSaveable { mutableStateOf(false) }
    var downloadsOpen by rememberSaveable { mutableStateOf(false) }

    MobileTheme(reduceMotion = state.reduceMotion) {
        val reduced = LocalReduceMotion.current
        BackHandler(enabled = true) {
            when {
                state.assistantSheetOpen -> viewModel.closeAssistant()
                state.playback != null -> if (state.playerPanel != null) viewModel.closePlayerPanel() else viewModel.stopPlayback()
                state.detail != null || state.addingWebsite -> viewModel.back()
                downloadsOpen -> downloadsOpen = false
                moreMenu -> moreMenu = false
                state.route in MoreRoutes -> moreMenu = true
                else -> if (!viewModel.back()) activity?.finish()
            }
        }

        Box(Modifier.fillMaxSize().background(NovaPalette.background)) {
            Scaffold(
                containerColor = NovaPalette.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    BottomBar(
                        selected = if (moreMenu) Tab.MORE else tabFor(state.route),
                        onSelect = { tab ->
                            val route = routeFor(tab)
                            if (route == null) {
                                moreMenu = true
                            } else {
                                moreMenu = false
                                downloadsOpen = false
                                viewModel.navigate(route)
                            }
                        }
                    )
                }
            ) { pad ->
                val screen = if (moreMenu) null else state.route
                AnimatedContent(
                    targetState = screen,
                    transitionSpec = {
                        if (reduced) EnterTransition.None togetherWith ExitTransition.None
                        else fadeIn(tween(220, delayMillis = 40)) togetherWith fadeOut(tween(120))
                    },
                    label = "screen",
                    modifier = Modifier.fillMaxSize().padding(bottom = pad.calculateBottomPadding())
                ) { target ->
                    val backToMore = { moreMenu = true }
                    when (target) {
                        null -> MoreScreen(
                            onOpen = { route -> moreMenu = false; viewModel.navigate(route) },
                            onDownloads = { downloadsOpen = true }
                        )
                        Route.HOME -> MobileHome(state, viewModel, onDualAudio = { moreMenu = false; viewModel.navigate(Route.DUAL_AUDIO) })
                        Route.MOVIES -> MobileBrowse(Route.MOVIES, state, viewModel)
                        Route.SERIES -> MobileBrowse(Route.SERIES, state, viewModel)
                        Route.DUAL_AUDIO -> MobileDualAudio(state, viewModel, onBack = backToMore)
                        Route.SEARCH -> MobileSearch(state, viewModel)
                        Route.MY_LIST -> MobileMyList(state, viewModel, onBack = backToMore)
                        Route.SOURCES -> MobileSources(state, viewModel, onBack = backToMore)
                        Route.SETTINGS -> MobileSettings(
                            state, viewModel, onBack = backToMore,
                            onShowDiagnostics = { moreMenu = false; viewModel.showDiagnostics() }
                        )
                        Route.DOWNLOADS -> MobileDownloads(state, viewModel, onBack = backToMore)
                    }
                }
            }

            AnimatedVisibility(
                visible = state.detail != null && state.playback == null,
                enter = if (reduced) EnterTransition.None else fadeIn(tween(200)) + slideInVertically(tween(300)) { it / 8 },
                exit = if (reduced) ExitTransition.None else fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 10 },
                modifier = Modifier.zIndex(2f)
            ) {
                MobileDetail(state, viewModel)
            }

            AnimatedVisibility(
                visible = downloadsOpen && state.detail == null && state.playback == null,
                enter = if (reduced) EnterTransition.None else fadeIn(tween(200)) + slideInVertically(tween(260)) { it / 10 },
                exit = if (reduced) ExitTransition.None else fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 12 },
                modifier = Modifier.zIndex(2f)
            ) {
                Box(Modifier.fillMaxSize().background(NovaPalette.background)) {
                    MobileDownloads(state, viewModel, onBack = { downloadsOpen = false })
                }
            }

            state.playback?.let { request ->
                Box(Modifier.zIndex(3f)) {
                    NovaPlayerHost(request = request, viewModel = viewModel) { player, title ->
                        MobilePlayerSurface(player = player, title = title, viewModel = viewModel)
                    }
                }
            }

            MobileToast(
                message = state.toast,
                raised = state.playback == null && state.detail == null,
                modifier = Modifier.align(Alignment.BottomCenter).zIndex(4f)
            )

            if (state.assistantSheetOpen) {
                AssistantSheet(state.assistantHistory, viewModel::askAssistant, viewModel::closeAssistant)
            }

            if (state.crashBanner) {
                val crash = state.crashes.firstOrNull()
                if (crash != null) {
                    Column(
                        Modifier.align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .fillMaxWidth()
                            .zIndex(6f)
                            .background(NovaPalette.surfaceHigh, RoundedCornerShape(16.dp))
                            .padding(16.dp)
                    ) {
                        Text("Nova crashed last time", style = MType.title)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            crash.summary + " \u00b7 " + CrashLog.timeLabel(crash.atMs),
                            style = MType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                downloadsOpen = false
                                moreMenu = false
                                viewModel.openDiagnosticsFromBanner()
                            }) { Text("View crash report") }
                            TextButton(onClick = viewModel::dismissCrashBanner) { Text("Dismiss") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationBar(containerColor = NovaPalette.background.copy(alpha = 0.97f), tonalElevation = 0.dp) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label, style = MType.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = NovaPalette.textPrimary,
                    selectedTextColor = NovaPalette.textPrimary,
                    indicatorColor = NovaPalette.accent.copy(alpha = 0.28f),
                    unselectedIconColor = NovaPalette.textMuted,
                    unselectedTextColor = NovaPalette.textMuted
                )
            )
        }
    }
}

@Composable
private fun MobileToast(message: String?, raised: Boolean, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf("") }
    if (message != null) last = message
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn() + slideInVertically { it },
        exit = fadeOut() + slideOutVertically { it },
        modifier = modifier.navigationBarsPadding().padding(bottom = if (raised) 92.dp else 28.dp)
    ) {
        Text(
            text = last,
            style = MType.body,
            modifier = Modifier
                .background(NovaPalette.surfaceHigh.copy(alpha = 0.97f), RoundedCornerShape(50))
                .padding(horizontal = 20.dp, vertical = 10.dp)
        )
    }
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileBrowse.kt` (176 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import dev.nova.tv.ui.theme.NovaPalette

/** Movies or Series: genre chips over an endless grid. */
@Composable
fun MobileBrowse(route: Route, state: NovaState, viewModel: NovaViewModel) {
    val type = if (route == Route.SERIES) "series" else "movie"
    val browse = state.browse[route]
    val genres = state.genres[type].orEmpty()
    val grid = rememberLazyGridState()
    LaunchedEffect(route) {
        // Arriving from a deep link or a cold start: make sure the grid has something.
        if (browse == null || (browse.items.isEmpty() && !browse.loading)) viewModel.loadBrowse(route, reset = true)
    }
    LaunchedEffect(browse?.genre) { grid.scrollToItem(0) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(route.label)
        if (genres.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = ScreenPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp)
            ) {
                item(key = "all") { GenreChip("All", browse?.genre == null) { viewModel.selectGenre(route, null) } }
                items(genres, key = { it }) { g -> GenreChip(g, browse?.genre == g) { viewModel.selectGenre(route, g) } }
            }
        }
        PosterGrid(
            items = browse?.items.orEmpty(),
            loading = browse?.loading ?: true,
            exhausted = browse?.exhausted ?: false,
            onOpen = viewModel::openTitle,
            onNearEnd = { viewModel.loadBrowse(route) },
            state = grid,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun GenreChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MType.label) },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = NovaPalette.textPrimary,
            selectedLabelColor = NovaPalette.background,
            labelColor = NovaPalette.textPrimary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = NovaPalette.textMuted.copy(alpha = 0.35f)
        )
    )
}

/** Search as you type. With an empty box, the first home row fills the grid. */
@Composable
fun MobileSearch(state: NovaState, viewModel: NovaViewModel) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (state.query.isEmpty()) runCatching { focus.requestFocus() }
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            placeholder = { Text("Films and series", style = MType.body.copy(color = NovaPalette.textMuted)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.setQuery("") }) { Icon(Icons.Filled.Clear, contentDescription = "Clear") }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            textStyle = MType.body,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = NovaPalette.accent,
                unfocusedBorderColor = NovaPalette.textMuted.copy(alpha = 0.3f),
                focusedContainerColor = NovaPalette.surface,
                unfocusedContainerColor = NovaPalette.surface
            ),
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = ScreenPadding, vertical = 10.dp)
                .focusRequester(focus)
        )
        if (state.searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding).height(2.dp), color = NovaPalette.accent)
        } else {
            Spacer(Modifier.height(2.dp))
        }
        Spacer(Modifier.height(8.dp))
        val idle = state.query.trim().length < 2
        val items = if (idle) state.shelves.firstOrNull { it.items.isNotEmpty() && it.style == dev.nova.tv.ui.screens.ShelfStyle.POSTER }?.items.orEmpty() else state.results
        if (!idle && !state.searching && items.isEmpty()) {
            EmptyNote("No matches")
        } else {
            PosterGrid(
                items = items,
                loading = !idle && state.searching && items.isEmpty(),
                exhausted = true,
                onOpen = { keyboard?.hide(); viewModel.openTitle(it) },
                onNearEnd = {},
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun MobileMyList(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("My List", onBack = onBack)
        if (state.myList.isEmpty()) {
            EmptyNote("Nothing saved yet")
        } else {
            PosterGrid(
                items = state.myList,
                loading = false,
                exhausted = true,
                onOpen = viewModel::openTitle,
                onNearEnd = {},
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileCards.kt` (327 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.ui.components.ShimmerBox
import dev.nova.tv.ui.screens.Shelf
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.ShelfStyle
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import kotlinx.coroutines.flow.distinctUntilChanged

internal val PosterWidth = 112.dp
internal val LandscapeWidth = 228.dp
internal val ScreenPadding = 16.dp
private val CardShape = RoundedCornerShape(10.dp)

/** Touch feedback: cards sink a little under the finger. */
@Composable
internal fun Modifier.pressable(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val reduced = LocalReduceMotion.current
    val scale by animateFloatAsState(if (pressed && !reduced) 0.95f else 1f, spring(stiffness = 900f), label = "press")
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = source, indication = null, onClick = onClick)
}

@Composable
internal fun PosterCard(meta: MetaPreview, onClick: () -> Unit, modifier: Modifier = Modifier.width(PosterWidth)) {
    Box(
        modifier
            .aspectRatio(2f / 3f)
            .clip(CardShape)
            .background(NovaPalette.surface)
            .pressable(onClick)
    ) {
        if (!meta.poster.isNullOrBlank()) {
            AsyncImage(
                model = meta.poster,
                contentDescription = meta.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // No art: the name is the only way to tell titles apart.
            Text(
                meta.name,
                style = MType.label,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(10.dp)
            )
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun LandscapeCard(
    meta: MetaPreview,
    progress: Float,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    Column(
        Modifier.width(LandscapeWidth).then(
            if (onLongClick != null) {
                Modifier.combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                    onLongClick = onLongClick
                )
            } else {
                Modifier.pressable(onClick)
            }
        )
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(CardShape)
                .background(NovaPalette.surface)
        ) {
            val art = meta.background ?: meta.poster
            if (!art.isNullOrBlank()) {
                AsyncImage(model = art, contentDescription = meta.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (progress > 0f) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.22f))
                ) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.03f, 1f)).fillMaxHeight().background(NovaPalette.accent))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(meta.name, style = MType.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One endless row. Pages in more when the last few cards come into view. */
@Composable
internal fun ShelfRow(
    shelf: Shelf,
    onOpen: (MetaPreview) -> Unit,
    onNearEnd: () -> Unit,
    onRemove: (String) -> Unit = {}
) {
    val rowState = rememberLazyListState()
    val landscape = shelf.style == ShelfStyle.LANDSCAPE
    LaunchedEffect(shelf.key, shelf.items.size, shelf.exhausted) {
        snapshotFlow { rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (!shelf.exhausted && shelf.items.isNotEmpty() && last >= shelf.items.size - 5) onNearEnd() }
    }
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Text(shelf.title, style = MType.section, modifier = Modifier.padding(horizontal = ScreenPadding))
        Spacer(Modifier.height(10.dp))
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(shelf.items, key = { "${shelf.key}:${it.id}" }) { meta ->
                if (landscape) {
                    LandscapeCard(
                        meta, shelf.progress[meta.id] ?: 0f,
                        onClick = { onOpen(meta) },
                        onLongClick = if (shelf.key == NovaViewModel.KEY_CONTINUE) ({ onRemove(meta.id) }) else null
                    )
                }
                else PosterCard(meta, onClick = { onOpen(meta) })
            }
            if (shelf.loading || (shelf.items.isEmpty() && !shelf.exhausted)) {
                items(if (shelf.items.isEmpty()) 5 else 1) {
                    ShimmerBox(
                        if (landscape) Modifier.width(LandscapeWidth).aspectRatio(16f / 9f)
                        else Modifier.width(PosterWidth).aspectRatio(2f / 3f),
                        radius = 10.dp
                    )
                }
            }
        }
    }
}

@Composable
internal fun ShimmerShelf(landscape: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        ShimmerBox(Modifier.padding(horizontal = ScreenPadding).width(140.dp).height(18.dp), radius = 6.dp)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.padding(horizontal = ScreenPadding), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(5) {
                ShimmerBox(
                    if (landscape) Modifier.width(LandscapeWidth).aspectRatio(16f / 9f) else Modifier.width(PosterWidth).aspectRatio(2f / 3f),
                    radius = 10.dp
                )
            }
        }
    }
}

/** An endless poster grid, three or more columns depending on width. */
@Composable
internal fun PosterGrid(
    items: List<MetaPreview>,
    loading: Boolean,
    exhausted: Boolean,
    onOpen: (MetaPreview) -> Unit,
    onNearEnd: () -> Unit,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    header: (@Composable () -> Unit)? = null
) {
    LaunchedEffect(items.size, exhausted) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (!exhausted && !loading && items.isNotEmpty() && last >= items.size - 9) onNearEnd() }
    }
    LazyVerticalGrid(
        state = state,
        columns = GridCells.Adaptive(minSize = 104.dp),
        contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
    ) {
        if (header != null) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { header() }
        }
        items(items, key = { it.id }) { meta ->
            PosterCard(meta, onClick = { onOpen(meta) }, modifier = Modifier.fillMaxWidth())
        }
        if (loading) {
            items(if (items.isEmpty()) 12 else 3) {
                ShimmerBox(Modifier.fillMaxWidth().aspectRatio(2f / 3f), radius = 10.dp)
            }
        }
    }
}

/** A screen title, with a back arrow for pages reached from More. */
/**
 * The Nova Assistant presence (mobile): same design language as the
 * app's cards — surface fill, accent avatar, title + live line.
 */
@Composable
internal fun AssistantCard(line: String, modifier: Modifier = Modifier, onAsk: (() -> Unit)? = null) {
    Row(
        modifier
            .then(if (onAsk != null) Modifier.clickable { onAsk() } else Modifier)
            .background(NovaPalette.surfaceHigh, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(36.dp).background(NovaPalette.accent, RoundedCornerShape(50)),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(11.dp).background(NovaPalette.background, RoundedCornerShape(50)))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Nova Assistant", style = MType.meta.copy(color = NovaPalette.accent))
            Spacer(Modifier.height(3.dp))
            Text(line, style = MType.body, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (onAsk != null) {
            Spacer(Modifier.width(10.dp))
            Text("Ask Nova", style = MType.meta.copy(color = NovaPalette.accent))
        }
    }
}

@Composable
internal fun ScreenHeader(title: String, onBack: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = if (onBack != null) 4.dp else ScreenPadding, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        }
        Text(title, style = MType.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.invoke()
    }
}

@Composable
internal fun Badge(text: String, accent: Boolean = false) {
    Text(
        text,
        style = MType.label,
        modifier = Modifier
            .background(if (accent) NovaPalette.accent.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

@Composable
internal fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MType.meta)
    }
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileDetail.kt` (492 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.Video
import dev.nova.tv.finder.DualAudio
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.SourceEntry
import dev.nova.tv.finder.stateCaption
import dev.nova.tv.ui.screens.DetailState
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette

/**
 * A title's page. Sources are found in the background from the moment it
 * opens; Play goes live as soon as one is ranked. The full list is one tap
 * away in a bottom sheet for anyone who wants to choose.
 */
@Composable
fun MobileDetail(state: NovaState, viewModel: NovaViewModel) {
    val detail = state.detail ?: return
    val title = detail.title
    val reduced = LocalReduceMotion.current
    val headerHeight = (LocalConfiguration.current.screenHeightDp * 0.48f).dp.coerceIn(260.dp, 460.dp)

    Box(Modifier.fillMaxSize().background(NovaPalette.background)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "header") {
                Box(Modifier.fillMaxWidth().height(headerHeight)) {
                    val zoom = if (reduced) 1f else {
                        val t = rememberInfiniteTransition(label = "kenburns")
                        val z by t.animateFloat(1f, 1.07f, infiniteRepeatable(tween(22_000, easing = LinearEasing), RepeatMode.Reverse), label = "zoom")
                        z
                    }
                    val art = title.background ?: title.poster
                    if (!art.isNullOrBlank()) {
                        AsyncImage(
                            model = art,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom }
                        )
                    }
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(0f to NovaPalette.background.copy(alpha = 0.55f), 0.25f to Color.Transparent, 0.6f to Color.Transparent, 1f to NovaPalette.background)
                        )
                    )
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = ScreenPadding)) {
                        if (!title.logo.isNullOrBlank()) {
                            AsyncImage(
                                model = title.logo,
                                contentDescription = title.name,
                                contentScale = ContentScale.Fit,
                                alignment = Alignment.BottomStart,
                                modifier = Modifier.fillMaxWidth(0.7f).height(90.dp)
                            )
                        } else {
                            Text(title.name, style = MType.hero, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            item(key = "info") { InfoLine(detail) }
            item(key = "actions") { Actions(detail, viewModel) }
            item(key = "overview") { Overview(detail) }
            if (detail.isSeries && title.videos.isNotEmpty()) {
                item(key = "seasons") { Seasons(detail, viewModel) }
                items(title.episodes(detail.season), key = { "ep:${it.season}:${it.episode}" }) { v ->
                    EpisodeRow(v, detail, viewModel)
                }
            }
        }

        IconButton(
            onClick = viewModel::closeTitle,
            colors = IconButtonDefaults.iconButtonColors(containerColor = NovaPalette.background.copy(alpha = 0.55f)),
            modifier = Modifier.statusBarsPadding().padding(8.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }

        if (detail.showSources) {
            SourcesSheet(detail.sources.streams, detail.resolving, detail.fromDualAudio, detail.streamId, viewModel, detail.sources.entries)
        }
    }
}

@Composable
private fun InfoLine(detail: DetailState) {
    val title = detail.title
    Row(
        Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (title.rating > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFFFC94D), modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("%.1f".format(title.rating), style = MType.label)
            }
        }
        if (title.shortInfo.isNotBlank()) Text(title.shortInfo, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        detail.sources.streams.firstOrNull()?.quality?.takeIf { it.isNotBlank() }?.let { Badge(it) }
        if (detail.sources.streams.any { DualAudio.hasEnglishPlusOther(it) }) Badge("Dual", accent = true)
    }
}

@Composable
private fun Actions(detail: DetailState, viewModel: NovaViewModel) {
    val streams = detail.sources.streams
    val ready = streams.isNotEmpty()
    val resume = detail.resume
    Column(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val label = when {
            ready && resume != null -> "Resume"
            ready && detail.isSeries -> "Play  S${detail.season} E${detail.episode}"
            ready -> "Play"
            detail.resolving -> "Finding sources"
            else -> "Not available yet"
        }
        Button(
            onClick = { if (ready) viewModel.play(0) else if (!detail.resolving) viewModel.retrySources() },
            enabled = ready || !detail.resolving,
            colors = ButtonDefaults.buttonColors(
                containerColor = NovaPalette.textPrimary,
                contentColor = NovaPalette.background,
                disabledContainerColor = NovaPalette.surfaceHigh,
                disabledContentColor = NovaPalette.textPrimary
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            when {
                ready -> Icon(Icons.Filled.PlayArrow, contentDescription = null)
                detail.resolving -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                else -> Icon(Icons.Filled.Refresh, contentDescription = null)
            }
            Spacer(Modifier.width(8.dp))
            Text(if (!ready && !detail.resolving) "Try again" else label, style = MType.section.copy(color = if (ready || !detail.resolving) NovaPalette.background else NovaPalette.textPrimary))
        }
        if (resume != null && ready) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).height(3.dp).background(Color.White.copy(alpha = 0.18f), RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxWidth(resume.fraction.coerceIn(0.02f, 1f)).fillMaxHeight().background(NovaPalette.accent, RoundedCornerShape(2.dp)))
                }
                TextButton(onClick = { viewModel.play(0, fromStart = true) }) { Text("From start", style = MType.label) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ActionIcon(
                label = if (detail.inList) "In My List" else "My List",
                icon = if (detail.inList) Icons.Filled.Check else Icons.Filled.Add,
                onClick = viewModel::toggleMyList
            )
            ActionIcon(
                label = if (detail.sources.entries.isNotEmpty()) {
                    "Sources  ${detail.sources.readyCount} ready \u00b7 ${detail.sources.entries.size}"
                } else if (streams.isEmpty()) {
                    "Sources"
                } else {
                    "Sources  ${streams.size}"
                },
                icon = Icons.AutoMirrored.Filled.List,
                onClick = viewModel::toggleSourcesSheet
            )
            ActionIcon(label = "Download", icon = Icons.Filled.KeyboardArrowDown, onClick = viewModel::downloadBest)
            ActionIcon(
                label = if (detail.titleFinding) detail.findStatus.ifBlank { "Finding\u2026" } else "Find sources",
                icon = Icons.Filled.Search,
                onClick = viewModel::runTitleFinder
            )
            ActionIcon(label = "Search again", icon = Icons.Filled.Refresh, onClick = viewModel::retrySources)
        }
    }
}

@Composable
private fun ActionIcon(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = NovaPalette.textPrimary)
        Spacer(Modifier.height(4.dp))
        Text(label, style = MType.label.copy(color = NovaPalette.textMuted))
    }
}

@Composable
private fun Overview(detail: DetailState) {
    val text = detail.currentVideo?.overview?.takeIf { it.isNotBlank() } ?: detail.title.description
    if (text.isBlank()) return
    var expanded by remember(detail.streamId) { mutableStateOf(false) }
    Text(
        text,
        style = MType.body.copy(color = NovaPalette.textPrimary.copy(alpha = 0.86f)),
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
            .padding(horizontal = ScreenPadding, vertical = 12.dp)
    )
}

@Composable
private fun Seasons(detail: DetailState, viewModel: NovaViewModel) {
    val seasons = detail.title.seasons.filter { it > 0 }.ifEmpty { detail.title.seasons }
    if (seasons.size <= 1) {
        Text("Episodes", style = MType.section, modifier = Modifier.padding(start = ScreenPadding, top = 14.dp, bottom = 6.dp))
        return
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = ScreenPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
    ) {
        items(seasons, key = { it }) { s ->
            FilterChip(
                selected = s == detail.season,
                onClick = { viewModel.selectSeason(s) },
                label = { Text(if (s == 0) "Specials" else "Season $s", style = MType.label) },
                shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = NovaPalette.textPrimary,
                    selectedLabelColor = NovaPalette.background
                )
            )
        }
    }
}

@Composable
private fun EpisodeRow(v: Video, detail: DetailState, viewModel: NovaViewModel) {
    val selected = v.episode == detail.episode && v.season == detail.season
    Row(
        Modifier
            .fillMaxWidth()
            .clickable {
                if (selected && detail.sources.streams.isNotEmpty()) viewModel.play(0)
                else viewModel.selectEpisode(v.season, v.episode)
            }
            .background(if (selected) NovaPalette.surface else Color.Transparent)
            .padding(horizontal = ScreenPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.width(132.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(NovaPalette.surfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            if (!v.thumbnail.isNullOrBlank()) {
                AsyncImage(model = v.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (selected) {
                Box(Modifier.size(34.dp).background(NovaPalette.background.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
                    if (detail.sources.streams.isEmpty() && detail.resolving) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.textPrimary)
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Play", modifier = Modifier.size(20.dp))
                    }
                }
            }
            val progress = if (selected) detail.resume?.fraction ?: 0f else 0f
            if (progress > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.2f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.03f, 1f)).fillMaxHeight().background(NovaPalette.accent))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${v.episode}.  ${v.label}",
                style = MType.body.copy(color = if (selected) NovaPalette.textPrimary else NovaPalette.textPrimary.copy(alpha = 0.9f)),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            v.overview?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(2.dp))
                Text(it, style = MType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Every ranked source, best first. Tap one to play it; the rest stay as failover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesSheet(
    streams: List<Stream>,
    resolving: Boolean,
    fromDualAudio: Boolean,
    streamId: String,
    viewModel: NovaViewModel,
    entries: List<SourceEntry> = emptyList()
) {
    // Presentation lanes (dual/multi first); ranking inside a lane and
    // failover order are unchanged — entries keep their ranked index.
    val grouped = remember(streams) { DualAudio.groupByLane(streams) }
    // §52 state captions (Listed/Checking/Failed) keyed by media URL.
    val entryByUrl = remember(entries) {
        entries.mapNotNull { e -> e.stream?.url?.let { it to e } }.toMap()
    }
    // Servers-only edition: every source is a server - one list, no categories.
    // Entries keep their ranked index into the full list for play().
    val sections = remember(grouped) {
        grouped.filter { (_, entries) -> entries.isNotEmpty() }.toList()
    }
    val listState = rememberLazyListState()
    LaunchedEffect(fromDualAudio, sections) {
        if (fromDualAudio) {
            var pos = 0
            for ((lane, entries) in sections) {
                if (lane == DualAudio.AudioLane.DUAL) {
                    listState.scrollToItem(pos)
                    break
                }
                pos += 1 + entries.size
            }
        }
    }
    // Open fully expanded: a partially-expanded start read as "stuck at
    // the peek" with the source list hiding below the fold. With the
    // partial anchor skipped, Expanded is the sheet's only resting
    // place besides Hidden.
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(sheet) { runCatching { sheet.expand() } }
    ModalBottomSheet(
        onDismissRequest = viewModel::toggleSourcesSheet,
        sheetState = sheet,
        containerColor = NovaPalette.surface
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sources", style = MType.title, modifier = Modifier.weight(1f))
            if (!resolving) FilledTonalButton(onClick = viewModel::sweepServers) { Text("Sweep servers", style = MType.label) }
            if (resolving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
        }
        if (streams.isEmpty()) {
            EmptyNote(if (resolving) "Searching" else "None found yet")
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                sections.forEach { (lane, entries) ->
                    item(key = "lane:$lane") {
                        Text(
                            lane?.label ?: "Servers",
                            style = MType.meta.copy(color = NovaPalette.accent),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                        )
                    }
                    itemsIndexed(entries, key = { _, e -> e.second.url ?: "s${e.first}" }) { _, entry ->
                        val i = entry.first
                        val stream = entry.second
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.play(i) }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stream.sourceName.ifBlank { stream.name?.lineSequence()?.firstOrNull() ?: "Source ${i + 1}" },
                                style = MType.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            stream.sizeBytes.takeIf { it > 0 }?.let { Text(FinderRules.formatSize(it), style = MType.meta) }
                            stream.url?.let { entryByUrl[it] }?.let { it.stateCaption() }
                                ?.let { Text(it, style = MType.meta) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (i == 0) Badge("Best", accent = true)
                            if (stream.isWebsiteServer) Badge("Server")
                            if (DualAudio.hasEnglishPlusOther(stream)) Badge("Dual")
                            stream.quality.takeIf { it.isNotBlank() }?.let { Badge(it) }
                        }
                    }
                    if (i < streams.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Color.White.copy(alpha = 0.06f))
                    }
                }
                // §52 outcome rows: servers that answered without media
                // (the contract caveat) — visible, explained, retry via sweep.
                val infoEntries = entries.filter { it.stream == null }
                if (infoEntries.isNotEmpty()) {
                    item(key = "lane:outcomes") {
                        Text(
                            "Unavailable / failed",
                            style = MType.meta.copy(color = NovaPalette.accent),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                        )
                    }
                    items(infoEntries, key = { "x:" + it.refId }) { e ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.sweepServers() }
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(e.label, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(e.stateCaption() ?: e.state.name, style = MType.meta)
                            }
                        }
                    }
                }
            }
        }
    }
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileDownloads.kt` (101 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nova.tv.download.DownloadJob
import dev.nova.tv.download.DownloadStatus
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.theme.NovaPalette

/** Offline downloads: progress, pause/resume, delete. */
@Composable
fun MobileDownloads(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Downloads", onBack = onBack)
        if (state.downloads.isEmpty()) {
            EmptyNote("Downloads you start appear here.\nOpen a title and tap Download.")
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.downloads, key = { it.id }) { job -> DownloadRow(job, viewModel) }
                item { Spacer(Modifier.padding(bottom = 24.dp)) }
            }
        }
    }
}

@Composable
private fun DownloadRow(job: DownloadJob, viewModel: NovaViewModel) {
    Column(Modifier.fillMaxWidth().background(NovaPalette.surface, RoundedCornerShape(14.dp)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(job.title, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (job.subtitle.isNotBlank()) {
                    Text(job.subtitle, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(statusLabel(job), style = MType.meta.copy(color = if (job.status == DownloadStatus.FAILED) NovaPalette.accent else NovaPalette.textMuted))
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { job.progress },
            modifier = Modifier.fillMaxWidth().height(4.dp),
            color = NovaPalette.accent,
            trackColor = Color.White.copy(alpha = 0.14f)
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(sizeText(job), style = MType.meta, modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                when (job.status) {
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED ->
                        TextButton(onClick = { viewModel.pauseDownload(job.id) }) { Text("Pause", style = MType.label) }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED ->
                        TextButton(onClick = { viewModel.resumeDownload(job.id) }) { Text("Resume", style = MType.label) }
                    DownloadStatus.DONE -> Unit
                }
                TextButton(onClick = { viewModel.removeDownload(job.id) }) { Text("Delete", style = MType.label) }
            }
        }
        if (job.status == DownloadStatus.FAILED && job.error.isNotBlank()) {
            Text(job.error, style = MType.meta.copy(color = NovaPalette.accent), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun statusLabel(job: DownloadJob): String = when (job.status) {
    DownloadStatus.QUEUED -> "Queued"
    DownloadStatus.RUNNING -> "${(job.progress * 100).toInt()}%  ·  ${job.connections} connections"
    DownloadStatus.PAUSED -> "Paused"
    DownloadStatus.DONE -> "Downloaded"
    DownloadStatus.FAILED -> "Failed"
}

private fun sizeText(job: DownloadJob): String {
    val done = FinderRules.formatSize(job.bytes).ifBlank { "0 MB" }
    return if (job.totalBytes > 0) "$done / ${FinderRules.formatSize(job.totalBytes)}" else done
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileHome.kt` (247 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil.compose.AsyncImage
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.ui.components.ShimmerBox
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Shelf
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.absoluteValue

@Composable
fun MobileHome(state: NovaState, viewModel: NovaViewModel, onDualAudio: () -> Unit) = SpotlightFeed(
    shelves = state.shelves,
    hero = state.hero,
    loading = state.homeLoading,
    error = state.homeError,
    viewModel = viewModel,
    onRefresh = viewModel::refresh,
    onMoreShelves = viewModel::loadMoreShelves,
    topBar = {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = ScreenPadding, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("NOVA", style = MType.wordmark)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onDualAudio) { Icon(Icons.Filled.Star, contentDescription = "Dual Audio") }
        }
    }
)

/** Dual Audio: international titles; their sources rank English plus the original first. */
@Composable
fun MobileDualAudio(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) = SpotlightFeed(
    shelves = state.dualShelves,
    hero = state.dualShelves.firstOrNull()?.items.orEmpty().filter { !it.background.isNullOrBlank() }.take(6),
    loading = state.dualLoading || (state.dualShelves.isEmpty() && state.homeLoading),
    error = null,
    viewModel = viewModel,
    onRefresh = viewModel::loadDualAudio,
    onMoreShelves = viewModel::loadMoreDualShelves,
    topBar = { ScreenHeader("Dual Audio", onBack = onBack) }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpotlightFeed(
    shelves: List<Shelf>,
    hero: List<MetaPreview>,
    loading: Boolean,
    error: String?,
    viewModel: NovaViewModel,
    onRefresh: () -> Unit,
    onMoreShelves: () -> Unit,
    topBar: @Composable () -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(shelves.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (shelves.isNotEmpty() && last >= listState.layoutInfo.totalItemsCount - 3) onMoreShelves() }
    }
    PullToRefreshBox(
        isRefreshing = loading && shelves.isNotEmpty(),
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item(key = "hero") {
                if (hero.isNotEmpty()) Spotlight(hero, onOpen = viewModel::openTitle, onPlay = viewModel::openAndPlay)
                else if (loading) ShimmerBox(Modifier.fillMaxWidth().height(heroHeight()), radius = 0.dp)
                else Spacer(Modifier.statusBarsPadding().height(56.dp))
            }
            if (error != null && shelves.isEmpty()) {
                item(key = "error") {
                    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Can't reach the catalogue", style = MType.section)
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = onRefresh) { Text("Try again") }
                    }
                }
            }
            if (loading && shelves.isEmpty()) {
                items(4, key = { "shimmer$it" }) { ShimmerShelf(landscape = it == 0) }
            }
            items(shelves, key = { it.key }) { shelf ->
                if (shelf.items.isNotEmpty() || shelf.loading) {
                    ShelfRow(
                        shelf,
                        onOpen = viewModel::openTitle,
                        onNearEnd = { viewModel.loadMoreInShelf(shelf.key) },
                        onRemove = viewModel::removeFromContinueWatching
                    )
                }
            }
            item(key = "end") { Spacer(Modifier.height(28.dp)) }
        }
        // Over the art, not part of the scroll: the wordmark stays put.
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(NovaPalette.background.copy(alpha = 0.75f), Color.Transparent)))
        ) { topBar() }
    }
}

@Composable
private fun heroHeight() = (LocalConfiguration.current.screenHeightDp * 0.62f).dp.coerceIn(360.dp, 560.dp)

/** Swipeable spotlight that advances on its own; pages parallax as they move. */
@Composable
private fun Spotlight(items: List<MetaPreview>, onOpen: (MetaPreview) -> Unit, onPlay: (MetaPreview) -> Unit) {
    val pager = rememberPagerState { items.size }
    val reduced = LocalReduceMotion.current
    LaunchedEffect(pager.currentPage, items.size, pager.isScrollInProgress) {
        if (reduced || items.size < 2 || pager.isScrollInProgress) return@LaunchedEffect
        delay(6_500)
        pager.animateScrollToPage((pager.currentPage + 1) % items.size)
    }
    Box(Modifier.fillMaxWidth().height(heroHeight())) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { items[it].id }) { page ->
            val meta = items[page]
            Box(Modifier.fillMaxSize().pressable { onOpen(meta) }) {
                AsyncImage(
                    model = meta.background ?: meta.poster,
                    contentDescription = meta.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            if (!reduced) {
                                // Read the pager inside the layer so a swipe redraws, not recomposes.
                                val offset = pager.currentPage - page + pager.currentPageOffsetFraction
                                translationX = offset * size.width * 0.35f
                                val s = lerp(1.08f, 1f, 1f - offset.absoluteValue.coerceIn(0f, 1f))
                                scaleX = s; scaleY = s
                            }
                        }
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Transparent, 1f to NovaPalette.background)
                    )
                )
                Column(
                    Modifier.align(Alignment.BottomStart).padding(horizontal = ScreenPadding, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!meta.logo.isNullOrBlank()) {
                        AsyncImage(
                            model = meta.logo,
                            contentDescription = meta.name,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.BottomStart,
                            modifier = Modifier.fillMaxWidth(0.66f).height(84.dp)
                        )
                    } else {
                        Text(meta.name, style = MType.hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val info = listOfNotNull(meta.genres.take(2).joinToString("  ·  ").ifBlank { null }, meta.shortInfo.ifBlank { null })
                    if (info.isNotEmpty()) Text(info.joinToString("  ·  "), style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onPlay(meta) },
                            colors = ButtonDefaults.buttonColors(containerColor = NovaPalette.textPrimary, contentColor = NovaPalette.background)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play", style = MType.body.copy(color = NovaPalette.background))
                        }
                        FilledTonalButton(onClick = { onOpen(meta) }) {
                            Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Details", style = MType.body)
                        }
                    }
                }
            }
        }
        if (items.size > 1) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = ScreenPadding, bottom = 30.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                repeat(items.size) { i ->
                    val selected = i == pager.currentPage
                    Box(
                        Modifier
                            .height(5.dp)
                            .width(if (selected) 16.dp else 5.dp)
                            .background(if (selected) NovaPalette.textPrimary else NovaPalette.textMuted.copy(alpha = 0.5f), RoundedCornerShape(50))
                    )
                }
            }
        }
    }
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobilePlayer.kt` (810 lines)

```kotlin
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.mobile

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import dev.nova.tv.player.NovaPlayer
import dev.nova.tv.player.SkipSeconds
import dev.nova.tv.player.formatPlaybackRate
import dev.nova.tv.player.nextPlaybackRate
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.player.applySubtitleStyle
import dev.nova.tv.player.preload.PreloadMode
import dev.nova.tv.ui.player.BufferingOverlay
import dev.nova.tv.ui.player.PanelOption
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.PlayerPanel
import dev.nova.tv.ui.screens.UpNext
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import kotlinx.coroutines.delay

private const val DOUBLE_TAP_MS = 10_000L

/**
 * The touch chrome over the one shared player (the same NovaPlayer, failover
 * queue, preloader and DNS the TV build uses).
 *
 *  - Tap shows or hides the controls; double-tap the left or right third to
 *    skip 10 s; drag up/down on the left for brightness, on the right for
 *    volume.
 *  - Landscape and full screen while playing; both are handed back on exit.
 *  - Leaving the app floats the video in picture-in-picture.
 */
@Composable
fun MobilePlayerSurface(player: NovaPlayer, title: String, viewModel: NovaViewModel) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()
    val chrome by viewModel.chromeState.collectAsStateWithLifecycle()
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val buffering by player.buffering.collectAsStateWithLifecycle()
    val pip = LocalPip.current
    val panel = ui.playerPanel
    val failure = session.failure

    FullscreenLandscape()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    DisposableEffect(Unit) {
        MobilePlayback.active = true
        onDispose { MobilePlayback.active = false }
    }

    LaunchedEffect(engine.isPlaying, engine.isBuffering, session.ended, failure) {
        viewModel.chrome.update {
            it.copy(playing = engine.isPlaying, buffering = engine.isBuffering, ended = session.ended, error = failure?.message)
        }
    }

    val showChrome = chrome.chromeVisible && failure == null && panel == null && ui.upNext == null && !pip.active
    val chromeShown by rememberUpdatedState(showChrome)

    var seekFlash by remember { mutableStateOf<SeekFlash?>(null) }
    var level by remember { mutableStateOf<Level?>(null) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val exo = player.player
        var playerView by remember { mutableStateOf<PlayerView?>(null) }
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    this.player = exo
                }.also { playerView = it }
            },
            modifier = Modifier.fillMaxSize()
        )
        LaunchedEffect(playerView, ui.subtitleStyle) {
            playerView?.applySubtitleStyle(ui.subtitleStyle)
        }

        if (!pip.active) {
            GestureLayer(
                onTap = { if (chromeShown) viewModel.chrome.hideNow() else viewModel.chrome.onUserActive() },
                onDoubleTap = { side ->
                    when (side) {
                        Side.LEFT -> { player.seekBy(-DOUBLE_TAP_MS); seekFlash = SeekFlash(Side.LEFT, System.nanoTime()) }
                        Side.RIGHT -> { player.seekBy(DOUBLE_TAP_MS); seekFlash = SeekFlash(Side.RIGHT, System.nanoTime()) }
                        Side.CENTER -> player.togglePlay()
                    }
                },
                onLevel = { level = it }
            )
        }

        // Buffering is shown once, in the middle, with its percentage, and
        // only while playback is actually waiting (never over a paused film).
        if (!showChrome && failure == null && !pip.active && !session.stallPrompt && engine.isBuffering) {
            buffering?.let { status ->
                BufferingOverlay(status, Modifier.align(Alignment.Center), ringSize = 88.dp)
            }
        }

        seekFlash?.let { flash ->
            LaunchedEffect(flash.at) { delay(650); seekFlash = null }
            Text(
                if (flash.side == Side.LEFT) "−10s" else "+10s",
                style = MType.section,
                modifier = Modifier
                    .align(if (flash.side == Side.LEFT) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 56.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            )
        }

        level?.let { l ->
            LevelPill(l, Modifier.align(Alignment.TopCenter).padding(top = 40.dp))
        }

        if (!pip.active) {
            session.notice?.let { notice ->
                Text(
                    notice,
                    style = MType.meta.copy(color = NovaPalette.textPrimary),
                    maxLines = 2,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .safeDrawingPadding()
                        .padding(top = 12.dp)
                        .background(NovaPalette.surface.copy(alpha = 0.92f), RoundedCornerShape(50))
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
        }

        // Nova Assistant popup: live extraction lines while a sweep runs.
        ui.assistantLine?.takeIf { panel == null && !session.stallPrompt }?.let { line ->
            AssistantCard(
                line,
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 16.dp, vertical = 104.dp)
            )
        }

        AnimatedVisibility(visible = showChrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Controls(player, title, viewModel, onPip = { pip.enter() })
        }

        if (session.stallPrompt && failure == null && panel == null && !pip.active) {
            // Keep-or-change (mobile twin of the TV card): nothing
            // switches on its own; the viewer decides, however long
            // this source needs to load.
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .background(NovaPalette.surface.copy(alpha = 0.97f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Still buffering", style = MType.title)
                Text("Still buffering. It won't switch on its own \u2014 keep waiting here, or change source (resumes at the same spot).", style = MType.meta)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { player.keepCurrentSource() }) { Text("Keep source") }
                    FilledTonalButton(onClick = { player.changeSourceAfterStall() }) { Text("Change source") }
                }
            }
        }


        failure?.let { problem ->
            if (!pip.active) {
                Column(
                    Modifier.fillMaxSize().background(NovaPalette.background.copy(alpha = 0.92f)).padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("This one won't play right now", style = MType.title)
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (problem.retryable) {
                            Button(onClick = player::retry) { Text("Try again") }
                        }
                        FilledTonalButton(onClick = { viewModel.openPlayerPanel(PlayerPanel.SOURCES) }) { Text("Other sources") }
                        FilledTonalButton(onClick = viewModel::stopPlayback) { Text("Close") }
                    }
                }
            }
        }

        if (!pip.active) {
            ui.upNext?.let { next -> UpNextCard(next, viewModel, Modifier.align(Alignment.BottomEnd)) }
        }

        AnimatedVisibility(
            visible = panel != null && !pip.active,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = viewModel::closePlayerPanel)
            )
        }
        AnimatedVisibility(
            visible = panel != null && !pip.active,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            var last by remember { mutableStateOf(PlayerPanel.SOURCES) }
            if (panel != null) last = panel
            Panel(last, player, viewModel, ui.subtitleStyle)
        }
    }
}

/** Landscape, edge to edge, bars hidden; everything handed back on exit. */
@Composable
private fun FullscreenLandscape() {
    val activity = LocalContext.current as? Activity ?: return
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = activity.window
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = before
            // Brightness set by the swipe gesture belongs to playback only.
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }
}

private enum class Side { LEFT, CENTER, RIGHT }
private data class SeekFlash(val side: Side, val at: Long)
private data class Level(val brightness: Boolean, val value: Float)

@Composable
private fun GestureLayer(onTap: () -> Unit, onDoubleTap: (Side) -> Unit, onLevel: (Level?) -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val tap by rememberUpdatedState(onTap)
    val double by rememberUpdatedState(onDoubleTap)
    val report by rememberUpdatedState(onLevel)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { o ->
                        val third = size.width / 3f
                        double(if (o.x < third) Side.LEFT else if (o.x > third * 2) Side.RIGHT else Side.CENTER)
                    }
                )
            }
            .pointerInput(Unit) {
                var brightness = true
                var value = 0f
                val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                detectVerticalDragGestures(
                    onDragStart = { start ->
                        brightness = start.x < size.width / 2f
                        value = if (brightness) {
                            activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f
                        } else {
                            audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
                        }
                        report(Level(brightness, value))
                    },
                    onDragEnd = { report(null) },
                    onDragCancel = { report(null) },
                    onVerticalDrag = { change, dy ->
                        change.consume()
                        value = (value - dy / (size.height * 0.8f)).coerceIn(0f, 1f)
                        if (brightness) {
                            activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = value.coerceAtLeast(0.02f) } }
                        } else {
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value * maxVolume).toInt(), 0)
                        }
                        report(Level(brightness, value))
                    }
                )
            }
    )
}

@Composable
private fun LevelPill(level: Level, modifier: Modifier) {
    Row(
        modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(if (level.brightness) "Brightness" else "Volume", style = MType.label)
        Spacer(Modifier.width(12.dp))
        LinearProgressIndicator(
            progress = { level.value },
            modifier = Modifier.width(120.dp).height(4.dp),
            color = NovaPalette.textPrimary,
            trackColor = Color.White.copy(alpha = 0.25f),
            drawStopIndicator = {}
        )
    }
}

@Composable
private fun Controls(player: NovaPlayer, title: String, viewModel: NovaViewModel, onPip: () -> Unit) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()
    val preload by player.preloadStatus.collectAsStateWithLifecycle()
    val buffering by player.buffering.collectAsStateWithLifecycle()
    val upNext = remember(title) { viewModel.nextEpisode() }

    Box(Modifier.fillMaxSize()) {
        // Scrims top and bottom so white text reads over any frame.
        Box(Modifier.fillMaxWidth().height(120.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))))
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(170.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
        )

        Row(
            Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = viewModel::stopPlayback) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close") }
            Column(Modifier.weight(1f)) {
                Text(title, style = MType.section, maxLines = 1, overflow = TextOverflow.Ellipsis)
                session.current?.label?.let {
                    Text(
                        if (session.sources.size > 1) "$it · ${session.index + 1}/${session.sources.size}" else it,
                        style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            TextButtonPill("PiP", onClick = onPip)
        }

        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(44.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SkipButton(back = true) { player.seekBy(-SkipSeconds.TAP); viewModel.chrome.onUserActive() }
            Box(
                Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.35f))
                    .clickable { player.togglePlay(); viewModel.chrome.onUserActive() },
                contentAlignment = Alignment.Center
            ) {
                when {
                    engine.isBuffering -> Text("${buffering?.percent ?: 0}%", style = MType.section)
                    engine.isPlaying -> Icon(PauseIcon, contentDescription = "Pause", modifier = Modifier.size(40.dp))
                    else -> Icon(Icons.Filled.PlayArrow, contentDescription = "Play", modifier = Modifier.size(44.dp))
                }
            }
            SkipButton(back = false) { player.seekBy(SkipSeconds.TAP); viewModel.chrome.onUserActive() }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            SeekBar(
                position = engine.currentPositionMs,
                duration = engine.durationMs,
                buffered = engine.bufferedPositionMs,
                preloadedAhead = if (preload.active) preload.aheadMs else 0L,
                onScrub = { viewModel.chrome.onUserActive() },
                onSeek = { player.engine.seekTo(it) }
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${dev.nova.tv.ui.player.formatTime(engine.currentPositionMs)} / ${if (engine.durationMs > 0) dev.nova.tv.ui.player.formatTime(engine.durationMs) else "--:--"}",
                    style = MType.label,
                    modifier = Modifier.padding(end = 8.dp)
                )
                // FastStream-style anti-buffering: Off → Preload → Multi preload.
                TextButtonPill(
                    if (preload.unavailable) "No preload" else preload.mode.label,
                    active = preload.mode != PreloadMode.OFF && !preload.unavailable
                ) {
                    val next = player.preloadMode().next()
                    player.setPreload(next)
                    viewModel.setPreload(next)
                    viewModel.chrome.onUserActive()
                }
                if (session.sources.size > 1) TextButtonPill("Sources  ${session.sources.size}") { viewModel.openPlayerPanel(PlayerPanel.SOURCES) }
                TextButtonPill("Quality") { viewModel.openPlayerPanel(PlayerPanel.QUALITY) }
                TextButtonPill("Audio") { viewModel.openPlayerPanel(PlayerPanel.AUDIO) }
                TextButtonPill("Subtitles") { viewModel.openPlayerPanel(PlayerPanel.SUBTITLES) }
                // Speed reads the live engine rate and persists it, so the TV
                // surface and the next title start at the same speed.
                TextButtonPill(
                    if (engine.playbackSpeed == 1f) "Speed" else formatPlaybackRate(engine.playbackSpeed),
                    active = engine.playbackSpeed != 1f
                ) {
                    val next = nextPlaybackRate(engine.playbackSpeed)
                    player.setRate(next)
                    viewModel.setPlaybackRate(next)
                    viewModel.chrome.onUserActive()
                }
                if (upNext != null) TextButtonPill("Next episode", onClick = viewModel::playNext)
            }
        }
    }
}

@Composable
private fun TextButtonPill(label: String, active: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        style = MType.label.copy(color = if (active) Color.White else NovaPalette.textPrimary),
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) NovaPalette.accent else Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}

@Composable
private fun SkipButton(back: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Filled.Refresh,
            contentDescription = if (back) "Back 10 seconds" else "Forward 10 seconds",
            modifier = Modifier.size(40.dp).graphicsLayer { if (back) scaleX = -1f }
        )
        Text("${SkipSeconds.TAP / 1000}", style = MType.label)
    }
}

/**
 * Seek bar that shows what is safe to watch: the player's own buffer and,
 * when preload is on, how far ahead the preloader has stored the file.
 */
@Composable
private fun SeekBar(
    position: Long,
    duration: Long,
    buffered: Long,
    preloadedAhead: Long,
    onScrub: () -> Unit,
    onSeek: (Long) -> Unit
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val scrub by rememberUpdatedState(onScrub)
    val seek by rememberUpdatedState(onSeek)
    val total by rememberUpdatedState(duration)
    fun frac(ms: Long) = if (duration <= 0) 0f else (ms.toFloat() / duration).coerceIn(0f, 1f)
    val played = if (dragging) dragFraction else frac(position)

    BoxWithConstraints(Modifier.fillMaxWidth().height(30.dp)) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { o ->
                        if (total > 0) seek(((o.x / widthPx).coerceIn(0f, 1f) * total).toLong())
                        scrub()
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> dragging = true; dragFraction = (o.x / widthPx).coerceIn(0f, 1f); scrub() },
                        onDragEnd = {
                            if (total > 0) seek((dragFraction * total).toLong())
                            dragging = false
                        },
                        onDragCancel = { dragging = false },
                        onHorizontalDrag = { change, dx ->
                            change.consume()
                            dragFraction = (dragFraction + dx / widthPx).coerceIn(0f, 1f)
                            scrub()
                        }
                    )
                }
        ) {
            val h = if (dragging) 6.dp.toPx() else 4.dp.toPx()
            val y = size.height / 2f - h / 2f
            val r = CornerRadius(h / 2f)
            drawRoundRect(Color.White.copy(alpha = 0.22f), Offset(0f, y), Size(size.width, h), r)
            val ahead = frac(maxOf(buffered, position + preloadedAhead))
            if (ahead > 0f) drawRoundRect(Color.White.copy(alpha = 0.42f), Offset(0f, y), Size(size.width * ahead, h), r)
            drawRoundRect(NovaPalette.accent, Offset(0f, y), Size(size.width * played, h), r)
            drawCircle(NovaPalette.accent, radius = if (dragging) 9.dp.toPx() else 6.dp.toPx(), center = Offset(size.width * played, size.height / 2f))
        }
        if (dragging && duration > 0) {
            Text(
                dev.nova.tv.ui.player.formatTime((dragFraction * duration).toLong()),
                style = MType.label,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = ((maxWidth - 56.dp) * dragFraction).coerceAtLeast(0.dp))
                    .graphicsLayer { translationY = -36.dp.toPx() }
                    .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun Panel(
    panel: PlayerPanel,
    player: NovaPlayer,
    viewModel: NovaViewModel,
    subtitleStyle: SubtitleStyle
) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()
    // Sources panel category: Servers or Addons (default follows the
    // playing source). Options keep their global index for selectSource.
    // Keyed by this playback's queue head: a pick never latches onto
        // the next title; every playback opens on Servers when present.
    var pickedCategory by rememberSaveable(session.sources.firstOrNull()?.url) { mutableStateOf<String?>(null) }
    val serverCount = session.sources.count { it.isWebsiteServer }
    val addonCount = session.sources.size - serverCount
    val wantedServers = when (pickedCategory) {
        "servers" -> true
        "addons" -> false
        else -> serverCount > 0
    }
    val showServers = if (wantedServers) serverCount > 0 else addonCount == 0

    val options: List<PanelOption> = when (panel) {
        PlayerPanel.SOURCES -> session.sources.withIndex()
            .filter { it.value.isWebsiteServer == showServers }
            .map { (i, stream) ->
            val tried = i in session.tried && i != session.index
            PanelOption(
                stream.label,
                listOfNotNull(
                    if (i == session.index) "Playing" else if (tried) "Failed" else null,
                    "Server".takeIf { stream.isWebsiteServer }
                ).joinToString(" · ").ifBlank { null },
                i == session.index
            ) {
                player.selectSource(i)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.QUALITY -> listOf(
            PanelOption("Auto", null, engine.selectedVideoIndex < 0) {
                player.engine.selectVideoTrack(-1)
                viewModel.closePlayerPanel()
            }
        ) + engine.videoTracks.map { track ->
            PanelOption(track.displayLabel(), null, track.index == engine.selectedVideoIndex) {
                player.engine.selectVideoTrack(track.index)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.AUDIO -> engine.audioTracks.map { track ->
            val detail = listOfNotNull(
                track.language?.uppercase(),
                track.channelCount.takeIf { it > 0 }?.let { "${it}ch" }
            ).joinToString("  ·  ").ifBlank { null }
            PanelOption(track.displayLabel(), detail, track.index == engine.selectedAudioIndex) {
                player.engine.selectAudioTrack(track.index)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.SUBTITLES -> listOf(
            PanelOption("Off", null, engine.selectedSubtitleTrack == null) {
                player.engine.selectSubtitleTrack(null)
                viewModel.closePlayerPanel()
            }
        ) + listOf(
            // Style rows stay open so the change is visible over the picture.
            PanelOption("Caption font", subtitleStyle.font.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextFont())
            },
            PanelOption("Text colour", subtitleStyle.textColor.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextTextColor())
            },
            PanelOption("Border", subtitleStyle.border.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBorder())
            },
            PanelOption("Caption size", subtitleStyle.sizeLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextSize())
            },
            PanelOption("Caption box", subtitleStyle.backgroundLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBackground())
            },
            PanelOption("Caption height", subtitleStyle.bottomLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBottom())
            }
        ) + engine.subtitleTracks.map { track ->
            PanelOption(track.displayLabel(), null, track.id == engine.selectedSubtitleTrack?.id) {
                player.engine.selectSubtitleTrack(track)
                viewModel.closePlayerPanel()
            }
        }
    }
    Column(
        Modifier
            .width(340.dp)
            .fillMaxHeight()
            .background(NovaPalette.surface.copy(alpha = 0.98f))
            .safeDrawingPadding()
            .padding(vertical = 12.dp)
    ) {
        Text(panel.label, style = MType.title, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        if (panel == PlayerPanel.SOURCES && serverCount > 0 && addonCount > 0) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showServers) Button(onClick = { pickedCategory = "servers" }) { Text("Servers \u00b7 $serverCount", style = MType.label) }
                else FilledTonalButton(onClick = { pickedCategory = "servers" }) { Text("Servers \u00b7 $serverCount", style = MType.label) }
                if (!showServers) Button(onClick = { pickedCategory = "addons" }) { Text("Addons \u00b7 $addonCount", style = MType.label) }
                else FilledTonalButton(onClick = { pickedCategory = "addons" }) { Text("Addons \u00b7 $addonCount", style = MType.label) }
            }
        }
        if (options.isEmpty()) {
            Text(if (panel == PlayerPanel.AUDIO) "One audio track" else "None available", style = MType.meta, modifier = Modifier.padding(20.dp))
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
                itemsIndexed(options) { _, option ->
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = option.onPick).padding(horizontal = 20.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            option.label,
                            style = MType.body.copy(color = if (option.selected) NovaPalette.accent else NovaPalette.textPrimary),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        option.detail?.let { Text(it, style = MType.meta, modifier = Modifier.padding(start = 8.dp)) }
                        if (option.selected) {
                            Icon(Icons.Filled.Check, contentDescription = null, tint = NovaPalette.accent, modifier = Modifier.padding(start = 8.dp).size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Up next with a countdown; Cancel stays on the finished episode. */
@Composable
private fun UpNextCard(next: UpNext, viewModel: NovaViewModel, modifier: Modifier) {
    var left by remember(next) { mutableIntStateOf(UP_NEXT_SECONDS) }
    val reduced = LocalReduceMotion.current
    LaunchedEffect(next) {
        while (left > 0) {
            delay(1_000)
            left--
        }
        viewModel.playNext()
    }
    Column(
        modifier
            .safeDrawingPadding()
            .padding(16.dp)
            .width(300.dp)
            .background(NovaPalette.surface.copy(alpha = 0.97f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!next.thumbnail.isNullOrBlank()) {
            AsyncImage(
                model = next.thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
            )
        }
        Text(next.label, style = MType.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!reduced) {
            LinearProgressIndicator(
                progress = { 1f - left / UP_NEXT_SECONDS.toFloat() },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = NovaPalette.accent,
                trackColor = Color.White.copy(alpha = 0.15f),
                drawStopIndicator = {}
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = viewModel::playNext,
                colors = ButtonDefaults.buttonColors(containerColor = NovaPalette.textPrimary, contentColor = NovaPalette.background)
            ) { Text("Play in $left", style = MType.label.copy(color = NovaPalette.background)) }
            FilledTonalButton(onClick = viewModel::cancelUpNext) { Text("Cancel", style = MType.label) }
        }
    }
}

private const val UP_NEXT_SECONDS = 8

/** Material "pause" (two bars). material-icons-core does not ship it. */
private val PauseIcon: ImageVector by lazy {
    ImageVector.Builder("Pause", 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes("M6,19h4V5H6v14zM14,5v14h4V5h-4z"), fill = SolidColor(Color.White))
        .build()
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileSources.kt` (418 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.ui.theme.NovaPalette

/** The More tab: the pages that do not need a tab of their own. */
@Composable
fun MoreScreen(onOpen: (Route) -> Unit, onDownloads: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 12.dp)) {
        Text("NOVA", style = MType.wordmark, modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp))
        MoreRow("Downloads", Icons.Filled.KeyboardArrowDown, onDownloads)
        MoreRow("My List", Icons.Filled.Favorite) { onOpen(Route.MY_LIST) }
        MoreRow("Dual Audio", Icons.Filled.Star) { onOpen(Route.DUAL_AUDIO) }
        MoreRow("Sources", Icons.Filled.Search) { onOpen(Route.SOURCES) }
        MoreRow("Settings", Icons.Filled.Settings) { onOpen(Route.SETTINGS) }
    }
}

@Composable
private fun MoreRow(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = ScreenPadding, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = NovaPalette.textMuted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MType.body, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = NovaPalette.textMuted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MobileSources(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { viewModel.refreshCrashes() }
    var activityOpen by rememberSaveable { mutableStateOf(true) }
    var nativeOpen by rememberSaveable { mutableStateOf(true) }
    var builtinOpen by rememberSaveable { mutableStateOf(false) }
    var builtinShowAll by rememberSaveable { mutableStateOf(false) }
    var addedOpen by rememberSaveable { mutableStateOf(true) }
    var diagOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.focusDiagnostics) {
        if (state.focusDiagnostics) {
            diagOpen = true
            viewModel.consumeDiagnosticsFocus()
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Sources", onBack = onBack)
        LazyColumn(contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { SectionHeader("Activity", state.finderLog.size, activityOpen) { activityOpen = !activityOpen } }
            if (activityOpen) {
                if (state.finderLog.isEmpty()) {
                    item {
                        Text(
                            "Extraction and finder runs narrate here as they happen.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    item(key = "log:assistant") {
                        AssistantCard(state.finderLog.last(), Modifier.padding(horizontal = 4.dp, vertical = 4.dp), onAsk = { viewModel.openAssistant() })
                    }
                    val logRest = state.finderLog.dropLast(1).takeLast(5).reversed()
                    itemsIndexed(logRest, key = { i, _ -> "log:$i" }) { _, line ->
                        Text(
                            line,
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            item { SectionHeader("Diagnostics", state.crashes.size, diagOpen) { diagOpen = !diagOpen } }
            if (diagOpen) {
                if (state.crashes.isEmpty()) {
                    item { Text("No crashes recorded. If the app dies, the trace is kept here for the next launch.", style = MType.meta, modifier = Modifier.padding(horizontal = 4.dp)) }
                } else {
                    val crash = state.crashes.first()
                    item(key = "crash:last") {
                        Column(Modifier.padding(horizontal = 4.dp)) {
                            Text(crash.summary, style = MType.body)
                            Text(CrashLog.timeLabel(crash.atMs) + " \u00b7 thread " + crash.thread, style = MType.meta)
                            Spacer(Modifier.height(8.dp))
                            Text(crash.stackTrace, style = MType.meta, maxLines = 12, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { clipboard.setText(AnnotatedString(CrashLog.fullText(state.crashes))) }) { Text("Copy crash log") }
                            if (state.crashes.size > 1) {
                                Spacer(Modifier.height(6.dp))
                                Text("${state.crashes.size - 1} older crash(es) kept below.", style = MType.meta)
                            }
                        }
                    }
                    items(state.crashes.drop(1), key = { "crash:${it.atMs}" }) { older ->
                        Text("${older.summary} \u00b7 ${CrashLog.timeLabel(older.atMs)}", style = MType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                    }
                }
            }

            item { Section("Paste a link") }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = viewModel::startPaste) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste a link", style = MType.label)
                    }
                    Text(
                        "Paste a watch or embed link and Nova extracts its servers.",
                        style = MType.meta,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            item { SectionHeader("Native servers", state.nativeProviders.size, nativeOpen) { nativeOpen = !nativeOpen } }
            if (nativeOpen) {
                if (state.nativeProviders.isEmpty()) {
                    item {
                        Text(
                            "No native servers enabled. They are built in — reinstall Nova to restore them.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                items(state.nativeProviders, key = { "n:" + it.id }) { provider ->
                    ItemRow(provider.name, provider.homeUrl) { viewModel.removeNativeProvider(provider.id) }
                }
            }

            item { SectionHeader("Searchable sites", state.builtinWebsites.size, builtinOpen) { builtinOpen = !builtinOpen } }
            item { Text("Saved and built-in sites search by title + year + episode. Embed hosts (below) resolve media behind pages - listed in the directory, not searched by title.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (builtinOpen) {
                item { Text("Streaming sites from the FMHY directory, searched automatically for every title. Dead sites drop off on their own after health sweeps. Remove any you don't want.", style = MType.meta) }
                if (state.builtinWebsites.isEmpty()) {
                    item { Text("None active - every built-in site has been removed.", style = MType.meta) }
                }
                val builtinShown = if (builtinShowAll) state.builtinWebsites else state.builtinWebsites.take(25)
                items(builtinShown, key = { "b:" + it.url }) { site ->
                    ItemRow(site.name, site.url) { viewModel.removeBuiltinWebsite(site.url) }
                }
                if (state.builtinWebsites.size > 25) {
                    item {
                        SettingRow(if (builtinShowAll) "Show fewer sites" else "Show all ${state.builtinWebsites.size} sites", onClick = { builtinShowAll = !builtinShowAll }) {
                            Text(if (builtinShowAll) "Less" else "All", style = MType.meta)
                        }
                    }
                }
            }

            item { SectionHeader("Added by you", state.websites.size + state.directSources.size, addedOpen) { addedOpen = !addedOpen } }
            if (addedOpen) {
                item { Section("Websites") }
                item {
                    Button(onClick = viewModel::startAddWebsite) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add website", style = MType.label)
                    }
                }
                if (state.websites.isEmpty()) {
                    item {
                        Text(
                            "Nothing added yet — paste a link above or add a site Nova should pull servers from.",
                            style = MType.meta,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                items(state.websites, key = { "w:" + it.url }) { site ->
                    ItemRow(site.name, site.url) { viewModel.removeWebsite(site.url) }
                }
                if (state.directSources.isNotEmpty()) {
                    item { Section("Imported for titles") }
                    items(state.directSources, key = { "d:" + it.titleKey + "|" + it.url }) { src ->
                        ItemRow(src.label, src.url) { viewModel.removeDirectSource(src.titleKey, src.url) }
                    }
                }
            }

            item { Spacer(Modifier.padding(bottom = 24.dp)) }
        }
    }

    if (state.addingWebsite) {
        AlertDialog(
            onDismissRequest = viewModel::cancelAddWebsite,
            title = { Text("Add website", style = MType.title) },
            text = {
                OutlinedTextField(
                    value = state.websiteDraft,
                    onValueChange = viewModel::setWebsiteDraft,
                    singleLine = true,
                    placeholder = { Text("example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::saveWebsite, enabled = state.websiteDraft.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelAddWebsite) { Text("Cancel") } },
            containerColor = NovaPalette.surface
        )
    }

    if (state.showPaste) {
        AlertDialog(
            onDismissRequest = viewModel::cancelPaste,
            title = { Text("Paste a link", style = MType.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.pasteDraft,
                        onValueChange = viewModel::setPasteDraft,
                        singleLine = true,
                        placeholder = { Text("https://… watch or embed page") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth()
                    )
                    when {
                        state.pasting -> Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                            Text("Extracting servers…", style = MType.meta)
                        }
                        state.pasteError != null -> Text(state.pasteError, style = MType.meta)
                        state.pastedResults.isNotEmpty() -> {
                            Text("${state.pastedResults.size} server(s) found — tap to play", style = MType.meta)
                            LazyColumn(
                                Modifier.height(260.dp).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.pastedResults.size) { index ->
                                    val media = state.pastedResults[index]
                                    SettingRow(
                                        runCatching { java.net.URL(media.url).host }.getOrDefault("").ifBlank { "server" },
                                        onClick = { viewModel.playPasted(index) }
                                    ) {
                                        Text("Play", style = MType.meta.copy(color = NovaPalette.accent))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::submitPaste,
                    enabled = state.pasteDraft.isNotBlank() && !state.pasting
                ) { Text("Find servers") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelPaste) { Text("Close") } },
            containerColor = NovaPalette.surface
        )
    }
}

@Composable
fun MobileSettings(
    state: NovaState,
    viewModel: NovaViewModel,
    onBack: () -> Unit,
    onShowDiagnostics: () -> Unit = { viewModel.showDiagnostics() }
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", onBack = onBack)
        Column(Modifier.padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingRow("Autoplay next episode", onClick = viewModel::toggleAutoplay) { NovaSwitch(state.autoplayNext) { viewModel.toggleAutoplay() } }
            SettingRow("Reduce motion", onClick = { viewModel.setReduceMotion(!state.reduceMotion) }) {
                NovaSwitch(state.reduceMotion) { viewModel.setReduceMotion(it) }
            }
            SettingRow("Video quality", onClick = viewModel::cycleQuality) { Text(if (state.preferredQuality == "auto") "Best available" else state.preferredQuality, style = MType.meta) }
            SettingRow("Quality ceiling", onClick = viewModel::cycleQualityCeiling) { Text(state.qualityCeiling, style = MType.meta) }
            SettingRow("Anti-buffering", onClick = viewModel::cyclePreload) { Text(state.preload.label, style = MType.meta) }
            SettingRow("DNS", onClick = viewModel::cycleDns) { Text(state.dns.label, style = MType.meta) }
            SettingRow("Prefer English audio", onClick = viewModel::togglePreferEnglishAudio) {
                NovaSwitch(state.preferEnglishAudio) { viewModel.togglePreferEnglishAudio() }
            }
            SettingRow("Clear watch history", onClick = viewModel::clearHistory) {}
            SettingRow("Reload catalogue", onClick = viewModel::refresh) { Text("Nova ${BuildConfig.VERSION_NAME}", style = MType.meta) }
            SettingRow("Crash reports", onClick = onShowDiagnostics) {
                Text(if (state.crashes.isEmpty()) "None" else "${state.crashes.size} kept", style = MType.meta)
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String, count: Int? = null, open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(top = 18.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text + if (count != null) " \u00b7 $count" else "", style = MType.section, modifier = Modifier.weight(1f))
        Icon(
            if (open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = NovaPalette.textMuted
        )
    }
}

@Composable
private fun Section(text: String) {
    Text(text, style = MType.section, modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
}

@Composable
private fun SettingRow(label: String, onClick: (() -> Unit)?, trailing: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(NovaPalette.surface, RoundedCornerShape(14.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

@Composable
private fun ItemRow(title: String, subtitle: String, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(NovaPalette.surface, RoundedCornerShape(14.dp)).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, contentDescription = "Remove $title", tint = NovaPalette.textMuted) }
    }
}

@Composable
private fun NovaSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(checkedTrackColor = NovaPalette.accent, checkedThumbColor = NovaPalette.textPrimary)
    )
}
```

## `src/mobile/java/dev/nova/tv/mobile/MobileTheme.kt` (56 lines)

```kotlin
package dev.nova.tv.mobile

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette

/**
 * Same palette as the TV build, phone-sized type. The TV scale starts at
 * 18 sp for a sofa three metres away; a phone is read at arm's length.
 */
object MType {
    val hero = TextStyle(fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = NovaPalette.textPrimary, letterSpacing = (-0.3).sp)
    val title = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = NovaPalette.textPrimary)
    val section = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = NovaPalette.textPrimary)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, color = NovaPalette.textPrimary)
    val meta = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, color = NovaPalette.textMuted)
    val label = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, color = NovaPalette.textPrimary)
    val wordmark = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp, color = NovaPalette.accent)
}

private val Scheme = darkColorScheme(
    primary = NovaPalette.accent,
    onPrimary = Color.White,
    primaryContainer = NovaPalette.accent.copy(alpha = 0.24f),
    onPrimaryContainer = NovaPalette.textPrimary,
    secondaryContainer = NovaPalette.accent.copy(alpha = 0.22f),
    onSecondaryContainer = NovaPalette.textPrimary,
    background = NovaPalette.background,
    onBackground = NovaPalette.textPrimary,
    surface = NovaPalette.background,
    onSurface = NovaPalette.textPrimary,
    surfaceVariant = NovaPalette.surfaceHigh,
    onSurfaceVariant = NovaPalette.textMuted,
    surfaceContainerLowest = NovaPalette.background,
    surfaceContainerLow = NovaPalette.surface,
    surfaceContainer = NovaPalette.surface,
    surfaceContainerHigh = NovaPalette.surfaceHigh,
    surfaceContainerHighest = NovaPalette.surfaceHigh,
    outline = NovaPalette.textMuted.copy(alpha = 0.4f),
    outlineVariant = Color.White.copy(alpha = 0.08f),
    error = NovaPalette.danger
)

@Composable
fun MobileTheme(reduceMotion: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme) {
        CompositionLocalProvider(LocalReduceMotion provides reduceMotion, content = content)
    }
}
```
