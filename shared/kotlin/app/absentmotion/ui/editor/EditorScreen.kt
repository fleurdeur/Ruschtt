package app.absentmotion.ui.editor

import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collectLatest
import app.absentmotion.media.videoUris
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.platform.Log
import app.absentmotion.platform.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.key
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.stepBack
import app.absentmotion.editor.ungroupQuestion
import app.absentmotion.editor.ungroupSelected
import app.absentmotion.ui.editor.panels.FullColorPicker
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Motion
import androidx.compose.animation.core.tween
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.Swap
import app.absentmotion.ui.theme.enterFade
import app.absentmotion.ui.theme.presence
import app.absentmotion.editor.FullColor
import androidx.compose.runtime.remember
import app.absentmotion.model.mediaUris
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.ui.tutorial.tutorialGuard
import app.absentmotion.ui.tutorial.tutorialTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import app.absentmotion.ui.home.DialogPill

internal val LocalEditorScope = staticCompositionLocalOf<CoroutineScope> { error("outside the editor") }

@Composable
fun EditorScreen(state: EditorState, onExit: () -> Unit) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.project }.collectLatest { project ->
            app.absentmotion.media.VideoProxies.inUse(state, withContext(kotlinx.coroutines.Dispatchers.Default) { project.videoUris() })
        }
    }
    DisposableEffect(state) { onDispose { app.absentmotion.media.VideoProxies.inUse(state, emptySet()) } }
    CompositionLocalProvider(LocalEditorScope provides scope, LocalDeskEditor provides deskLayout) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    app.absentmotion.editor.PreviewCache.interaction()
                }
            }
        }) {
            EditorBody(state, onExit)
            if (!state.lookOnly) ToolTicks(state)
            state.enhanceCompare?.let { images ->
                app.absentmotion.ui.home.ToolSheet(stringResource(R.string.ai_compare), { state.enhanceCompare = null }, bottom = {
                    app.absentmotion.ui.home.BigButton(stringResource(R.string.action_close), Modifier.fillMaxWidth().padding(16.dp)) { state.enhanceCompare = null }
                }) {
                    app.absentmotion.ui.editor.effects.EnhanceCompare(images, Modifier.padding(vertical = 16.dp))
                }
            }
            val color = remember { arrayOfNulls<FullColor>(1) }.also { if (state.fullColor != null) it[0] = state.fullColor }[0]
            Presence(state.fullColor != null) { color?.let { PhoneScreen(onDismiss = { state.endGesture(); state.fullColor = null }, title = stringResource(R.string.color), onConfirm = { state.endGesture(); state.fullColor = null }) { Box(Modifier.fillMaxSize().presence(rise = 16.dp)) { FullColorPicker(state, it) } } } }
            if (state.cameraOpen) EditorCamera(state, scope)
            if (state.mcpOpen) McpPanel(state)
            if (state.collabOpen) CollabPanel(state)
            if (state.captionsOpen) CaptionsSheet(state) { state.captionsOpen = false }
            if (state.recordOpen) RecordSheet(state, { state.recordOpen = false })
            if (deskLayout) SourcePickBar(state, Modifier.align(Alignment.BottomCenter).padding(16.dp).widthIn(max = 560.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
        }
    }
}

