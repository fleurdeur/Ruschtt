package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.LocalDensity
import app.absentmotion.ui.export.ExportIcons
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.PointMode
import app.absentmotion.editor.addShape
import app.absentmotion.editor.addText
import app.absentmotion.model.ShapeCatalog
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.enterFade
import app.absentmotion.ui.theme.presence
import app.absentmotion.ui.tutorial.tutorialGuard
import app.absentmotion.ui.tutorial.tutorialTarget

/**
 * Landscape phone layout following the resolve Edit-page arrangement,
 * resized to Android and Ruschtt's theme: viewer + transport + timeline
 * in the center, side panels in the preview's letterbox. Every control
 * is wired to the same editor state as portrait.
 *
 * The preview is sized by the scene aspect inside the center pane, so a
 * portrait scene (or any scene narrower than the pane) leaves black
 * space beside the video. The media bin (left) and the deck/inspector
 * (right) overlay INTO that black space, anchored to the video's edges
 * and confined to the preview pane's height — above the transport bar,
 * so they never cover the play/undo/preview-mode buttons below the
 * preview. When a side's black space is too narrow for the panel's
 * minimum width, that side falls back to its old layout column (the
 * inspector falls back to a screen-edge card, still confined to the
 * preview pane). The layer inspector is never a layout column:
 * selecting a layer floats it as a card (close button = deselect), so
 * the preview and timeline keep their size. The deck switch
 * (Layers/Color/Audio, [TimelineDeckBar]) sits in its own row BELOW the
 * timeline as in earlier versions (portrait hosts it inside the
 * preview-mode panel instead). The media pool stays available on every
 * deck. All side panels are drag-resizable, persisted like the timeline
 * height; the persisted width is clamped to the available black space in
 * overlay mode.
 *
 * Compact phones (<500dp tall) use the CapCut-PC arrangement instead:
 * preview row on top and the timeline full-width underneath, so the
 * preview keeps a reserved minimum height at phone-landscape heights
 * (~320-430dp) instead of being squeezed between the timeline and the
 * old tab bar (now removed; its height flows to preview/timeline).
 */
