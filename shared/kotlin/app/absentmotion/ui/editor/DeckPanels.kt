package app.absentmotion.ui.editor

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.absentmotion.R
import app.absentmotion.audio.AudioFx
import app.absentmotion.audio.AudioFxJson
import app.absentmotion.audio.AudioPresets
import app.absentmotion.audio.FxKind
import app.absentmotion.audio.GainRef
import app.absentmotion.audio.MAX_GAIN
import app.absentmotion.audio.STEREO_LEVEL_MAX
import app.absentmotion.audio.StereoInvertRef
import app.absentmotion.audio.StereoLeftLevelRef
import app.absentmotion.audio.StereoLeftPanRef
import app.absentmotion.audio.StereoRightLevelRef
import app.absentmotion.audio.StereoRightPanRef
import app.absentmotion.audio.VoicePresets
import app.absentmotion.audio.at
import app.absentmotion.audio.audioEffects
import app.absentmotion.audio.audioFxNumber
import app.absentmotion.audio.audioFxRef
import app.absentmotion.audio.fits
import app.absentmotion.audio.gain
import app.absentmotion.audio.keyed
import app.absentmotion.audio.moveAudioEffect
import app.absentmotion.audio.stereoMix
import app.absentmotion.audio.updateAudioEffect
import app.absentmotion.audio.withAudioEffects
import app.absentmotion.audio.withVoicePreset
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.KeyTarget
import app.absentmotion.editor.bookmarkTransients
import app.absentmotion.editor.openEasing
import app.absentmotion.editor.duckMusicUnderDialogue
import app.absentmotion.editor.setGain
import app.absentmotion.editor.split
import app.absentmotion.editor.toggleKeyframe
import app.absentmotion.editor.trimEnd
import app.absentmotion.editor.trimStart
import app.absentmotion.editor.withGainFades
import app.absentmotion.editor.startTracking
import app.absentmotion.editor.startStabilize
import app.absentmotion.editor.maskBrush
import app.absentmotion.editor.cutBrushMask
import app.absentmotion.library.openableUri
import app.absentmotion.media.openGrabber
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.addEffect
import app.absentmotion.model.effectProperty
import app.absentmotion.model.effects
import app.absentmotion.model.PropRef
import app.absentmotion.model.formatFloats
import app.absentmotion.model.moveEffect
import app.absentmotion.model.removeEffect
import app.absentmotion.model.valueAt
import app.absentmotion.model.withEffect
import app.absentmotion.model.withEffectProperty
import app.absentmotion.model.withEffectPropertyManual
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Bottom timeline deck switcher: Layers (the timeline) / Color / Audio.
 * Only the active deck is composed, so switching decks never builds the
 * other panels. In portrait the bar floats at the deck's top-right,
 * below the preview, and follows timeline resizes because it lives
 * inside the deck box. In landscape it is hosted on the preview instead
 * (LandscapePreviewPane, top-right of the video) — TimelineDeckContent
 * is called with showBar=false there, so it never shows twice.
 * Disable it in Settings (timelineDeckSwitch) to get the classic timeline.
 */
@Composable
internal fun TimelineDeckContent(
    state: EditorState,
    modifier: Modifier = Modifier,
    showBar: Boolean = true,
    rightDocked: Boolean = false,
    layers: @Composable () -> Unit,
) {
    if (!state.settings.timelineDeckSwitch) {
        layers()
        return
    }
    Box(modifier.background(Am.TimelineBg)) {
        // When the deck is docked into the landscape right panel (see
        // LandscapeEditorBody), this bottom area always shows the timeline
        // itself, so grading/mixing never covers the tracks up.
        when {
            rightDocked -> layers()
            // The floating bar row (below) carries the close affordance when
            // shown; when the host hides the bar (landscape bottom deck) the
            // deck itself shows its own close button instead.
            state.timelineDeck == 1 -> ColorDeck(state, Modifier.fillMaxSize(), showClose = !showBar)
            state.timelineDeck == 2 -> AudioDeck(state, Modifier.fillMaxSize(), showClose = !showBar)
            else -> layers()
        }
        if (showBar && !rightDocked) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DeckCloseButton(state, Modifier.size(38.dp))
                Spacer(Modifier.width(6.dp))
                TimelineDeckBar(state)
            }
        }
    }
}

@Composable
internal fun TimelineDeckBar(state: EditorState, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val labels = listOf(R.string.deck_layers, R.string.deck_color, R.string.deck_audio)
    val icons = listOf(IconLayers, IconWheel, IconAudioWave)
    val deck = state.timelineDeck.coerceIn(0, 2)
    Box(modifier) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                .border(1.dp, Am.FieldHi.copy(alpha = 0.35f), RoundedCornerShape(50))
                .clickable { open = true }.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icons[deck], null, Modifier.size(20.dp), tint = Am.Accent)
            Spacer(Modifier.width(7.dp))
            Text(stringResource(labels[deck]), color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, softWrap = false)
            Spacer(Modifier.width(4.dp))
            Icon(IconExpandMore, null, Modifier.size(18.dp), tint = Am.HomeMid)
        }
        DropdownMenu(open, { open = false }, containerColor = Am.Card) {
            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Am.HomeInk) {
                labels.forEachIndexed { index, res ->
                    DropdownMenuItem(
                        text = { Text(stringResource(res), color = Am.HomeInk) },
                        leadingIcon = {
                            Icon(
                                icons[index], null, Modifier.size(18.dp),
                                tint = if (index == deck) Am.Accent else Am.HomeMid,
                            )
                        },
                        onClick = { state.timelineDeck = index; open = false },
                    )
                }
            }
        }
    }
}

/**
 * Deck close (×) affordance: every deck host shows one — the floating bar
 * row in bottom/wide hosts, the deck header when the bar is hidden
 * (landscape bottom) and next to the undock button when right-docked.
 * Lucide-style close cross drawn directly (two round strokes) at 22dp in a
 * ≥36dp tappable chip, so it always renders with no vector asset lookup;
 * closes the deck back to Layers (and undocks, so reopening the deck returns
 * it to the bottom strip).
 */
