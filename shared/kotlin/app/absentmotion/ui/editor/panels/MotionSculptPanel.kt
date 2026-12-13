package app.absentmotion.ui.editor.panels

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.SculptSample
import app.absentmotion.editor.SculptSession
import app.absentmotion.editor.SculptStage
import app.absentmotion.editor.deleteMotionSculpt
import app.absentmotion.model.Pt
import app.absentmotion.ui.editor.previewFrame
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// ---------------------------------------------------------------- overlay

@Composable
internal fun MotionSculptOverlay(state: EditorState, modifier: Modifier = Modifier, reserveEnd: Dp = 0.dp) {
    val session = state.sculptSession ?: return
    val context = LocalContext.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val reservePx = with(LocalDensity.current) { reserveEnd.toPx() }
    val scene = state.scene
    val (scale, dx, dy) = previewFrame(
        size.width.toFloat(), size.height.toFloat(), reservePx,
        scene.width.toFloat(), scene.height.toFloat(), state.canvasZoom, state.canvasPan,
    )
    val liveScale by rememberUpdatedState(scale)
    val liveOffset by rememberUpdatedState(Offset(dx, dy))
    val liveSession by rememberUpdatedState(session)
    var recordStartMs by remember(session.layerId) { mutableLongStateOf(0L) }

    fun toScene(at: Offset): Pt {
        val p = (at - liveOffset) / liveScale.coerceAtLeast(0.0001f)
        return Pt(p.x, p.y)
    }

    // Playhead follows the recording clock.
    LaunchedEffect(session.stage, session.layerId) {
        while (session.stage == SculptStage.Recording) {
            delay(16)
            val start = recordStartMs
            if (start == 0L) continue
            val elapsed = (SystemClock.uptimeMillis() - start) / 1000f
            session.elapsedSec = elapsed
            val duration = session.segmentDuration().coerceAtLeast(0.05f)
            session.progress = (elapsed / duration).coerceIn(0f, 1f)
            val frame = session.startFrame + (elapsed * scene.fps).roundToInt()
            state.frame = frame.coerceIn(0, maxOf(scene.lastFrame, 0))
            if (!session.freeDuration && !session.partMode && elapsed >= session.durationSec && session.stage == SculptStage.Recording) {
                if (!state.finishMotionSculptRecording()) {
                    Toast.makeText(context, context.getString(R.string.sculpt_nothing), Toast.LENGTH_SHORT).show()
                }
                break
            }
        }
    }

    Box(modifier.onSizeChanged { size = it }) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(session) {
                awaitEachGesture {
                    val current = liveSession
                    if (current.stage != SculptStage.Ready && current.stage != SculptStage.Recording) return@awaitEachGesture
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (current.stage != SculptStage.Ready && current.stage != SculptStage.Recording) return@awaitEachGesture
                    down.consume()
                    val grab = toScene(down.position)
                    val startMs = down.uptimeMillis
                    recordStartMs = startMs
                    current.samples.clear()
                    current.samples += SculptSample(0f, 0f, 0f)
                    current.elapsedSec = 0f
                    current.stage = SculptStage.Recording
                    drag(down.id) { change ->
                        change.consume()
                        // The duration timer may have ended the take while
                        // the finger is still down: stop appending then.
                        if (current.stage != SculptStage.Recording) return@drag
                        val t = (change.uptimeMillis - startMs) / 1000f
                        if (t < 0f) return@drag
                        val scenePos = toScene(change.position)
                        val last = current.samples.lastOrNull()
                        if (last == null || t - last.t >= 0.008f) {
                            current.samples += SculptSample(t, scenePos.x - grab.x, scenePos.y - grab.y)
                        }
                        current.elapsedSec = t
                        val duration = current.segmentDuration().coerceAtLeast(0.05f)
                        current.progress = (t / duration).coerceIn(0f, 1f)
                    }
                    if (!state.finishMotionSculptRecording()) {
                        Toast.makeText(context, context.getString(R.string.sculpt_nothing), Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) {
            val base = session.baseLocation
            fun screen(p: Pt) = Offset(p.x * scale + dx, p.y * scale + dy)
            when (session.stage) {
                SculptStage.Recording, SculptStage.Ready -> {
                    if (base != null && session.samples.isNotEmpty()) {
                        val path = Path()
                        session.samples.forEachIndexed { i, sample ->
                            val point = screen(Pt(base[0] + sample.dx, base[1] + sample.dy))
                            if (i == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                        }
                        drawPath(path, Am.Accent.copy(alpha = 0.9f), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                        val last = session.samples.last()
                        drawCircle(Am.Accent, 7.dp.toPx(), screen(Pt(base[0] + last.dx, base[1] + last.dy)))
                    } else if (base != null) {
                        drawCircle(Am.Accent.copy(alpha = 0.6f), 10.dp.toPx(), screen(Pt(base[0], base[1])))
                    }
                }
                SculptStage.Review -> {
                    if (session.previewPoints.isNotEmpty()) {
                        val path = Path()
                        session.previewPoints.forEachIndexed { i, point ->
                            val screenPoint = screen(point)
                            if (i == 0) path.moveTo(screenPoint.x, screenPoint.y) else path.lineTo(screenPoint.x, screenPoint.y)
                        }
                        drawPath(path, Am.Accent.copy(alpha = 0.75f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                        val step = maxOf(1, session.previewPoints.size / 60)
                        session.previewPoints.forEachIndexed { i, point ->
                            if (i % step == 0) drawCircle(Am.Accent, 4.dp.toPx(), screen(point))
                        }
                    }
                }
                else -> Unit
            }
        }
        if (session.stage == SculptStage.Ready || session.stage == SculptStage.Recording) {
            Text(
                stringResource(if (session.stage == SculptStage.Ready) R.string.sculpt_drag_hint else R.string.sculpt_release_hint),
                color = Color.White,
                fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                    .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- panel

@Composable
internal fun MotionSculptPanel(state: EditorState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val session = state.sculptSession
    if (session == null) {
        LaunchedEffect(Unit) { state.sculptOpen = false }
        Box(modifier)
        return
    }
    // Selection changed under the session: close instead of sculpting the wrong layer.
    LaunchedEffect(state.selectedId) {
        if (state.selectedId != null && state.selectedId != session.layerId) state.closeMotionSculpt()
    }
    val layer = state.scene.layer(session.layerId)
    val isCamera = layer?.kind == "camera"
    var tab by remember(session.layerId) { mutableStateOf("adjust") }

    // Scrollable: on short phones the Review controls (Apply/Discard) must
    // stay reachable instead of being cut off at the bottom.
    Column(
        modifier.background(Am.Panel).padding(horizontal = 14.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sculpt_title), color = Am.OnDark, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("✕", color = Am.OnDark, fontSize = 16.sp, modifier = Modifier.clickable { state.closeMotionSculpt() }.padding(8.dp))
        }
        when {
            isCamera -> {
                Text(stringResource(R.string.sculpt_camera_unsupported), color = Am.OnDarkDim, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            }
            session.stage == SculptStage.Choose -> {
                Text(stringResource(R.string.sculpt_existing), color = Am.OnDarkDim, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SculptButton(stringResource(R.string.sculpt_edit_settings), Modifier.weight(1f), filled = true) {
                        session.stage = SculptStage.Review
                        session.recomputePreview()
                        tab = "adjust"
                    }
                    SculptButton(stringResource(R.string.sculpt_record_new), Modifier.weight(1f)) {
                        session.hadExisting = false
                        session.stage = SculptStage.Setup
                    }
                    SculptButton(stringResource(R.string.sculpt_delete), Modifier.weight(1f)) {
                        state.edit("sculpt-delete") { it.deleteMotionSculpt(session.layerId) }
                        state.endGesture()
                        state.closeMotionSculpt()
                    }
                }
            }
            session.stage == SculptStage.Ready || session.stage == SculptStage.Recording -> {
                Text(
                    stringResource(if (session.stage == SculptStage.Ready) R.string.sculpt_drag_hint else R.string.sculpt_recording),
                    color = Am.OnDark, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
                )
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Am.Well)) {
                    Box(
                        Modifier.fillMaxWidth(session.progress.coerceIn(0f, 1f)).height(6.dp)
                            .clip(RoundedCornerShape(3.dp)).background(Am.Accent),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (session.freeDuration && !session.partMode) "%.1f s".format(session.elapsedSec)
                    else "${(session.progress * 100).roundToInt()}%",
                    color = Am.OnDarkDim, fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                SculptButton(stringResource(R.string.sculpt_cancel), Modifier.fillMaxWidth()) {
                    session.stage = if (session.hadExisting) SculptStage.Choose else SculptStage.Setup
                    state.frame = session.startFrame
                }
            }
            session.stage == SculptStage.Review -> {
                if (session.samples.isEmpty()) {
                    Text(stringResource(R.string.sculpt_record_first), color = Am.OnDarkDim, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((key, res) in listOf("record" to R.string.sculpt_record, "adjust" to R.string.sculpt_adjust, "part" to R.string.sculpt_part)) {
                        val selected = tab == key
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).background(if (selected) Am.Accent else Am.Well)
                                .clickable { tab = key }.padding(horizontal = 14.dp, vertical = 8.dp),
                        ) { Text(stringResource(res), color = if (selected) Am.OnAccent else Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
                when (tab) {
                    "adjust" -> SculptAdjustTab(state, session)
                    "part" -> SculptPartTab(state, session)
                    else -> SculptRecordTab(state, session, part = false)
                }
            }
            else -> SculptRecordTab(state, session, part = false)
        }
    }
}

@Composable
private fun SculptRecordTab(state: EditorState, session: SculptSession, part: Boolean) {
    val context = LocalContext.current
    Column(Modifier.padding(top = 8.dp)) {
        Text(stringResource(R.string.sculpt_intro), color = Am.OnDarkDim, fontSize = 12.sp)
        SculptSwitchRow(stringResource(R.string.sculpt_free_duration), session.freeDuration) {
            if (session.stage != SculptStage.Ready && session.stage != SculptStage.Recording) session.freeDuration = it
        }
        if (!session.freeDuration && !part) {
            SculptSliderRow(stringResource(R.string.sculpt_duration), session.durationSec, 0.2f..60f, "%.1f s") { session.durationSec = it }
        }
        Text(
            stringResource(R.string.sculpt_starts_at, "%.1f s".format((state.frame.coerceAtLeast(0)) / state.scene.fps.coerceAtLeast(1).toFloat())),
            color = Am.OnDarkDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(10.dp))
        SculptButton(stringResource(R.string.sculpt_record), Modifier.fillMaxWidth(), filled = true) {
            state.armMotionSculpt(part)
        }
        @Suppress("UNUSED_EXPRESSION") context
    }
}

@Composable
private fun SculptAdjustTab(state: EditorState, session: SculptSession) {
    Column(Modifier.padding(top = 8.dp)) {
        SculptSliderRow(stringResource(R.string.sculpt_smoothing), session.smoothing * 100f, 0f..100f, "%.0f%%") { session.smoothing = it / 100f; session.recomputePreview() }
        SculptSliderRow(stringResource(R.string.sculpt_intensity), session.intensity * 100f, 20f..250f, "%.0f%%") { session.intensity = it / 100f; session.recomputePreview() }
        SculptSliderRow(stringResource(R.string.sculpt_detail), session.detail * 100f, 0f..100f, "%.0f%%") { session.detail = it / 100f; session.recomputePreview() }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sculpt_speed), color = Am.OnDark, fontSize = 13.sp, modifier = Modifier.width(110.dp))
            for ((mode, res) in listOf(0 to R.string.sculpt_speed_recorded, 1 to R.string.sculpt_speed_constant, 2 to R.string.sculpt_speed_eased)) {
                val selected = session.speedMode == mode
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (selected) Am.Accent else Am.Well)
                        .clickable { session.speedMode = mode; session.recomputePreview() }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) { Text(stringResource(res), color = if (selected) Am.OnAccent else Am.OnDark, fontSize = 12.sp) }
                Spacer(Modifier.width(6.dp))
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sculpt_follow_path), color = Am.OnDark, fontSize = 13.sp, modifier = Modifier.weight(1f))
            PanelSwitch(session.followPath, onChange = { session.followPath = it })
        }
        Text(stringResource(R.string.sculpt_follow_hint), color = Am.OnDarkDim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SculptButton(stringResource(R.string.sculpt_play), Modifier.weight(1f)) {
                state.frame = session.startFrame
                state.playing = true
            }
            SculptButton(stringResource(R.string.sculpt_apply), Modifier.weight(1f), filled = true) {
                state.applyMotionSculpt()
            }
            SculptButton(stringResource(R.string.sculpt_discard), Modifier.weight(1f)) {
                state.closeMotionSculpt()
            }
        }
    }
}

@Composable
private fun SculptPartTab(state: EditorState, session: SculptSession) {
    Column(Modifier.padding(top = 8.dp)) {
        Text(stringResource(R.string.sculpt_part_hint), color = Am.OnDarkDim, fontSize = 12.sp)
        SculptSliderRow(stringResource(R.string.sculpt_from), session.partFrom, 0f..session.segmentDuration(), "%.1f s") {
            session.partFrom = it.coerceAtMost(session.partTo - 0.1f)
        }
        SculptSliderRow(stringResource(R.string.sculpt_to), session.partTo, 0f..session.segmentDuration(), "%.1f s") {
            session.partTo = it.coerceAtLeast(session.partFrom + 0.1f)
        }
        Spacer(Modifier.height(8.dp))
        SculptButton(stringResource(R.string.sculpt_record_part), Modifier.fillMaxWidth(), filled = true) {
            state.armMotionSculpt(part = true)
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SculptButton(stringResource(R.string.sculpt_apply), Modifier.weight(1f), filled = true) { state.applyMotionSculpt() }
            SculptButton(stringResource(R.string.sculpt_discard), Modifier.weight(1f)) { state.closeMotionSculpt() }
        }
    }
}

@Composable
private fun SculptSliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: String, onValue: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Am.OnDark, fontSize = 13.sp, modifier = Modifier.width(110.dp), maxLines = 1)
        ThinSlider(
            value, onValueChange = onValue,
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            valueRange = range,
        )
        Text(format.format(value.coerceIn(range)), color = Am.OnDarkDim, fontSize = 12.sp, modifier = Modifier.width(52.dp))
    }
}

@Composable
private fun SculptSwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Am.OnDark, fontSize = 13.sp, modifier = Modifier.weight(1f))
        PanelSwitch(checked, onChange = onChange)
    }
}

@Composable
private fun SculptButton(label: String, modifier: Modifier = Modifier, filled: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(10.dp)).background(if (filled) Am.Accent else Am.Well)
            .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 12.dp),
        Alignment.Center,
    ) {
        Text(label, color = if (filled) Am.OnAccent else Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