@Composable
internal fun LandscapeEditorBody(state: EditorState, onExit: () -> Unit, addLibrary: AddLibrary) {
    // No top-level imePadding: the keyboard used to shrink the WHOLE
    // landscape editor (preview included) while editing text. It is applied
    // to the right inspector pane only (see LandscapeInspector).
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Am.TopBar).systemBarsPadding().displayCutoutPadding(),
    ) {
        val screenW = maxWidth
        val screenH = maxHeight
        val deckSwitchOn = state.settings.timelineDeckSwitch
        val deck = if (deckSwitchOn) state.timelineDeck else 0
        // Compact landscape (phones held sideways, ~320-430dp tall): every
        // fixed strip shrinks so the preview always keeps a usable height
        // and width instead of being squeezed to nothing above the timeline.
        val compact = screenH < 500.dp
        // Side-column widths, persisted across sessions in the same
        // "settings" prefs store and apply() pattern as timelineHeightDp
        // (AppSettings); 0 means automatic (the fixed widths below).
        // Kept here so resizable-column plumbing stays inside the
        // landscape editor instead of growing AppSettings.
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
        var binWidthStored by remember { mutableIntStateOf(prefs.getInt("landscapeBinWidthDp", 0)) }
        var rightWidthStored by remember { mutableIntStateOf(prefs.getInt("landscapeRightWidthDp", 0)) }
        val onBinResize: (Dp) -> Unit = { v ->
            val dp = kotlin.math.round(v.value).toInt()
            binWidthStored = dp
            prefs.edit().putInt("landscapeBinWidthDp", dp).apply()
        }
        val onBinReset: () -> Unit = {
            binWidthStored = 0
            prefs.edit().putInt("landscapeBinWidthDp", 0).apply()
        }
        val onRightResize: (Dp) -> Unit = { v ->
            val dp = kotlin.math.round(v.value).toInt()
            rightWidthStored = dp
            prefs.edit().putInt("landscapeRightWidthDp", dp).apply()
        }
        val onRightReset: () -> Unit = {
            rightWidthStored = 0
            prefs.edit().putInt("landscapeRightWidthDp", 0).apply()
        }
        // Heights too: the media pool and inspector/deck cards are resizable
        // in both directions. They are overlays, so resizing never re-lays
        // out the preview behind them.
        var binHeightStored by remember { mutableIntStateOf(prefs.getInt("landscapeBinHeightDp", 0)) }
        var rightHeightStored by remember { mutableIntStateOf(prefs.getInt("landscapeRightHeightDp", 0)) }
        val onBinHeightResize: (Dp) -> Unit = { v ->
            val dp = kotlin.math.round(v.value).toInt()
            binHeightStored = dp
            prefs.edit().putInt("landscapeBinHeightDp", dp).apply()
        }
        val onBinHeightReset: () -> Unit = {
            binHeightStored = 0
            prefs.edit().putInt("landscapeBinHeightDp", 0).apply()
        }
        val onRightHeightResize: (Dp) -> Unit = { v ->
            val dp = kotlin.math.round(v.value).toInt()
            rightHeightStored = dp
            prefs.edit().putInt("landscapeRightHeightDp", dp).apply()
        }
        val onRightHeightReset: () -> Unit = {
            rightHeightStored = 0
            prefs.edit().putInt("landscapeRightHeightDp", 0).apply()
        }
        val binMaxW = minOf(340.dp, (screenW * 0.45f).coerceAtLeast(140.dp))
        // Windows-style minimize: the pool collapses to a thin icon strip so
        // the preview gets the space back, and one tap restores the exact
        // saved width and height. The stored layout is never touched while
        // minimized (the resize handles are hidden), so restore is lossless.
        var binMinimized by remember { mutableStateOf(false) }
        val binSavedW = (binWidthStored.takeIf { it > 0 }?.dp ?: if (compact) 168.dp else 204.dp)
            .coerceIn(140.dp, 340.dp).coerceAtMost(binMaxW)
        val binW = if (binMinimized) 64.dp else binSavedW
        val autoRightW = if (compact) 288.dp else if (deck == 0) 348.dp else if (state.settings.deckDockRight && deck != 0) 348.dp else 304.dp
        val rightMaxW = minOf(440.dp, (screenW * 0.62f).coerceAtLeast(240.dp))
        val rightW = (rightWidthStored.takeIf { it > 0 }?.dp ?: autoRightW)
            .coerceIn(240.dp, 440.dp).coerceAtMost(rightMaxW)
        val topBarH = if (compact) 38.dp else 42.dp
        val playBarH = if (compact) 38.dp else 46.dp
        val handleH = 16.dp
        // The deck switch row sits BELOW the timeline in landscape (the
        // preview-mode panel carries it in portrait only).
        val deckBarH = if (deckSwitchOn) (if (compact) 36.dp else 38.dp) else 0.dp
        // Media pool stays available on every deck (it used to vanish as
        // soon as Color/Audio was open) and on ordinary phone widths in
        // both orientations; the letterbox decision below still moves it
        // between overlay and column.
        val showBin = screenW >= if (compact) 560.dp else 600.dp
        // Right side wants a panel only for decks (Color/Audio scopes/
        // mixer, docked or not); it overlays the preview's right black
        // space and falls back to a layout column when too narrow (see
        // letterbox geometry below). The layer inspector (deck 0) is an
        // overlay card — see inspectorOverlay below — so selecting a layer
        // never shrinks the preview or narrows the timeline.
        // Color/Audio decks live ONLY below the timeline now: never dock
        // them into the right side of the preview (that hid their sections
        // and properties). The right side remains for layer inspection only.
        val showRight = false
        // Changeable deck layout: docked decks live in the right panel
        // (bottom stays the timeline); undocked decks keep the old
        // bottom-strip + scopes/mixer right panel.
        val rightDocked = false
        val inspectorOverlay = deck == 0 && state.selectedId != null && !state.addOpen
        // Reserve the preview first: fixed chrome + a minimum preview strip
        // come off the height before the timeline gets its share. The 16dp
        // resize handle is counted too — leaving it out used to shrink the
        // preview by exactly that strip on every compact phone.
        val timelineH: Dp = if (compact) {
            val previewMin = 132.dp
            val timelineMin = 92.dp
            val avail = screenH - topBarH - handleH - deckBarH
            val maxTimeline = avail - playBarH - previewMin
            val wanted = (state.settings.timelineHeightDp.takeIf { it >= 180 }?.dp ?: 220.dp) * 0.6f
            if (maxTimeline >= timelineMin) {
                wanted.coerceIn(timelineMin, maxTimeline)
            } else {
                // Below ~340dp tall both minimums cannot hold; split what is
                // left proportionally so neither preview nor timeline vanishes.
                (avail * 0.40f).coerceIn(64.dp, (avail - playBarH - 80.dp).coerceAtLeast(64.dp))
            }
        } else {
            val fixedH = topBarH + playBarH + deckBarH
            val timelineBudget = (screenH - fixedH - 160.dp).coerceAtLeast(96.dp)
            val wanted = (state.settings.timelineHeightDp.takeIf { it >= 180 }?.dp ?: 220.dp)
                .coerceIn(140.dp, minOf(timelineBudget, (screenH * 0.55f).coerceAtLeast(140.dp)))
            // A Color/Audio deck needs room for its sections+properties;
            // below the timeline it is the main work area, not a strip.
            if (deck != 0) maxOf(wanted, (screenH * 0.42f).coerceAtMost(timelineBudget)) else wanted
        }
        // --- Letterbox geometry -------------------------------------------------
        // The preview pane is the center column between the (fallback)
        // side columns: its height is what remains after the top bar,
        // transport bar, timeline handle and timeline (same in both
        // branches below), and its width is the screen width minus any
        // fallback column + handle. At fit view (canvasZoom 1, no pan —
        // the same nominal rect Preview draws into) the video is centered
        // in the pane with `sideBar` of black space on each side when the
        // pane is wider than the scene aspect allows. Side panels overlay
        // into that black space (card inset 8dp from the pane edge, 8dp
        // gap to the video); a side whose black space cannot fit its
        // minimum panel width (content min + 14dp resize handle + 16dp
        // insets) falls back to a layout column. Recompute after each
        // flip because a column on one side narrows the pane, and with
        // it the other side's black space. The inspector (deck 0) never
        // becomes a column: too little black space keeps its old
        // screen-edge card, but confined to the preview pane height.
        val handleW = 14.dp
        val sceneAspect = state.scene.width.coerceAtLeast(1).toFloat() /
            state.scene.height.coerceAtLeast(1).toFloat()
        val previewH = (screenH - topBarH - playBarH - handleH - timelineH).coerceAtLeast(0.dp)
        // Side panels span from the top bar down past the timeline (the PC
        // editor layout): they live in the preview's black side space and,
        // when tall enough, continue beside/below the preview over the
        // timeline area. They are drawn in the OUTER box after the timeline,
        // so nothing paints over them. Resizing their height never changes
        // the preview geometry - it only changes how far down they reach.
        val sidePanelH = (screenH - topBarH - deckBarH - 16.dp).coerceAtLeast(120.dp)
        val cardMinH = minOf(120.dp, sidePanelH)
        val binCardH = (binHeightStored.takeIf { it > 0 }?.dp ?: sidePanelH).coerceIn(cardMinH, sidePanelH)
        val rightCardH = (rightHeightStored.takeIf { it > 0 }?.dp ?: sidePanelH).coerceIn(cardMinH, sidePanelH)
        var binOverlay = showBin
        var rightDeckOverlay = showRight
        repeat(3) {
            val paneWNow = screenW -
                (if (showBin && !binOverlay) binW + handleW else 0.dp) -
                (if (showRight && !rightDeckOverlay) rightW + handleW else 0.dp)
            val barNow = (paneWNow - minOf(previewH * sceneAspect, paneWNow)) / 2f
            if (showBin && binOverlay && barNow < 140.dp + handleW + 16.dp) binOverlay = false
            if (showRight && rightDeckOverlay && barNow < 240.dp + handleW + 16.dp) rightDeckOverlay = false
        }
        val binColumn = showBin && !binOverlay
        val rightDeckColumn = showRight && !rightDeckOverlay
        val paneW = screenW -
            (if (binColumn) binW + handleW else 0.dp) -
            (if (rightDeckColumn) rightW + handleW else 0.dp)
        val videoW = minOf(previewH * sceneAspect, paneW)
        val sideBar = (paneW - videoW) / 2f
        val paneX = if (binColumn) binW + handleW else 0.dp
        val videoRightAbs = paneX + sideBar + videoW
        val fitsInspectorBlack = inspectorOverlay && sideBar >= 240.dp + 16.dp
        val textEdit = state.panel == EditorPanel.EditText &&
            state.selectedId?.let { state.scene.layer(it) }?.kind == "text"
        val textUi = remember { TextEditUi() }
        if (compact) {
            // CapCut-PC style: preview center, timeline bottom full-width.
            // The media bin / deck overlay into the preview's side black
            // space (or fall back to columns when it is too narrow) and
            // are only as tall as the preview pane; the inspector floats
            // over the preview (below), and the timeline gets full width.
            Column(Modifier.fillMaxSize()) {
                EditorTopBar(
                    state, onExit,
                    Modifier.fillMaxWidth().height(topBarH).enterFade().tutorialGuard(any = true),
                )
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    if (binColumn) {
                        LandscapeBin(state, addLibrary, binW) { binMinimized = !binMinimized }
                        if (!binMinimized) ColumnResizeHandle(
                            current = binW, min = 140.dp, max = binMaxW, growRight = true,
                            description = "Resize media pool", onResize = onBinResize, onReset = onBinReset,
                        )
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        LandscapePreviewPane(
                            state, Modifier.weight(1f).fillMaxWidth(),
                            // Side panels are drawn in the outer box (after the
                            // timeline) so they can extend down beside it.
                        )
                        LandscapePlayBar(state, playBarH)
                    }
                    if (rightDeckColumn && !state.addOpen) {
                        ColumnResizeHandle(
                            current = rightW, min = 240.dp, max = rightMaxW, growRight = false,
                            description = "Resize inspector", onResize = onRightResize, onReset = onRightReset,
                        )
                        Column(Modifier.width(rightW).fillMaxHeight().background(Am.Panel)) {
                            LandscapeRightPane(state, addLibrary, textEdit, textUi, deck, rightDocked)
                        }
                    }
                }
                TimelineResizeHandle(state, timelineH, (screenH * 0.62f).coerceAtLeast(320.dp))
                Box(Modifier.fillMaxWidth().height(timelineH).background(Am.TimelineBg).tutorialTarget("timeline")) {
                    TimelineDeckContent(state, Modifier.fillMaxSize(), showBar = false, rightDocked = rightDocked) {
                        // The inspector overlay is confined to the preview
                        // pane (above the transport bar and timeline), so
                        // no portrait panel covers the timeline: selection
                        // must never truncate/hide lane rows (see Timeline).
                        CompositionLocalProvider(LocalTimelineUncovered provides true) {
                            Timeline(state, Modifier.fillMaxSize())
                        }
                    }
                }
                LandscapeDeckBar(state, deckBarH)
            }
            // The add panel is taller than the compact preview row, so it
            // floats over the preview instead of being clipped inside the
            // short preview row.
            if (state.addOpen) {
                Box(
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = timelineH + handleH + deckBarH + 8.dp)
                        .width(minOf(440.dp, screenW * 0.62f)).height(AddPopupHeight),
                ) {
                    AddPopup(state, Modifier.fillMaxSize(), addLibrary)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                EditorTopBar(
                    state, onExit,
                    Modifier.fillMaxWidth().height(topBarH).enterFade().tutorialGuard(any = true),
                )
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    if (binColumn) {
                        LandscapeBin(state, addLibrary, binW) { binMinimized = !binMinimized }
                        if (!binMinimized) ColumnResizeHandle(
                            current = binW, min = 140.dp, max = binMaxW, growRight = true,
                            description = "Resize media pool", onResize = onBinResize, onReset = onBinReset,
                        )
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        LandscapePreviewPane(
                            state, Modifier.weight(1f).fillMaxWidth(),
                            // Side panels are drawn in the outer box (after the
                            // timeline) so they can extend down beside it.
                        )
                        LandscapePlayBar(state, playBarH)
                        TimelineResizeHandle(state, timelineH, (screenH * 0.62f).coerceAtLeast(320.dp))
                        Box(Modifier.fillMaxWidth().height(timelineH).background(Am.TimelineBg).tutorialTarget("timeline")) {
                            TimelineDeckContent(state, Modifier.fillMaxSize(), showBar = false, rightDocked = rightDocked) {
                                CompositionLocalProvider(LocalTimelineUncovered provides true) {
                                    Timeline(state, Modifier.fillMaxSize())
                                }
                            }
                        }
                        LandscapeDeckBar(state, deckBarH)
                    }
                    if (rightDeckColumn) {
                        ColumnResizeHandle(
                            current = rightW, min = 240.dp, max = rightMaxW, growRight = false,
                            description = "Resize inspector", onResize = onRightResize, onReset = onRightReset,
                        )
                        Column(Modifier.width(rightW).fillMaxHeight().background(Am.Panel)) {
                            LandscapeRightPane(state, addLibrary, textEdit, textUi, deck, rightDocked)
                        }
                    }
                }
            }
            // Same floating add panel as compact: the inspector card is gone
            // from the row, so AddPopup must not live in a layout column.
            if (state.addOpen) {
                Box(
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = timelineH + handleH + deckBarH + 8.dp)
                        .width(minOf(440.dp, screenW * 0.62f)).height(AddPopupHeight),
                ) {
                    AddPopup(state, Modifier.fillMaxSize(), addLibrary)
                }
            }
        }
        // Media pool / Color-Audio deck overlay cards, drawn in the OUTER
        // box AFTER the timeline so they can reach down past the preview
        // (the PC-editor layout). Width and height are both resizable; the
        // preview's geometry was computed above and is never changed here.
        if (binOverlay) {
            // Minimized: the whole card collapses to the header strip (no
            // resize handles), so it really gets out of the preview's way.
            val binCardW = if (binMinimized) binW else binW + handleW
            val binCardHShown = if (binMinimized) 46.dp else binCardH
            Box(
                Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = topBarH + 8.dp)
                    .width(binCardW).height(binCardHShown)
                    .clip(RoundedCornerShape(12.dp)).background(Am.Panel)
                    .pointerInput(Unit) {},
            ) {
                LandscapeBinOverlay(
                    state, addLibrary, binCardW, binCardHShown, sidePanelH,
                    minOf(binMaxW, sideBar - handleW - 16.dp),
                    onBinResize, onBinReset, onBinHeightResize, onBinHeightReset,
                    onMinimize = { binMinimized = !binMinimized },
                    minimized = binMinimized,
                )
            }
        }
        if (rightDeckOverlay && !state.addOpen) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(end = 8.dp, top = topBarH + 8.dp)
                    .width(rightW + handleW).height(rightCardH)
                    .clip(RoundedCornerShape(12.dp)).background(Am.Panel)
                    .pointerInput(Unit) {},
            ) {
                LandscapeRightOverlay(
                    state, addLibrary, textEdit, textUi, deck, rightDocked,
                    rightW + handleW, rightCardH, sidePanelH,
                    minOf(rightMaxW, sideBar - handleW - 16.dp),
                    onRightResize, onRightReset, onRightHeightResize, onRightHeightReset,
                )
            }
        }
        // Layer inspector as a floating card in the preview's right black
        // space (all landscape widths, compact and non-compact): it never
        // takes layout width, so selecting a layer cannot shrink the
        // preview or narrow/shift the timeline. The card is anchored to
        // the video's right edge and confined to the preview pane's
        // height (top bar to transport bar), so it never covers the
        // transport buttons below the preview; with too little black
        // space it falls back to the old screen-edge card, still confined
        // to the preview pane. The rest of the canvas stays tappable for
        // selecting/dragging layers. Dismiss via the close button
        // (deselects), tapping the selected timeline row again, or
        // selecting another layer (card follows). Docked Color/Audio
        // decks are unaffected (deck != 0, so this never shows then).
        if (inspectorOverlay) {
            val inspectorCardW = if (fitsInspectorBlack) minOf(rightW, sideBar - 16.dp) else rightW
            val inspectorLeft = if (fitsInspectorBlack) videoRightAbs + 8.dp else screenW - 8.dp - inspectorCardW
            // The inspector card can be dragged by its header and locked in
            // place; the lock is persisted so a pocket tap cannot move it.
            var dragX by remember { mutableFloatStateOf(0f) }
            var dragY by remember { mutableFloatStateOf(0f) }
            var locked by remember { mutableStateOf(prefs.getBoolean("inspectorLocked", false)) }
            val density = LocalDensity.current
            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(start = inspectorLeft, top = topBarH + 8.dp)
                    .offset(x = dragX.dp, y = dragY.dp)
                    .width(inspectorCardW)
                    .height(rightCardH)
                    .clip(RoundedCornerShape(12.dp)).background(Am.Panel)
                    .pointerInput(Unit) {}.tutorialTarget("side_panel"),
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        ColumnResizeHandle(
                            current = inspectorCardW, min = 240.dp,
                            max = if (fitsInspectorBlack) minOf(rightMaxW, sideBar - 16.dp) else rightMaxW,
                            growRight = false,
                            description = "Resize inspector", onResize = onRightResize, onReset = onRightReset,
                        )
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            Row(
                                Modifier.fillMaxWidth().height(32.dp).padding(start = 10.dp, end = 4.dp)
                                    .then(if (locked) Modifier else Modifier.pointerInput(inspectorLeft, inspectorCardW, rightCardH) {
                                        detectDragGestures { change, drag ->
                                            val dx = with(density) { drag.x.toDp().value }
                                            val dy = with(density) { drag.y.toDp().value }
                                            val minX = -inspectorLeft.value
                                            val maxX = screenW.value - inspectorLeft.value - inspectorCardW.value
                                            val maxY = (screenH - topBarH - 16.dp - rightCardH).value
                                            dragX = (dragX + dx).coerceIn(minX, maxOf(minX, maxX))
                                            dragY = (dragY + dy).coerceIn(0f, maxOf(0f, maxY))
                                            change.consume()
                                        }
                                    }),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Inspector", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.weight(1f))
                                Box(
                                    Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))
                                        .background(if (locked) Am.Accent.copy(alpha = 0.18f) else Am.Card)
                                        .clickable { locked = !locked; prefs.edit().putBoolean("inspectorLocked", locked).apply() },
                                    Alignment.Center,
                                ) {
                                    Icon(
                                        ExportIcons.Lock, stringResource(if (locked) R.string.palette_locked else R.string.palette_lock),
                                        Modifier.size(14.dp), tint = if (locked) Am.Accent else Am.HomeInk,
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                                        .clickable { state.selectedId = null },
                                    Alignment.Center,
                                ) {
                                    Icon(ChromeIcons.CloseThick, stringResource(R.string.action_close), Modifier.size(15.dp), tint = Am.HomeInk)
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                LandscapeInspector(state, addLibrary, textEdit, textUi)
                            }
                        }
                    }
                    RowResizeHandle(
                        current = rightCardH, min = cardMinH, max = sidePanelH, growDown = true,
                        description = "Resize inspector height",
                        onResize = onRightHeightResize, onReset = onRightHeightReset,
                    )
                }
            }
        }
    }
}