@Composable
internal fun DeckCloseButton(state: EditorState, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(Am.Card)
            .border(1.dp, Am.FieldHi.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .clickable {
                state.timelineDeck = 0
                state.settings.deckDockRight = false
            },
        Alignment.Center,
    ) {
        // Drawn directly (two round strokes) instead of a vector glyph: the
        // close x must always render, costs nothing per frame, and carries
        // the Lucide "x" shape (straight 45-degree cross, round caps).
        androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
            val inset = 5.5.dp.toPx()
            val stroke = 2.dp.toPx()
            drawLine(Am.HomeInk, androidx.compose.ui.geometry.Offset(inset, inset), androidx.compose.ui.geometry.Offset(size.width - inset, size.height - inset), stroke, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(Am.HomeInk, androidx.compose.ui.geometry.Offset(size.width - inset, inset), androidx.compose.ui.geometry.Offset(inset, size.height - inset), stroke, androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

// ------------------------------------------------------------------ Color

private val ColorNodePanels = mapOf(
    "absent.colorwheels" to (0 to "WHEELS"),
    "absent.levels" to (1 to "LEVELS"),
    "absent.channelmixer" to (2 to "MIXER"),
    "absent.exposure" to (3 to "HDR"),
    "absent.qualifier" to (4 to "KEY"),
    "absent.chromakey" to (4 to "KEY"),
    "absent.curves" to (5 to "CURVES"),
    "absent.colorwarper" to (6 to "WARP"),
    "absent.colormanage" to (7 to "SPACE"),
    "absent.cameralog" to (7 to "SPACE"),
    "absent.filmlook" to (8 to "FILM"),
    "absent.motionfx" to (8 to "FILM"),
    "absent.lutapply" to (11 to "LUT"),
    "absent.masterwheels" to (12 to "MASTER"),
    "absent.creativelooks" to (12 to "LOOKS"),
)

@Composable
private fun FilmstripThumb(state: EditorState, item: Layer, index: Int, selected: Boolean) {
    val context = LocalContext.current
    val fill = item.mediaFill
    var bmp by remember(item.id, fill?.uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id, fill?.uri) {
        val f = fill ?: return@LaunchedEffect
        bmp = withContext(Dispatchers.IO) {
            runCatching { grabFrameBitmap(context, f.uri, 0) }.getOrNull()
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(width = 62.dp, height = 38.dp).clip(RoundedCornerShape(10.dp))
                .background(Am.PanelInset)
                .border(if (selected) 2.dp else 1.dp, if (selected) Am.Accent else Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                .clickable { state.selectedId = item.id },
            Alignment.Center,
        ) {
            val b = bmp
            if (b != null) {
                androidx.compose.foundation.Image(
                    b.asImageBitmap(), null, Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                )
            } else {
                Icon(IconFilm, null, Modifier.size(20.dp), tint = Am.HomeMid.copy(alpha = 0.7f))
            }
            Box(
                Modifier.align(Alignment.TopStart).padding(3.dp).clip(RoundedCornerShape(4.dp))
                    .background(if (selected) Am.Accent else Am.HomeBg.copy(alpha = 0.75f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                Alignment.Center,
            ) {
                Text(
                    "V${index + 1}", color = if (selected) Am.OnAccent else Am.HomeInk,
                    fontSize = 8.sp, fontWeight = FontWeight.Bold,
                )
            }
            if (selected) {
                Box(Modifier.fillMaxSize().border(2.dp, Am.Accent, RoundedCornerShape(10.dp)))
            }
        }
        Text(
            item.label.ifBlank { item.kind },
            color = if (selected) Am.Accent else Am.HomeMid,
            fontSize = 9.sp, maxLines = 1, softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.width(66.dp).padding(top = 2.dp),
        )
    }
}

@Composable
internal fun ColorDeck(state: EditorState, modifier: Modifier = Modifier, dockedRight: Boolean = false, showClose: Boolean = true) {
    var panel by remember { mutableStateOf(0) }
    val layer = state.selectedLayer
    val tabs = listOf(
        Triple(IconWheel, "WHEELS", 0),
        Triple(IconLevels, "LEVELS", 1),
        Triple(IconMixer, "MIXER", 2),
        Triple(IconSun, "HDR", 3),
        Triple(IconQualifier, "KEY", 4),
        Triple(IconCurve, "CURVES", 5),
        Triple(IconWarp, "WARP", 6),
        Triple(IconSwapHoriz, "SPACE", 7),
        Triple(IconFilm, "FILM", 8),
        Triple(IconScopes, "SCOPES", 9),
        Triple(IconNodes, "NODES", 10),
        Triple(IconLut, "LUT", 11),
        Triple(IconPalette, "LOOKS", 12),
        Triple(IconMatch, "MATCH", 13),
        Triple(IconMaskWindow, "MASK", 14),
    )
    // AE-style layout: a persistent tool rail on the left keeps every tool
    // one tap away at full size on wide panels, and the selected tool's
    // controls fill the remaining panel (scrolling only inside the panel
    // when needed). On narrow panels (phone portrait, right-docked
    // landscape) the rail becomes a horizontal tab strip above the panel
    // so the controls keep the full deck width instead of being squeezed
    // beside a 76dp rail. On short decks (compact landscape bottom deck)
    // the whole right column scrolls as one so nothing sits below the fold.
    BoxWithConstraints(modifier) {
        val narrowTabs = maxWidth < 500.dp
        val compactH = maxHeight < 220.dp
        // Reserve room for the floating deck bar (+ its close button) only
        // when the host actually shows it (showClose == false); the deck's
        // own header close needs no reservation.
        val endPad = if (dockedRight || narrowTabs || showClose) 0.dp else 168.dp
        val headerEndPad = if (dockedRight || showClose) 0.dp else 168.dp
        val filmstripRow: @Composable () -> Unit = {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(end = endPad),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.scene.layers.forEachIndexed { layerIndex, item ->
                    FilmstripThumb(state, item, layerIndex, selected = item.id == layer?.id)
                }
            }
        }
        val nodeStrip: @Composable (Layer) -> Unit = { lyr ->
            val nodes = lyr.effects.mapIndexedNotNull { effectIndex, effect ->
                ColorNodePanels[effect["id"]]?.let { (panelIndex, label) -> Triple(effectIndex, panelIndex, label) }
            }
            if (nodes.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp, end = endPad),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(Am.PanelInset)
                            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(IconNodes, null, Modifier.size(16.dp), tint = Am.Accent)
                        Spacer(Modifier.width(5.dp))
                        Text("NODES", color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                    nodes.forEachIndexed { nodePos, (effectIndex, panelIndex, label) ->
                        if (nodePos > 0) Icon(IconChevronRight, null, Modifier.size(14.dp), tint = Am.HomeMid.copy(alpha = 0.7f))
                        val on = panel == panelIndex
                        Row(
                            Modifier.clip(RoundedCornerShape(10.dp)).background(if (on) Am.Accent else Am.Card)
                                .border(1.dp, if (on) Am.Accent else Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.clickable { panel = panelIndex }.padding(start = 9.dp, top = 6.dp, bottom = 6.dp),
                                Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(deckPanelIcon(panelIndex), null, Modifier.size(16.dp), tint = if (on) Am.OnAccent else Am.Accent)
                                    Spacer(Modifier.width(5.dp))
                                    Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                                }
                            }
                            Box(
                                Modifier.padding(start = 2.dp).size(36.dp).clip(RoundedCornerShape(8.dp))
                                    .background(if (on) Am.OnAccent.copy(alpha = 0.2f) else Am.PanelInset)
                                    .clickable {
                                        state.editSelected { current ->
                                            if (current.id == lyr.id) current.removeEffect(effectIndex) else current
                                        }
                                    },
                                Alignment.Center,
                            ) { Icon(IconCloseMark, "Remove node", Modifier.size(20.dp), tint = if (on) Am.OnAccent else Am.HomeMid) }
                            Spacer(Modifier.width(3.dp))
                        }
                    }
                }
            }
        }
        val panelContent: @Composable (Layer) -> Unit = { lyr ->
            when (panel) {
                0 -> WheelsPanel(state, lyr)
                1 -> LevelsPanel(state, lyr)
                2 -> MixerPanel(state, lyr)
                3 -> HdrPanel(state, lyr)
                4 -> QualifierPanel(state, lyr)
                5 -> CurvesPanel(state, lyr)
                6 -> WarperPanel(state, lyr)
                7 -> SpacePanel(state, lyr)
                8 -> FilmPanel(state, lyr)
                9 -> ScopesPanel(state, lyr)
                10 -> NodeGraphPanel(state, lyr, onJump = { panel = it })
                11 -> LutPanel(state, lyr)
                12 -> CreatorPanel(state, lyr)
                13 -> MatchPanel(state, lyr)
                14 -> MaskPanel(state, lyr)
                else -> LutPanel(state, lyr)
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (narrowTabs) {
                Row(
                    Modifier.fillMaxWidth().padding(end = headerEndPad),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(IconColorDrop, null, Modifier.size(24.dp), tint = Am.Accent)
                    Spacer(Modifier.width(8.dp))
                    Text("COLOR", color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    Spacer(Modifier.weight(1f))
                    if (dockedRight) {
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp)).background(Am.Card)
                                .clickable { state.settings.deckDockRight = false }.padding(8.dp),
                            Alignment.Center,
                        ) {
                            Icon(IconDockBottom, "Undock deck to bottom", Modifier.size(20.dp), tint = Am.HomeInk)
                        }
                    }
                    if (dockedRight || showClose) {
                        DeckCloseButton(state, Modifier.padding(start = 8.dp).size(38.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    tabs.forEach { (icon, name, index) ->
                        val on = panel == index
                        Column(
                            Modifier.width(62.dp).clip(RoundedCornerShape(12.dp))
                                .background(if (on) Am.Accent else Am.Card)
                                .border(1.dp, if (on) Am.Accent else Am.HomeLine.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .clickable { panel = index }.padding(vertical = 7.dp, horizontal = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(icon, null, Modifier.size(22.dp), tint = if (on) Am.OnAccent else Am.HomeInk)
                            Spacer(Modifier.height(3.dp))
                            Text(
                                name, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 9.sp,
                                fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Am.HomeLine.copy(alpha = 0.5f)))
                Spacer(Modifier.height(8.dp))
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (!narrowTabs) {
                    Column(
                        Modifier.width(80.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                                .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(14.dp)).padding(vertical = 8.dp),
                            Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(IconColorDrop, null, Modifier.size(22.dp), tint = Am.Accent)
                                Spacer(Modifier.height(2.dp))
                                Text("COLOR", color = Am.HomeMid, fontSize = 9.sp, fontWeight = FontWeight.Bold, softWrap = false)
                            }
                        }
                        if (dockedRight) {
                            Box(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.Card)
                                    .clickable { state.settings.deckDockRight = false }.padding(vertical = 8.dp),
                                Alignment.Center,
                            ) {
                                Icon(IconDockBottom, "Undock deck to bottom", Modifier.size(20.dp), tint = Am.HomeInk)
                            }
                        }
                        if (dockedRight || showClose) {
                            DeckCloseButton(state, Modifier.fillMaxWidth().height(38.dp))
                        }
                        tabs.forEach { (icon, name, index) ->
                            val on = panel == index
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                    .background(if (on) Am.Accent else Am.Card)
                                    .border(1.dp, if (on) Am.Accent else Am.HomeLine.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                    .clickable { panel = index }.padding(vertical = 8.dp, horizontal = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(icon, null, Modifier.size(22.dp), tint = if (on) Am.OnAccent else Am.HomeInk)
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        name, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Am.HomeLine.copy(alpha = 0.5f)))
                    Spacer(Modifier.width(10.dp))
                }
                if (compactH) {
                    Column(
                        Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    ) {
                        filmstripRow()
                        if (layer == null) {
                            Text(
                                stringResource(R.string.deck_select_layer), color = Am.HomeMid, fontSize = 13.sp,
                                softWrap = true, modifier = Modifier.padding(top = 16.dp),
                            )
                        } else {
                            nodeStrip(layer)
                            Spacer(Modifier.height(8.dp))
                            panelContent(layer)
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                } else {
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        filmstripRow()
                        if (layer == null) {
                            Text(
                                stringResource(R.string.deck_select_layer), color = Am.HomeMid, fontSize = 13.sp,
                                softWrap = true, modifier = Modifier.padding(top = 16.dp),
                            )
                        } else {
                            nodeStrip(layer)
                            Box(
                                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Spacer(Modifier.height(8.dp))
                                    panelContent(layer)
                                    Spacer(Modifier.height(12.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


private fun averageRgb(bitmap: Bitmap): FloatArray {
    val w = bitmap.width
    val h = bitmap.height
    val px = IntArray(w * h)
    bitmap.getPixels(px, 0, w, 0, 0, w, h)
    var r = 0.0; var g = 0.0; var b = 0.0; var n = 0
    for (c in px) {
        r += (c shr 16 and 0xFF) / 255.0
        g += (c shr 8 and 0xFF) / 255.0
        b += (c and 0xFF) / 255.0
        n++
    }
    if (n == 0) return floatArrayOf(0f, 0f, 0f)
    return floatArrayOf((r / n).toFloat(), (g / n).toFloat(), (b / n).toFloat())
}

private fun gammaForChannel(src: Float, target: Float): Float {
    if (src <= 0.01f || target <= 0.01f) return 1f
    val g = kotlin.math.ln(target.coerceIn(0.01f, 0.99f)) / kotlin.math.ln(src.coerceIn(0.01f, 0.99f))
    return if (g.isFinite()) g.coerceIn(0.5f, 2f) else 1f
}

/** Shot matching: balances this layer toward a reference layer (or to a
 *  neutral gray-world balance of itself) via Channel Mixer gammas and an
 *  Exposure stops trim, measured from the actual frames. */
@Composable
private fun MatchPanel(state: EditorState, layer: Layer) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val catalog by state.engine.effects.collectAsState()
    var refId by remember(layer.id) { mutableStateOf<Long?>(null) }
    var status by remember(layer.id) { mutableStateOf("") }
    var busy by remember(layer.id) { mutableStateOf(false) }
    val refs = state.scene.layers.filter { it.id != layer.id && it.mediaFill != null }
    val reference = refs.firstOrNull { it.id == refId } ?: refs.firstOrNull()

    fun applyBalance(srcAvg: FloatArray, targetAvg: FloatArray) {
        fun ensureFx(cur: Layer, key: String): Pair<Layer, Int> {
            val def = catalog.definitions.firstOrNull { it.key == key } ?: return cur to -1
            val at = cur.effects.indexOfFirst { it["id"] == def.id }
            if (at >= 0) return cur to at
            val next = cur.addEffect(def.instance())
            return next to next.effects.indexOfFirst { it["id"] == def.id }
        }
        state.editSelected { cur ->
            if (cur.id != layer.id) cur else {
                var next = cur
                val (withMixer, mixerAt) = ensureFx(next, "channelmixer")
                next = withMixer
                if (mixerAt >= 0) {
                    next = next.withEffect(mixerAt) { fx ->
                        fx.withEffectProperty("gammaRed", "float", formatFloats(floatArrayOf(gammaForChannel(srcAvg[0], targetAvg[0]))), next.t, next.snap)
                            .withEffectProperty("gammaGreen", "float", formatFloats(floatArrayOf(gammaForChannel(srcAvg[1], targetAvg[1]))), next.t, next.snap)
                            .withEffectProperty("gammaBlue", "float", formatFloats(floatArrayOf(gammaForChannel(srcAvg[2], targetAvg[2]))), next.t, next.snap)
                    }
                }
                val srcLuma = 0.2126f * srcAvg[0] + 0.7152f * srcAvg[1] + 0.0722f * srcAvg[2]
                val tgtLuma = 0.2126f * targetAvg[0] + 0.7152f * targetAvg[1] + 0.0722f * targetAvg[2]
                if (srcLuma > 0.01f && tgtLuma > 0.01f) {
                    val stops = (kotlin.math.log2(tgtLuma / srcLuma)).coerceIn(-2f, 2f)
                    val (withExp, expAt) = ensureFx(next, "exposure")
                    next = withExp
                    if (expAt >= 0) {
                        next = next.withEffect(expAt) { fx ->
                            fx.withEffectProperty("stops", "float", formatFloats(floatArrayOf(stops)), next.t, next.snap)
                        }
                    }
                }
                next
            }
        }
    }

    Column(deckCardModifier()) {
        DeckSectionHeader("Shot Matching", IconMatch, "Reference · Gray-world balance")
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IconFilm, null, Modifier.size(15.dp), tint = Am.Accent)
            Spacer(Modifier.width(6.dp))
            Text("REFERENCE", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        if (refs.isEmpty()) {
            Text("Add another media layer to match against it.", color = Am.HomeMid, fontSize = 12.sp)
        } else {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (ref in refs) {
                    val on = reference?.id == ref.id
                    Column(
                        Modifier.width(88.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (on) Am.Accent else Am.PanelInset)
                            .border(1.dp, if (on) Am.Accent else Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .clickable { refId = ref.id }.padding(9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(IconFilm, null, Modifier.size(22.dp), tint = if (on) Am.OnAccent else Am.Accent)
                        Spacer(Modifier.height(5.dp))
                        Text(
                            ref.label.ifBlank { ref.kind }, color = if (on) Am.OnAccent else Am.HomeInk,
                            fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FairlightPill(if (busy) "Matching…" else "Auto-match", false, IconWand) {
                val ref = reference ?: return@FairlightPill
                busy = true
                scope.launch(Dispatchers.IO) {
                    val srcFill = layer.mediaFill
                    val refFill = ref.mediaFill
                    val srcAvg = srcFill?.let { grabFrameBitmap(context, it.uri, (it.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)) }?.let(::averageRgb)
                    val refTime = (refFill?.inTime ?: 0) + (state.timeMs - ref.startTime).coerceIn(0, (ref.endTime - ref.startTime).coerceAtLeast(0))
                    val refAvg = refFill?.let { grabFrameBitmap(context, it.uri, refTime.coerceAtLeast(0)) }?.let(::averageRgb)
                    withContext(Dispatchers.Main) {
                        busy = false
                        if (srcAvg != null && refAvg != null) {
                            applyBalance(srcAvg, refAvg)
                            status = "Matched to ${ref.label}: R %.2f G %.2f B %.2f".format(refAvg[0], refAvg[1], refAvg[2])
                        } else {
                            status = "Could not read frames to match"
                        }
                    }
                }
            }
            FairlightPill(if (busy) "Balancing…" else "Gray-world balance", false, IconHistogram) {
                busy = true
                scope.launch(Dispatchers.IO) {
                    val fill = layer.mediaFill
                    val avg = fill?.let { grabFrameBitmap(context, it.uri, (it.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)) }?.let(::averageRgb)
                    withContext(Dispatchers.Main) {
                        busy = false
                        if (avg != null) {
                            val mean = (avg[0] + avg[1] + avg[2]) / 3f
                            applyBalance(avg, floatArrayOf(mean, mean, mean))
                            status = "Balanced: R %.2f G %.2f B %.2f".format(avg[0], avg[1], avg[2])
                        } else {
                            status = "Could not read a frame to balance"
                        }
                    }
                }
            }
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            DeckReadoutChip(status, IconCheckMark)
        }
        Text(
            "At playhead → Mixer gammas + exposure.",
            color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** Power windows (mask brush), tracking, stabilization and AI masks —
 *  the secondary-correction tools, wired to the editor's real systems. */
@Composable
private fun MaskPanel(state: EditorState, layer: Layer) {
    var status by remember(layer.id) { mutableStateOf("") }
    Column(deckCardModifier()) {
        DeckSectionHeader("Power Windows & Tracking", IconMaskWindow, "Windows · Track · Stabilize · AI")
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DeckActionTile(IconMaskWindow, "Mask brush") {
                state.maskBrush()
                status = "Paint on preview; feather in Blending."
            }
            DeckActionTile(IconScissors, "Cut to layer") {
                state.cutBrushMask(layer.id)
                status = "Masked area copied to a new layer."
            }
            DeckActionTile(IconTargetTrack, "Track point") {
                state.startTracking()
                status = "Place points on the preview, then run the track from the drawing tools."
            }
            DeckActionTile(IconStabilizeFrame, "Stabilize") {
                state.startStabilize()
                status = "Two-point lock against camera shake."
            }
            DeckActionTile(IconWand, "Magic Mask") {
                state.playing = false
                state.effectCategory = "ai"
                state.effectBrowserOpen = true
                status = "AI tools isolate the subject."
            }
            DeckActionTile(IconWand, "FX browser") {
                state.playing = false
                state.effectBrowserOpen = true
                status = "GPU effects in the browser."
            }
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconInfoBadge, null, Modifier.size(14.dp), tint = Am.Accent)
                Spacer(Modifier.width(6.dp))
                Text(status, color = Am.HomeMid, fontSize = 11.sp, maxLines = 2, modifier = Modifier.weight(1f))
            }
        }
    }
}

private suspend fun readCameraMetadata(context: android.content.Context, uri: String): String =
    withContext(Dispatchers.IO) {
        runCatching {
            val parts = mutableListOf<String>()
            runCatching {
                context.contentResolver.openInputStream(Uri.parse(openableUri(uri)))?.use { input ->
                    val exif = android.media.ExifInterface(input)
                    listOf(
                        android.media.ExifInterface.TAG_MAKE to "Make",
                        android.media.ExifInterface.TAG_MODEL to "Model",
                        android.media.ExifInterface.TAG_ISO_SPEED_RATINGS to "ISO",
                        android.media.ExifInterface.TAG_F_NUMBER to "f/",
                        android.media.ExifInterface.TAG_EXPOSURE_TIME to "Exposure",
                        android.media.ExifInterface.TAG_FOCAL_LENGTH to "Focal",
                        android.media.ExifInterface.TAG_DATETIME_ORIGINAL to "Shot",
                    ).forEach { (tag, label) ->
                        exif.getAttribute(tag)?.takeIf { it.isNotBlank() }?.let { parts += "$label $it" }
                    }
                }
            }
            if (parts.isEmpty()) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(openableUri(uri), null)
                    listOf(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH to "W",
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT to "H",
                        MediaMetadataRetriever.METADATA_KEY_BITRATE to "Bitrate",
                        MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE to "FPS",
                        MediaMetadataRetriever.METADATA_KEY_DATE to "Date",
                    ).forEach { (key, label) ->
                        retriever.extractMetadata(key)?.takeIf { it.isNotBlank() }?.let { parts += "$label $it" }
                    }
                } finally {
                    retriever.release()
                }
            }
            if (parts.isEmpty()) "No camera metadata in this file" else parts.joinToString(" · ")
        }.getOrDefault("Metadata unavailable for this file")
    }

@Composable
private fun HdrPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "exposure")
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var analysis by remember(layer.id) { mutableStateOf("") }
    var analyzing by remember(layer.id) { mutableStateOf(false) }
    Column(deckCardModifier()) {
        DeckSectionHeader("Exposure / Gamma (HDR)", IconSun, "Stops · Offset · Gamma")
        if (!EnsureEffectRow(state, layer, index, definition, "Exposure / Gamma (HDR)")) return@Column
        val stopsNow = deckValue(layer, index, "stops", 0.7f)
        Box(
            Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
        ) {
            Canvas(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
                drawRoundRect(
                    Brush.horizontalGradient(listOf(Color(0xFF2A2A2A), Color(0xFF9A9A9A), Color.White)),
                    Offset(0f, size.height * 0.3f), Size(size.width, size.height * 0.4f), CornerRadius(4.dp.toPx()),
                )
                val mx = ((stopsNow + 3f) / 6f).coerceIn(0f, 1f) * size.width
                drawLine(Am.Accent, Offset(mx, 0f), Offset(mx, size.height), 2.dp.toPx())
                drawCircle(Am.Accent, 4.dp.toPx(), Offset(mx, size.height * 0.5f))
                drawCircle(Color.White, 4.dp.toPx(), Offset(mx, size.height * 0.5f), style = Stroke(1.5.dp.toPx()))
            }
            Text("-3", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 3.dp))
            Text("0", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp))
            Text("+3", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 3.dp))
        }
        Spacer(Modifier.height(8.dp))
        DeckSliderRow("Stops", stopsNow, -3f..3f, reset = 0.7f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "stops"), fallback = "0") { deckSet(state, layer, index, "stops", "float", it) }
        DeckSliderRow("Offset", deckValue(layer, index, "offset", 0f), -1f..1f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "offset"), fallback = "0") { deckSet(state, layer, index, "offset", "float", it) }
        DeckSliderRow("Gamma", deckValue(layer, index, "gamma", 1f), 0.1f..3f, reset = 1f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "gamma"), fallback = "0") { deckSet(state, layer, index, "gamma", "float", it) }
        val soft = layer.effects.getOrNull(index)?.effectProperty("soft")?.valueAt(layer.t) == "true"
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.PanelInset).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(IconLimiterCeiling, null, Modifier.size(18.dp), tint = Am.Accent)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Soft clip", color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("Highlight roll-off", color = Am.HomeMid, fontSize = 9.sp)
            }
            Box(
                Modifier.width(46.dp).height(26.dp).clip(RoundedCornerShape(50))
                    .background(if (soft) Am.Accent else Am.FieldHi)
                    .clickable {
                        state.editSelected { current ->
                            if (current.id != layer.id) current
                            else current.withEffect(index) { it.withEffectProperty("soft", "bool", (!soft).toString(), current.t, current.snap) }
                        }
                    }.padding(3.dp),
                Alignment.CenterStart,
            ) {
                Box(
                    Modifier.size(20.dp).align(if (soft) Alignment.CenterEnd else Alignment.CenterStart)
                        .clip(CircleShape).background(Color.White),
                )
            }
            Spacer(Modifier.width(7.dp))
            Text(if (soft) "ON" else "OFF", color = if (soft) Am.Accent else Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        val fill = layer.mediaFill
        if (fill != null) {
            Spacer(Modifier.height(8.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f))
                            .clickable(enabled = !analyzing) {
                                analyzing = true
                                scope.launch(Dispatchers.IO) {
                                    val result = analyzeHdr(context, fill.uri, state.scene.media(fill.uri)?.duration ?: 0L)
                                    withContext(Dispatchers.Main) {
                                        analyzing = false
                                        analysis = result
                                    }
                                }
                            }.padding(horizontal = 14.dp, vertical = 8.dp),
                        Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(IconHistogram, null, Modifier.size(15.dp), tint = Am.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text(if (analyzing) "Analysing…" else "Analyse HDR", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (analysis.isNotBlank()) {
                    Spacer(Modifier.height(7.dp))
                    DeckReadoutChip(analysis, IconSun)
                }
            }
        }
    }
}

/** Samples 24 frames across the clip and reports luma stats mapped to nits
 *  on a 1000-nit SDR reference (the same numbers a mastering display sees). */
private suspend fun analyzeHdr(context: android.content.Context, uri: String, durationMs: Long): String =
    withContext(Dispatchers.IO) {
        runCatching {
            val grabber = openGrabber(context, Uri.parse(openableUri(uri)))
            try {
                val total = if (durationMs > 0) durationMs else 10_000L
                var minL = 1f; var maxL = 0f; var sum = 0.0; var n = 0L
                for (i in 0 until 24) {
                    val at = total * i / 23
                    val frame = grabber.scaledFrame(at * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 128, 72) ?: continue
                    try {
                        val px = IntArray(frame.width * frame.height)
                        frame.getPixels(px, 0, frame.width, 0, 0, frame.width, frame.height)
                        for (c in px) {
                            val l = (0.2126f * (c shr 16 and 0xFF) + 0.7152f * (c shr 8 and 0xFF) + 0.0722f * (c and 0xFF)) / 255f
                            if (l < minL) minL = l
                            if (l > maxL) maxL = l
                            sum += l; n++
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                if (n == 0L) "No frames decoded" else {
                    val avg = sum / n
                    "Min %.0f · Avg %.0f · Max %.0f nits".format(minL * 1000, avg * 1000, maxL * 1000)
                }
            } finally {
                grabber.release()
            }
        }.getOrDefault("Analysis failed")
    }

private fun androidx.compose.ui.graphics.drawscope.DrawScope.rangeWindow(lo: Float, hi: Float) {
    val l = lo.coerceIn(0f, 1f) * size.width
    val r = hi.coerceIn(0f, 1f) * size.width
    if (l > 1f) drawRect(Color.Black.copy(alpha = 0.62f), Offset(0f, 0f), Size(l, size.height))
    if (r < size.width - 1f) drawRect(Color.Black.copy(alpha = 0.62f), Offset(r, 0f), Size(size.width - r, size.height))
    drawRoundRect(
        Color.White,
        Offset(l, 1.dp.toPx()),
        Size((r - l).coerceAtLeast(2.dp.toPx()), size.height - 2.dp.toPx()),
        CornerRadius(8.dp.toPx()),
        style = Stroke(1.8.dp.toPx()),
    )
}

/** Graphical HSL cues for the qualifier: hue spectrum with the selected
 *  window (drag to move it), saturation and luma ranges shaded. */
@Composable
private fun HslRangeBars(state: EditorState, layer: Layer, index: Int) {
    val hueC = deckValue(layer, index, "hueC", 210f)
    val hueW = deckValue(layer, index, "hueW", 40f)
    val satLo = deckValue(layer, index, "satLo", 0.1f)
    val satHi = deckValue(layer, index, "satHi", 0.9f)
    val lumLo = deckValue(layer, index, "lumLo", 0.05f)
    val lumHi = deckValue(layer, index, "lumHi", 0.95f)
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("HUE", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            DeckReadoutChip("%.0f° ±%.0f°".format(hueC, hueW / 2f))
            Spacer(Modifier.width(6.dp))
            Text("drag to move", color = Am.HomeMid, fontSize = 9.sp, softWrap = false)
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            Modifier.fillMaxWidth().height(28.dp)
                .pointerInput(index) {
                    detectDragGestures(
                        onDragStart = { deckSet(state, layer, index, "hueC", "angle", (it.x / size.width).coerceIn(0f, 1f) * 360f) },
                        onDrag = { change, _ ->
                            deckSet(state, layer, index, "hueC", "angle", (change.position.x / size.width).coerceIn(0f, 1f) * 360f)
                        },
                        onDragEnd = { state.endGesture() },
                        onDragCancel = { state.endGesture() },
                    )
                },
        ) {
            val rainbow = listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)
            drawRoundRect(Brush.horizontalGradient(rainbow), Offset.Zero, size, CornerRadius(10.dp.toPx()))
            val left = ((hueC - hueW / 2f) / 360f)
            val right = ((hueC + hueW / 2f) / 360f)
            fun dim(x0: Float, x1: Float) {
                if (x1 > x0) drawRect(Color.Black.copy(alpha = 0.62f), Offset(x0, 0f), Size(x1 - x0, size.height))
            }
            fun window(x0: Float, x1: Float) {
                if (x1 > x0) drawRoundRect(
                    Color.White,
                    Offset(x0, 1.dp.toPx()), Size(x1 - x0, size.height - 2.dp.toPx()),
                    CornerRadius(9.dp.toPx()), style = Stroke(1.8.dp.toPx()),
                )
            }
            when {
                left < 0f -> {
                    dim(right * size.width, (1f + left) * size.width)
                    window(0f, right * size.width)
                    window(left * size.width + size.width, size.width)
                }
                right > 1f -> {
                    dim((right - 1f) * size.width, left * size.width)
                    window(left * size.width, size.width)
                    window(0f, (right - 1f) * size.width)
                }
                else -> {
                    dim(0f, left * size.width)
                    dim(right * size.width, size.width)
                    window(left * size.width, right * size.width)
                }
            }
            val cx = (hueC / 360f).coerceIn(0f, 1f) * size.width
            drawLine(Color.White, Offset(cx, 0f), Offset(cx, size.height), 2.dp.toPx())
            drawCircle(Color.White, 5.dp.toPx(), Offset(cx, size.height / 2))
            drawCircle(Color(0xFF222222), 2.6.dp.toPx(), Offset(cx, size.height / 2))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("SATURATION", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            DeckReadoutChip("%.2f–%.2f".format(satLo, satHi))
        }
        Spacer(Modifier.height(4.dp))
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            drawRoundRect(
                Brush.horizontalGradient(listOf(Color.hsv(hueC, 0f, 0.55f), Color.hsv(hueC, 1f, 0.55f))),
                Offset.Zero, size, CornerRadius(9.dp.toPx()),
            )
            rangeWindow(satLo, satHi)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("LUMA", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            DeckReadoutChip("%.2f–%.2f".format(lumLo, lumHi))
        }
        Spacer(Modifier.height(4.dp))
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            drawRoundRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.White)),
                Offset.Zero, size, CornerRadius(9.dp.toPx()),
            )
            rangeWindow(lumLo, lumHi)
        }
    }
}

@Composable
private fun QualifierPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "qualifier")
    val context = LocalContext.current
    val fill = layer.mediaFill
    var picked by remember(layer.id, index) { mutableStateOf<String?>(null) }
    Column(deckCardModifier()) {
        DeckSectionHeader("HSL Qualifier", IconQualifier, "Pick frame · HSL window · Matte")
        if (fill != null && index >= 0) {
            val mediaTime = (fill.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)
            val frame by produceState<Bitmap?>(null, fill.uri, mediaTime / 1000, layer.id) {
                value = withContext(Dispatchers.IO) { grabFrameBitmap(context, fill.uri, mediaTime) }
            }
            val bmp = frame
            if (bmp != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconEyedropper, null, Modifier.size(18.dp), tint = Am.Accent)
                    Spacer(Modifier.width(6.dp))
                    Text("Tap frame to pick HSL", color = Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, softWrap = true, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.Accent.copy(alpha = 0.5f), RoundedCornerShape(14.dp)),
                ) {
                    androidx.compose.foundation.Image(
                        bmp.asImageBitmap(), null,
                        Modifier.fillMaxSize().pointerInput(bmp, index) {
                            detectTapGestures { at ->
                                val x = (at.x / size.width * bmp.width).toInt().coerceIn(0, bmp.width - 1)
                                val y = (at.y / size.height * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                                val c = bmp.getPixel(x, y)
                                val r = android.graphics.Color.red(c) / 255f
                                val g = android.graphics.Color.green(c) / 255f
                                val b = android.graphics.Color.blue(c) / 255f
                                val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                                val l = (mx + mn) / 2f
                                val d = mx - mn
                                val s = if (d == 0f) 0f else if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
                                var h = when {
                                    d == 0f -> 0f
                                    mx == r -> (g - b) / d + if (g < b) 6f else 0f
                                    mx == g -> (b - r) / d + 2f
                                    else -> (r - g) / d + 4f
                                }
                                h *= 60f
                                picked = "HSL %.0f° %.0f%% %.0f%%".format(h, s * 100, l * 100)
                                state.editSelected { current ->
                                    if (current.id != layer.id) current else current.withEffect(index) { node ->
                                        node.withEffectProperty("hueC", "angle", formatFloats(floatArrayOf(h)), current.t, current.snap)
                                            .withEffectProperty("satLo", "float", formatFloats(floatArrayOf((s - 0.25f).coerceAtLeast(0f))), current.t, current.snap)
                                            .withEffectProperty("satHi", "float", formatFloats(floatArrayOf((s + 0.3f).coerceAtMost(1f))), current.t, current.snap)
                                            .withEffectProperty("lumLo", "float", formatFloats(floatArrayOf((l - 0.3f).coerceAtLeast(0f))), current.t, current.snap)
                                            .withEffectProperty("lumHi", "float", formatFloats(floatArrayOf((l + 0.3f).coerceAtMost(1f))), current.t, current.snap)
                                    }
                                }
                            }
                        },
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                }
                if (picked != null) {
                    Spacer(Modifier.height(6.dp))
                    DeckReadoutChip(picked ?: "", IconTargetTrack)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (!EnsureEffectRow(state, layer, index, definition, "HSL Qualifier")) return
        HslRangeBars(state, layer, index)
        val viewV = deckValue(layer, index, "view", 0f).roundToInt()
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.PanelInset).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("Grade", "Matte", "Gray").forEachIndexed { i, label ->
                val on = viewV == i
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(9.dp)).background(if (on) Am.Accent else Color.Transparent)
                        .clickable { deckSet(state, layer, index, "view", "float", i.toFloat()); state.endGesture() }
                        .padding(vertical = 7.dp),
                    Alignment.Center,
                ) { Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
            val inv = layer.effects.getOrNull(index)?.effectProperty("invert")?.valueAt(layer.t) == "true"
            Box(
                Modifier.width(76.dp).clip(RoundedCornerShape(9.dp)).background(if (inv) Am.Accent else Am.Card)
                    .clickable {
                        state.editSelected { current ->
                            if (current.id != layer.id) current
                            else current.withEffect(index) { it.withEffectProperty("invert", "bool", (!inv).toString(), current.t, current.snap) }
                        }
                    }.padding(vertical = 7.dp),
                Alignment.Center,
            ) { Text("Invert", color = if (inv) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
        }
        Spacer(Modifier.height(8.dp))
        DeckSliderRow("Hue Center", deckValue(layer, index, "hueC", 210f), 0f..360f, reset = 210f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "hueC"), fallback = "0") { deckSet(state, layer, index, "hueC", "angle", it) }
        DeckSliderRow("Hue Width", deckValue(layer, index, "hueW", 40f), 0f..180f, reset = 40f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "hueW"), fallback = "0") { deckSet(state, layer, index, "hueW", "float", it) }
        DeckSliderRow("Hue Soft", deckValue(layer, index, "hueSoft", 20f), 0f..90f, reset = 20f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "hueSoft"), fallback = "0") { deckSet(state, layer, index, "hueSoft", "float", it) }
        DeckSliderRow("Sat Low", deckValue(layer, index, "satLo", 0.1f), 0f..1f, reset = 0.1f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "satLo"), fallback = "0") { deckSet(state, layer, index, "satLo", "float", it) }
        DeckSliderRow("Sat High", deckValue(layer, index, "satHi", 0.9f), 0f..1f, reset = 0.9f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "satHi"), fallback = "0") { deckSet(state, layer, index, "satHi", "float", it) }
        DeckSliderRow("Luma Low", deckValue(layer, index, "lumLo", 0.05f), 0f..1f, reset = 0.05f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "lumLo"), fallback = "0") { deckSet(state, layer, index, "lumLo", "float", it) }
        DeckSliderRow("Luma High", deckValue(layer, index, "lumHi", 0.95f), 0f..1f, reset = 0.95f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "lumHi"), fallback = "0") { deckSet(state, layer, index, "lumHi", "float", it) }
        DeckSliderRow("Matte Blur", deckValue(layer, index, "softness", 0f), 0f..12f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "softness"), fallback = "0") { deckSet(state, layer, index, "softness", "float", it) }
        DeckSliderRow("Grade Stops", deckValue(layer, index, "gradeStops", 0f), -3f..3f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "gradeStops"), fallback = "0") { deckSet(state, layer, index, "gradeStops", "float", it) }
    }
}

private suspend fun grabFrameBitmap(context: android.content.Context, uri: String, timeMs: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val grabber = openGrabber(context, Uri.parse(openableUri(uri)))
            try {
                grabber.scaledFrame(timeMs.toLong() * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 256, 144)
            } finally {
                grabber.release()
            }
        }.getOrNull()
    }

/** Finds (or offers to add) the deck's effect on [layer]; returns its index. */
@Composable
private fun deckEffectIndex(state: EditorState, layer: Layer, key: String): Pair<Int, app.absentmotion.effects.EffectDefinition?> {
    val catalog by state.engine.effects.collectAsState()
    val definition = remember(catalog, key) { catalog.definitions.firstOrNull { it.key == key } }
    val index = layer.effects.indexOfFirst { it["id"] == definition?.id }
    return index to definition
}

/**
 * Single-property deck write through the editor's undoable edit path.
 * Keyed by layer+effect+property so a slider drag / wheel drag coalesces
 * into ONE history entry (EditHistory gesture key); the owning widget ends
 * the gesture with `state.endGesture()` on release/tap (see DeckSlider,
 * ColorWheel), and discrete taps on the same property do the same, so each
 * user gesture is exactly one undo step — never one entry per tick.
 */
private fun deckSet(state: EditorState, layer: Layer, index: Int, name: String, type: String, value: Float, key: Any? = null) {
    state.editSelected(key ?: "deck-${layer.id}-$index-$name") { current ->
        if (current.id != layer.id) current
        else current.withEffect(index) { it.withEffectPropertyManual(name, type, formatFloats(floatArrayOf(value)), current.t, current.snap) }
    }
}

/**
 * Multi-property deck write (wheel hue+amount, wheel reset, curves
 * identity reset) as ONE undoable edit under [key]: the properties can
 * never be observed or undone half-applied, and a drag coalesces into a
 * single history entry via the shared gesture key.
 */
private fun deckSetAll(
    state: EditorState,
    layer: Layer,
    index: Int,
    key: String,
    props: List<Triple<String, String, Float>>,
) {
    state.editSelected(key) { current ->
        if (current.id != layer.id) current
        else current.withEffect(index) { fx ->
            props.fold(fx) { acc, (name, type, value) ->
                acc.withEffectProperty(name, type, formatFloats(floatArrayOf(value)), current.t, current.snap)
            }
        }
    }
}

private fun deckValue(layer: Layer, index: Int, name: String, fallback: Float): Float =
    layer.effects.getOrNull(index)?.effectProperty(name)?.valueAt(layer.t)?.toFloatOrNull() ?: fallback

@Composable
private fun EnsureEffectRow(state: EditorState, layer: Layer, index: Int, definition: app.absentmotion.effects.EffectDefinition?, label: String): Boolean {
    if (index >= 0) return true
    if (definition == null) return false
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Am.Card)
            .border(1.dp, Am.Accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(IconPlusMark, null, Modifier.size(26.dp), tint = Am.Accent)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, softWrap = true, maxLines = 2, lineHeight = 16.sp)
            Text("Node not added", color = Am.HomeMid, fontSize = 10.sp, softWrap = true)
        }
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(Am.Accent).clickable {
                state.editSelected { if (it.id == layer.id) it.addEffect(definition.instance()) else it }
            }.padding(horizontal = 14.dp, vertical = 9.dp),
            Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconPlusMark, null, Modifier.size(13.dp), tint = Am.OnAccent)
                Spacer(Modifier.width(4.dp))
                Text("ADD", color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    return false
}

@Composable
private fun CreatorPanel(state: EditorState, layer: Layer) {
    val (masterIndex, masterDef) = deckEffectIndex(state, layer, "masterwheels")
    val (lookIndex, lookDef) = deckEffectIndex(state, layer, "creativelooks")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(deckCardModifier()) {
            DeckSectionHeader("Master Wheels", IconWheel, "Shadows · Midtones · Highlights")
            if (EnsureEffectRow(state, layer, masterIndex, masterDef, "Master Wheels")) {
                val wheels = listOf(
                    Triple("shadows", "Shadows", 210f),
                    Triple("midtones", "Midtones", 120f),
                    Triple("highlights", "Highlights", 35f),
                )
                val wheelCol: @Composable (Triple<String, String, Float>) -> Unit = { wheel ->
                    val (prefix, label, defaultHue) = wheel
                    Column(
                        Modifier.width(108.dp).clip(RoundedCornerShape(16.dp)).background(Am.PanelInset)
                            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(16.dp)).padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                label.uppercase(), color = Am.HomeInk, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f), softWrap = true, maxLines = 2, lineHeight = 11.sp,
                            )
                            Box(
                                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(Am.FieldHi.copy(alpha = 0.45f)).clickable {
                                    deckSetAll(
                                        state, layer, masterIndex, "deck-wheel-${layer.id}-$masterIndex-$prefix",
                                        listOf(
                                            Triple(prefix + "Hue", "angle", defaultHue),
                                            Triple(prefix + "Amount", "float", 0f),
                                            Triple(prefix + "Level", "float", 0f),
                                        ),
                                    )
                                    state.endGesture()
                                },
                                Alignment.Center,
                            ) { Icon(IconResetArrow, "Reset $label", Modifier.size(18.dp), tint = Am.HomeMid) }
                        }
                        Spacer(Modifier.height(8.dp))
                        ColorWheel(
                            hue = deckValue(layer, masterIndex, prefix + "Hue", defaultHue),
                            amount = deckValue(layer, masterIndex, prefix + "Amount", 0f),
                            onChange = { hue, amount ->
                                deckSetAll(
                                    state, layer, masterIndex, "deck-wheel-${layer.id}-$masterIndex-$prefix",
                                    listOf(Triple(prefix + "Hue", "angle", hue), Triple(prefix + "Amount", "float", amount)),
                                )
                            },
                            onDragEnd = { state.endGesture() },
                        )
                        Spacer(Modifier.height(7.dp))
                        DeckReadoutChip(
                            "%.0f° · %.2f".format(
                                deckValue(layer, masterIndex, prefix + "Hue", defaultHue),
                                deckValue(layer, masterIndex, prefix + "Amount", 0f),
                            ),
                        )
                        Spacer(Modifier.height(4.dp))
                        DeckSlider(
                            value = deckValue(layer, masterIndex, prefix + "Level", 0f),
                            range = -1f..1f,
                            onChange = { deckSet(state, layer, masterIndex, prefix + "Level", "float", it) },
                            modifier = Modifier.width(88.dp).height(24.dp),
                            reset = 0f,
                            onFinished = { state.endGesture() },
                        )
                        Text("LEVEL", color = Am.HomeMid.copy(alpha = 0.8f), fontSize = 8.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                }
                // Narrow panels get a 2+1 grid so every wheel is visible
                // without horizontal scrolling (same pattern as WheelsPanel).
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth < 430.dp) {
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            wheels.chunked(2).forEach { pair ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                                ) {
                                    pair.forEach { wheelCol(it) }
                                }
                            }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            wheels.forEach { wheelCol(it) }
                        }
                    }
                }
            }
        }
        Column(deckCardModifier()) {
            DeckSectionHeader("Creative Looks", IconPalette, "Looks · Intensity")
            if (EnsureEffectRow(state, layer, lookIndex, lookDef, "Creative Looks")) {
                val looks = listOf(
                    Pair("None", listOf(Color(0xFF8A8A8A), Color(0xFFCCCCCC))),
                    Pair("Teal/Orng", listOf(Color(0xFF0E7C86), Color(0xFFF2994A))),
                    Pair("Warm Fade", listOf(Color(0xFFB08968), Color(0xFFE8D29A))),
                    Pair("Cool", listOf(Color(0xFF2D5DA8), Color(0xFF9CC4E4))),
                    Pair("Mono+", listOf(Color(0xFF111111), Color(0xFFF2F2F2))),
                    Pair("Faded", listOf(Color(0xFF9A938A), Color(0xFFD8CFC0))),
                    Pair("Mono", listOf(Color(0xFF333333), Color(0xFFAAAAAA))),
                    Pair("Golden", listOf(Color(0xFFB86A1E), Color(0xFFF2C14E))),
                    Pair("Blue", listOf(Color(0xFF12325E), Color(0xFF4E9BE6))),
                )
                val lookV = deckValue(layer, lookIndex, "look", 1f).roundToInt().coerceIn(0, 8)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    looks.forEachIndexed { i, (name, cols) ->
                        val on = lookV == i
                        Column(
                            Modifier.width(66.dp).clip(RoundedCornerShape(14.dp))
                                .background(if (on) Am.Accent else Am.PanelInset)
                                .border(1.dp, if (on) Am.Accent else Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                .clickable { deckSet(state, layer, lookIndex, "look", "float", i.toFloat()); state.endGesture() }
                                .padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier.fillMaxWidth().height(26.dp).clip(RoundedCornerShape(8.dp))
                                    .background(Brush.horizontalGradient(cols)),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                name, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 9.sp,
                                fontWeight = FontWeight.Bold, softWrap = true, maxLines = 2, lineHeight = 11.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                DeckSliderRow("Look", deckValue(layer, lookIndex, "look", 1f), 0f..8f, reset = 1f, onFinished = { state.endGesture() }) {
                    deckSet(state, layer, lookIndex, "look", "float", it.roundToInt().toFloat())
                }
                DeckSliderRow("Intensity", deckValue(layer, lookIndex, "intensity", 1f), 0f..1f, reset = 1f, onFinished = { state.endGesture() }) {
                    deckSet(state, layer, lookIndex, "intensity", "float", it)
                }
            }
        }
    }
}

@Composable
private fun DeckWheelItem(state: EditorState, layer: Layer, index: Int, prefix: String, label: String, accentColor: Color = Am.Accent) {
    val defaultHue = if (prefix == "lift") 210f else if (prefix == "gain") 35f else 0f
    val defaultAmount = if (prefix == "lift" || prefix == "gain") 0.3f else 0f
    Column(
        Modifier.width(108.dp).clip(RoundedCornerShape(16.dp)).background(Am.PanelInset)
            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(16.dp)).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(IconWheel, null, Modifier.size(15.dp), tint = accentColor)
            Spacer(Modifier.width(5.dp))
            Text(
                label.uppercase(), color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f), softWrap = true, maxLines = 2, lineHeight = 12.sp,
            )
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(Am.FieldHi.copy(alpha = 0.45f)).clickable {
                    deckSetAll(
                        state, layer, index, "deck-wheel-${layer.id}-$index-$prefix",
                        listOf(
                            Triple(prefix + "Hue", "angle", defaultHue),
                            Triple(prefix + "Amount", "float", defaultAmount),
                            Triple(prefix + "Level", "float", 0f),
                        ),
                    )
                    state.endGesture()
                },
                Alignment.Center,
            ) { Icon(IconResetArrow, "Reset $label wheel", Modifier.size(18.dp), tint = Am.HomeMid) }
        }
        Spacer(Modifier.height(8.dp))
        ColorWheel(
            hue = deckValue(layer, index, prefix + "Hue", defaultHue),
            amount = deckValue(layer, index, prefix + "Amount", defaultAmount),
            onChange = { hue, amount ->
                deckSetAll(
                    state, layer, index, "deck-wheel-${layer.id}-$index-$prefix",
                    listOf(Triple(prefix + "Hue", "angle", hue), Triple(prefix + "Amount", "float", amount)),
                )
            },
            onDragEnd = { state.endGesture() },
        )
        Spacer(Modifier.height(7.dp))
        DeckReadoutChip(
            "%.0f° · %.2f".format(
                deckValue(layer, index, prefix + "Hue", defaultHue),
                deckValue(layer, index, prefix + "Amount", defaultAmount),
            ),
        )
        Spacer(Modifier.height(4.dp))
        DeckSlider(
            value = deckValue(layer, index, prefix + "Level", 0f),
            range = -1f..1f,
            onChange = { deckSet(state, layer, index, prefix + "Level", "float", it) },
            modifier = Modifier.width(88.dp).height(24.dp),
            accentColor = accentColor, reset = 0f,
            onFinished = { state.endGesture() },
        )
        Text("LEVEL", color = Am.HomeMid.copy(alpha = 0.8f), fontSize = 8.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun WheelsPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "colorwheels")
    Column(deckCardModifier()) {
    DeckSectionHeader("Primaries", IconWheel, "Lift · Gamma · Gain · Offset")
    if (!EnsureEffectRow(state, layer, index, definition, "Color Tune")) return@Column
    val wheels = listOf(
        Triple("lift", "Lift", Color(0xFF8FA3C7)),
        Triple("gamma", "Gamma", Color(0xFF9FBF9A)),
        Triple("gain", "Gain", Color(0xFFE8D29A)),
        Triple("offset", "Offset", Color(0xFFD8D8D8)),
    )
    // Wide panels show all four wheels in a row; narrow ones (portrait,
    // right-docked) get a 2x2 grid so no wheel is hidden off-edge.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 430.dp) {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                wheels.chunked(2).forEach { pair ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    ) {
                        pair.forEach { (prefix, label, wheelColor) ->
                            DeckWheelItem(state, layer, index, prefix, label, wheelColor)
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((prefix, label, wheelColor) in wheels) {
                    DeckWheelItem(state, layer, index, prefix, label, wheelColor)
                }
            }
        }
    }
    }
}