@Composable
private fun EditorBody(state: EditorState, onExit: () -> Unit) {
    val wide = LocalWide.current
    BackHandler { if (state.previewPanelOpen) state.previewPanelOpen = false else if (!state.stepBack() && !app.absentmotion.platform.PlatformFeatures.desktop) onExit() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) state.endGesture() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val discordContext = LocalContext.current
    val discordTitle = state.project.node["title"]
    LaunchedEffect(discordTitle, state.settings.discordDetails, state.settings.discordStateText) {
        app.absentmotion.ai.DiscordPresence.update(
            discordContext,
            state.settings.discordDetails.ifBlank { "Editing in Ruschtt" },
            state.settings.discordStateText.ifBlank { discordTitle?.takeIf { it.isNotBlank() } ?: "" },
        )
    }
    if (!deskLayout && !wide && state.panel == EditorPanel.EditText && state.selectedId?.let { state.scene.layer(it) }?.kind == "text") {
        PhoneScreen(plain = true) { TextEditor(state) }
        return
    }
    if (!deskLayout && state.drawing != null && state.drawing !is app.absentmotion.editor.PointMode) {
        PhoneScreen(fillWidth = Dp.Infinity) { DrawingEditor(state) }
        return
    }
    PointSession(state)
    val addLibrary = rememberAddLibrary(state.settings.demoMode)
    Playback(state)
    LaunchedEffect(state.playing) { state.engine.setPlaying(state.playing) }
    LaunchedEffect(state) { app.absentmotion.media.ModelDetail.budget.drop(1).collect { state.engine.refreshMedia() } }
    LaunchedEffect(state.panel, state.selectedId) {
        state.easingOpen = false
        state.keypad = null
        if (state.panel == EditorPanel.Tools) state.keyTarget = null
    }
    if (state.easingHint) AlertDialog(
        onDismissRequest = { state.easingHint = false }, title = { Text(stringResource(if (state.easingBetween) R.string.easing_between_title else R.string.add_keyframes_first)) },
        text = { Text(state.easingElsewhere?.let { stringResource(R.string.easing_keys_elsewhere, stringResource(it)) } ?: stringResource(if (state.easingBetween) R.string.easing_between_text else R.string.easing_needs_at_least_two_keyframes)) },
        confirmButton = { DialogPill(stringResource(R.string.ok)) { state.easingHint = false } },
        containerColor = Am.Field, titleContentColor = Am.OnDark, textContentColor = Am.OnDark,
    )
    if (state.ungroupAsk) androidx.compose.material3.AlertDialog(
        onDismissRequest = { state.ungroupAsk = false },
        text = { Text(stringResource(state.scene.ungroupQuestion(state.selectedId)), color = Am.OnDark) },
        confirmButton = { DialogPill(stringResource(R.string.layer_tool_ungroup)) { state.ungroupAsk = false; state.ungroupSelected() } },
        dismissButton = { DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { state.ungroupAsk = false } },
        containerColor = Am.Field,
    )
    state.pointsAsk?.let { go ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { state.pointsAsk = null },
            text = { Text(stringResource(R.string.shape_points_lose_animation), color = Am.OnDark) },
            confirmButton = { DialogPill(stringResource(R.string.action_continue)) { state.pointsAsk = null; go() } },
            dismissButton = { DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { state.pointsAsk = null } },
            containerColor = Am.Field,
        )
    }
    MissingMediaCheck(state)
    if (deskLayout) {
        if (app.absentmotion.platform.PlatformFeatures.desktop) DeskWorkspace(state, onExit, addLibrary)
        else Column(Modifier.fillMaxSize().background(Am.TopBar).windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)) {
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                DeskTopBar(state, onExit, app.absentmotion.desk.LocalDeskMenu.current)
            }
            Box(Modifier.fillMaxWidth().weight(1f)) { DeskWorkspace(state, onExit, addLibrary) }
        }
        return
    }
    val config = LocalConfiguration.current
    val landscapePhone = state.settings.forceLandscape ||
        (!isTablet(config.smallestScreenWidthDp) && config.screenWidthDp > config.screenHeightDp)
    Box(Modifier.fillMaxSize()) {
        when {
            landscapePhone -> LandscapeEditorBody(state, onExit, addLibrary)
            wide -> WideEditorBody(state, onExit, addLibrary)
            else -> PhoneEditorBody(state, onExit, addLibrary)
        }
        SlideOver(state.effectBrowserOpen) { PhoneScreen(fillWidth = if (!deskLayout && app.absentmotion.ui.adaptive.adaptiveWindowIsWide()) 0.dp else if (wide && LocalConfiguration.current.screenWidthDp >= 900) Dp.Infinity else 720.dp) { app.absentmotion.ui.editor.effects.EffectBrowser(state) } }
        SlideOver(state.presetsOpen) { PhoneScreen { PresetScreen(state) } }
        SlideOver(state.toolOpen != 0 || state.userTool != null) { PhoneScreen(fillWidth = 720.dp) { EditorTools(state, LocalEditorScope.current) } }
        SlideOver(state.pluginOpen) { PluginSheet(state) { state.pluginOpen = false } }
        state.mcpAsk?.let { ask ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text("${ask.agent} wants to do this") },
                text = { Text("${ask.tool}\n${ask.detail}") },
                confirmButton = {
                    Text(
                        "Approve", color = Am.Accent, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        modifier = Modifier.clickable { state.answerMcpAsk(true) }.padding(10.dp),
                    )
                },
                dismissButton = {
                    Text(
                        "Deny", color = Am.OnDarkDim,
                        modifier = Modifier.clickable { state.answerMcpAsk(false) }.padding(10.dp),
                    )
                },
                containerColor = Am.Panel,
            )
        }
        if (state.beatMarkersOpen) state.selected?.let { BeatMarkerSheet(state, it) { state.beatMarkersOpen = false } }
        if (state.beatLinkOpen) state.selected?.let { BeatLinkSheet(state, it) { state.beatLinkOpen = false } }
    }
}