@Composable
private fun LandscapeBin(state: EditorState, addLibrary: AddLibrary, width: Dp, onMinimize: () -> Unit) {
    // 0 Media, 1 Shapes, 2 Audio. Text is a direct quick-add tile (like the
    // phone FAB QuickBar), not a page. Each page is a lazy grid that scrolls
    // inside this fixed-width column, so the bin never squeezes the preview:
    // width stays `width` and the page only takes the column's own height.
    var tab by remember { mutableIntStateOf(0) }
    // 64dp is the minimized strip (resizable columns never go below 140dp).
    val minimized = width <= 64.dp
    Column(Modifier.width(width).fillMaxHeight().background(Am.Panel)) {
        Row(
            Modifier.fillMaxWidth().height(38.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(IconMediaGrid, "Media pool", Modifier.size(18.dp), tint = Am.Accent)
            if (!minimized) {
                Spacer(Modifier.width(6.dp))
                Text("Media Pool", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            } else Spacer(Modifier.weight(1f))
            // Minimize / restore, like a Windows window.
            Box(
                Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(Am.Card)
                    .clickable(onClick = onMinimize),
                Alignment.Center,
            ) {
                Text(if (minimized) "□" else "—", color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (minimized) return@Column
        // Four tabs in a narrow overlay can't keep their labels: below
        // ~190dp the row goes icon-only so every button stays fully
        // visible (no clipped or ellipsized half-tabs).
        val narrowTabs = width < 190.dp
        Row(
            Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LandscapeBinTab(IconMediaGrid, stringResource(R.string.add_tab_media).takeUnless { narrowTabs }, tab == 0, Modifier.weight(1f).fillMaxHeight()) { tab = 0 }
            LandscapeBinTab(IconShapes, stringResource(R.string.add_tab_shape).takeUnless { narrowTabs }, tab == 1, Modifier.weight(1f).fillMaxHeight()) { tab = 1 }
            LandscapeBinTab(IconMusicNote, stringResource(R.string.add_tab_audio).takeUnless { narrowTabs }, tab == 2, Modifier.weight(1f).fillMaxHeight()) { tab = 2 }
            LandscapeBinTab(IconTextTitle, stringResource(R.string.add_quick_text).takeUnless { narrowTabs }, false, Modifier.weight(1f).fillMaxHeight()) { state.addText() }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                1 -> LandscapeShapes(state, Modifier.fillMaxSize())
                // Side-library mode lays both tabs out as vertical grids in
                // the narrow column (the phone popup uses horizontal grids).
                2 -> CompositionLocalProvider(LocalSideLibrary provides true) {
                    AudioTab(state, Modifier.fillMaxSize(), addLibrary)
                }
                else -> CompositionLocalProvider(LocalSideLibrary provides true) {
                    MediaTab(state, Modifier.fillMaxSize(), addLibrary)
                }
            }
        }
    }
}

@Composable
private fun LandscapeBinTab(icon: ImageVector, label: String?, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = if (active) Am.Accent else Am.HomeMid
    Column(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(if (active) Am.Accent.copy(alpha = 0.16f) else Am.Card)
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, label, Modifier.size(18.dp), tint = tint)
        if (label != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                label, color = tint, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Shapes quick-add grid: same add action as the phone FAB shape pages (`state.addShape(def)`). */
@Composable
private fun LandscapeShapes(state: EditorState, modifier: Modifier = Modifier) {
    LazyVerticalGrid(
        GridCells.Adaptive(72.dp), modifier,
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(ShapeCatalog.all) { _, def ->
            Column(
                Modifier.clip(RoundedCornerShape(8.dp)).background(Am.Card)
                    .clickable { state.addShape(def) }
                    .padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ShapeThumbnail(def, state.engine, Modifier.size(40.dp))
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(def.title), color = Am.HomeInk, fontSize = 10.sp, lineHeight = 12.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().height(24.dp),
                )
            }
        }
    }
}

@Composable
private fun LandscapePreviewPane(
    state: EditorState,
    modifier: Modifier = Modifier,
    leftPanelWidth: Dp? = null,
    rightPanelWidth: Dp? = null,
    leftPanelHeight: Dp? = null,
    rightPanelHeight: Dp? = null,
    leftPanel: (@Composable (totalWidth: Dp, totalHeight: Dp) -> Unit)? = null,
    rightPanel: (@Composable (totalWidth: Dp, totalHeight: Dp) -> Unit)? = null,
) {
    // The nominal fit rect (canvasZoom 1, no pan) decides where the side
    // black space is: videoW is the scene-aspect width that fits this
    // pane's height, clamped to the pane width; sideBar is the black
    // strip on each side. Overlay panels are cards inset 8dp from the
    // pane edge and 8dp from the video, only as tall as this pane, so
    // they sit between the black space and never reach the transport
    // bar below the preview. Their desired widths (persisted content
    // width + resize handle) are clamped to the strip, mirroring the
    // caller's overlay/fallback decision for this pane.
    BoxWithConstraints(modifier.tutorialTarget("preview")) {
        val sceneW = state.scene.width.coerceAtLeast(1)
        val sceneH = state.scene.height.coerceAtLeast(1)
        val videoW = minOf(maxHeight * (sceneW.toFloat() / sceneH), maxWidth)
        val sideBar = (maxWidth - videoW) / 2f
        Preview(state, Modifier.fillMaxSize())
        (state.drawing as? PointMode)?.let { PointOverlay(state, it, Modifier.fillMaxSize()) }
        if (state.sculptOpen && state.sculptSession != null) {
            app.absentmotion.ui.editor.panels.MotionSculptOverlay(state, Modifier.fillMaxSize())
        }
        leftPanel?.let { slot ->
            val w = minOf(leftPanelWidth ?: 0.dp, (sideBar - 16.dp).coerceAtLeast(0.dp))
            val h = minOf(leftPanelHeight ?: (maxHeight - 16.dp), (maxHeight - 16.dp)).coerceAtLeast(0.dp)
            if (w > 0.dp) {
                Box(
                    Modifier.align(Alignment.TopStart)
                        .padding(start = 8.dp, top = 8.dp)
                        .width(w).height(h)
                        .clip(RoundedCornerShape(12.dp)).background(Am.Panel)
                        .pointerInput(Unit) {},
                ) { slot(w, h) }
            }
        }
        rightPanel?.let { slot ->
            val w = minOf(rightPanelWidth ?: 0.dp, (sideBar - 16.dp).coerceAtLeast(0.dp))
            val h = minOf(rightPanelHeight ?: (maxHeight - 16.dp), (maxHeight - 16.dp)).coerceAtLeast(0.dp)
            if (w > 0.dp) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(end = 8.dp, top = 8.dp)
                        .width(w).height(h)
                        .clip(RoundedCornerShape(12.dp)).background(Am.Panel)
                        .pointerInput(Unit) {},
                ) { slot(w, h) }
            }
        }
        Presence(state.previewPanelOpen) {
            // No deck switch here in landscape: it lives below the timeline.
            PreviewModePanel(
                state,
                Modifier.align(Alignment.CenterEnd).presence(slideX = 0.4f).tutorialGuard(any = true),
            )
        }
        AnimateButton(state, Modifier.align(Alignment.BottomEnd))
        if (state.settings.transitionInPreview) {
            TransitionButton(state, Modifier.align(Alignment.BottomStart).padding(12.dp).tutorialTarget("transition"))
        }
        HistoryNotes(state, Modifier.align(Alignment.BottomCenter))
    }
}

/** Media bin overlay card content: bin (persisted width) + its resize
 *  handle on the video side, so the card total is content + 14dp. */
@Composable
private fun LandscapeBinOverlay(
    state: EditorState,
    addLibrary: AddLibrary,
    totalWidth: Dp,
    totalHeight: Dp,
    maxHeight: Dp,
    maxContentWidth: Dp,
    onResize: (Dp) -> Unit,
    onReset: () -> Unit,
    onHeightResize: (Dp) -> Unit,
    onHeightReset: () -> Unit,
    onMinimize: () -> Unit,
    minimized: Boolean = false,
) {
    if (minimized) {
        LandscapeBin(state, addLibrary, totalWidth, onMinimize)
        return
    }
    val contentW = (totalWidth - 14.dp).coerceAtLeast(0.dp)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LandscapeBin(state, addLibrary, contentW, onMinimize)
            ColumnResizeHandle(
                current = contentW, min = 140.dp, max = maxContentWidth, growRight = true,
                description = "Resize media pool", onResize = onResize, onReset = onReset,
            )
        }
        RowResizeHandle(
            current = totalHeight, min = minOf(120.dp, maxHeight), max = maxHeight, growDown = true,
            description = "Resize media pool height", onResize = onHeightResize, onReset = onHeightReset,
        )
    }
}

/** Deck (Color/Audio) overlay card content: resize handle on the video
 *  side + deck pane, so the card total is content + 14dp. */
@Composable
private fun LandscapeRightOverlay(
    state: EditorState,
    addLibrary: AddLibrary,
    textEdit: Boolean,
    textUi: TextEditUi,
    deck: Int,
    rightDocked: Boolean,
    totalWidth: Dp,
    totalHeight: Dp,
    maxHeight: Dp,
    maxContentWidth: Dp,
    onResize: (Dp) -> Unit,
    onReset: () -> Unit,
    onHeightResize: (Dp) -> Unit,
    onHeightReset: () -> Unit,
) {
    val contentW = (totalWidth - 14.dp).coerceAtLeast(0.dp)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            ColumnResizeHandle(
                current = contentW, min = 240.dp, max = maxContentWidth, growRight = false,
                description = "Resize inspector", onResize = onResize, onReset = onReset,
            )
            Column(Modifier.width(contentW).fillMaxHeight()) {
                LandscapeRightPane(state, addLibrary, textEdit, textUi, deck, rightDocked)
            }
        }
        RowResizeHandle(
            current = totalHeight, min = minOf(120.dp, maxHeight), max = maxHeight, growDown = true,
            description = "Resize inspector height", onResize = onHeightResize, onReset = onHeightReset,
        )
    }
}