@Composable
private fun ColorWheel(hue: Float, amount: Float, onChange: (Float, Float) -> Unit, onDragEnd: (() -> Unit)? = null) {
    val latest by androidx.compose.runtime.rememberUpdatedState(onChange)
    val latestEnd by androidx.compose.runtime.rememberUpdatedState(onDragEnd)
    Box(Modifier.size(88.dp)) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                fun hit(at: Offset) {
                    val centre = Offset(size.width / 2f, size.height / 2f)
                    val d = at - centre
                    val radius = minOf(size.width, size.height) / 2f
                    var angle = Math.toDegrees(atan2(d.y.toDouble(), d.x.toDouble())).toFloat()
                    if (angle < 0) angle += 360f
                    val sat = (sqrt((d.x * d.x + d.y * d.y).toDouble()) / radius).toFloat().coerceIn(0f, 1f)
                    latest((angle + 90f) % 360f, sat)
                }
                detectDragGestures(
                    onDragStart = { hit(it) },
                    onDrag = { change, _ -> hit(change.position) },
                    onDragEnd = { latestEnd?.invoke() },
                    onDragCancel = { latestEnd?.invoke() },
                )
            },
        ) {
            val centre = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension / 2f
            // Trackball disc: saturated hue rim (sweep gradient) fading to a
            // grey center, like Resolve's wheels.
            val rainbow = listOf(
                Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red,
            )
            drawCircle(Color.Black.copy(alpha = 0.35f), radius, Offset(centre.x, centre.y + 2.dp.toPx()))
            drawCircle(Brush.sweepGradient(rainbow, centre), radius * 0.97f, centre)
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFF8A8A8A).copy(alpha = 0.92f), Color.Transparent),
                    center = centre, radius = radius,
                ),
                radius * 0.97f, centre,
            )
            // Bevel highlight + inner/outer rings evoke a Resolve trackball.
            drawCircle(
                Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.28f), Color.Transparent),
                    center = Offset(centre.x - radius * 0.38f, centre.y - radius * 0.38f),
                    radius = radius * 0.85f,
                ),
                radius * 0.97f, centre,
            )
            drawCircle(Am.HomeInk.copy(alpha = 0.65f), radius * 0.97f, centre, style = Stroke(1.5.dp.toPx()))
            drawCircle(Color.White.copy(alpha = 0.35f), radius * 0.66f, centre, style = Stroke(1.dp.toPx()))
            drawCircle(Color.White.copy(alpha = 0.18f), radius * 0.34f, centre, style = Stroke(1.dp.toPx()))
            drawLine(
                Color.White.copy(alpha = 0.16f),
                Offset(centre.x - radius, centre.y), Offset(centre.x + radius, centre.y),
                1.dp.toPx(),
            )
            drawLine(
                Color.White.copy(alpha = 0.16f),
                Offset(centre.x, centre.y - radius), Offset(centre.x, centre.y + radius),
                1.dp.toPx(),
            )
            val rad = Math.toRadians((hue - 90).toDouble())
            val dotR = (amount.coerceIn(0f, 1f) * radius * 0.88f)
            val dot = Offset(centre.x + cos(rad).toFloat() * dotR, centre.y + sin(rad).toFloat() * dotR)
            drawLine(
                Color.White.copy(alpha = 0.5f), centre, dot, 1.4.dp.toPx(),
            )
            drawCircle(Color.Black.copy(alpha = 0.35f), 8.dp.toPx(), Offset(dot.x, dot.y + 1.5.dp.toPx()))
            drawCircle(Color.White, 8.dp.toPx(), dot)
            drawCircle(Am.Accent, 5.dp.toPx(), dot)
            drawCircle(Am.OnAccent, 2.dp.toPx(), dot)
        }
    }
}

@Composable
private fun LevelsPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "levels")
    Column(deckCardModifier()) {
        DeckSectionHeader("Levels", IconLevels, "Input · Gamma · Output")
        if (!EnsureEffectRow(state, layer, index, definition, "Levels")) return@Column
        val inBlack = deckValue(layer, index, "inBlack", 0.1f)
        val inWhite = deckValue(layer, index, "inWhite", 0.85f)
        val gamma = deckValue(layer, index, "gamma", 1f)
        val outBlack = deckValue(layer, index, "outBlack", 0f)
        val outWhite = deckValue(layer, index, "outWhite", 1f)
        // Graphical input/output window: black bar, live window, gamma curve.
        Box(
            Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
        ) {
            Canvas(Modifier.fillMaxSize().padding(8.dp)) {
                val plotW = size.width
                val plotH = size.height
                fun px(v: Float) = v.coerceIn(0f, 1f) * plotW
                fun mapped(v: Float): Float {
                    val t = ((v - inBlack) / (inWhite - inBlack).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                    val g = if (gamma > 0.01f) t.pow(1f / gamma) else t
                    return outBlack + g * (outWhite - outBlack)
                }
                drawRoundRect(
                    Brush.horizontalGradient(listOf(Color.Black, Color(0xFF777777), Color.White)),
                    Offset(0f, plotH * 0.72f), Size(plotW, plotH * 0.16f), CornerRadius(4.dp.toPx()),
                )
                val l = px(inBlack); val r = px(inWhite)
                drawRoundRect(
                    Am.Accent, Offset(l, plotH * 0.68f), Size((r - l).coerceAtLeast(4.dp.toPx()), plotH * 0.24f),
                    CornerRadius(4.dp.toPx()), style = Stroke(1.6.dp.toPx()),
                )
                val path = Path()
                for (i in 0..40) {
                    val v = i / 40f
                    val x = px(v); val y = plotH * 0.62f - mapped(v) * plotH * 0.52f
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Am.Accent, style = Stroke(2.dp.toPx()))
                drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, plotH * 0.62f - plotH * 0.52f * 0.5f), Offset(plotW, plotH * 0.62f - plotH * 0.52f * 0.5f), 1.dp.toPx())
            }
            Text("IN → OUT", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart).padding(7.dp))
        }
        Spacer(Modifier.height(8.dp))
        DeckSliderRow("In Black", inBlack, 0f..0.5f, reset = 0.1f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "inBlack"), fallback = "0") { deckSet(state, layer, index, "inBlack", "float", it) }
        DeckSliderRow("In White", inWhite, 0.5f..1f, reset = 0.85f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "inWhite"), fallback = "0") { deckSet(state, layer, index, "inWhite", "float", it) }
        DeckSliderRow("Gamma", gamma, 0.1f..3f, reset = 1f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "gamma"), fallback = "0") { deckSet(state, layer, index, "gamma", "float", it) }
        DeckSliderRow("Out Black", outBlack, 0f..0.5f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "outBlack"), fallback = "0") { deckSet(state, layer, index, "outBlack", "float", it) }
        DeckSliderRow("Out White", outWhite, 0.5f..1f, reset = 1f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "outWhite"), fallback = "0") { deckSet(state, layer, index, "outWhite", "float", it) }
    }
}

@Composable
private fun MixerPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "channelmixer")
    Column(deckCardModifier()) {
        DeckSectionHeader("Channel Mixer", IconMixer, "Per-channel gamma + offset")
        if (!EnsureEffectRow(state, layer, index, definition, "Channel Mixer")) return@Column
        val channels = listOf(
            Triple("Gamma R", "gammaRed", Color(0xFFE5484D)),
            Triple("Gamma G", "gammaGreen", Color(0xFF35C759)),
            Triple("Gamma B", "gammaBlue", Color(0xFF4E9BE6)),
        )
        // RGB balance bars: height encodes gamma relative to unity.
        Row(Modifier.fillMaxWidth().height(52.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            channels.forEach { (label, key, chColor) ->
                val v = deckValue(layer, index, key, 1f)
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.BottomCenter) {
                        val frac = ((v - 0.1f) / 2.9f).coerceIn(0.04f, 1f)
                        Box(
                            Modifier.fillMaxWidth(0.55f).fillMaxHeight(frac).clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                                .background(chColor.copy(alpha = 0.85f)),
                        )
                        Box(
                            Modifier.fillMaxHeight(0.31f)
                                .width(1.dp).background(Color.White.copy(alpha = 0.45f)),
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(label.takeLast(1), color = chColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        channels.forEach { (label, key, chColor) ->
            DeckSliderRow(label, deckValue(layer, index, key, 1f), 0.1f..3f, reset = 1f, accent = chColor, onFinished = { state.endGesture() }) {
                deckSet(state, layer, index, key, "float", it)
            }
        }
        DeckSliderRow("Offset", deckValue(layer, index, "offset", 0f), -0.5f..0.5f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "offset"), fallback = "0") { deckSet(state, layer, index, "offset", "float", it) }
    }
}

@Composable
private fun DeckSectionHeader(title: String, icon: ImageVector? = null, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                // Real Material glyph at readable size — no decorative chip disc.
                Icon(icon, null, Modifier.size(24.dp), tint = Am.Accent)
                Spacer(Modifier.width(9.dp))
            }
            Column(Modifier.weight(1f)) {
                // Left-aligned at a consistent indent; wraps to a second line
                // instead of clipping on narrow (portrait / docked) panels.
                Text(title.uppercase(), color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = true, maxLines = 2, lineHeight = 15.sp)
                if (subtitle != null) Text(subtitle, color = Am.HomeMid, fontSize = 10.sp, softWrap = true, maxLines = 2, lineHeight = 13.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(26.dp).height(1.dp).background(Am.Accent.copy(alpha = 0.6f)))
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f).height(1.dp).background(Am.HomeLine.copy(alpha = 0.5f)))
        }
    }
}

/** Grouped Resolve-style card chrome for a deck section: rounded panel,
 *  hairline border and generous padding. Content scrolls only in the outer
 *  deck column (never a nested verticalScroll). */
private fun deckCardModifier(): Modifier = Modifier.fillMaxWidth()
    .clip(RoundedCornerShape(12.dp)).background(Am.Card)
    .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
    .padding(8.dp)

@Composable
private fun DeckReadoutChip(text: String, icon: ImageVector? = null) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Am.FieldHi.copy(alpha = 0.45f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(15.dp), tint = Am.Accent)
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, softWrap = true, maxLines = 2, lineHeight = 13.sp)
    }
}

@Composable
private fun DeckActionTile(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.width(104.dp).clip(RoundedCornerShape(14.dp))
            .background(if (active) Am.Accent else Am.PanelInset)
            .border(1.dp, if (active) Am.Accent else Am.HomeLine.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .clickable { onClick() }.padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = if (active) Am.OnAccent else Am.Accent)
        Spacer(Modifier.height(6.dp))
        Text(
            label, color = if (active) Am.OnAccent else Am.HomeInk, fontSize = 10.sp,
            fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            lineHeight = 12.sp, maxLines = 2, softWrap = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun deckPanelIcon(panelIndex: Int): ImageVector = when (panelIndex) {
    1 -> IconLevels
    2 -> IconMixer
    3 -> IconSun
    4 -> IconQualifier
    5 -> IconCurve
    6 -> IconWarp
    7 -> IconSwapHoriz
    8 -> IconFilm
    9 -> IconScopes
    10 -> IconNodes
    11 -> IconLut
    12 -> IconPalette
    13 -> IconMatch
    14 -> IconMaskWindow
    else -> IconWheel
}

private fun fxIconFor(kind: FxKind): ImageVector = when (kind) {
    FxKind.Eq -> IconEqBands
    FxKind.LowPass -> IconFilterDown
    FxKind.HighPass -> IconFilterUp
    FxKind.Reverb -> IconReverbWaves
    FxKind.Echo -> IconEchoRepeat
    FxKind.Compressor -> IconCompressor
    FxKind.Gate -> IconGateStep
    FxKind.HighPitch -> IconArrowUp
    FxKind.LowPitch -> IconArrowDown
    FxKind.Voice -> IconMic
    FxKind.Vibrato -> IconVibratoWave
    FxKind.RingModulator -> IconRingMod
    FxKind.BassBoost -> IconEqBands
    FxKind.DeHum -> IconDeHum
    FxKind.Expander -> IconExpander
    FxKind.Clipper -> IconScissors
    FxKind.Chorus -> IconChorusRings
    FxKind.DeEsser -> IconWaveScope
    FxKind.EightD -> IconOrbit
    FxKind.Limiter -> IconLimiterCeiling
}

@Composable
private fun DeckSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    reset: Float? = null,
    accent: Color? = null,
    valueText: String? = null,
    keyOn: Boolean? = null,
    onKeyToggle: (() -> Unit)? = null,
    // Ends the undo gesture opened by keyed onChange writes (slider drags,
    // taps and the reset button alike): one history entry per gesture.
    onFinished: (() -> Unit)? = null,
    // Manual keyframe/easing controls, wired to the app's existing helpers.
    state: EditorState? = null,
    layer: Layer? = null,
    keyRef: PropRef? = null,
    fallback: String = "0",
    onChange: (Float) -> Unit,
) {
    // Labels are left-aligned at the row start and value readouts sit in a
    // right-aligned chip. On narrow panels (phone portrait, right-docked
    // landscape) the label/value line stacks above a full-width slider so
    // neither the label nor the slider thumb is squeezed/clipped.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val valueChip: @Composable () -> Unit = {
            Box(
                Modifier.widthIn(min = 54.dp).clip(RoundedCornerShape(8.dp))
                    .background(Am.FieldHi.copy(alpha = 0.4f)).padding(horizontal = 6.dp, vertical = 3.dp),
                Alignment.Center,
            ) {
                Text(
                    valueText ?: "%.2f".format(value), color = Am.HomeInk, fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        val resetButton: @Composable () -> Unit = {
            if (reset != null) {
                Box(
                    Modifier.padding(start = 6.dp).size(32.dp).clip(RoundedCornerShape(8.dp))
                        .background(Am.FieldHi.copy(alpha = 0.45f))
                        .clickable { onChange(reset); onFinished?.invoke() },
                    Alignment.Center,
                ) { Icon(IconResetArrow, "Reset $label", Modifier.size(18.dp), tint = Am.HomeMid) }
            }
        }
        val keyState = state
        val keyLayer = layer
        val keyProp = keyRef
        val manualKey = keyState != null && keyLayer != null && keyProp != null
        val hasKey = if (keyLayer != null && keyProp != null) keyLayer.onKeyframe(keyProp) else false
        val keyButton: @Composable () -> Unit = {
            if (onKeyToggle != null || manualKey) {
                Box(
                    Modifier.padding(start = 6.dp).size(32.dp).clip(RoundedCornerShape(8.dp))
                        .background(Am.FieldHi.copy(alpha = 0.45f))
                        .clickable {
                            if (onKeyToggle != null) onKeyToggle()
                            else if (keyState != null && keyProp != null) {
                                keyState.keyTarget = KeyTarget(keyProp, fallback)
                                keyState.toggleKeyframe()
                            }
                        },
                    Alignment.Center,
                ) {
                    val active = if (manualKey) hasKey else keyOn == true
                    Icon(
                        if (active) PanelIcons.KeyframeRemove else PanelIcons.Keyframe,
                        stringResource(if (active) R.string.a11y_remove_keyframe else R.string.a11y_add_keyframe),
                        Modifier.size(18.dp), tint = if (active) Am.Accent else Am.HomeMid,
                    )
                }
            }
            if (manualKey) {
                Box(
                    Modifier.padding(start = 6.dp).size(32.dp).clip(RoundedCornerShape(8.dp))
                        .background(Am.FieldHi.copy(alpha = 0.45f))
                        .clickable {
                            keyState.keyTarget = KeyTarget(keyProp, fallback)
                            if (keyLayer.easing(keyProp) != null) keyState.openEasing(keyLayer, keyProp)
                            else keyState.hintEasing(keyLayer.keyframes(keyProp).size)
                        },
                    Alignment.Center,
                ) {
                    Icon(PanelIcons.Easing, stringResource(R.string.a11y_easing), Modifier.size(18.dp), tint = Am.HomeMid)
                }
            }
        }
        if (maxWidth < 380.dp) {
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        label, color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        softWrap = true, maxLines = 2, lineHeight = 15.sp, modifier = Modifier.weight(1f),
                    )
                    valueChip()
                    keyButton()
                    resetButton()
                }
                DeckSlider(
                    value, range, onChange, Modifier.fillMaxWidth().height(30.dp),
                    accentColor = accent ?: Am.Accent, reset = reset, onFinished = onFinished,
                )
            }
        } else {
            Row(Modifier.fillMaxWidth().height(38.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label, color = Am.HomeInk, fontSize = 12.sp,
                    modifier = Modifier.width(112.dp), maxLines = 1, softWrap = false,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                DeckSlider(value, range, onChange, Modifier.weight(1f).height(30.dp), accentColor = accent ?: Am.Accent, reset = reset, onFinished = onFinished)
                Box(Modifier.padding(start = 6.dp), Alignment.Center) { valueChip() }
                keyButton()
                resetButton()
            }
        }
    }
}