@Composable
internal fun EditorTools(state: EditorState, scope: kotlinx.coroutines.CoroutineScope) {
    val context = LocalContext.current
    var shown by remember { mutableIntStateOf(state.toolOpen) }
    if (state.toolOpen != 0) shown = state.toolOpen
    var compressFrom by remember { mutableStateOf<android.net.Uri?>(null) }
    val close = { state.toolOpen = 0 }
    BackHandler(state.toolOpen != 0) { close() }
    val add: (android.net.Uri) -> Unit = { uri ->
        state.toolOpen = 0
        state.addOpen = false
        scope.launch { state.addToolResult(context, uri) }
    }
    val userKey = state.userTool
    val userTools = app.absentmotion.ui.home.rememberUserTools()
    androidx.compose.runtime.CompositionLocalProvider(app.absentmotion.ui.home.LocalAddToProject provides add) {
        Box(Modifier.fillMaxSize().background(Am.HomeBg)) {
            if (userKey != null) app.absentmotion.ui.home.UserToolOpener(userTools.firstOrNull { it.key == userKey }, remember(state) { state.toolProject(context) }, onAdd = { files ->
                state.userTool = null
                state.addOpen = false
                scope.launch { state.oneStep { files.forEach { state.addToolResult(context, android.net.Uri.fromFile(it)) } } }
            }) { state.userTool = null }
            else when (shown) {
                1 -> app.absentmotion.ui.home.CompressScreen(compressFrom) { close() }
                2 -> app.absentmotion.ui.home.DownloaderScreen(state.store, state.settings, {}, { uri -> compressFrom = uri; state.toolOpen = 1 }) { close() }
                3 -> app.absentmotion.ui.home.TrimScreen { close() }
                4 -> app.absentmotion.ui.home.ExtractAudioScreen { close() }
                5 -> app.absentmotion.ui.home.GifScreen { close() }
                6 -> app.absentmotion.ui.home.EnhanceImageScreen { close() }
                7 -> app.absentmotion.ui.home.SendScreen(state.store, state.projectId) { close() }
                8 -> app.absentmotion.ui.home.ConvertImageScreen { close() }
                9 -> app.absentmotion.ui.home.MergeScreen { close() }
                10 -> app.absentmotion.ui.home.AiVideoScreen(app.absentmotion.ui.home.AiVideoMode.Twixtor) { close() }
                11 -> app.absentmotion.ui.home.AiVideoScreen(app.absentmotion.ui.home.AiVideoMode.DeadFrames) { close() }
                12 -> app.absentmotion.ui.home.AiVideoScreen(app.absentmotion.ui.home.AiVideoMode.GmAnime) { close() }
                13 -> app.absentmotion.ui.home.AiVideoScreen(app.absentmotion.ui.home.AiVideoMode.GmSoul) { close() }
                // Presets open the editor-native browser; the created project
                // from Image-to-XMLpersists in Home (its onOpen opens it there).
                14 -> LaunchedEffect(Unit) {
                    state.presetsOpen = true
                    close()
                }
                15 -> app.absentmotion.ui.home.ImageToXmlScreen(state.store, { close() }) { close() }
                16 -> app.absentmotion.ui.home.TikTokScreen({ close() }, add)
                17 -> app.absentmotion.ui.home.ExtensionScreen { close() }
                18 -> app.absentmotion.ui.home.PluginsTab(Modifier.fillMaxSize())
                19 -> app.absentmotion.ui.home.TikTokUploadScreen(state.settings) { close() }
            }
        }
    }
}