/**
 * Deck switch row below the timeline in landscape (the layout earlier
 * versions had). Portrait keeps the switch inside the preview-mode panel
 * instead, so this is landscape-only. Open Color/Audio decks carry their
 * own close button (TimelineDeckContent runs showBar=false here).
 */
@Composable
private fun LandscapeDeckBar(state: EditorState, height: Dp) {
    if (height <= 0.dp) return
    Row(
        Modifier.fillMaxWidth().height(height).background(Am.TimelineBg),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TimelineDeckBar(state)
    }
}

@Composable
private fun LandscapePlayBar(state: EditorState, height: Dp) {
    Box(Modifier.fillMaxWidth().height(height).background(Am.TimelineBg).tutorialTarget("playbar")) {
        PlayBar(state, Modifier.fillMaxSize().tutorialGuard(any = true))
        LevelMeter(state, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.1.dp))
    }
}

@Composable
private fun LandscapeRightPane(
    state: EditorState,
    addLibrary: AddLibrary,
    textEdit: Boolean,
    textUi: TextEditUi,
    deck: Int,
    rightDocked: Boolean,
) {
    when (deck) {
        // The full deck (sections + properties), not just scopes/mixer:
        // the deck is the reason the user opened Color/Audio in landscape.
        // dockedRight only changes the deck's own layout, never what it shows.
        1 -> ColorDeck(state, Modifier.fillMaxSize(), dockedRight = rightDocked)
        2 -> AudioDeck(state, Modifier.fillMaxSize(), dockedRight = rightDocked)
        else -> LandscapeInspector(state, addLibrary, textEdit, textUi)
    }
}

@Composable
private fun LandscapeInspector(state: EditorState, addLibrary: AddLibrary, textEdit: Boolean, textUi: TextEditUi) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalSideHeight provides maxHeight) {
            if (textEdit) {
                // imePadding lives HERE, not on the editor root: the keyboard
                // shrinks only this pane, never the preview.
                Box(Modifier.fillMaxSize().imePadding()) {
                    TextEditor(state, textUi, embedded = true)
                }
            } else {
                LowerPanels(state, addLibrary, top = true)
            }
        }
    }
}