/** Value readout for an FX parameter, mirroring AudioEffectsPanel's units. */
private fun fxParamText(param: app.absentmotion.audio.FxParam, v: Float): String = when (param.unit) {
    "Hz" -> if (v >= 1000f) "%.2f kHz".format(v / 1000f) else "%.0f Hz".format(v)
    "dB" -> "%.1f dB".format(v)
    "st" -> "%+.1f st".format(v)
    "ms" -> if (v < 10f) "%.1f ms".format(v) else "%.0f ms".format(v)
    "%" -> "%.0f%%".format(v * 100f)
    ":1" -> "%.1f:1".format(v)
    "Q" -> "%.2f".format(v)
    "rev/s" -> "%.2f".format(v)
    else -> "%.2f".format(v)
}

/** Log-scale fraction (0..1) for [param] at [v], and its inverse. */
private fun fxLogFraction(param: app.absentmotion.audio.FxParam, v: Float): Float =
    (kotlin.math.ln((v / param.min).toDouble()) / kotlin.math.ln((param.max / param.min).toDouble())).toFloat().coerceIn(0f, 1f)

private fun fxLogValue(param: app.absentmotion.audio.FxParam, fraction: Float): Float =
    param.min * (param.max / param.min).pow(fraction.coerceIn(0f, 1f))

@Composable
private fun DeckSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = Am.Accent,
    reset: Float? = null,
    // Called once when the gesture ends (drag release/cancel, tap,
    // double-tap reset) so keyed onChange writes coalesce into one
    // history entry per gesture instead of one per tick.
    onFinished: (() -> Unit)? = null,
) {
    val fraction = ((value - range.start) / (range.endInclusive - range.start).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
    Canvas(
        modifier.pointerInput(range, reset) {
            detectTapGestures(
                onDoubleTap = { if (reset != null) { onChange(reset); onFinished?.invoke() } },
                onTap = { at -> onChange(range.start + (at.x / size.width).coerceIn(0f, 1f) * (range.endInclusive - range.start)); onFinished?.invoke() },
            )
        }.pointerInput(range) {
            detectDragGestures(
                onDrag = { change, _ -> onChange(range.start + (change.position.x / size.width).coerceIn(0f, 1f) * (range.endInclusive - range.start)) },
                onDragEnd = { onFinished?.invoke() },
                onDragCancel = { onFinished?.invoke() },
            )
        },
    ) {
        val y = size.height / 2
        drawRoundRect(Am.FieldHi.copy(alpha = 0.75f), Offset(0f, y - 3.dp.toPx()), Size(size.width, 6.dp.toPx()), CornerRadius(3.dp.toPx()))
        // Quarter ticks under the track.
        for (i in 0..4) {
            val tx = size.width * i / 4f
            drawLine(
                Color.White.copy(alpha = 0.28f),
                Offset(tx, y + 5.dp.toPx()), Offset(tx, y + 8.dp.toPx()), 1.dp.toPx(),
            )
        }
        val x = fraction * size.width
        drawRoundRect(accentColor, Offset(0f, y - 3.dp.toPx()), Size(x.coerceAtLeast(6.dp.toPx()), 6.dp.toPx()), CornerRadius(3.dp.toPx()))
        // Center tick on bipolar ranges (Resolve sliders notch at zero).
        if (range.start < 0f && range.endInclusive > 0f) {
            val cx = (-range.start / (range.endInclusive - range.start).coerceAtLeast(0.0001f)) * size.width
            drawLine(
                Color.White.copy(alpha = 0.55f),
                Offset(cx, y - 6.dp.toPx()), Offset(cx, y + 6.dp.toPx()),
                1.dp.toPx(),
            )
        }
        drawCircle(Color.Black.copy(alpha = 0.3f), 7.5.dp.toPx(), Offset(x, y + 1.2.dp.toPx()))
        drawCircle(Color.White, 7.5.dp.toPx(), Offset(x, y))
        drawCircle(accentColor, 7.5.dp.toPx(), Offset(x, y), style = Stroke(1.8.dp.toPx()))
        drawCircle(accentColor, 2.4.dp.toPx(), Offset(x, y))
    }
}

private data class ScopeData(
    val histR: FloatArray, val histG: FloatArray, val histB: FloatArray,
    val lumaMin: FloatArray, val lumaMax: FloatArray,
    val xy: FloatArray = FloatArray(0),
    val parRMin: FloatArray = FloatArray(0), val parRMax: FloatArray = FloatArray(0),
    val parGMin: FloatArray = FloatArray(0), val parGMax: FloatArray = FloatArray(0),
    val parBMin: FloatArray = FloatArray(0), val parBMax: FloatArray = FloatArray(0),
)

@Composable
internal fun ScopesPanel(state: EditorState, layer: Layer) {
    val context = LocalContext.current
    val fill = layer.mediaFill
    if (fill == null) {
        Column(deckCardModifier()) {
            DeckSectionHeader("Scopes", IconScopes, "Histogram · Waveform · CIE · Parade")
            Text(stringResource(R.string.deck_select_layer), color = Am.HomeMid, fontSize = 13.sp)
        }
        return
    }
    val mediaTime = (fill.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)
    val scopes by produceState<ScopeData?>(null, fill.uri, mediaTime / 1000) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val grabber = openGrabber(context, Uri.parse(openableUri(fill.uri)))
                try {
                    val frame = grabber.scaledFrame(mediaTime.toLong() * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 256, 144) ?: return@runCatching null
                    computeScopes(frame).also { frame.recycle() }
                } finally {
                    grabber.release()
                }
            }.getOrNull()
        }
    }
    val data = scopes
    // Standalone in the landscape right pane the available height is short
    // and finite: shrink the scopes and scroll inside the card. Inside the
    // Color deck's own scroll the height is unbounded, so no nested scroll.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxHeight < 360.dp
        Column(deckCardModifier().then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier)) {
        DeckSectionHeader("Scopes", IconScopes, "Histogram · Waveform · CIE xy · Parade")
        if (data == null) {
            Box(
                Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                    .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(IconScopes, null, Modifier.size(28.dp), tint = Am.HomeMid)
                    Spacer(Modifier.height(6.dp))
                    Text("Reading frame…", color = Am.HomeMid, fontSize = 11.sp)
                }
            }
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scopeH = if (compact) 104.dp else if (maxWidth < 380.dp) 150.dp else 190.dp
            Row(Modifier.fillMaxWidth().height(scopeH), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val bins = data.histR.size
                        val maxY = (data.histR + data.histG + data.histB).maxOrNull() ?: 1f
                        val drawHist = { hist: FloatArray, color: Color ->
                            val path = Path()
                            path.moveTo(6.dp.toPx(), size.height - 6.dp.toPx())
                            for (i in 0 until bins) {
                                val x = 6.dp.toPx() + i * (size.width - 12.dp.toPx()) / bins
                                val y = size.height - 6.dp.toPx() - (hist[i] / maxY) * (size.height - 16.dp.toPx())
                                path.lineTo(x, y)
                            }
                            path.lineTo(size.width - 6.dp.toPx(), size.height - 6.dp.toPx())
                            path.close()
                            drawPath(path, color.copy(alpha = 0.55f))
                        }
                        drawHist(data.histR, Color(0xE6E5484D))
                        drawHist(data.histG, Color(0xE650C878))
                        drawHist(data.histB, Color(0xE64E9BE6))
                        drawRoundRect(Am.HomeLine.copy(alpha = 0.35f), Offset.Zero, size, CornerRadius(14.dp.toPx()), style = Stroke(1.dp.toPx()))
                    }
                    Text("HIST", color = Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                            .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp))
                }
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val cols = data.lumaMin.size
                        for (i in 0 until cols) {
                            val x = 6.dp.toPx() + i * (size.width - 12.dp.toPx()) / cols
                            val top = size.height - 6.dp.toPx() - data.lumaMax[i] * (size.height - 16.dp.toPx())
                            val bottom = size.height - 6.dp.toPx() - data.lumaMin[i] * (size.height - 16.dp.toPx())
                            drawLine(Color(0xFFBFE3C8), Offset(x, top), Offset(x, bottom), strokeWidth = 2.dp.toPx())
                        }
                        drawRoundRect(Am.HomeLine.copy(alpha = 0.35f), Offset.Zero, size, CornerRadius(14.dp.toPx()), style = Stroke(1.dp.toPx()))
                    }
                    Text("WAVE", color = Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                            .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp))
                }
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        fun px(x: Float) = 6.dp.toPx() + x / 0.85f * (size.width - 12.dp.toPx())
                        fun py(y: Float) = size.height - 6.dp.toPx() - y / 0.95f * (size.height - 12.dp.toPx())
                        val locus = listOf(
                            0.1741f to 0.0050f, 0.1714f to 0.0051f, 0.1644f to 0.0130f, 0.1566f to 0.0177f,
                            0.0913f to 0.1327f, 0.0082f to 0.5384f, 0.0743f to 0.8338f, 0.2296f to 0.7543f,
                            0.3731f to 0.6368f, 0.5122f to 0.4866f, 0.6915f to 0.3083f, 0.7260f to 0.2747f,
                            0.7190f to 0.2809f, 0.7350f to 0.2650f,
                        )
                        val locusPath = Path()
                        locus.forEachIndexed { i, (lx, ly) ->
                            val point = Offset(px(lx), py(ly))
                            if (i == 0) locusPath.moveTo(point.x, point.y) else locusPath.lineTo(point.x, point.y)
                        }
                        locusPath.close()
                        drawPath(locusPath, Color.White.copy(alpha = 0.45f), style = Stroke(1.dp.toPx()))
                        fun triangle(r: Offset, g: Offset, b: Offset, color: Color) {
                            val path = Path().apply {
                                moveTo(px(r.x), py(r.y)); lineTo(px(g.x), py(g.y)); lineTo(px(b.x), py(b.y)); close()
                            }
                            drawPath(path, color, style = Stroke(1.dp.toPx()))
                        }
                        triangle(Offset(0.64f, 0.33f), Offset(0.30f, 0.60f), Offset(0.15f, 0.06f), Am.Accent)
                        triangle(Offset(0.680f, 0.320f), Offset(0.265f, 0.690f), Offset(0.150f, 0.060f), Color.White.copy(alpha = 0.4f))
                        val white = Offset(px(0.3127f), py(0.3290f))
                        drawLine(Color.White, Offset(white.x - 4.dp.toPx(), white.y), Offset(white.x + 4.dp.toPx(), white.y), 1.dp.toPx())
                        drawLine(Color.White, Offset(white.x, white.y - 4.dp.toPx()), Offset(white.x, white.y + 4.dp.toPx()), 1.dp.toPx())
                        var i = 0
                        while (i + 1 < data.xy.size) {
                            drawCircle(Color(0xFFBFE3C8).copy(alpha = 0.55f), 1.6.dp.toPx(), Offset(px(data.xy[i]), py(data.xy[i + 1])))
                            i += 2
                        }
                        drawRoundRect(Am.HomeLine.copy(alpha = 0.35f), Offset.Zero, size, CornerRadius(14.dp.toPx()), style = Stroke(1.dp.toPx()))
                    }
                    Text("CIE xy", color = Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                            .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp))
                }
            }
            if (data.parRMin.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.fillMaxWidth().height(if (compact) 72.dp else 110.dp).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val cols = data.parRMin.size
                        fun channel(mins: FloatArray, maxs: FloatArray, color: Color) {
                            for (i in 0 until cols) {
                                val x = 6.dp.toPx() + i * (size.width - 12.dp.toPx()) / cols
                                val top = size.height - 6.dp.toPx() - maxs[i] * (size.height - 12.dp.toPx())
                                val bottom = size.height - 6.dp.toPx() - mins[i] * (size.height - 12.dp.toPx())
                                drawLine(color, Offset(x, top), Offset(x, bottom), strokeWidth = 2.dp.toPx())
                            }
                        }
                        channel(data.parRMin, data.parRMax, Color(0xFFE5484D))
                        channel(data.parGMin, data.parGMax, Color(0xFF35C759))
                        channel(data.parBMin, data.parBMax, Color(0xFF4E9BE6))
                        drawRoundRect(Am.HomeLine.copy(alpha = 0.35f), Offset.Zero, size, CornerRadius(14.dp.toPx()), style = Stroke(1.dp.toPx()))
                    }
                    Text("RGB PARADE", color = Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                            .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp))
                }
            }
        }
        }
    }
}