@Composable
private fun SlideOver(open: Boolean, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        open,
        // Aurea inspector-page physics: 300 ms, incoming page slides a full
        // width while the outgoing one drifts only a third (parallax).
        enter = androidx.compose.animation.slideInHorizontally(tween(300, easing = Motion.EaseOut)) { it },
        exit = androidx.compose.animation.slideOutHorizontally(tween(300, easing = Motion.EaseOut)) { -it / 3 },
    ) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) {}) { content() }
    }
}

@Composable
private fun PhoneEditorBody(state: EditorState, onExit: () -> Unit, addLibrary: AddLibrary) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(Am.TopBar).systemBarsPadding().displayCutoutPadding().imePadding()) {
            val available = maxHeight
            val shown = remember { state.bodyShown }
            SideEffect { state.bodyShown = true }
            if (state.settings.forceLandscape || maxWidth > maxHeight * 1.12f) {
                LandscapeEditorBody(state, onExit, addLibrary)
                return@BoxWithConstraints
            }
            Column(Modifier.fillMaxSize()) {
                EditorTopBar(state, onExit, Modifier.fillMaxWidth().height(42.dp).enterFade(skip = shown).tutorialGuard(any = true))
                Box(Modifier.fillMaxWidth().weight(1f).tutorialTarget("preview")) {
                    Preview(state, Modifier.fillMaxSize())
                    (state.drawing as? app.absentmotion.editor.PointMode)?.let { PointOverlay(state, it, Modifier.fillMaxSize()) }
                    if (state.sculptOpen && state.sculptSession != null) app.absentmotion.ui.editor.panels.MotionSculptOverlay(state, Modifier.fillMaxSize())
                    // The Layers/Color/Audio switch lives inside the
                    // preview-mode panel (below zoom), not below the
                    // timeline: clicking it cycles the label and the deck
                    // layout follows it.
                    Presence(state.previewPanelOpen) { PreviewModePanel(state, Modifier.align(Alignment.CenterEnd).presence(slideX = 0.4f).tutorialGuard(any = true), showDeckSwitch = true) }
                    AnimateButton(state, Modifier.align(Alignment.BottomEnd))
                    if (state.settings.transitionInPreview) TransitionButton(state, Modifier.align(Alignment.BottomStart).padding(12.dp).tutorialTarget("transition"))
                    HistoryNotes(state, Modifier.align(Alignment.BottomCenter))
                }
                Box(Modifier.fillMaxWidth().height(46.dp).enterFade(skip = shown).tutorialTarget("playbar")) {
                    PlayBar(state, Modifier.fillMaxSize().tutorialGuard(any = true))
                    LevelMeter(state, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.1.dp))
                }
                val screen = LocalConfiguration.current
                val customHeight = state.settings.timelineHeightDp.takeIf { it >= 180 }?.dp
                val wanted = customHeight ?: if (isTablet(screen.smallestScreenWidthDp)) maxOf(280, screen.screenHeightDp * 2 / 5).dp else 280.dp
                val lower = lowerPanelHeight(available, wanted)
                val scroll = androidx.compose.foundation.rememberScrollState()
                LaunchedEffect(scroll) { androidx.compose.runtime.snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) } }
                TimelineResizeHandle(state, lower, (available * 0.62f).coerceAtLeast(320.dp))
                Box(Modifier.fillMaxWidth().height(lower).enterFade(skip = shown).background(Am.TimelineBg).tutorialTarget("timeline").verticalScroll(scroll, enabled = lower < wanted && !(state.settings.timelineDeckSwitch && state.timelineDeck != 0))) {
                    Box(Modifier.fillMaxWidth().height(wanted)) {
                        // No deck bar here: the switch is in the preview-mode
                        // panel, and open Color/Audio decks carry their own
                        // close button (showBar=false -> showClose=true).
                        TimelineDeckContent(state, Modifier.fillMaxSize(), showBar = false) { Timeline(state, Modifier.fillMaxSize()) }
                        LowerPanels(state, addLibrary)
                    }
                }
            }
        }
}

internal fun lowerPanelHeight(available: Dp, wanted: Dp): Dp = minOf(wanted, maxOf(available - EditorBars - MinPreview, MinLower))

/**
 * Divider between the preview and the timeline (Aurea-style): dragging it up
 * grows the timeline, down shrinks it; the height persists in settings and a
 * double-tap resets to the automatic height. The height at drag start is the
 * base, so the resize has no drift while dragging.
 */
@Composable
internal fun TimelineResizeHandle(state: EditorState, current: Dp, max: Dp) {
    val liveCurrent by rememberUpdatedState(current)
    val liveMax by rememberUpdatedState(max)
    var startDp by remember { mutableStateOf(0.dp) }
    var totalPx by remember { mutableFloatStateOf(0f) }
    val hint = stringResource(R.string.timeline_resize_hint)
    Box(
        Modifier.fillMaxWidth().height(16.dp).background(Am.TimelineBg)
            .semantics { contentDescription = hint }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { startDp = liveCurrent; totalPx = 0f },
                    onDragEnd = { totalPx = 0f },
                    onDragCancel = { totalPx = 0f },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        totalPx += dragAmount
                        val draggedDp = totalPx / density
                        val next = (startDp.value - draggedDp).coerceIn(180f, liveMax.value)
                        state.settings.timelineHeightDp = kotlin.math.round(next).toInt()
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { state.settings.timelineHeightDp = 0 })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(44.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Am.Caption.copy(alpha = 0.55f)))
    }
}

/**
 * Horizontal cousin of [ColumnResizeHandle] for the landscape overlay cards
 * (media pool, inspector/deck): dragging vertically resizes the card's
 * HEIGHT only — the preview pane behind it is never re-laid out, it just
 * gets more/less covered. Double-tap resets to the automatic height.
 * [growDown] says which drag direction makes the card taller (down for a
 * top-anchored card).
 */
@Composable
internal fun RowResizeHandle(
    current: Dp,
    min: Dp,
    max: Dp,
    growDown: Boolean,
    description: String,
    onResize: (Dp) -> Unit,
    onReset: () -> Unit,
) {
    val liveCurrent by rememberUpdatedState(current)
    val liveMin by rememberUpdatedState(min)
    val liveMax by rememberUpdatedState(max)
    val liveGrowDown by rememberUpdatedState(growDown)
    val liveOnResize by rememberUpdatedState(onResize)
    val liveOnReset by rememberUpdatedState(onReset)
    var startDp by remember { mutableStateOf(0.dp) }
    var totalPx by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.height(14.dp).fillMaxWidth()
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { startDp = liveCurrent; totalPx = 0f },
                    onDragEnd = { totalPx = 0f },
                    onDragCancel = { totalPx = 0f },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        totalPx += dragAmount
                        val draggedDp = totalPx / density
                        val grown = if (liveGrowDown) startDp.value + draggedDp else startDp.value - draggedDp
                        liveOnResize(grown.coerceIn(liveMin.value, liveMax.value).dp)
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { liveOnReset() })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(44.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Am.Caption.copy(alpha = 0.55f)))
    }
}

/**
 * Vertical cousin of [TimelineResizeHandle] for the landscape side columns
 * (media pool left, inspector/deck right): dragging sideways resizes the
 * column, a double-tap resets to the automatic width. The width at drag
 * start is the base (no drift), and [growRight] says which drag direction
 * widens the column — right for the left pool, left for the right column.
 * Persistence is the caller's job ([onResize]/[onReset]), mirroring how
 * [TimelineResizeHandle] writes `timelineHeightDp`.
 */
@Composable
internal fun ColumnResizeHandle(
    current: Dp,
    min: Dp,
    max: Dp,
    growRight: Boolean,
    description: String,
    onResize: (Dp) -> Unit,
    onReset: () -> Unit,
) {
    val liveCurrent by rememberUpdatedState(current)
    val liveMin by rememberUpdatedState(min)
    val liveMax by rememberUpdatedState(max)
    val liveGrowRight by rememberUpdatedState(growRight)
    val liveOnResize by rememberUpdatedState(onResize)
    val liveOnReset by rememberUpdatedState(onReset)
    var startDp by remember { mutableStateOf(0.dp) }
    var totalPx by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.width(14.dp).fillMaxHeight()
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { startDp = liveCurrent; totalPx = 0f },
                    onDragEnd = { totalPx = 0f },
                    onDragCancel = { totalPx = 0f },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        totalPx += dragAmount
                        val draggedDp = totalPx / density
                        val grown = if (liveGrowRight) startDp.value + draggedDp else startDp.value - draggedDp
                        liveOnResize(grown.coerceIn(liveMin.value, liveMax.value).dp)
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { liveOnReset() })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(4.dp, 44.dp).clip(RoundedCornerShape(2.dp)).background(Am.Caption.copy(alpha = 0.55f)))
    }
}