private fun computeScopes(bitmap: Bitmap): ScopeData {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val bins = 64
    val histR = FloatArray(bins); val histG = FloatArray(bins); val histB = FloatArray(bins)
    val cols = 96
    val lumaMin = FloatArray(cols) { 1f }
    val lumaMax = FloatArray(cols)
    val parRMin = FloatArray(cols) { 1f }; val parRMax = FloatArray(cols)
    val parGMin = FloatArray(cols) { 1f }; val parGMax = FloatArray(cols)
    val parBMin = FloatArray(cols) { 1f }; val parBMax = FloatArray(cols)
    val xy = ArrayList<Float>()
    for (y in 0 until h) {
        for (x in 0 until w) {
            val c = pixels[y * w + x]
            val r = (c shr 16 and 0xFF) / 255f
            val g = (c shr 8 and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            histR[(r * (bins - 1)).roundToInt()]++
            histG[(g * (bins - 1)).roundToInt()]++
            histB[(b * (bins - 1)).roundToInt()]++
            val ci = (x * cols / w).coerceIn(0, cols - 1)
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            if (luma < lumaMin[ci]) lumaMin[ci] = luma
            if (luma > lumaMax[ci]) lumaMax[ci] = luma
            if (r < parRMin[ci]) parRMin[ci] = r
            if (r > parRMax[ci]) parRMax[ci] = r
            if (g < parGMin[ci]) parGMin[ci] = g
            if (g > parGMax[ci]) parGMax[ci] = g
            if (b < parBMin[ci]) parBMin[ci] = b
            if (b > parBMax[ci]) parBMax[ci] = b
            if ((y * w + x) % 13 == 0) {
                val lr = r.pow(2.2f); val lg = g.pow(2.2f); val lb = b.pow(2.2f)
                val xx = lr * 0.4124f + lg * 0.3576f + lb * 0.1805f
                val yy = lr * 0.2126f + lg * 0.7152f + lb * 0.0722f
                val zz = lr * 0.0193f + lg * 0.1192f + lb * 0.9505f
                val sum = xx + yy + zz
                if (sum > 0.0001f) { xy += xx / sum; xy += yy / sum }
            }
        }
    }
    return ScopeData(histR, histG, histB, lumaMin, lumaMax, xy.toFloatArray(), parRMin, parRMax, parGMin, parGMax, parBMin, parBMax)
}

// ------------------------------------------------------------------ Audio

@Composable
internal fun AudioDeck(state: EditorState, modifier: Modifier = Modifier, dockedRight: Boolean = false, showClose: Boolean = true) {
    // Fairlight-style tabs: Tracks (gain/mute/pan per track), Mixer (vertical
    // strips) and FX (per-track effects, buses, loudness, MIDI). The meter
    // bridge stays pinned above the tabs so levels are always visible.
    // On narrow panels (phone portrait, right-docked landscape) the title
    // and the segmented tabs stack on separate full-width rows; the old
    // single row reserved 110dp for the deck-switch bar and squeezed the
    // FAIRLIGHT title and tabs to nothing at 320dp. On short decks
    // (compact landscape) the header collapses to one row and the meter
    // bridge compacts itself (see MeterBridge).
    val tracks = state.scene.layers
    var previousGain by remember { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    var tab by remember { mutableStateOf(0) }
    // Reserve room for the floating deck bar (+ close) only when the host
    // shows it (showClose == false); the header's own close needs none.
    val endPad = if (dockedRight || showClose) 0.dp else 168.dp
    BoxWithConstraints(modifier) {
        val narrow = maxWidth < 500.dp
        val compactH = maxHeight < 240.dp
        // Short decks (compact landscape bottom/docked) scroll as a whole:
        // header + meter bridge + a bounded tab area, so every control is
        // reachable by scrolling the deck itself. Taller decks keep the
        // pinned header/bridge with the tab content weighted between them.
        Column(
            Modifier.fillMaxSize()
                .then(if (compactH) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            val tabMod = if (compactH) Modifier.fillMaxWidth().height(220.dp) else Modifier.weight(1f).fillMaxWidth()
            val tabIcons = listOf(IconMusicNotes, IconMixer, IconWand)
            val tabLabels = listOf("Tracks", "Mixer", "FX")
            if (narrow && compactH) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconAudioWave, null, Modifier.size(24.dp), tint = Am.Accent)
                    Spacer(Modifier.width(8.dp))
                    Text("FAIRLIGHT", color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    Spacer(Modifier.width(10.dp))
                    Row(
                        Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp)).padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        tabLabels.forEachIndexed { index, label ->
                            val on = tab == index
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(11.dp)).background(if (on) Am.Accent else Color.Transparent)
                                    .clickable { tab = index }.padding(horizontal = 6.dp, vertical = 6.dp),
                                Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(tabIcons[index], null, Modifier.size(16.dp), tint = if (on) Am.OnAccent else Am.HomeMid)
                                    Spacer(Modifier.width(4.dp))
                                    Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                                }
                            }
                        }
                    }
                    if (dockedRight) {
                        Box(
                            Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).background(Am.Card)
                                .clickable { state.settings.deckDockRight = false }.size(36.dp),
                            Alignment.Center,
                        ) {
                            Icon(IconDockBottom, "Undock deck to bottom", Modifier.size(20.dp), tint = Am.HomeInk)
                        }
                    }
                    if (dockedRight || showClose) {
                        DeckCloseButton(state, Modifier.padding(start = 6.dp).size(38.dp))
                    }
                }
            } else if (narrow) {
                Row(
                    Modifier.fillMaxWidth().padding(end = endPad),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(IconAudioWave, null, Modifier.size(26.dp), tint = Am.Accent)
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text("FAIRLIGHT", color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = false)
                        Text(stringResource(R.string.deck_audio), color = Am.HomeMid, fontSize = 9.sp, softWrap = true, maxLines = 1)
                    }
                    if (dockedRight) {
                        Box(
                            Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).background(Am.Card)
                                .clickable { state.settings.deckDockRight = false }.size(36.dp),
                            Alignment.Center,
                        ) {
                            Icon(IconDockBottom, "Undock deck to bottom", Modifier.size(20.dp), tint = Am.HomeInk)
                        }
                    }
                    if (dockedRight || showClose) {
                        DeckCloseButton(state, Modifier.padding(start = 6.dp).size(38.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp)).padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    tabLabels.forEachIndexed { index, label ->
                        val on = tab == index
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(11.dp)).background(if (on) Am.Accent else Color.Transparent)
                                .clickable { tab = index }.padding(horizontal = 8.dp, vertical = 7.dp),
                            Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(tabIcons[index], null, Modifier.size(16.dp), tint = if (on) Am.OnAccent else Am.HomeMid)
                                Spacer(Modifier.width(5.dp))
                                Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                            }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(end = endPad), verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconAudioWave, null, Modifier.size(26.dp), tint = Am.Accent)
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text("FAIRLIGHT", color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = false)
                        Text(stringResource(R.string.deck_audio), color = Am.HomeMid, fontSize = 9.sp, softWrap = true, maxLines = 1)
                    }
                    Row(
                        Modifier.clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp)).padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        tabLabels.forEachIndexed { index, label ->
                            val on = tab == index
                            Box(
                                Modifier.clip(RoundedCornerShape(11.dp)).background(if (on) Am.Accent else Color.Transparent)
                                    .clickable { tab = index }.padding(horizontal = 11.dp, vertical = 6.dp),
                                Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(tabIcons[index], null, Modifier.size(15.dp), tint = if (on) Am.OnAccent else Am.HomeMid)
                                    Spacer(Modifier.width(5.dp))
                                    Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                                }
                            }
                        }
                    }
                    if (dockedRight) {
                        Box(
                            Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).background(Am.Card)
                                .clickable { state.settings.deckDockRight = false }.size(36.dp),
                            Alignment.Center,
                        ) {
                            Icon(IconDockBottom, "Undock deck to bottom", Modifier.size(20.dp), tint = Am.HomeInk)
                        }
                    }
                    if (dockedRight || showClose) {
                        DeckCloseButton(state, Modifier.padding(start = 6.dp).size(38.dp))
                    }
                }
            }
            MeterBridge(state, dockedRight, reserveBar = !dockedRight && !showClose)
            Spacer(Modifier.height(8.dp))
            when (tab) {
                1 -> Box(tabMod) {
                    MixerStrips(state)
                }
                2 -> Column(
                    tabMod.verticalScroll(rememberScrollState()),
                ) {
                    FairlightExtras(state)
                }
                else -> {
                    if (tracks.isEmpty()) {
                        Text(stringResource(R.string.deck_no_audio), color = Am.HomeMid, fontSize = 13.sp, softWrap = true, modifier = Modifier.padding(top = 16.dp))
                    } else {
                        Column(
                            tabMod.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            tracks.forEachIndexed { index, track ->
                                val selected = state.selectedId == track.id
                                val capable = track.kind == "audio" || track.mediaFill?.video == true
                                val gain = track.gain
                                val muted = gain <= 0f
                                val mix = track.stereoMix
                                val pan = ((mix.leftPan + mix.rightPan) / 2f).coerceIn(-1f, 1f)
                                val panText = when {
                                    pan < -0.02f -> "L %.0f%%".format(-pan * 100f)
                                    pan > 0.02f -> "R %.0f%%".format(pan * 100f)
                                    else -> "C"
                                }
                                // Two-line track card: identity + level on the
                                // first line, full-width Gain and Pan sliders
                                // below, so no control is squeezed at 320dp.
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                        .background(if (selected) Am.Card else Am.Card.copy(alpha = 0.7f))
                                        .border(1.dp, if (selected) Am.Accent else Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                                        .clickable { state.selectedId = track.id }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.width(4.dp).height(34.dp).clip(RoundedCornerShape(2.dp)).background(if (capable) Am.AudioBar else Am.FieldHi))
                                        Spacer(Modifier.width(9.dp))
                                        Box(Modifier.size(width = 30.dp, height = 22.dp).clip(RoundedCornerShape(7.dp)).background(Am.AudioBar), Alignment.Center) {
                                            Text("A${index + 1}", color = Am.OnAudioBar, fontSize = 9.sp, fontWeight = FontWeight.Bold, softWrap = false)
                                        }
                                        Spacer(Modifier.width(9.dp))
                                        Column(Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    if (track.kind == "audio") IconSpeaker else IconFilm, null, Modifier.size(15.dp),
                                                    tint = if (capable) Am.Accent else Am.HomeMid,
                                                )
                                                Spacer(Modifier.width(5.dp))
                                                Text(
                                                    track.label.ifBlank { "A${index + 1}" },
                                                    color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                                    softWrap = false,
                                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            Spacer(Modifier.height(4.dp))
                                            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                                                val segs = 12
                                                val frac = if (capable) (gain / MAX_GAIN).coerceIn(0f, 1f) else 0f
                                                val lit = (frac * segs).roundToInt().coerceIn(0, segs)
                                                val segW = size.width / segs
                                                for (i in 0 until segs) {
                                                    val c = when {
                                                        i < 8 -> Color(0xFF35C759)
                                                        i < 10 -> Color(0xFFFFCC00)
                                                        else -> Color(0xFFFF3B30)
                                                    }
                                                    drawRoundRect(
                                                        if (i < lit) c else Am.FieldHi.copy(alpha = 0.35f),
                                                        Offset(i * segW + segW * 0.08f, 0f),
                                                        Size(segW * 0.84f, size.height),
                                                        CornerRadius(2.dp.toPx()),
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            Modifier.widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                                                .background(Am.FieldHi.copy(alpha = 0.4f)).padding(horizontal = 5.dp, vertical = 3.dp),
                                            Alignment.Center,
                                        ) {
                                            Text(
                                                "${(gain * 100).roundToInt()}%", color = Am.HomeInk, fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold, softWrap = false, maxLines = 1,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            )
                                        }
                                        if (capable) Box(
                                            Modifier.padding(start = 6.dp).size(34.dp).clip(RoundedCornerShape(9.dp))
                                                .background(if (muted) Color(0xFFE5484D) else Am.PanelInset)
                                                .border(1.dp, if (muted) Color(0xFFE5484D) else Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                                                .clickable {
                                                    state.selectedId = track.id
                                                    if (muted) state.setGain(previousGain[track.id] ?: 1f)
                                                    else {
                                                        previousGain = previousGain + (track.id to gain)
                                                        state.setGain(0f)
                                                    }
                                                },
                                            Alignment.Center,
                                        ) {
                                            Icon(
                                                if (muted) IconMuteX else IconSpeaker,
                                                if (muted) "Unmute track" else "Mute track",
                                                Modifier.size(19.dp),
                                                tint = if (muted) Color.White else Am.HomeInk,
                                            )
                                        }
                                    }
                                    if (capable) {
                                        Spacer(Modifier.height(4.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                "Gain", color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                                                softWrap = false, modifier = Modifier.width(44.dp),
                                            )
                                            DeckSlider(
                                                value = gain,
                                                range = 0f..MAX_GAIN,
                                                onChange = {
                                                    if (state.selectedId != track.id) state.selectedId = track.id
                                                    state.setGain(it, "deck-gain-${track.id}")
                                                },
                                                modifier = Modifier.weight(1f).height(28.dp),
                                                onFinished = { state.endGesture() },
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Row(
                                                Modifier.width(44.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(IconPanBalance, null, Modifier.size(14.dp), tint = Am.HomeMid)
                                                Spacer(Modifier.width(3.dp))
                                                Text("Pan", color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                                            }
                                            DeckSlider(
                                                value = pan,
                                                range = -1f..1f,
                                                onChange = { value ->
                                                    if (state.selectedId != track.id) state.selectedId = track.id
                                                    state.editSelected("deck-pan-${track.id}") {
                                                        it.withValue(StereoLeftPanRef, formatFloats(floatArrayOf(value)))
                                                            .withValue(StereoRightPanRef, formatFloats(floatArrayOf(value)))
                                                    }
                                                },
                                                modifier = Modifier.weight(1f).height(28.dp),
                                                reset = 0f,
                                                onFinished = { state.endGesture() },
                                            )
                                            Box(
                                                Modifier.padding(start = 6.dp).widthIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
                                                    .background(Am.FieldHi.copy(alpha = 0.4f)).padding(horizontal = 5.dp, vertical = 3.dp),
                                                Alignment.Center,
                                            ) {
                                                Text(
                                                    panText, color = Am.HomeInk, fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold, softWrap = false, maxLines = 1,
                                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Curves / Warper / Space / Film

@Composable
private fun CurvesPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "curves")
    Column(deckCardModifier()) {
        val modes = listOf("Custom", "Hue→Hue", "Hue→Sat", "Hue→Luma", "Luma→Sat", "Sat→Sat")
        val channels = listOf("Luma", "Red", "Green", "Blue")
        val modeV = deckValue(layer, index, "mode", 0f).roundToInt().coerceIn(0, modes.lastIndex)
        val channelV = deckValue(layer, index, "channel", 0f).roundToInt().coerceIn(0, channels.lastIndex)
        DeckSectionHeader(
            if (modeV == 0) "Curves — Custom ${channels[channelV]}" else "Curves — ${modes[modeV]}",
            IconCurve,
            "Drag points · Histogram backdrop",
        )
        if (!EnsureEffectRow(state, layer, index, definition, "Curves")) return
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            modes.forEachIndexed { i, label ->
                val on = modeV == i
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card)
                        .clickable { deckSet(state, layer, index, "mode", "float", i.toFloat()); state.endGesture() }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    Alignment.Center,
                ) { Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
        }
        if ((modeV == 0)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                channels.forEachIndexed { i, label ->
                    val on = channelV == i
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card)
                            .clickable { deckSet(state, layer, index, "channel", "float", i.toFloat()); state.endGesture() }
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                        Alignment.Center,
                    ) { Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
                }
            }
        }
        val ys = FloatArray(5) { deckValue(layer, index, "y$it", it / 4f) }
        val context = LocalContext.current
        val fill = layer.mediaFill
        val histBins by produceState<List<Float>?>(null, fill?.uri, layer.id) {
            val f = fill
            value = if (f == null) null else withContext(Dispatchers.IO) {
                runCatching {
                    val frame = grabFrameBitmap(context, f.uri, 0) ?: return@runCatching null
                    try {
                        val w = frame.width; val hgt = frame.height
                        val pixels = IntArray(w * hgt)
                        frame.getPixels(pixels, 0, w, 0, 0, w, hgt)
                        val bins = FloatArray(32)
                        for (c in pixels) {
                            val luma = (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f
                            bins[(luma * 31.999f).toInt().coerceIn(0, 31)]++
                        }
                        val max = bins.maxOrNull() ?: 1f
                        bins.map { it / max.coerceAtLeast(1f) }
                    } finally {
                        frame.recycle()
                    }
                }.getOrNull()
            }
        }
        Canvas(
            Modifier.fillMaxWidth().height(128.dp).clip(RoundedCornerShape(14.dp))
                .border(1.dp, Am.HomeLine.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                .pointerInput(index) {
                    detectDragGestures(
                        onDrag = { change, _ ->
                            val fx = (change.position.x / size.width).coerceIn(0f, 1f)
                            val fy = 1f - (change.position.y / size.height).coerceIn(0f, 1f)
                            val nearest = (0..4).minByOrNull { kotlin.math.abs(it / 4f - fx) } ?: 2
                            // One gesture key for the whole drag (not per point):
                            // crossing points mid-drag stays a single undo entry.
                            deckSet(state, layer, index, "y$nearest", "float", fy.coerceIn(0f, 1f), key = "deck-curves-${layer.id}-$index")
                        },
                        onDragEnd = { state.endGesture() },
                        onDragCancel = { state.endGesture() },
                    )
                },
        ) {
            drawRoundRect(Am.PanelInset, Offset.Zero, size, CornerRadius(14.dp.toPx()))
            val plotW = size.width - 12.dp.toPx()
            val plotH = size.height - 12.dp.toPx()
            fun px(x: Float) = 6.dp.toPx() + x * plotW
            fun py(y: Float) = size.height - 6.dp.toPx() - y * plotH
            val stepX = size.width / 4f
            for (i in 0..4) {
                drawLine(Am.FieldHi.copy(alpha = 0.5f), Offset(stepX * i, 6.dp.toPx()), Offset(stepX * i, size.height - 6.dp.toPx()), 1.dp.toPx())
                drawLine(Am.FieldHi.copy(alpha = 0.5f), Offset(6.dp.toPx(), size.height * i / 4f), Offset(size.width - 6.dp.toPx(), size.height * i / 4f), 1.dp.toPx())
            }
            // Identity diagonal reference.
            for (i in 0 until 10 step 2) {
                val x0 = i / 10f; val x1 = (i + 1) / 10f
                drawLine(Color.White.copy(alpha = 0.22f), Offset(px(x0), py(x0)), Offset(px(x1), py(x1)), 1.dp.toPx())
            }
            // Luminance histogram backdrop (like Resolve's curves view).
            histBins?.let { bins ->
                val bw = plotW / bins.size
                bins.forEachIndexed { b, v ->
                    val bh = v.coerceIn(0f, 1f) * plotH * 0.92f
                    if (bh > 1f) {
                        drawRect(
                            Am.Accent.copy(alpha = 0.20f),
                            Offset(6.dp.toPx() + b * bw, size.height - 6.dp.toPx() - bh),
                            Size(bw.coerceAtLeast(1f), bh),
                        )
                    }
                }
            }
            // Fritsch-Carlson monotone cubic: the same tangents the curves
            // shader evaluates, so the drawn bezier IS the applied curve.
            val sec = FloatArray(4) { (ys[it + 1] - ys[it]) * 4f }
            val tan = FloatArray(5)
            tan[0] = sec[0]; tan[4] = sec[3]
            for (i in 1..3) tan[i] = if (sec[i - 1] * sec[i] <= 0f) 0f else (sec[i - 1] + sec[i]) * 0.5f
            for (seg in 0..3) {
                val d = sec[seg]
                if (kotlin.math.abs(d) < 1e-9f) {
                    tan[seg] = 0f; tan[seg + 1] = 0f
                } else {
                    val a = tan[seg] / d; val b = tan[seg + 1] / d
                    val h = a * a + b * b
                    if (h > 9f) {
                        val k = 3f / sqrt(h)
                        tan[seg] = k * a * d; tan[seg + 1] = k * b * d
                    }
                }
            }
            fun curveY(x: Float): Float {
                val t = (x * 4f).coerceIn(0f, 4f)
                val seg = minOf(t.toInt(), 3)
                val u = t - seg
                val u2 = u * u; val u3 = u2 * u
                val h00 = 2f * u3 - 3f * u2 + 1f
                val h10 = u3 - 2f * u2 + u
                val h01 = -2f * u3 + 3f * u2
                val h11 = u3 - u2
                return h00 * ys[seg] + h10 * 0.25f * tan[seg] + h01 * ys[seg + 1] + h11 * 0.25f * tan[seg + 1]
            }
            val path = Path()
            val fillPath = Path()
            for (i in 0..60) {
                val x = i / 60f
                val pxx = px(x); val pyy = py(curveY(x).coerceIn(0f, 1f))
                if (i == 0) {
                    path.moveTo(pxx, pyy); fillPath.moveTo(pxx, pyy)
                } else {
                    path.lineTo(pxx, pyy); fillPath.lineTo(pxx, pyy)
                }
            }
            fillPath.lineTo(px(1f), py(0f)); fillPath.lineTo(px(0f), py(0f)); fillPath.close()
            drawPath(fillPath, Am.Accent.copy(alpha = 0.16f))
            drawPath(path, Am.Accent, style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx()))
            for (i in 0..4) {
                val pxx = px(i / 4f); val pyy = py(ys[i])
                val dx = 11.dp.toPx()
                val dy = tan[i] * (dx / plotW) * plotH
                drawLine(Color.White.copy(alpha = 0.55f), Offset(pxx - dx, pyy + dy), Offset(pxx + dx, pyy - dy), 1.2.dp.toPx())
                drawCircle(Color.White, 9.dp.toPx(), Offset(pxx, pyy))
                drawCircle(Am.Accent, 5.dp.toPx(), Offset(pxx, pyy))
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeckReadoutChip(ys.joinToString(" · ") { "%.2f".format(it) }, IconCurve)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f))
                    .clickable {
                        deckSetAll(
                            state, layer, index, "deck-curves-${layer.id}-$index",
                            (0..4).map { Triple("y$it", "float", it / 4f) },
                        )
                        state.endGesture()
                    }.padding(horizontal = 11.dp, vertical = 6.dp),
                Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconResetArrow, null, Modifier.size(13.dp), tint = Am.Accent)
                    Spacer(Modifier.width(5.dp))
                    Text("Identity", color = Am.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text("Drag points to reshape.", color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun WarperPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "colorwarper")
    Column(deckCardModifier()) {
        DeckSectionHeader("Color Warper", IconWarp, "Center hue · Protected pin")
        if (!EnsureEffectRow(state, layer, index, definition, "Color Warper")) return@Column
        val centerCol: @Composable () -> Unit = {
            Column(
                Modifier.width(112.dp).clip(RoundedCornerShape(16.dp)).background(Am.PanelInset)
                    .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(16.dp)).padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ColorWheel(
                    hue = deckValue(layer, index, "hueC", 150f),
                    amount = deckValue(layer, index, "amount", 0.7f),
                    onChange = { hue, amount ->
                        deckSetAll(
                            state, layer, index, "deck-warper-${layer.id}-$index",
                            listOf(Triple("hueC", "angle", hue), Triple("amount", "float", amount)),
                        )
                    },
                    onDragEnd = { state.endGesture() },
                )
                Spacer(Modifier.height(6.dp))
                Text("CENTER", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                DeckReadoutChip("%.0f° · %.2f".format(deckValue(layer, index, "hueC", 150f), deckValue(layer, index, "amount", 0.7f)))
            }
        }
        val pinCol: @Composable () -> Unit = {
            Column(
                Modifier.width(112.dp).clip(RoundedCornerShape(16.dp)).background(Am.PanelInset)
                    .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(16.dp)).padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ColorWheel(
                    hue = deckValue(layer, index, "pinHue", 25f),
                    amount = 0.3f,
                    onChange = { hue, _ -> deckSet(state, layer, index, "pinHue", "angle", hue) },
                    onDragEnd = { state.endGesture() },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "PIN · PROTECTED", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    softWrap = true, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                DeckReadoutChip("%.0f°".format(deckValue(layer, index, "pinHue", 25f)), IconTargetTrack)
            }
        }
        // Narrow panels stack the wheels so the pin wheel is never hidden
        // off-edge behind a horizontal scroll.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 400.dp) {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    centerCol()
                    pinCol()
                }
            } else {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    centerCol()
                    pinCol()
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        DeckSliderRow("Hue Shift", deckValue(layer, index, "hueShift", 20f), -180f..180f, reset = 20f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "hueShift"), fallback = "0") { deckSet(state, layer, index, "hueShift", "angle", it) }
        DeckSliderRow("Sat Shift", deckValue(layer, index, "satShift", 0.1f), -1f..1f, reset = 0.1f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "satShift"), fallback = "0") { deckSet(state, layer, index, "satShift", "float", it) }
        DeckSliderRow("Pin Width", deckValue(layer, index, "pinWidth", 18f), 0f..90f, reset = 18f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(index, "pinWidth"), fallback = "0") { deckSet(state, layer, index, "pinWidth", "float", it) }
    }
}

@Composable
private fun SpacePanel(state: EditorState, layer: Layer) {
    val (manageIndex, manageDef) = deckEffectIndex(state, layer, "colormanage")
    val (logIndex, logDef) = deckEffectIndex(state, layer, "cameralog")
    Column(deckCardModifier()) {
        DeckSectionHeader("Color Space", IconSwapHoriz, "Rec.709 · Display P3 · Rec.2020")
        if (EnsureEffectRow(state, layer, manageIndex, manageDef, "Color Manage")) {
            DeckSliderRow("From", deckValue(layer, manageIndex, "fromSpace", 0f), 0f..2f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(manageIndex, "fromSpace"), fallback = "0") { deckSet(state, layer, manageIndex, "fromSpace", "float", it.roundToInt().toFloat()) }
            DeckSliderRow("To", deckValue(layer, manageIndex, "toSpace", 1f), 0f..2f, reset = 1f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(manageIndex, "toSpace"), fallback = "0") { deckSet(state, layer, manageIndex, "toSpace", "float", it.roundToInt().toFloat()) }
            Text("0 Rec.709 · 1 Display P3 · 2 Rec.2020", color = Am.Caption, fontSize = 10.sp)
        }
    }
    Spacer(Modifier.height(10.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("Camera Log Decode", IconVideoCamera, "Log decode before grading")
        if (EnsureEffectRow(state, layer, logIndex, logDef, "Camera Log Decode")) {
            DeckSliderRow("Source", deckValue(layer, logIndex, "source", 0f), 0f..5f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(logIndex, "source"), fallback = "0") { deckSet(state, layer, logIndex, "source", "float", it.roundToInt().toFloat()) }
            DeckSliderRow("Exposure", deckValue(layer, logIndex, "exposure", 0f), -3f..3f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(logIndex, "exposure"), fallback = "0") { deckSet(state, layer, logIndex, "exposure", "float", it) }
            Text("0 S-Log3 · 1 LogC3 · 2 RED Log3G10 · 3 V-Log · 4 DJI D-Log · 5 Apple Log", color = Am.Caption, fontSize = 10.sp)
        }
    }
    Spacer(Modifier.height(10.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("CST Presets", IconSwapHoriz, "Log → Rec.709 working → delivery")
        val catalog by state.engine.effects.collectAsState()
        fun applyCst(source: Float, toSpace: Float) {
            fun ensureFx(cur: Layer, key: String): Pair<Layer, Int> {
                val def = catalog.definitions.firstOrNull { it.key == key } ?: return cur to -1
                val at = cur.effects.indexOfFirst { it["id"] == def.id }
                if (at >= 0) return cur to at
                val next = cur.addEffect(def.instance())
                return next to next.effects.indexOfFirst { it["id"] == def.id }
            }
            state.editSelected { cur ->
                if (cur.id != layer.id) cur else {
                    var next = cur
                    val (withLog, logAt) = ensureFx(next, "cameralog")
                    next = withLog
                    if (logAt >= 0) next = next.withEffect(logAt) { fx -> fx.withEffectProperty("source", "float", formatFloats(floatArrayOf(source)), next.t, next.snap) }
                    val (withManage, manageAt) = ensureFx(next, "colormanage")
                    next = withManage
                    if (manageAt >= 0) {
                        next = next.withEffect(manageAt) { fx ->
                            fx.withEffectProperty("fromSpace", "float", formatFloats(floatArrayOf(0f)), next.t, next.snap)
                                .withEffectProperty("toSpace", "float", formatFloats(floatArrayOf(toSpace)), next.t, next.snap)
                        }
                    }
                    next
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FairlightPill("S-Log3 → 709", false, IconVideoCamera) { applyCst(0f, 0f) }
            FairlightPill("ACEScct working (2020)", false, IconSwapHoriz) { applyCst(0f, 2f) }
            FairlightPill("LogC3 → 2020", false, IconVideoCamera) { applyCst(1f, 2f) }
            FairlightPill("RED → 709", false, IconVideoCamera) { applyCst(2f, 0f) }
            FairlightPill("V-Log → 709", false, IconVideoCamera) { applyCst(3f, 0f) }
            FairlightPill("Apple → P3", false, IconVideoCamera) { applyCst(5f, 1f) }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DeckReadoutChip("LOG", IconVideoCamera)
            Icon(IconChevronRight, null, Modifier.size(13.dp), tint = Am.HomeMid)
            DeckReadoutChip("ACEScct working · 2020", IconSwapHoriz)
            Icon(IconChevronRight, null, Modifier.size(13.dp), tint = Am.HomeMid)
            DeckReadoutChip("709 · P3 · 2020", IconMediaGrid)
        }
    }
    Spacer(Modifier.height(10.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("Camera Metadata", IconInfoBadge, "EXIF · codec info")
        Spacer(Modifier.height(6.dp))
        run {
            val context = LocalContext.current
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var metaText by remember(layer.id) { mutableStateOf("") }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f))
                        .clickable {
                            val fill = layer.mediaFill
                            if (fill != null) {
                                scope.launch(Dispatchers.IO) {
                                    val text = readCameraMetadata(context.applicationContext, fill.uri)
                                    withContext(Dispatchers.Main) { metaText = text }
                                }
                            }
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(IconSearchBadge, null, Modifier.size(14.dp), tint = Am.Accent)
                        Spacer(Modifier.width(6.dp))
                        Text("Read metadata", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                }
                }
                if (metaText.isNotBlank()) {
                    Spacer(Modifier.height(7.dp))
                    DeckReadoutChip(metaText, IconInfoBadge)
                }
            }
        }
    }
}

@Composable
private fun FilmPanel(state: EditorState, layer: Layer) {
    val (filmIndex, filmDef) = deckEffectIndex(state, layer, "filmlook")
    val (motionIndex, motionDef) = deckEffectIndex(state, layer, "motionfx")
    Column(deckCardModifier()) {
        DeckSectionHeader("Film Look", IconFilm, "Grain · Halation · Bleach · Vignette")
        if (EnsureEffectRow(state, layer, filmIndex, filmDef, "Film Look")) {
            DeckSliderRow("Grain", deckValue(layer, filmIndex, "grain", 0.12f), 0f..1f, reset = 0.12f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(filmIndex, "grain"), fallback = "0") { deckSet(state, layer, filmIndex, "grain", "float", it) }
            DeckSliderRow("Grain Size", deckValue(layer, filmIndex, "grainSize", 1.4f), 0.5f..5f, reset = 1.4f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(filmIndex, "grainSize"), fallback = "0") { deckSet(state, layer, filmIndex, "grainSize", "float", it) }
            DeckSliderRow("Halation", deckValue(layer, filmIndex, "halation", 0.4f), 0f..1f, reset = 0.4f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(filmIndex, "halation"), fallback = "0") { deckSet(state, layer, filmIndex, "halation", "float", it) }
            DeckSliderRow("Bleach", deckValue(layer, filmIndex, "bleach", 0.3f), 0f..1f, reset = 0.3f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(filmIndex, "bleach"), fallback = "0") { deckSet(state, layer, filmIndex, "bleach", "float", it) }
            DeckSliderRow("Vignette", deckValue(layer, filmIndex, "vignette", 0.25f), 0f..1f, reset = 0.25f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(filmIndex, "vignette"), fallback = "0") { deckSet(state, layer, filmIndex, "vignette", "float", it) }
            Spacer(Modifier.height(6.dp))
            val grainNow = deckValue(layer, filmIndex, "grain", 0.12f)
            Box(
                Modifier.fillMaxWidth().height(38.dp).clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                    .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val dotCount = 240
                    for (i in 0 until dotCount) {
                        val fx = kotlin.math.abs(kotlin.math.sin(i * 12.9898) * 43758.5453).let { it - kotlin.math.floor(it) }
                        val fy = kotlin.math.abs(kotlin.math.sin(i * 78.233) * 12543.123).let { it - kotlin.math.floor(it) }
                        val on = (i % 100) < (grainNow.coerceIn(0f, 1f) * 100).toInt()
                        if (on) {
                            val c = if (i % 2 == 0) Color.White.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.55f)
                            drawCircle(c, 1.1.dp.toPx(), Offset(fx.toFloat() * size.width, fy.toFloat() * size.height))
                        }
                    }
                }
                Text("GRAIN", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomStart).padding(start = 7.dp, bottom = 4.dp))
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("Motion FX", IconTransient, "Noise reduction · Motion blur")
        if (EnsureEffectRow(state, layer, motionIndex, motionDef, "Motion FX")) {
            DeckSliderRow("NR Strength", deckValue(layer, motionIndex, "nrStrength", 0.4f), 0f..1f, reset = 0.4f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(motionIndex, "nrStrength"), fallback = "0") { deckSet(state, layer, motionIndex, "nrStrength", "float", it) }
            DeckSliderRow("Motion Blur", deckValue(layer, motionIndex, "blurAmount", 0f), 0f..1f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(motionIndex, "blurAmount"), fallback = "0") { deckSet(state, layer, motionIndex, "blurAmount", "float", it) }
            DeckSliderRow("Blur Angle", deckValue(layer, motionIndex, "blurAngle", 0f), 0f..360f, reset = 0f, onFinished = { state.endGesture() }, state = state, layer = layer, keyRef = PropRef.effect(motionIndex, "blurAngle"), fallback = "0") { deckSet(state, layer, motionIndex, "blurAngle", "angle", it) }
        }
    }
}

// ---------------------------------------------------------------- Meter bridge (audio deck)

/** Segmented L/R master meters driven by the engine mix levels, with peak
 *  hold and dB readouts — the Fairlight meter-bridge pattern. */
@Composable
private fun MeterBridge(state: EditorState, dockedRight: Boolean = false, reserveBar: Boolean = true) {
    var levelL by remember { mutableStateOf(0f) }
    var levelR by remember { mutableStateOf(0f) }
    var peakL by remember { mutableStateOf(0f) }
    var peakR by remember { mutableStateOf(0f) }
    var mode by remember { mutableStateOf(0) }
    LaunchedEffect(state, mode) {
        while (true) {
            val mix = state.engine.audio?.mix
            val l = if (state.playing) (mix?.masterLeft ?: 0f) else 0f
            val r = if (state.playing) (mix?.masterRight ?: 0f) else 0f
            // Ballistics per meter type: Digital = fast peak, PPM = slow
            // attack/slow fall, VU = averaged (both-way smoothing).
            val (attack, release) = when (mode) {
                1 -> 0.35f to 0.97f
                2 -> 0.88f to 0.92f
                else -> 1f to 0.82f
            }
            levelL = if (mode == 2) levelL * release + l * (1f - release) else maxOf(l * attack + levelL * (1f - attack), levelL * release)
            levelR = if (mode == 2) levelR * release + r * (1f - release) else maxOf(r * attack + levelR * (1f - attack), levelR * release)
            peakL = maxOf(peakL * 0.996f, levelL)
            peakR = maxOf(peakR * 0.996f, levelR)
            delay(50)
        }
    }
    fun dbOf(v: Float): Float = if (v <= 0.001f) -60f else (20.0 * kotlin.math.log10(v.toDouble())).toFloat()
    // Narrow decks stack the meter-mode pills full-width below the meters
    // (the single row squeezed meters, dB readout and pills together);
    // short decks (compact landscape) shrink the meters instead of
    // pushing the tab content below the fold.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 500.dp
        val compactH = maxHeight < 240.dp
        val meterH = if (compactH) 38.dp else 84.dp
        val cardMod = Modifier.fillMaxWidth()
            .padding(end = if (dockedRight || narrow || compactH || !reserveBar) 0.dp else 168.dp, top = 8.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(18.dp)).background(Am.Card)
            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(18.dp)).padding(horizontal = 12.dp, vertical = 10.dp)
        val modePills: @Composable (Boolean) -> Unit = { fillWidth ->
            Row(
                Modifier.then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                    .clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                    .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(12.dp)).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                listOf("Digital", "PPM", "VU").forEachIndexed { index, label ->
                    val on = mode == index
                    Box(
                        Modifier.then(if (fillWidth) Modifier.weight(1f) else Modifier)
                            .clip(RoundedCornerShape(9.dp)).background(if (on) Am.Accent else Color.Transparent)
                            .clickable { mode = index }
                            .padding(horizontal = if (compactH) 7.dp else 10.dp, vertical = if (compactH) 5.dp else 6.dp),
                        Alignment.Center,
                    ) {
                        Text(
                            label, color = if (on) Am.OnAccent else Am.HomeInk,
                            fontSize = if (compactH) 9.sp else 10.sp, fontWeight = FontWeight.Bold, softWrap = false,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
                        )
                    }
                }
            }
        }
        val mainCol: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(IconSpeaker, null, Modifier.size(24.dp), tint = Am.Accent)
                if (!compactH) {
                    Spacer(Modifier.height(4.dp))
                    Text("MAIN", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, softWrap = false)
                }
            }
        }
        val readouts: @Composable () -> Unit = {
            Column {
                Text("%.1f dB".format(dbOf(maxOf(levelL, levelR))), color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.Bold, softWrap = false)
                Text("Peak %.1f dB".format(dbOf(maxOf(peakL, peakR))), color = Am.HomeMid, fontSize = 10.sp, softWrap = false)
                Spacer(Modifier.height(3.dp))
                Text(listOf("DIGITAL", "PPM", "VU")[mode], color = Am.Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, softWrap = false)
            }
        }
        if (narrow && compactH) {
            // Tightest case (portrait deck, docked pane): short meters and
            // inline mode pills, without the MAIN icon column, so the row
            // fits a 320dp-wide card without squeezing the readouts.
            Row(cardMod, verticalAlignment = Alignment.CenterVertically) {
                SegmentMeter("L", levelL, peakL, meterH)
                Spacer(Modifier.width(8.dp))
                SegmentMeter("R", levelR, peakR, meterH)
                Spacer(Modifier.width(12.dp))
                readouts()
                Spacer(Modifier.weight(1f))
                modePills(false)
            }
        } else if (narrow && !compactH) {
            Column(cardMod) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    mainCol()
                    Spacer(Modifier.width(12.dp))
                    SegmentMeter("L", levelL, peakL, meterH)
                    Spacer(Modifier.width(8.dp))
                    SegmentMeter("R", levelR, peakR, meterH)
                    Spacer(Modifier.width(12.dp))
                    readouts()
                }
                Spacer(Modifier.height(8.dp))
                modePills(true)
            }
        } else {
            Row(cardMod, verticalAlignment = Alignment.CenterVertically) {
                mainCol()
                Spacer(Modifier.width(12.dp))
                SegmentMeter("L", levelL, peakL, meterH)
                Spacer(Modifier.width(8.dp))
                SegmentMeter("R", levelR, peakR, meterH)
                Spacer(Modifier.width(12.dp))
                readouts()
                Spacer(Modifier.weight(1f))
                modePills(false)
            }
        }
    }
}

@Composable
private fun SegmentMeter(label: String, level: Float, peak: Float, meterHeight: androidx.compose.ui.unit.Dp = 84.dp) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.clip(RoundedCornerShape(9.dp)).background(Am.PanelInset)
                .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(9.dp)).padding(3.dp),
        ) {
            Canvas(Modifier.size(width = 17.dp, height = meterHeight)) {
                val segs = 20
                val frac = level.coerceIn(0f, 1f).toDouble().pow(0.55).toFloat()
                val lit = (frac * segs).roundToInt().coerceIn(0, segs)
                val segH = size.height / segs
                for (i in 0 until segs) {
                    val y = size.height - (i + 1) * segH
                    val c = when {
                        i < 13 -> Color(0xFF35C759)
                        i < 17 -> Color(0xFFFFCC00)
                        else -> Color(0xFFFF3B30)
                    }
                    val col = if (i < lit) c else Am.FieldHi.copy(alpha = 0.3f)
                    drawRoundRect(col, Offset(0f, y + segH * 0.16f), Size(size.width, segH * 0.68f), CornerRadius(2.dp.toPx()))
                }
                val pf = peak.coerceIn(0f, 1f).toDouble().pow(0.55).toFloat()
                val py = size.height - pf * size.height
                drawLine(Color.White, Offset(-1.dp.toPx(), py), Offset(size.width + 1.dp.toPx(), py), 1.8.dp.toPx())
                drawCircle(Color.White, 1.6.dp.toPx(), Offset(size.width / 2, py))
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(label, color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

// ---------------------------------------------------------------- Mixer strips (landscape)

/** Vertical channel strips for the landscape Audio page: one fader + mute
 *  per capable track, wired to the same gain state as the Audio deck. */
@Composable
internal fun MixerStrips(state: EditorState) {
    val tracks = state.scene.layers.filter { it.kind == "audio" || it.mediaFill?.video == true }
    var previousGain by remember { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    // The fader shrinks with the available height and the whole strip
    // column scrolls internally, so the Pan/Mute controls stay reachable
    // in short landscape decks instead of clipping below the fold.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val faderH = (maxHeight - 245.dp).coerceIn(56.dp, 140.dp)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IconMixer, null, Modifier.size(24.dp), tint = Am.Accent)
            Spacer(Modifier.width(8.dp))
            Text("Mixer", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold, softWrap = false)
            Spacer(Modifier.width(8.dp))
            DeckReadoutChip("${tracks.size} CH", IconAudioWave)
        }
        Spacer(Modifier.height(8.dp))
        if (tracks.isEmpty()) {
            Text(stringResource(R.string.deck_no_audio), color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            return@Column
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tracks.forEachIndexed { index, track ->
                val selected = state.selectedId == track.id
                val gain = track.gain
                val frac = (gain / MAX_GAIN).coerceIn(0f, 1f)
                val stripMix = track.stereoMix
                val stripPan = ((stripMix.leftPan + stripMix.rightPan) / 2f).coerceIn(-1f, 1f)
                val stripPanText = when {
                    stripPan < -0.02f -> "L %.0f%%".format(-stripPan * 100f)
                    stripPan > 0.02f -> "R %.0f%%".format(stripPan * 100f)
                    else -> "C"
                }
                Column(
                    Modifier.width(82.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (selected) Am.Card else Am.Card.copy(alpha = 0.75f))
                        .border(1.dp, if (selected) Am.Accent else Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        .clickable { state.selectedId = track.id }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(width = 32.dp, height = 20.dp).clip(RoundedCornerShape(7.dp)).background(Am.AudioBar), Alignment.Center) {
                        Text("A${index + 1}", color = Am.OnAudioBar, fontSize = 9.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        track.label.ifBlank { "A${index + 1}" },
                        color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(5.dp))
                    // Graphical vertical fader (tap/drag sets the same track gain).
                    Canvas(
                        Modifier.width(56.dp).height(faderH).pointerInput(track.id) {
                            detectTapGestures { at ->
                                val f = (1f - at.y / size.height).coerceIn(0f, 1f)
                                state.selectedId = track.id
                                state.setGain(f * MAX_GAIN, "deck-gain-${track.id}")
                                state.endGesture()
                            }
                        }.pointerInput(track.id) {
                            detectDragGestures(
                                onDragStart = { at ->
                                    val f = (1f - at.y / size.height).coerceIn(0f, 1f)
                                    state.selectedId = track.id
                                    state.setGain(f * MAX_GAIN, "deck-gain-${track.id}")
                                },
                                onDrag = { change, _ ->
                                    val f = (1f - change.position.y / size.height).coerceIn(0f, 1f)
                                    state.setGain(f * MAX_GAIN, "deck-gain-${track.id}")
                                },
                                onDragEnd = { state.endGesture() },
                                onDragCancel = { state.endGesture() },
                            )
                        },
                    ) {
                        val cx = size.width / 2
                        drawRoundRect(
                            Am.FieldHi.copy(alpha = 0.7f),
                            Offset(cx - 3.dp.toPx(), 4.dp.toPx()),
                            Size(6.dp.toPx(), size.height - 8.dp.toPx()),
                            CornerRadius(3.dp.toPx()),
                        )
                        val thumbY = size.height - frac * (size.height - 8.dp.toPx()) - 4.dp.toPx()
                        drawRoundRect(
                            Am.Accent,
                            Offset(cx - 3.dp.toPx(), thumbY),
                            Size(6.dp.toPx(), (size.height - 4.dp.toPx() - thumbY).coerceAtLeast(4.dp.toPx())),
                            CornerRadius(3.dp.toPx()),
                        )
                        for (i in 0..4) {
                            val ty = 6.dp.toPx() + i * (size.height - 12.dp.toPx()) / 4f
                            drawLine(Am.HomeMid.copy(alpha = 0.45f), Offset(2.dp.toPx(), ty), Offset(10.dp.toPx(), ty), 1.dp.toPx())
                            drawLine(Am.HomeMid.copy(alpha = 0.45f), Offset(size.width - 10.dp.toPx(), ty), Offset(size.width - 2.dp.toPx(), ty), 1.dp.toPx())
                        }
                        val unityY = size.height - (1f / MAX_GAIN).coerceIn(0f, 1f) * (size.height - 8.dp.toPx()) - 4.dp.toPx()
                        drawLine(Color.White.copy(alpha = 0.7f), Offset(cx - 12.dp.toPx(), unityY), Offset(cx + 12.dp.toPx(), unityY), 1.4.dp.toPx())
                        drawRoundRect(Color.Black.copy(alpha = 0.3f), Offset(cx - 17.dp.toPx(), thumbY - 6.dp.toPx()), Size(34.dp.toPx(), 13.dp.toPx()), CornerRadius(4.dp.toPx()))
                        drawRoundRect(Color.White, Offset(cx - 17.dp.toPx(), thumbY - 7.5.dp.toPx()), Size(34.dp.toPx(), 13.dp.toPx()), CornerRadius(4.dp.toPx()))
                        drawRoundRect(Am.Accent, Offset(cx - 17.dp.toPx(), thumbY - 7.5.dp.toPx()), Size(34.dp.toPx(), 13.dp.toPx()), CornerRadius(4.dp.toPx()), style = Stroke(1.6.dp.toPx()))
                        drawLine(Am.Accent, Offset(cx - 11.dp.toPx(), thumbY - 1.dp.toPx()), Offset(cx + 11.dp.toPx(), thumbY - 1.dp.toPx()), 1.8.dp.toPx())
                    }
                    Spacer(Modifier.height(5.dp))
                    Canvas(Modifier.width(56.dp).height(6.dp)) {
                        val segs = 10
                        val lit = (frac * segs).roundToInt().coerceIn(0, segs)
                        val segW = size.width / segs
                        for (i in 0 until segs) {
                            val c = when {
                                i < 7 -> Color(0xFF35C759)
                                i < 9 -> Color(0xFFFFCC00)
                                else -> Color(0xFFFF3B30)
                            }
                            drawRoundRect(
                                if (i < lit) c else Am.FieldHi.copy(alpha = 0.35f),
                                Offset(i * segW + segW * 0.1f, 0f), Size(segW * 0.8f, size.height), CornerRadius(2.dp.toPx()),
                            )
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                    Box(
                        Modifier.widthIn(min = 44.dp).clip(RoundedCornerShape(7.dp)).background(Am.FieldHi.copy(alpha = 0.4f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        Alignment.Center,
                    ) {
                        Text(
                            "${(gain * 100).roundToInt()}%", color = Am.HomeInk, fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold, softWrap = false, maxLines = 1,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(IconPanBalance, null, Modifier.size(13.dp), tint = Am.HomeMid)
                        Spacer(Modifier.width(3.dp))
                        Text("PAN", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                    DeckSlider(
                        value = stripPan,
                        range = -1f..1f,
                        onChange = { value ->
                            if (state.selectedId != track.id) state.selectedId = track.id
                            state.editSelected("deck-pan-${track.id}") {
                                it.withValue(StereoLeftPanRef, formatFloats(floatArrayOf(value)))
                                    .withValue(StereoRightPanRef, formatFloats(floatArrayOf(value)))
                            }
                        },
                        modifier = Modifier.width(60.dp).height(24.dp),
                        reset = 0f,
                        onFinished = { state.endGesture() },
                    )
                    Box(
                        Modifier.widthIn(min = 40.dp).clip(RoundedCornerShape(7.dp)).background(Am.FieldHi.copy(alpha = 0.4f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        Alignment.Center,
                    ) {
                        Text(
                            stripPanText, color = Am.HomeInk, fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold, softWrap = false, maxLines = 1,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    val muted = gain <= 0f
                    Box(
                        Modifier.padding(top = 5.dp).size(width = 44.dp, height = 28.dp).clip(RoundedCornerShape(9.dp))
                            .background(if (muted) Color(0xFFE5484D) else Am.PanelInset)
                            .border(1.dp, if (muted) Color(0xFFE5484D) else Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                            .clickable {
                                state.selectedId = track.id
                                if (muted) state.setGain(previousGain[track.id] ?: 1f)
                                else {
                                    previousGain = previousGain + (track.id to gain)
                                    state.setGain(0f)
                                }
                            },
                        Alignment.Center,
                    ) {
                        Icon(
                            if (muted) IconMuteX else IconSpeaker,
                            if (muted) "Unmute track" else "Mute track",
                            Modifier.size(17.dp),
                            tint = if (muted) Color.White else Am.HomeInk,
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun FairlightPill(label: String, active: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (active) Am.Accent else Am.Card)
            .border(1.dp, if (active) Am.Accent else Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(50))
            .clickable { onClick() }.padding(horizontal = 12.dp, vertical = 7.dp),
        Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(18.dp), tint = if (active) Am.OnAccent else Am.Accent)
                Spacer(Modifier.width(6.dp))
            }
            Text(label, color = if (active) Am.OnAccent else Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1)
        }
    }
}

@Composable
private fun DeckEqCurve(fx: AudioFx) {
    val param = { key: String -> FxKind.Eq.params.first { it.key == key } }
    val lowFreq = fx[param("lowFreq")]; val lowGain = fx[param("lowGain")]
    val highFreq = fx[param("highFreq")]; val highGain = fx[param("highGain")]
    val mids = listOf(
        Triple(fx[param("mid1Freq")], fx[param("mid1Gain")], fx[param("mid1Q")]),
        Triple(fx[param("mid2Freq")], fx[param("mid2Gain")], fx[param("mid2Q")]),
        Triple(fx[param("mid3Freq")], fx[param("mid3Gain")], fx[param("mid3Q")]),
    )
    fun curveGain(freq: Float): Float {
        val lf = kotlin.math.ln(freq.toDouble()).toFloat()
        var g = lowGain / (1f + kotlin.math.exp(((lf - kotlin.math.ln(lowFreq.toDouble()).toFloat()) * 2.5f).toDouble()).toFloat())
        for ((f0, gain, q) in mids) {
            val sigma = (0.5f / q.coerceAtLeast(0.1f)).coerceIn(0.12f, 1.1f)
            val d = lf - kotlin.math.ln(f0.toDouble()).toFloat()
            g += gain * kotlin.math.exp((-(d * d) / (2f * sigma * sigma)).toDouble()).toFloat()
        }
        g += highGain / (1f + kotlin.math.exp((-(lf - kotlin.math.ln(highFreq.toDouble()).toFloat()) * 2.5f).toDouble()).toFloat())
        return g.coerceIn(-24f, 24f)
    }
    val lineColor = if (fx.bypass) Am.HomeMid else Am.Accent
    val textMeasurer = rememberTextMeasurer()
    Box(
        Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
    ) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
            val zeroY = size.height / 2
            val halfH = size.height * 0.42f
            fun xFor(freq: Float): Float {
                val t = (kotlin.math.ln(freq.toDouble()) - kotlin.math.ln(20.0)) / (kotlin.math.ln(20000.0) - kotlin.math.ln(20.0))
                return (t.toFloat().coerceIn(0f, 1f)) * size.width
            }
            fun yFor(gainDb: Float): Float = zeroY - (gainDb.coerceIn(-24f, 24f) / 24f) * halfH
            for (gf in listOf(20f, 100f, 1000f, 10000f, 20000f)) {
                val gx = xFor(gf)
                drawLine(Am.HomeLine.copy(alpha = 0.35f), Offset(gx, 0f), Offset(gx, size.height - 12.dp.toPx()), 1.dp.toPx())
            }
            drawLine(Color.White.copy(alpha = 0.4f), Offset(0f, zeroY), Offset(size.width, zeroY), 1.dp.toPx())
            val curve = Path()
            val fill = Path()
            for (i in 0..72) {
                val t = i / 72f
                val freq = kotlin.math.exp(kotlin.math.ln(20.0) + t * (kotlin.math.ln(20000.0) - kotlin.math.ln(20.0))).toFloat()
                val x = xFor(freq); val y = yFor(curveGain(freq))
                if (i == 0) { curve.moveTo(x, y); fill.moveTo(x, y) } else { curve.lineTo(x, y); fill.lineTo(x, y) }
            }
            fill.lineTo(size.width, zeroY); fill.lineTo(0f, zeroY); fill.close()
            drawPath(fill, lineColor.copy(alpha = 0.16f))
            drawPath(curve, lineColor, style = Stroke(2.4.dp.toPx()))
            val nodes = listOf(lowFreq to lowGain, highFreq to highGain) + mids.map { it.first to it.second }
            for ((freq, _) in nodes) {
                val nx = xFor(freq); val ny = yFor(curveGain(freq))
                drawLine(lineColor.copy(alpha = 0.45f), Offset(nx, zeroY), Offset(nx, ny), 1.2.dp.toPx())
                drawCircle(Color.White, 6.dp.toPx(), Offset(nx, ny))
                drawCircle(lineColor, 6.dp.toPx(), Offset(nx, ny), style = Stroke(1.8.dp.toPx()))
                drawCircle(lineColor, 2.2.dp.toPx(), Offset(nx, ny))
            }
            for ((gf, label) in listOf(20f to "20", 100f to "100", 1000f to "1k", 10000f to "10k", 20000f to "20k")) {
                val layout = textMeasurer.measure(label, TextStyle(color = Color.Gray, fontSize = 8.sp))
                val cx = xFor(gf).coerceIn(10.dp.toPx(), size.width - 10.dp.toPx())
                drawText(layout, topLeft = Offset(cx - layout.size.width / 2, size.height - 1.dp.toPx() - layout.size.height))
            }
        }
        Text("EQ", color = Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp))
        if (fx.bypass || fx.mix < 0.999f) {
            Text(
                if (fx.bypass) "BYPASSED" else "MIX %.0f%%".format(fx.mix * 100),
                color = if (fx.bypass) Color(0xFFE5484D) else Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                    .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun LoudnessGauge(text: String) {
    val textMeasurer = rememberTextMeasurer()
    val integrated = Regex("Integrated (-?[0-9.]+)").find(text)?.groupValues?.getOrNull(1)?.toFloatOrNull()
    val shortTerm = Regex("Short-term (-?[0-9.]+)").find(text)?.groupValues?.getOrNull(1)?.toFloatOrNull()
    val lra = Regex("LRA (-?[0-9.]+)").find(text)?.groupValues?.getOrNull(1)?.toFloatOrNull()
    Column {
        Box(
            Modifier.fillMaxWidth().height(66.dp).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
        ) {
            Canvas(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                fun xFor(v: Float): Float = ((v + 36f) / 36f).coerceIn(0f, 1f) * size.width
                val trackY = size.height * 0.42f
                val trackH = 10.dp.toPx()
                drawRoundRect(
                    Brush.horizontalGradient(listOf(Color(0xFF35C759), Color(0xFFFFCC00), Color(0xFFFF3B30))),
                    Offset(0f, trackY), Size(size.width, trackH), CornerRadius(5.dp.toPx()),
                )
                // target zone (-16..-14 LUFS) outline
                drawRoundRect(
                    Color.White.copy(alpha = 0.6f),
                    Offset(xFor(-16f), trackY - 3.dp.toPx()),
                    Size((xFor(-14f) - xFor(-16f)).coerceAtLeast(3.dp.toPx()), trackH + 6.dp.toPx()),
                    CornerRadius(4.dp.toPx()), style = Stroke(1.2.dp.toPx()),
                )
                val markerV = integrated ?: -14f
                val markerColor = if (integrated != null) Am.Accent else Am.HomeMid
                val mx = xFor(markerV)
                val tri = Path().apply {
                    moveTo(mx - 5.dp.toPx(), trackY - 8.dp.toPx())
                    lineTo(mx + 5.dp.toPx(), trackY - 8.dp.toPx())
                    lineTo(mx, trackY - 2.dp.toPx())
                    close()
                }
                drawPath(tri, markerColor)
                drawLine(markerColor, Offset(mx, trackY - 2.dp.toPx()), Offset(mx, trackY + trackH + 3.dp.toPx()), 2.dp.toPx())
                for ((v, label) in listOf(-36f to "-36", -24f to "-24", -14f to "-14", -6f to "-6", 0f to "0")) {
                    val layout = textMeasurer.measure(label, TextStyle(color = Color.Gray, fontSize = 8.sp))
                    val cx = xFor(v).coerceIn(9.dp.toPx(), size.width - 9.dp.toPx())
                    drawText(layout, topLeft = Offset(cx - layout.size.width / 2, size.height - 1.dp.toPx() - layout.size.height))
                }
            }
            Text(
                if (integrated != null) "%.1f LUFS".format(integrated) else "— LUFS",
                color = if (integrated != null) Am.Accent else Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                    .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Text("TARGET -14", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                    .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp))
        }
        if (shortTerm != null || lra != null) {
            Spacer(Modifier.height(7.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (shortTerm != null) DeckReadoutChip("ST %.1f".format(shortTerm), IconWaveScope)
                if (lra != null) DeckReadoutChip("LRA %.1f LU".format(lra), IconHistogram)
            }
        }
    }
}

@Composable
private fun FairlightExtras(state: EditorState) {
    val context = LocalContext.current
    val track = state.selectedLayer?.takeIf { it.kind == "audio" || it.mediaFill?.video == true }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var status by remember(track?.id) { mutableStateOf("") }
    var duckDepth by remember { mutableStateOf(0.65f) }
    var trackPresets by remember {
        mutableStateOf(
            runCatching {
                context.getSharedPreferences("fairlight_presets", android.content.Context.MODE_PRIVATE)
                    .getStringSet("presets", emptySet()).orEmpty()
            }.getOrDefault(emptySet()),
        )
    }
    fun saveTrackPresets(next: Set<String>) {
        trackPresets = next
        runCatching {
            context.getSharedPreferences("fairlight_presets", android.content.Context.MODE_PRIVATE)
                .edit().putStringSet("presets", next).apply()
        }
    }
    // JSON rack import, matching AudioEffectsPanel's import affordance.
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val imported = AudioFxJson.read(context, uri)
            withContext(Dispatchers.Main) {
                if (imported.isNotEmpty()) {
                    state.editSelected { it.withAudioEffects(it.audioEffects + imported) }
                    status = "Imported ${imported.size} effect(s)"
                } else {
                    status = "No effects found in that file"
                }
            }
        }
    }

    Column(deckCardModifier().padding(top = 2.dp)) {
        // ---- Recording & ADR -------------------------------------------------
        DeckSectionHeader("Recording & ADR", IconMic, "Voiceover · Library")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckActionTile(IconRecord, "Record ADR") {
                state.playing = false
                state.recordOpen = true
            }
            DeckActionTile(IconMusicNotes, "Sound library") { state.addOpen = true }
        }
        Text(
            "Mic monitors input in the record sheet.",
            color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp),
        )

        // ---- Precision editing ----------------------------------------------
    }
    Spacer(Modifier.height(12.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("Precision Editing", IconScissors, "Selected track")
        Spacer(Modifier.height(6.dp))
        if (track == null) {
            DeckReadoutChip("Select audio/video track", IconInfoBadge)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DeckActionTile(IconScissors, "Razor split") { state.split() }
                DeckActionTile(IconChevronRight, "Trim start") { state.trimStart() }
                DeckActionTile(IconChevronLeft, "Trim end") { state.trimEnd() }
                DeckActionTile(IconFade, "Fade in") { state.editSelected { it.withGainFades(250, 0) } }
                DeckActionTile(IconFade, "Fade out") { state.editSelected { it.withGainFades(0, 250) } }
                DeckActionTile(IconEchoRepeat, "Crossfade") { state.editSelected { it.withGainFades(250, 250) } }
                DeckActionTile(IconTransient, "Transients") {
                    status = "Scanning waveform…"
                    scope.launch(Dispatchers.IO) {
                        val added = runCatching { state.bookmarkTransients(context.applicationContext, track.id) }.getOrDefault(0)
                        withContext(Dispatchers.Main) {
                            status = if (added > 0) "Marked $added transients as bookmarks" else "No strong transients found"
                        }
                    }
                }
                DeckActionTile(IconKeyframe, "Next transient") {
                    val next = state.scene.bookmarks.firstOrNull { it > state.sampleMs }
                    if (next != null) state.frame = state.scene.frameAt(next)
                }
                DeckActionTile(IconGauge, "Speed…") {
                    state.timelineDeck = 0
                    state.panel = EditorPanel.Speed
                }
            }
            // Pan (stereo-mixer balance, keyframable like gain).
            val mix = track.stereoMix
            val pan = ((mix.leftPan + mix.rightPan) / 2f).coerceIn(-1f, 1f)
            DeckSliderRow("Pan", pan, -1f..1f, reset = 0f, onFinished = { state.endGesture() }) { value ->
                state.editSelected("deck-pan-${track.id}") {
                    it.withValue(StereoLeftPanRef, formatFloats(floatArrayOf(value)))
                        .withValue(StereoRightPanRef, formatFloats(floatArrayOf(value)))
                }
            }
            Box(
                Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                    .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
            ) {
                Canvas(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    val cy = size.height / 2
                    drawLine(Am.HomeMid.copy(alpha = 0.5f), Offset(0f, cy), Offset(size.width, cy), 1.5.dp.toPx())
                    for (fx in listOf(0f, 0.5f, 1f)) {
                        drawLine(Color.White.copy(alpha = 0.5f), Offset(size.width * fx, cy - 5.dp.toPx()), Offset(size.width * fx, cy + 5.dp.toPx()), 1.4.dp.toPx())
                    }
                    val dx = ((pan + 1f) / 2f).coerceIn(0f, 1f) * size.width
                    drawCircle(Color.White, 7.dp.toPx(), Offset(dx, cy))
                    drawCircle(Am.Accent, 7.dp.toPx(), Offset(dx, cy), style = Stroke(1.8.dp.toPx()))
                    drawCircle(Am.Accent, 2.6.dp.toPx(), Offset(dx, cy))
                }
                Text("L", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.CenterStart).padding(start = 5.dp))
                Text("C", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center).padding(bottom = 14.dp))
                Text("R", color = Am.HomeMid, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 5.dp))
            }
            // Stereo-mixer levels + phase (StereoMixerPanel parity): stored
            // as 0..STEREO_LEVEL_MAX gain, shown here as a percentage.
            DeckSliderRow(
                "Left level", mix.leftLevel * 100f, 0f..(STEREO_LEVEL_MAX * 100f), reset = 100f,
                valueText = "%.0f%%".format(mix.leftLevel * 100f),
                onFinished = { state.endGesture() },
            ) { value ->
                state.editSelected("deck-leftlevel-${track.id}") {
                    it.withValue(StereoLeftLevelRef, formatFloats(floatArrayOf(value / 100f)))
                }
            }
            DeckSliderRow(
                "Right level", mix.rightLevel * 100f, 0f..(STEREO_LEVEL_MAX * 100f), reset = 100f,
                valueText = "%.0f%%".format(mix.rightLevel * 100f),
                onFinished = { state.endGesture() },
            ) { value ->
                state.editSelected("deck-rightlevel-${track.id}") {
                    it.withValue(StereoRightLevelRef, formatFloats(floatArrayOf(value / 100f)))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DeckActionTile(IconSwapHoriz, if (mix.invert) "Phase inverted" else "Invert phase", mix.invert) {
                    state.editSelected {
                        it.withValue(StereoInvertRef, if (it.stereoMix.invert) "false" else "true")
                    }
                }
                DeckActionTile(IconResetArrow, "Reset stereo") {
                    state.editSelected {
                        it.withValue(StereoLeftLevelRef, "1")
                            .withValue(StereoRightLevelRef, "1")
                            .withValue(StereoLeftPanRef, "-1")
                            .withValue(StereoRightPanRef, "1")
                            .withValue(StereoInvertRef, "false")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DeckActionTile(IconKeyframe, "Keyframe gain", track.element(app.absentmotion.audio.GainRef)?.let { it.children.isNotEmpty() } == true) {
                    state.keyTarget = KeyTarget(GainRef, "1.000000")
                    state.toggleKeyframe()
                }
                DeckActionTile(IconCurve, "Automation…") {
                    state.timelineDeck = 0
                    state.volumeOpen = true
                }
            }
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconInfoBadge, null, Modifier.size(14.dp), tint = Am.Accent)
                Spacer(Modifier.width(6.dp))
                Text(status, color = Am.HomeMid, fontSize = 11.sp, maxLines = 2, modifier = Modifier.weight(1f))
            }
        }

        // ---- Repair, dialogue & ducking -------------------------------------
    }
    Spacer(Modifier.height(12.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("Repair & Dialogue", IconRepairCross, "Hum · Sibilance · Ducking")
        Spacer(Modifier.height(6.dp))
        Text(
            "De-hum · de-ess · gate · AI cleanup.",
            color = Am.Caption, fontSize = 10.sp,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DeckActionTile(IconWand, "AI tools") {
                state.playing = false
                state.effectCategory = "ai"
                state.effectBrowserOpen = true
            }
            DeckActionTile(IconCompressor, "Leveler") {
                state.editSelected { layer ->
                    var fx = layer.audioEffects
                    if (fx.none { it.kind == FxKind.Compressor } && fx.fits(FxKind.Compressor)) fx = fx + AudioFx.of(FxKind.Compressor)
                    layer.withAudioEffects(fx)
                }
            }
            DeckActionTile(IconMic, "Vocal Chain") {
                state.editSelected { layer ->
                    var fx = layer.audioEffects
                    for (kind in listOf(FxKind.HighPass, FxKind.Compressor, FxKind.Eq, FxKind.DeEsser)) {
                        if (fx.none { it.kind == kind } && fx.fits(kind)) fx = fx + AudioFx.of(kind)
                    }
                    layer.withAudioEffects(fx)
                }
            }
        }
        DeckSliderRow("Duck depth", duckDepth, 0f..0.95f, reset = 0.65f) { duckDepth = it }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DeckActionTile(IconVolumeDown, "Duck music") {
                val tracks = state.scene.layers.filter { it.kind == "audio" || it.mediaFill?.video == true }
                val dialogue = tracks.firstOrNull {
                    val l = it.label.lowercase()
                    "dialog" in l || "voice" in l || "vocal" in l || "narration" in l
                } ?: track
                val music = tracks.filter { it.id != dialogue?.id && (dialogue != null) }.filter {
                    val l = it.label.lowercase()
                    "music" in l || "bed" in l || "background" in l || "bgm" in l
                }.ifEmpty { tracks.filter { dialogue != null && it.id != dialogue.id } }
                if (dialogue == null || music.isEmpty()) {
                    status = "Select a dialogue track and at least one music track first"
                } else {
                    status = "Measuring dialogue…"
                    scope.launch(Dispatchers.IO) {
                        val touched = runCatching {
                            state.duckMusicUnderDialogue(context.applicationContext, dialogue.id, music.map { it.id }, duckDepth)
                        }.getOrDefault(0)
                        withContext(Dispatchers.Main) {
                            status = if (touched > 0) "Ducked ${music.size} music track(s) under dialogue" else "Ducking found nothing to do"
                        }
                    }
                }
            }
        }
        Text(
            "Music drops under dialogue.",
            color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp),
        )

        // ---- Full FX rack -----------------------------------------------------
    }
    Spacer(Modifier.height(12.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("Fairlight FX", IconEqBands, "Selected track · Rack")
        Spacer(Modifier.height(6.dp))
        if (track == null) {
            DeckReadoutChip("Select audio/video track", IconInfoBadge)
        } else {
            val current = track.audioEffects
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (kind in FxKind.entries) {
                    val on = current.any { it.kind == kind }
                    Column(
                        Modifier.width(84.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (on) Am.Accent else Am.PanelInset)
                            .border(1.dp, if (on) Am.Accent else Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .clickable {
                                state.editSelected { layer ->
                                    val fx = layer.audioEffects
                                    if (fx.any { it.kind == kind }) layer.withAudioEffects(fx.filterNot { it.kind == kind })
                                    else if (fx.fits(kind)) layer.withAudioEffects(fx + AudioFx.of(kind))
                                    else layer
                                }
                            }.padding(vertical = 9.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(fxIconFor(kind), null, Modifier.size(22.dp), tint = if (on) Am.OnAccent else Am.Accent)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(kind.label), color = if (on) Am.OnAccent else Am.HomeInk,
                            fontSize = 10.sp, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            lineHeight = 12.sp, maxLines = 2, softWrap = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(5.dp))
                        Box(Modifier.height(14.dp), Alignment.Center) {
                            if (on) Icon(IconCheckMark, null, Modifier.size(14.dp), tint = Am.OnAccent)
                        }
                    }
                }
            }
            current.firstOrNull { it.kind == FxKind.Eq }?.let { eqFx ->
                Spacer(Modifier.height(10.dp))
                DeckEqCurve(eqFx)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconTune, null, Modifier.size(20.dp), tint = Am.Accent)
                Spacer(Modifier.width(6.dp))
                Text(
                    "FX PARAMETERS", color = Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    softWrap = true, modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val anyOn = current.any { !it.bypass }
                FairlightPill(if (anyOn) "Bypass all" else "Turn on all", false, if (anyOn) IconEyeOff else IconEyeView) {
                    state.editSelected { it.withAudioEffects(it.audioEffects.map { fx -> fx.withBypass(anyOn) }) }
                }
                if (current.isNotEmpty()) {
                    FairlightPill("Clear rack", false, IconTrash) {
                        state.editSelected { it.withAudioEffects(emptyList()) }
                    }
                }
                FairlightPill("Import JSON", false, IconSaveDisk) {
                    importPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
            if (current.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                DeckReadoutChip("No FX on this track — tap a tile above to add one", IconInfoBadge)
            }
            current.forEachIndexed { fxIndex, fx ->
                val kind = fx.kind
                if (kind != null) {
                    Spacer(Modifier.height(8.dp))
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp)).padding(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(fxIconFor(kind), null, Modifier.size(20.dp), tint = if (fx.bypass) Am.HomeMid else Am.Accent)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(kind.label), color = Am.HomeInk, fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold, softWrap = true, maxLines = 2, lineHeight = 15.sp,
                                )
                                Text(
                                    if (fx.bypass) "Bypassed" else "Mix %.0f%%".format(fx.mix * 100f),
                                    color = Am.HomeMid, fontSize = 9.sp, softWrap = false,
                                )
                            }
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                                    .clickable(enabled = fxIndex > 0) {
                                        state.editSelected { it.moveAudioEffect(fxIndex, fxIndex - 1) }
                                    },
                                Alignment.Center,
                            ) {
                                Icon(
                                    IconArrowUp, "Move effect up", Modifier.size(19.dp),
                                    tint = if (fxIndex > 0) Am.HomeInk else Am.HomeMid.copy(alpha = 0.5f),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                                    .clickable(enabled = fxIndex < current.lastIndex) {
                                        state.editSelected { it.moveAudioEffect(fxIndex, fxIndex + 1) }
                                    },
                                Alignment.Center,
                            ) {
                                Icon(
                                    IconArrowDown, "Move effect down", Modifier.size(19.dp),
                                    tint = if (fxIndex < current.lastIndex) Am.HomeInk else Am.HomeMid.copy(alpha = 0.5f),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                                    .clickable { state.editSelected { it.updateAudioEffect(fxIndex) { e -> e.reset() } } },
                                Alignment.Center,
                            ) { Icon(IconResetArrow, "Reset effect", Modifier.size(19.dp), tint = Am.HomeInk) }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                                    .clickable { state.editSelected { it.updateAudioEffect(fxIndex) { e -> e.withBypass(!e.bypass) } } },
                                Alignment.Center,
                            ) {
                                Icon(
                                    if (fx.bypass) IconEyeOff else IconEyeView,
                                    if (fx.bypass) "Turn effect on" else "Bypass effect",
                                    Modifier.size(19.dp),
                                    tint = if (fx.bypass) Color(0xFFE5484D) else Am.HomeInk,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                                    .clickable {
                                        state.editSelected {
                                            it.withAudioEffects(it.audioEffects.filterIndexed { i, _ -> i != fxIndex })
                                        }
                                    },
                                Alignment.Center,
                            ) { Icon(IconTrash, "Remove effect", Modifier.size(19.dp), tint = Color(0xFFE5484D)) }
                        }
                        Spacer(Modifier.height(6.dp))
                        DeckSliderRow("Mix", fx.mix, 0f..1f, reset = 1f, valueText = "%.0f%%".format(fx.mix * 100f), onFinished = { state.endGesture() }) { v ->
                            state.editSelected("audiofx-$fxIndex-mix") { it.updateAudioEffect(fxIndex) { e -> e.withMix(v) } }
                        }
                        for (param in kind.params) {
                            val ref = audioFxRef(fxIndex, param)
                            val shown = fx.at(param, track.t)
                            val keyOn = fx.keyed(param)?.let { track.onKeyframe(ref) == true }
                            val onKeyToggle: (() -> Unit)? = if (fx.keyed(param) != null) {
                                {
                                    state.keyTarget = KeyTarget(ref, audioFxNumber(shown))
                                    state.toggleKeyframe()
                                }
                            } else null
                            val setParam: (Float) -> Unit = { actual ->
                                val coerced = actual.coerceIn(param.min, param.max)
                                state.editSelected("audiofx-$fxIndex-${param.key}") { l ->
                                    if (l.audioEffects.getOrNull(fxIndex)?.keyed(param) != null) {
                                        l.withValue(ref, audioFxNumber(coerced))
                                    } else {
                                        l.updateAudioEffect(fxIndex) { e -> e.with(param, coerced) }
                                    }
                                }
                            }
                            if (param.choices.isNotEmpty()) {
                                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    Text(
                                        stringResource(param.label), color = Am.HomeInk, fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold, softWrap = true, maxLines = 2,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Am.Card)
                                            .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(10.dp)).padding(3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        param.choices.forEachIndexed { choiceIndex, choiceLabel ->
                                            val choiceValue = if (choiceIndex == 0) param.min else param.max
                                            val choiceOn = choiceValue == shown
                                            Box(
                                                Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                                    .background(if (choiceOn) Am.Accent else Color.Transparent)
                                                    .clickable { setParam(choiceValue); state.endGesture() }.padding(vertical = 7.dp),
                                                Alignment.Center,
                                            ) {
                                                Text(
                                                    stringResource(choiceLabel),
                                                    color = if (choiceOn) Am.OnAccent else Am.HomeInk,
                                                    fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                }
                            } else if (param.log) {
                                DeckSliderRow(
                                    stringResource(param.label), fxLogFraction(param, shown), 0f..1f,
                                    reset = fxLogFraction(param, param.default),
                                    valueText = fxParamText(param, shown),
                                    keyOn = keyOn, onKeyToggle = onKeyToggle,
                                    onFinished = { state.endGesture() },
                                ) { v -> setParam(fxLogValue(param, v)) }
                            } else {
                                DeckSliderRow(
                                    stringResource(param.label), shown, param.min..param.max,
                                    reset = param.default,
                                    valueText = fxParamText(param, shown),
                                    keyOn = keyOn, onKeyToggle = onKeyToggle,
                                    onFinished = { state.endGesture() },
                                ) { v -> setParam(v) }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconStarPreset, null, Modifier.size(15.dp), tint = Am.Accent)
                Spacer(Modifier.width(6.dp))
                Text("PRESETS", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (preset in AudioPresets) {
                    FairlightPill(stringResource(preset.name), false, IconStarPreset) {
                        state.editSelected { it.withAudioEffects(preset.effects) }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconMic, null, Modifier.size(15.dp), tint = Am.Accent)
                Spacer(Modifier.width(6.dp))
                Text("VOICE PRESETS", color = Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
            }
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (preset in VoicePresets) {
                    FairlightPill(stringResource(preset.name), false, IconMic) {
                        state.editSelected { it.withVoicePreset(preset) }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FairlightPill("Save track preset", false, IconSaveDisk) {
                    val fx = track.audioEffects
                    if (fx.isNotEmpty()) {
                        val xml = app.absentmotion.model.XmlNode("audioEffects", children = fx.map { it.node }).toXml()
                        saveTrackPresets(trackPresets + ((track.label.ifBlank { "Track preset" }) + "|" + xml))
                        status = "Saved track preset"
                    }
                }
            }
            for (saved in trackPresets.sorted()) {
                val name = saved.substringBefore('|')
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(IconStarPreset, null, Modifier.size(15.dp), tint = Am.Accent)
                    Spacer(Modifier.width(7.dp))
                    Text(name, color = Am.HomeInk, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f)).clickable {
                            val root = runCatching { app.absentmotion.model.XmlNode.parse(saved.substringAfter('|')) }.getOrNull()
                            val fx = root?.children?.filter { it.name == "fx" }?.map { AudioFx(it) }.orEmpty()
                            if (fx.isNotEmpty()) state.editSelected { it.withAudioEffects(fx) }
                        }.padding(horizontal = 10.dp, vertical = 5.dp),
                        Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(IconCheckMark, null, Modifier.size(16.dp), tint = Am.Accent)
                            Spacer(Modifier.width(4.dp))
                            Text("Apply", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.Card).clickable { saveTrackPresets(trackPresets - saved) }.padding(horizontal = 10.dp, vertical = 5.dp),
                        Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(IconTrash, null, Modifier.size(16.dp), tint = Color(0xFFE5484D))
                            Spacer(Modifier.width(4.dp))
                            Text("Delete", color = Color(0xFFE5484D), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            Text(
                "Built-in rack — no VST/AU on Android.",
                color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp),
            )
        }

    }

        // ---- Loudness (BS.1770) ----------------------------------------------
        // Always shown: with no audio track selected it prompts for one
        // instead of vanishing from the FX tab entirely.
        Spacer(Modifier.height(12.dp))
        Column(deckCardModifier()) {
            DeckSectionHeader("Loudness", IconSpeaker, "BS.1770 · Integrated LUFS")
            if (track == null) {
                DeckReadoutChip("Select audio/video track", IconInfoBadge)
                Spacer(Modifier.height(8.dp))
                LoudnessGauge("")
            } else {
            Spacer(Modifier.height(2.dp))
            var loudnessText by remember(track.id) { mutableStateOf("") }
            var analysing by remember(track.id) { mutableStateOf(false) }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f))
                            .clickable(enabled = !analysing) {
                                val fill = track.mediaFill
                                if (fill != null) {
                                    analysing = true
                                    scope.launch(Dispatchers.IO) {
                                        val text = runCatching {
                                            app.absentmotion.audio.Loudness.analyseText(
                                                context,
                                                Uri.parse(openableUri(fill.uri)),
                                            )
                                        }.getOrDefault("Loudness unavailable for this file")
                                        withContext(Dispatchers.Main) {
                                            analysing = false
                                            loudnessText = text
                                        }
                                    }
                                }
                            }.padding(horizontal = 14.dp, vertical = 8.dp),
                        Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(IconGauge, null, Modifier.size(15.dp), tint = Am.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text(if (analysing) "Analyzing…" else "Analyze LUFS", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                LoudnessGauge(loudnessText)
                if (loudnessText.isNotBlank()) {
                    Spacer(Modifier.height(7.dp))
                    DeckReadoutChip(loudnessText, IconSpeaker)
                }
            }
            }
        }

        // ---- Project sounds (library / bins) ---------------------------------
        Spacer(Modifier.height(12.dp))
    Column(deckCardModifier()) {
        DeckSectionHeader("Project Sounds", IconMusicNotes, "Library · Bins")
        Spacer(Modifier.height(2.dp))
        run {
            val tracks = state.scene.layers.filter { it.kind == "audio" || it.mediaFill?.video == true }
            if (tracks.isEmpty()) {
                Text("No audio tracks yet — record or add one above.", color = Am.HomeMid, fontSize = 12.sp)
            } else {
                for (t in tracks) {
                    val media = t.mediaFill?.let { state.scene.media(it.uri) }
                    val durSec = (media?.duration ?: -1) / 1000
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (state.selectedId == t.id) Am.Card else Am.PanelInset)
                            .border(1.dp, if (state.selectedId == t.id) Am.Accent else Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .clickable { state.selectedId = t.id }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(Am.AudioBar),
                            Alignment.Center,
                        ) { Icon(IconAudioWave, null, Modifier.size(18.dp), tint = Am.OnAudioBar) }
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                t.label.ifBlank { "Track" }, color = Am.HomeInk, fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                listOfNotNull(media?.title?.takeIf { it.isNotBlank() }, if (durSec > 0) "${durSec}s" else null).joinToString(" · "),
                                color = Am.HomeMid, fontSize = 10.sp, maxLines = 1, softWrap = false,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                        if (state.selectedId == t.id) Icon(IconCheckMark, null, Modifier.size(16.dp), tint = Am.Accent)
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }

    }
        Spacer(Modifier.height(12.dp))
        BusSection(state)
        Spacer(Modifier.height(12.dp))
        MidiSection(state)
}

@Composable
private fun BusSection(state: EditorState) {
    val buses = listOf("Main", "Dialogue", "Music", "M&E")
    val encoded = state.scene.node["fairlightBuses"] ?: ""
    fun busGain(name: String): Float =
        encoded.split(',').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.toFloatOrNull() ?: 1f
    fun setBus(name: String, value: Float) {
        val next = buses.joinToString(",") { b -> "$b=${if (b == name) value else busGain(b)}" }
        state.edit("deck-bus-$name") { Scene(it.node.with("fairlightBuses", next)) }
    }
    Column(deckCardModifier()) {
        DeckSectionHeader("Buses / VCA", IconBusFork, "Main · Dialogue · Music · M&E")
        Row(Modifier.fillMaxWidth().height(46.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            buses.forEach { bus ->
                val frac = (busGain(bus) / 2f).coerceIn(0.05f, 1f)
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.BottomCenter) {
                        Box(
                            Modifier.fillMaxWidth(0.55f).fillMaxHeight(frac).clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                                .background(Am.AudioBar.copy(alpha = 0.9f)),
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        bus, color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        softWrap = true, maxLines = 2, lineHeight = 12.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        for (bus in buses) {
            DeckSliderRow(bus, busGain(bus), 0f..2f, reset = 1f, onFinished = { state.endGesture() }) { setBus(bus, it) }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                .clickable {
                    state.edit { scene ->
                        var next = scene
                        for (track in scene.layers.filter { it.kind == "audio" || it.mediaFill?.video == true }) {
                            val label = track.label.lowercase()
                            val bus = when {
                                "dialog" in label || "voice" in label || "vocal" in label -> "Dialogue"
                                "music" in label -> "Music"
                                "sfx" in label || "effect" in label || "m&e" in label -> "M&E"
                                else -> "Main"
                            }
                            val g = (track.gain * busGain(bus)).coerceIn(0f, MAX_GAIN)
                            next = next.update(track.id) { it.withValue(app.absentmotion.audio.GainRef, formatFloats(floatArrayOf(g))) }
                        }
                        next
                    }
                }.padding(horizontal = 14.dp, vertical = 8.dp),
            Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconCheckMark, null, Modifier.size(14.dp), tint = Am.OnAccent)
                Spacer(Modifier.width(6.dp))
                Text("Apply bus gains", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
            }
        }
        Text(
            "Routing by track name on apply.",
            color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 5.dp),
        )
    }
}

@Suppress("DEPRECATION")
@Composable
private fun MidiSection(state: EditorState) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf<List<String>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var device by remember { mutableStateOf<android.media.midi.MidiDevice?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { runCatching { device?.close() } }
    }
    Column(deckCardModifier()) {
        DeckSectionHeader("MIDI / MCU", IconMidiKeys, "Faders · Transport")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f))
                    .clickable {
                        val manager = context.getSystemService(android.media.midi.MidiManager::class.java)
                        val infos = manager?.devices?.toList().orEmpty()
                        devices = infos.map { it.properties.getString(android.media.midi.MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device" }
                        status = if (devices.isEmpty()) "No MIDI devices found" else "${devices.size} device(s) found"
                        val first = infos.firstOrNull()
                        if (first != null && manager != null) {
                            val receiver = object : android.media.midi.MidiReceiver() {
                                override fun onSend(bytes: ByteArray, offset: Int, count: Int, timestamp: Long) {
                                    if (count < 3) return
                                    val statusByte = bytes[offset].toInt() and 0xFF
                                    val cmd = statusByte and 0xF0
                                    val data1 = bytes[offset + 1].toInt() and 0x7F
                                    val data2 = bytes[offset + 2].toInt() and 0x7F
                                    scope.launch(Dispatchers.Main) {
                                        when (cmd) {
                                            0xB0 -> if (data1 == 1 || data1 == 7 || data1 == 11) {
                                                // Hardware fader stream: keyed so a physical
                                                // drag coalesces into one undo entry, not one
                                                // entry per CC message.
                                                state.setGain(data2 / 127f * MAX_GAIN, "deck-midi-gain")
                                            }
                                            0x90 -> if (data1 == 60 && data2 > 0) state.playing = !state.playing
                                        }
                                    }
                                }
                            }
                            manager.openDevice(first, { opened ->
                                device = opened
                                if (opened != null) {
                                    runCatching { opened.openOutputPort(0)?.connect(receiver) }
                                    status = "Connected — faders/transport mapped"
                                } else {
                                    status = "Could not open device"
                                }
                            }, null)
                        }
                    }.padding(horizontal = 14.dp, vertical = 8.dp),
                Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconPlugConnect, null, Modifier.size(15.dp), tint = Am.Accent)
                    Spacer(Modifier.width(6.dp))
                    Text(if (device == null) "Connect MIDI" else "Reconnect", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            Icon(
                if (device != null) IconCheckMark else IconInfoBadge, null, Modifier.size(17.dp),
                tint = if (device != null) Color(0xFF35C759) else Am.HomeMid,
            )
            if (status.isNotBlank()) {
                Text(
                    status, color = Am.Caption, fontSize = 11.sp, softWrap = true, maxLines = 2,
                    lineHeight = 14.sp, modifier = Modifier.weight(1f),
                )
            }
        }
        if (devices.isNotEmpty()) {
            Spacer(Modifier.height(7.dp))
            DeckReadoutChip(devices.joinToString(" · "), IconMidiKeys)
        }
        Text(
            "CC 1/7/11 → gain · C4 → play.",
            color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 5.dp),
        )
    }
}

// ---------------------------------------------------------------- Node graph

private data class GraphNode(val effectIndex: Int, val id: String, val label: String, val col: Int, val row: Int, val panel: Int?)

private fun graphLayout(layer: Layer): List<GraphNode> {
    val out = ArrayList<GraphNode>()
    var col = 0
    var row = 0
    for ((index, effect) in layer.effects.withIndex()) {
        val id = effect["id"] ?: continue
        when (id) {
            "absent.nodeparallelstart" -> {
                out += GraphNode(index, id, "PARALLEL", col, row, null)
                row++
            }
            "absent.nodelayer" -> {
                val endCol = (out.maxOfOrNull { it.col } ?: col) + 1
                out += GraphNode(index, id, "LAYER MIX", endCol, 0, null)
                col = endCol + 1
                row = 0
            }
            "absent.nodeoutside" -> {
                out += GraphNode(index, id, "OUTSIDE", col, row, null)
                col++
            }
            else -> {
                val panel = ColorNodePanels[id]?.first
                val label = ColorNodePanels[id]?.second ?: id.removePrefix("absent.").replaceFirstChar { it.uppercase() }
                out += GraphNode(index, id, label, col, row, panel)
                col++
            }
        }
    }
    return out
}

private fun insertEffectNode(state: EditorState, layer: Layer, afterIndex: Int, node: app.absentmotion.model.XmlNode) {
    state.editSelected { current ->
        if (current.id != layer.id) current else {
            val children = current.node.children.toMutableList()
            val effectPositions = children.indices.filter { children[it].name == "effect" }
            val at = if (afterIndex < 0 || afterIndex >= effectPositions.size) children.size else effectPositions[afterIndex] + 1
            children.add(at.coerceIn(0, children.size), node)
            current.copy(node = current.node.copy(children = children))
        }
    }
}

@Composable
private fun NodeGraphPanel(state: EditorState, layer: Layer, onJump: (Int) -> Unit) {
    val catalog by state.engine.effects.collectAsState()
    var selected by remember(layer.id) { mutableStateOf(-1) }
    val nodes = remember(layer.effects) { graphLayout(layer) }
    val textMeasurer = rememberTextMeasurer()
    Column(deckCardModifier()) {
        DeckSectionHeader("Node Editor", IconNodes, "Serial chain · Tap node to edit")
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
        ) {
            Canvas(
                Modifier.fillMaxSize().pointerInput(nodes) {
                    detectTapGestures { at ->
                        val cellW = 92.dp.toPx(); val cellH = 36.dp.toPx(); val gapX = 12.dp.toPx(); val gapY = 10.dp.toPx()
                        val hit = nodes.firstOrNull { node ->
                            val x = node.col * (cellW + gapX); val y = node.row * (cellH + gapY)
                            at.x in x..x + cellW && at.y in y..y + cellH
                        }
                        if (hit != null) {
                            selected = hit.effectIndex
                            state.effectIndex = hit.effectIndex
                            hit.panel?.let(onJump)
                        }
                    }
                },
            ) {
                val cellW = 92.dp.toPx(); val cellH = 36.dp.toPx(); val gapX = 12.dp.toPx(); val gapY = 10.dp.toPx()
                // dotted graph-paper backdrop
                var gy = 9.dp.toPx()
                while (gy < size.height) {
                    var gx = 9.dp.toPx()
                    while (gx < size.width) {
                        drawCircle(Am.HomeMid.copy(alpha = 0.16f), 1.dp.toPx(), Offset(gx, gy))
                        gx += 18.dp.toPx()
                    }
                    gy += 18.dp.toPx()
                }
                fun wire(x1: Float, y1: Float, x2: Float, y2: Float, color: Color, width: Float) {
                    val path = Path().apply {
                        moveTo(x1, y1)
                        cubicTo(x1 + (x2 - x1) * 0.5f, y1, x2 - (x2 - x1) * 0.5f, y2, x2, y2)
                    }
                    drawPath(path, color, style = Stroke(width))
                }
                // wires first (horizontal links + convergence to layer nodes), under the tiles
                for (node in nodes) {
                    val next = nodes.firstOrNull { it.col == node.col + 1 && it.row == node.row }
                    if (next != null) {
                        val y1 = node.row * (cellH + gapY) + cellH / 2
                        wire(
                            node.col * (cellW + gapX) + cellW, y1,
                            next.col * (cellW + gapX), y1,
                            Am.HomeMid.copy(alpha = 0.85f), 1.8.dp.toPx(),
                        )
                    }
                }
                for (node in nodes.filter { it.id == "absent.nodelayer" }) {
                    for (branch in nodes.filter { it.row > 0 && it.col < node.col }) {
                        val x1 = branch.col * (cellW + gapX) + cellW
                        val y1 = branch.row * (cellH + gapY) + cellH / 2
                        val x2 = node.col * (cellW + gapX)
                        val y2 = node.row * (cellH + gapY) + cellH / 2
                        wire(x1, y1, x2, y2, Am.HomeMid.copy(alpha = 0.55f), 1.2.dp.toPx())
                    }
                }
                for (node in nodes) {
                    val x = node.col * (cellW + gapX); val y = node.row * (cellH + gapY)
                    val isMarker = node.id == "absent.nodeparallelstart" || node.id == "absent.nodelayer" || node.id == "absent.nodeoutside"
                    val fill = if (node.effectIndex == selected) Am.Accent else if (isMarker) Am.FieldHi else Am.Card
                    drawRoundRect(
                        Color.Black.copy(alpha = 0.3f),
                        Offset(x, y + 2.dp.toPx()), Size(cellW, cellH), CornerRadius(12.dp.toPx()),
                    )
                    drawRoundRect(fill, Offset(x, y), Size(cellW, cellH), CornerRadius(12.dp.toPx()))
                    drawRoundRect(
                        if (node.effectIndex == selected) Color.White.copy(alpha = 0.5f) else Am.HomeLine.copy(alpha = 0.5f),
                        Offset(x, y), Size(cellW, cellH), CornerRadius(12.dp.toPx()), style = Stroke(1.dp.toPx()),
                    )
                    // accent strip + in/out ports
                    drawRoundRect(
                        if (node.effectIndex == selected) Color.White.copy(alpha = 0.85f) else Am.Accent.copy(alpha = 0.8f),
                        Offset(x + 3.dp.toPx(), y + 3.dp.toPx()), Size(cellW - 6.dp.toPx(), 3.dp.toPx()), CornerRadius(2.dp.toPx()),
                    )
                    drawCircle(Color.White, 3.5.dp.toPx(), Offset(x, y + cellH / 2))
                    drawCircle(Am.Accent, 3.5.dp.toPx(), Offset(x + cellW, y + cellH / 2))
                    val nodeLayout = textMeasurer.measure(
                        node.label.take(12),
                        TextStyle(color = if (node.effectIndex == selected) Color.White else Color.LightGray, fontSize = 10.sp, fontWeight = FontWeight.Bold),
                    )
                    drawText(nodeLayout, topLeft = Offset(x + cellW / 2 - nodeLayout.size.width / 2, y + cellH / 2 + 8.dp.toPx() - nodeLayout.size.height))
                }
                if (nodes.isEmpty()) {
                    val emptyLayout = textMeasurer.measure("No nodes yet", TextStyle(color = Color.Gray, fontSize = 11.sp))
                    drawText(emptyLayout, topLeft = Offset(size.width / 2 - emptyLayout.size.width / 2, size.height / 2 + 4.dp.toPx() - emptyLayout.size.height))
                }
            }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val canMove = selected >= 0
            for ((moveIcon, delta) in listOf(IconChevronLeft to -1, IconChevronRight to 1)) {
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (canMove) Am.Card else Am.Card.copy(alpha = 0.5f))
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .clickable(enabled = canMove) {
                            state.editSelected { current ->
                                if (current.id != layer.id) current
                                else current.moveEffect(selected, (selected + delta).coerceIn(0, current.effects.lastIndex))
                            }
                        },
                    Alignment.Center,
                ) { Icon(moveIcon, null, Modifier.size(20.dp), tint = if (canMove) Am.HomeInk else Am.HomeMid) }
            }
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).background(if (canMove) Color(0xFFE5484D) else Am.Card.copy(alpha = 0.5f))
                    .clickable(enabled = canMove) {
                        state.editSelected { current ->
                            if (current.id != layer.id) current else current.removeEffect(selected)
                        }
                        selected = -1
                    }.padding(horizontal = 12.dp, vertical = 9.dp),
                Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconTrash, null, Modifier.size(15.dp), tint = if (canMove) Color.White else Am.HomeMid)
                    Spacer(Modifier.width(6.dp))
                    Text("Delete", color = if (canMove) Color.White else Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (canMove) DeckReadoutChip(nodes.firstOrNull { it.effectIndex == selected }?.label?.take(12) ?: "", IconNodes)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IconPlusMark, null, Modifier.size(14.dp), tint = Am.Accent)
            Spacer(Modifier.width(6.dp))
            Text("ADD NODE", color = Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val catalogDef = { key: String -> catalog.definitions.firstOrNull { it.key == key } }
            val adds = listOf(
                "Wheels" to "colorwheels", "Levels" to "levels", "Mixer" to "channelmixer",
                "HDR" to "exposure", "Key" to "qualifier", "Curves" to "curves", "Warp" to "colorwarper",
                "Space" to "colormanage", "Log" to "cameralog", "Film" to "filmlook", "Motion" to "motionfx",
                "Master" to "masterwheels", "Looks" to "creativelooks", "LUT" to "lutapply",
            )
            for ((label, key) in adds) {
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .clickable {
                            val def = catalogDef(key) ?: return@clickable
                            insertEffectNode(state, layer, selected, def.instance())
                        }.padding(horizontal = 11.dp, vertical = 8.dp),
                    Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(IconPlusMark, null, Modifier.size(12.dp), tint = Am.Accent)
                        Spacer(Modifier.width(5.dp))
                        Text(label, color = Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                }
            }
            for ((label, channel) in listOf("Split R" to 0f, "Split G" to 1f, "Split B" to 2f)) {
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .clickable {
                            val def = catalogDef("nodesplit") ?: return@clickable
                            state.editSelected { current ->
                                if (current.id != layer.id) current else {
                                    val added = current.addEffect(def.instance())
                                    val at = added.effects.indexOfLast { it["id"] == def.id }
                                    if (at < 0) added else added.withEffect(at) {
                                        it.withEffectProperty("channel", "float", formatFloats(floatArrayOf(channel)), added.t, added.snap)
                                    }
                                }
                            }
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(IconPlusMark, null, Modifier.size(16.dp), tint = Am.Accent)
                        Spacer(Modifier.width(5.dp))
                        Text(label, color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                }
            }
            for ((label, markerId) in listOf("Parallel" to "absent.nodeparallelstart", "Layer Mix" to "absent.nodelayer", "Outside" to "absent.nodeoutside")) {
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .clickable {
                            val node = app.absentmotion.model.XmlNode(
                                "effect",
                                linkedMapOf("id" to markerId, "hidden" to "false"),
                                listOf(
                                    app.absentmotion.model.XmlNode("property", mapOf("name" to "mode", "type" to "float", "value" to "0")),
                                    app.absentmotion.model.XmlNode("property", mapOf("name" to "opacity", "type" to "float", "value" to "1")),
                                ),
                            )
                            insertEffectNode(state, layer, selected, node)
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(IconPlusMark, null, Modifier.size(16.dp), tint = Am.Accent)
                        Spacer(Modifier.width(5.dp))
                        Text(label, color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false)
                    }
                }
            }
        }
        if (nodes.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            DeckReadoutChip("No nodes — tap + above", IconPlusMark)
        }
    }
}

// ---------------------------------------------------------------- LUT browser

private fun parseCube(text: String): Pair<Int, FloatArray>? {
    var size = 0
    val values = ArrayList<Float>()
    for (line in text.lineSequence()) {
        val trimmed = line.trim()
        when {
            trimmed.startsWith("LUT_3D_SIZE") -> size = trimmed.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: 0
            trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("TITLE") ||
                trimmed.startsWith("DOMAIN_") || trimmed.startsWith("LUT_1D") -> Unit
            else -> {
                val parts = trimmed.split(Regex("\\s+"))
                if (parts.size == 3) {
                    val rgb = parts.mapNotNull { it.toFloatOrNull() }
                    if (rgb.size == 3) values.addAll(rgb)
                }
            }
        }
    }
    if (size <= 0) {
        val n = kotlin.math.cbrt((values.size / 3).toDouble()).roundToInt()
        if (n * n * n * 3 != values.size) return null
        size = n
    }
    if (values.size != size * size * size * 3) return null
    return size to values.toFloatArray()
}

private fun applyCube(data: FloatArray, size: Int, bitmap: Bitmap): Bitmap {
    val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    fun lut(r: Float, g: Float, b: Float): FloatArray {
        fun axis(v: Float) = (v.coerceIn(0f, 1f) * (size - 1)).let { it to (it - kotlin.math.floor(it)) }
        val (rf, rt) = axis(r); val (gf, gt) = axis(g); val (bf, bt) = axis(b)
        val r0 = kotlin.math.floor(rf).toInt(); val g0 = kotlin.math.floor(gf).toInt(); val b0 = kotlin.math.floor(bf).toInt()
        val r1 = minOf(r0 + 1, size - 1); val g1 = minOf(g0 + 1, size - 1); val b1 = minOf(b0 + 1, size - 1)
        fun sample(rr: Int, gg: Int, bb: Int, channel: Int) =
            data[((bb * size + gg) * size + rr) * 3 + channel]
        val result = FloatArray(3)
        for (channel in 0..2) {
            val c00 = sample(r0, g0, b0, channel) * (1 - rt) + sample(r1, g0, b0, channel) * rt
            val c10 = sample(r0, g1, b0, channel) * (1 - rt) + sample(r1, g1, b0, channel) * rt
            val c01 = sample(r0, g0, b1, channel) * (1 - rt) + sample(r1, g0, b1, channel) * rt
            val c11 = sample(r0, g1, b1, channel) * (1 - rt) + sample(r1, g1, b1, channel) * rt
            val c0 = c00 * (1 - gt) + c10 * gt
            val c1 = c01 * (1 - gt) + c11 * gt
            result[channel] = c0 * (1 - bt) + c1 * bt
        }
        return result
    }
    for (i in pixels.indices) {
        val c = pixels[i]
        val graded = lut(
            (c shr 16 and 0xFF) / 255f, (c shr 8 and 0xFF) / 255f, (c and 0xFF) / 255f,
        )
        pixels[i] = (c and 0xFF000000.toInt()) or
            ((graded[0].coerceIn(0f, 1f) * 255).roundToInt() shl 16) or
            ((graded[1].coerceIn(0f, 1f) * 255).roundToInt() shl 8) or
            (graded[2].coerceIn(0f, 1f) * 255).roundToInt()
    }
    out.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return out
}

@Composable
private fun LutPanel(state: EditorState, layer: Layer) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var lut by remember(layer.id) { mutableStateOf<Pair<Int, FloatArray>?>(null) }
    var lutName by remember(layer.id) { mutableStateOf("") }
    var preview by remember(layer.id) { mutableStateOf<Pair<Bitmap, Bitmap>?>(null) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val text = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull()
                val parsed = text?.let(::parseCube)
                withContext(Dispatchers.Main) {
                    if (parsed != null) {
                        lut = parsed
                        lutName = uri.lastPathSegment?.substringAfterLast('/') ?: "LUT"
                        // preview on the current frame
                        val fill = layer.mediaFill
                        if (fill != null) {
                            scope.launch(Dispatchers.IO) {
                                val mediaTime = (fill.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)
                                val frame = grabFrameBitmap(context, fill.uri, mediaTime)
                                if (frame != null) {
                                    val small = Bitmap.createScaledBitmap(frame, 96, 96, true)
                                    val graded = applyCube(parsed.second, parsed.first, small)
                                    withContext(Dispatchers.Main) { preview = small to graded }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Column(deckCardModifier()) {
        DeckSectionHeader("3D LUT", IconLut, ".cube · Trilinear preview")
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                    .clickable { picker.launch("*/*") }.padding(horizontal = 14.dp, vertical = 8.dp),
                Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconGradientColumns, null, Modifier.size(15.dp), tint = Am.OnAccent)
                    Spacer(Modifier.width(6.dp))
                    Text("Pick .cube", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (lutName.isNotBlank()) {
                Text(
                    lutName, color = Am.HomeInk, fontSize = 12.sp, maxLines = 1, softWrap = false,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        preview?.let { (before, after) ->
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.size(width = 92.dp, height = 68.dp).clip(RoundedCornerShape(12.dp))
                        .border(1.dp, Am.HomeLine.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                ) {
                    androidx.compose.foundation.Image(before.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    Text("ORIGINAL", color = Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).clip(RoundedCornerShape(6.dp))
                            .background(Am.HomeBg.copy(alpha = 0.65f)).padding(horizontal = 5.dp, vertical = 2.dp))
                }
                Box(
                    Modifier.size(width = 92.dp, height = 68.dp).clip(RoundedCornerShape(12.dp))
                        .border(1.dp, Am.Accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp)),
                ) {
                    androidx.compose.foundation.Image(after.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    Text("GRADED", color = Am.Accent, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).clip(RoundedCornerShape(6.dp))
                            .background(Am.HomeBg.copy(alpha = 0.65f)).padding(horizontal = 5.dp, vertical = 2.dp))
                }
            }
        }
        val parsed = lut
        if (parsed != null) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                    .clickable {
                        scope.launch(Dispatchers.IO) {
                            val (size, data) = parsed
                            val atlas = Bitmap.createBitmap(size * size, size, Bitmap.Config.ARGB_8888)
                            val pixels = IntArray(size * size * size)
                            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                                val base = ((b * size + g) * size + r) * 3
                                pixels[g * (size * size) + b * size + r] = (0xFF shl 24) or
                                    ((data[base].coerceIn(0f, 1f) * 255).roundToInt() shl 16) or
                                    ((data[base + 1].coerceIn(0f, 1f) * 255).roundToInt() shl 8) or
                                    (data[base + 2].coerceIn(0f, 1f) * 255).roundToInt()
                            }
                            atlas.setPixels(pixels, 0, size * size, 0, 0, size * size, size)
                            val dir = java.io.File(context.filesDir, "am-effects/textures").apply { mkdirs() }
                            java.io.File(dir, "lut-current.png").outputStream().use { atlas.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            withContext(Dispatchers.Main) {
                                state.engine.relabelEffects(context)
                                val definition = state.engine.effects.value.definitions.firstOrNull { it.id == "absent.lutapply" }
                                if (definition != null) {
                                    state.editSelected { current ->
                                        if (current.id != layer.id) current else {
                                            val existing = current.effects.indexOfFirst { it["id"] == definition.id }
                                            val withFx = if (existing >= 0) current else current.addEffect(definition.instance())
                                            val at = withFx.effects.indexOfLast { it["id"] == definition.id }
                                            if (at < 0) withFx else withFx.withEffect(at) {
                                                it.withEffectProperty("lutsize", "float", formatFloats(floatArrayOf(size.toFloat())), withFx.t, withFx.snap)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }.padding(horizontal = 14.dp, vertical = 8.dp),
                Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconCheckMark, null, Modifier.size(15.dp), tint = Am.OnAccent)
                    Spacer(Modifier.width(6.dp))
                    Text("Apply LUT (${parsed.first}³)", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        parsed?.let { (size, data) ->
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.fillMaxWidth().height(78.dp).clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                    .border(1.dp, Am.HomeLine.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
            ) {
                Canvas(Modifier.fillMaxSize().padding(8.dp)) {
                    val b = size / 2
                    val n = minOf(size, 18)
                    val cellW = this.size.width / n
                    val cellH = this.size.height / n
                    for (g in 0 until n) {
                        for (r in 0 until n) {
                            val sr = (r * (size - 1) / (n - 1).coerceAtLeast(1))
                            val sg = (g * (size - 1) / (n - 1).coerceAtLeast(1))
                            val base = ((b * size + sg) * size + sr) * 3
                            if (base + 2 < data.size) {
                                val c = Color(
                                    red = data[base].coerceIn(0f, 1f),
                                    green = data[base + 1].coerceIn(0f, 1f),
                                    blue = data[base + 2].coerceIn(0f, 1f),
                                )
                                drawRect(
                                    c,
                                    Offset(r * cellW + 0.8.dp.toPx(), (n - 1 - g) * cellH + 0.8.dp.toPx()),
                                    Size((cellW - 1.6.dp.toPx()).coerceAtLeast(1f), (cellH - 1.6.dp.toPx()).coerceAtLeast(1f)),
                                )
                            }
                        }
                    }
                }
                Text("LUT SLICE", color = Am.HomeInk, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                        .background(Am.HomeBg.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp))
            }
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                    .clickable {
                        scope.launch(Dispatchers.IO) {
                            val text = buildString {
                                append("LUT_3D_SIZE $size\n")
                                var i = 0
                                while (i + 2 < data.size) {
                                    append("%.6f %.6f %.6f\n".format(data[i], data[i + 1], data[i + 2]))
                                    i += 3
                                }
                            }
                            val file = java.io.File(context.cacheDir, "ruschtt-grade.cube")
                            file.writeText(text)
                            withContext(Dispatchers.Main) {
                                runCatching {
                                    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
                                    context.startActivity(
                                        android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                            type = "application/octet-stream"
                                            putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        },
                                    )
                                }
                            }
                        }
                    }.padding(horizontal = 14.dp, vertical = 8.dp),
                Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IconShareNodes, null, Modifier.size(15.dp), tint = Am.Accent)
                    Spacer(Modifier.width(6.dp))
                    Text("Export .cube", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text(
            "Trilinear preview on the current frame.",
            color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