private val EditorBars = 88.dp
private val MinPreview = 120.dp
private val MinLower = 140.dp

@Composable
internal fun LowerPanels(state: EditorState, addLibrary: AddLibrary, top: Boolean = false, transitionHere: Boolean = true) {
    Swap(
        when {
            state.sourcePick != null -> "pick"
            state.drawing is app.absentmotion.editor.PointMode -> "points"
            state.addOpen -> "add"
            state.sculptOpen && state.sculptSession != null -> "sculpt"
            state.puppetOpen -> "puppet"
            MultiSelect.active -> "multi"
            // Color/Audio decks own layer selection (filmstrip/tracks): the
            // layer workspace (Transform/Fill/Color...) only shows in Layers.
            state.settings.timelineDeckSwitch && state.timelineDeck != 0 -> "deck"
            state.selectedId == null -> "button"
            state.panel == EditorPanel.Tools -> if (state.volumeOpen) "volume" to state.easingOpen else "tools"
            else -> state.panel to state.easingOpen
        },
        Modifier.fillMaxSize(),
    ) {
        val lower = Modifier.align(if (top) Alignment.TopCenter else Alignment.BottomCenter).fillMaxWidth().pointerInput(Unit) {}.tutorialGuard(any = true)
        // Side (landscape inspector) panels always fill the column height:
        // capping them at the portrait PanelHeight left dead space and made
        // the selected-layer controls cramped and hard to tap.
        val tall = top
        when {
            state.audioFxOpen && state.selected?.let { it.kind == "audio" || it.mediaFill?.video == true } == true ->
                app.absentmotion.ui.editor.panels.PhoneFit((if (top) lower.fillMaxHeight() else lower.height(PanelHeight)).tutorialTarget("panel")) {
                    AudioEffectsPanel(state, Modifier.fillMaxSize()) { state.audioFxFocus = null; state.audioFxOpen = false }
                }
            state.sourcePick != null -> SourcePickBar(state, lower)
            state.drawing is app.absentmotion.editor.PointMode -> Box(lower.height(PanelHeight).background(Am.Panel).tutorialTarget("panel")) { (state.drawing as? app.absentmotion.editor.PointMode)?.let { PointPanel(state, it) } }
            state.addOpen -> AddPopup(state, lower.height(AddPopupHeight).tutorialTarget("add_panel"), addLibrary)
            state.puppetOpen -> PuppetPanel(state, lower.height(AddPopupHeight))
            // Full lower-area height (not the 200dp panel cap): the Review
            // stage carries tabs, sliders and Apply/Discard, which were
            // clipped before and left the flow looking stuck.
            state.sculptOpen && state.sculptSession != null -> app.absentmotion.ui.editor.panels.MotionSculptPanel(state, lower.fillMaxHeight())
            MultiSelect.active -> MultiBar(state, lower.height(48.dp))
            state.settings.timelineDeckSwitch && state.timelineDeck != 0 -> Box(Modifier.fillMaxSize())
            state.selectedId == null -> {
                if (transitionHere && !state.settings.transitionInPreview) TransitionButton(state, Modifier.align(Alignment.BottomEnd).padding(bottom = 58.dp).tutorialTarget("transition"), fromEnd = true)
                AddButton(state, Modifier.align(Alignment.BottomEnd).tutorialTarget("add"))
            }
            state.volumeOpen && state.panel == EditorPanel.Tools -> key(state.selectedId) { app.absentmotion.ui.editor.panels.PhoneFit((if (top) lower.fillMaxHeight() else lower.height(PanelHeight)).tutorialTarget("panel")) { VolumePanel(state, Modifier.fillMaxSize()) } }
            state.panel == EditorPanel.Tools -> LayerTools(state, (if (top) lower else lower.height(PanelHeight)).tutorialTarget("tools"), side = top)
            else -> app.absentmotion.ui.editor.panels.PhoneFit((if (tall) lower.fillMaxHeight() else lower.height(PanelHeight)).tutorialTarget("panel")) { LayerPanel(state, Modifier.fillMaxSize()) }
        }
    }
    Swap(state.keypad, Modifier.fillMaxSize(), rise = 0.dp) {
        state.keypad?.let { ValueKeypad(it, onClose = { state.keypad = null }, Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Playback(state: EditorState) {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(state.playing) {
        view.keepScreenOn = state.playing
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(state.countInRemaining) {
        if (state.countInRemaining > 0) { kotlinx.coroutines.delay(1000); state.countInStep() }
    }
    LaunchedEffect(state.playing) {
        if (!state.playing) return@LaunchedEffect
        if (state.frame >= state.scene.lastFrame) state.frame = 0
        state.engine.timing()
        val audio = state.engine.audio
        audio?.quality = state.settings.audioResampling
        try {
            var startFrame = state.frame
            var startMs = state.scene.frameStart(startFrame)
            var speed = state.settings.playbackSpeed
            var audible = audio?.play(startMs.toDouble(), speed / 4.0) == true
            var startNanos = withFrameNanos { it }
            var shown = startFrame
            while (state.playing) {
                val now = withFrameNanos { it }
                if (audible && audio?.interrupted == true) { state.playing = false; break }
                if (state.settings.playbackSpeed != speed) {
                    speed = state.settings.playbackSpeed
                    if (audible) audio?.changeSpeed(speed / 4.0) else { startFrame = state.frame; startNanos = now }
                }
                if (state.frame != shown) {
                    startFrame = state.frame
                    startMs = state.scene.frameStart(startFrame)
                    startNanos = now
                    audible = audio?.play(startMs.toDouble(), speed / 4.0) == true
                }
                val fps = state.scene.fps
                val frame = if (audible) {
                    val ms = audio?.positionMs() ?: startMs.toDouble()
                    startFrame + ((ms - startMs).coerceAtLeast(0.0) * fps / 1000.0 + 0.25).toInt()
                } else {
                    startFrame + previewFrameOffset(now - startNanos, fps, speed)
                }
                if (frame > state.scene.lastFrame) {
                    if (state.settings.loopingPlay && state.scene.lastFrame > 0) {
                        startFrame = 0
                        startMs = state.scene.frameStart(0)
                        startNanos = now
                        audible = audio?.play(startMs.toDouble(), speed / 4.0) == true
                        state.frame = 0
                    } else {
                        state.parkAtEnd()
                        state.playing = false
                    }
                } else {
                    state.frame = maxOf(frame, startFrame)
                }
                shown = state.frame
                audio?.frameShown(shown, state.scene.frameStart(shown))
            }
        } finally {
            audio?.stop()
            withContext(NonCancellable) { state.engine.timing().takeUnless { "\"samples\":0," in it || it == "{}" }?.let { Log.i("AMPlay", it) } }
        }
    }
}

internal fun previewFrameOffset(elapsedNanos: Long, fps: Int, speed: Int): Int =
    ((elapsedNanos.toDouble() * fps * speed / 4.0 + 250_000_000.0) / 1_000_000_000.0).toInt()

@Composable
private fun MissingMediaCheck(state: EditorState) {
    val context = LocalContext.current
    var names by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(state) {
        val scene = state.scene
        val gone = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            scene.node.mediaUris().filterTo(HashSet()) { uri ->
                runCatching { context.contentResolver.openAssetFileDescriptor(app.absentmotion.platform.Uri.parse(uri), "r")?.close() == null }.getOrDefault(true)
            }
        }
        state.missingMedia = gone
        names = gone.map { scene.media(it)?.filename?.ifEmpty { null } ?: it.substringAfterLast('/') }.sorted()
    }
    if (names.isNotEmpty()) androidx.compose.material3.AlertDialog(
        onDismissRequest = { names = emptyList() },
        title = { Text(stringResource(R.string.export_missing_title), color = Am.OnDark) },
        text = { Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { Text(stringResource(R.string.editor_missing_media, names.joinToString("\n")), color = Am.OnDark) } },
        confirmButton = { DialogPill(stringResource(R.string.ok)) { names = emptyList() } },
        containerColor = Am.Field,
    )
}
