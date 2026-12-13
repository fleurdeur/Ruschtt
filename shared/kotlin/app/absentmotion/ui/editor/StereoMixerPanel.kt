package app.absentmotion.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.audio.STEREO_LEVEL_MAX
import app.absentmotion.audio.StereoInvertRef
import app.absentmotion.audio.StereoLeftLevelRef
import app.absentmotion.audio.StereoLeftPanRef
import app.absentmotion.audio.StereoMix
import app.absentmotion.audio.StereoRightLevelRef
import app.absentmotion.audio.StereoRightPanRef
import app.absentmotion.audio.stereoMix
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.KeyTarget
import app.absentmotion.editor.KeypadField
import app.absentmotion.editor.KeypadRequest
import app.absentmotion.editor.toggleKeyframe
import app.absentmotion.model.PropRef
import app.absentmotion.platform.BackHandler
import app.absentmotion.ui.editor.panels.EasingPanel
import app.absentmotion.ui.editor.panels.PanelIcon
import app.absentmotion.ui.editor.panels.px
import app.absentmotion.ui.editor.panels.sliderSemantics
import app.absentmotion.ui.theme.Am
import java.util.Locale
import kotlin.math.roundToInt

private enum class StereoParam(val ref: PropRef, val title: Int, val min: Float, val max: Float, val defaultValue: String) {
    LeftLevel(StereoLeftLevelRef, R.string.stereo_left_level, 0f, STEREO_LEVEL_MAX * 100f, "1"),
    RightLevel(StereoRightLevelRef, R.string.stereo_right_level, 0f, STEREO_LEVEL_MAX * 100f, "1"),
    LeftPan(StereoLeftPanRef, R.string.stereo_left_pan, -100f, 100f, "-1"),
    RightPan(StereoRightPanRef, R.string.stereo_right_pan, -100f, 100f, "1"),
}

private fun StereoParam.read(mix: StereoMix): Float = when (this) {
    StereoParam.LeftLevel -> mix.leftLevelPercent
    StereoParam.RightLevel -> mix.rightLevelPercent
    StereoParam.LeftPan -> mix.leftPanPercent
    StereoParam.RightPan -> mix.rightPanPercent
}

private fun StereoParam.sliderValue(v: Float): Float = (v - min) / (max - min)

private fun StereoParam.fromSlider(v: Float): Float = min + (max - min) * v.coerceIn(0f, 1f)

@Composable
internal fun StereoMixerPanel(state: EditorState, modifier: Modifier = Modifier, onBack: () -> Unit) {
    val layer = state.selected ?: return
    var param by remember(layer.id) { mutableStateOf(StereoParam.LeftLevel) }
    DisposableEffect(Unit) { onDispose { state.easingOpen = false; state.keyTarget = null } }
    if (state.easingOpen) {
        SideEffect { state.keyTarget = KeyTarget(param.ref, param.defaultValue) }
        EasingPanel(state, modifier)
        return
    }
    SideEffect { state.keyTarget = KeyTarget(param.ref, param.defaultValue) }
    BackHandler { onBack() }
    val mix = layer.stereoMix
    val value = param.read(mix)
    val label = stringResource(param.title)
    val percent = param == StereoParam.LeftPan || param == StereoParam.RightPan
    val text = if (percent) String.format(Locale.US, "%+.0f%%", value) else String.format(Locale.US, "%.0f%%", value)

    Column(modifier.background(Am.Panel).padding(start = 62.px, top = 42.px, end = 62.px)) {
        Row(Modifier.fillMaxWidth().height(107.px).clip(RoundedCornerShape(4.dp)).background(Am.Button), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(62.px).fillMaxHeight().clickable(onClick = onBack), Alignment.Center) {
                DeskTip(stringResource(R.string.topbar_back)) { Icon(PanelIcons.Back, stringResource(R.string.topbar_back), Modifier.size(24.dp), tint = Am.OnDark) }
            }
            Text(stringResource(R.string.stereo_mixer), Modifier.weight(1f), color = Am.OnDark, fontSize = 15.sp, maxLines = 1)
            Box(Modifier.clickable { state.editSelected("stereo-phase") { it.withProp(StereoInvertRef.name, "bool", if (it.stereoMix.invert) "false" else "true") } }.padding(horizontal = 12.dp).fillMaxHeight(), Alignment.Center) {
                Text(stringResource(if (mix.invert) R.string.stereo_invert_phase_on else R.string.stereo_invert_phase_off), color = if (mix.invert) Am.AccentLit else Am.OnDark, fontSize = 12.sp, maxLines = 1)
            }
            Box(Modifier.width(48.px).fillMaxHeight().clickable {
                state.editSelected("stereo-reset") { layerNode ->
                    listOf(StereoLeftLevelRef, StereoRightLevelRef, StereoLeftPanRef, StereoRightPanRef).fold(layerNode) { acc, ref ->
                        acc.withProp(ref.name, "float", when (ref) {
                            StereoLeftLevelRef, StereoRightLevelRef -> "1"
                            StereoLeftPanRef -> "-1"
                            else -> "1"
                        })
                    }.withProp(StereoInvertRef.name, "bool", "false")
                }
            }, Alignment.Center) { DeskTip(stringResource(R.string.stereo_reset)) { Icon(ChromeIcons.Undo, stringResource(R.string.stereo_reset), Modifier.size(22.dp), tint = Am.OnDark) } }
        }
        Row(Modifier.fillMaxWidth().height(365.px).clip(RoundedCornerShape(4.dp)).background(Am.TimelineBg)) {
            Column(Modifier.width(140.px).fillMaxHeight().padding(top = 11.px)) {
                Box(Modifier.fillMaxWidth().height(118.px).clickable { state.toggleKeyframe() }, Alignment.Center) {
                    PanelIcon(if (layer.onKeyframe(param.ref)) PanelIcons.KeyframeRemove else PanelIcons.Keyframe, Am.OnDark, description = stringResource(if (layer.onKeyframe(param.ref)) R.string.a11y_remove_keyframe else R.string.a11y_add_keyframe))
                }
                Box(Modifier.fillMaxWidth().height(118.px).clickable { if (layer.easing(param.ref) != null) state.easingOpen = true else state.easingHint = true }, Alignment.Center) {
                    PanelIcon(PanelIcons.Easing, Am.OnDark, description = stringResource(R.string.a11y_easing))
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(end = 18.px), verticalArrangement = Arrangement.Center) {
                Row(Modifier.fillMaxWidth().height(40.px), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (p in StereoParam.entries) {
                        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(if (p == param) Am.Accent else Am.Button).clickable { param = p }, Alignment.Center) {
                            Text(stringResource(p.title), color = Am.OnDark, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
                Spacer(Modifier.height(20.px))
                Row(Modifier.fillMaxWidth().height(113.px), verticalAlignment = Alignment.CenterVertically) {
                    StereoSlider(param.sliderValue(value), { v -> setStereo(state, param, param.fromSlider(v)) }, { state.endGesture() }, Modifier.weight(1f).height(113.px))
                    Spacer(Modifier.width(18.px))
                    Box(Modifier.width(120.px).height(66.px).clip(RoundedCornerShape(4.dp)).background(Am.PanelInset).clickable {
                        state.keypad = KeypadRequest(listOf(KeypadField(label, value, "%", param.min, param.max)), 0) { values -> setStereo(state, param, values[0].coerceIn(param.min, param.max)); state.endGesture() }
                    }, Alignment.Center) { Text(text, color = Am.OnDark, fontSize = 14.sp, maxLines = 1) }
                }
                Spacer(Modifier.height(6.px))
                Text(label, color = Am.OnDark.copy(alpha = 0.55f), fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

private fun setStereo(state: EditorState, param: StereoParam, value: Float) {
    val stored = when (param) {
        StereoParam.LeftLevel -> value / 100f
        StereoParam.RightLevel -> value / 100f
        StereoParam.LeftPan, StereoParam.RightPan -> value / 100f
    }
    state.editSelected("stereo-${param.name}") { it.withProp(param.ref.name, "float", String.format(Locale.US, "%.6f", stored)) }
}

@Composable
private fun StereoSlider(fraction: Float, set: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier) {
    Canvas(modifier.semanticsSlider(fraction, set).pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            fun update(x: Float) {
                val pad = 45.px.toPx()
                set(((x - pad) / (size.width - 2 * pad).coerceAtLeast(1f)).coerceIn(0f, 1f))
            }
            down.consume()
            update(down.position.x)
            try {
                do {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.pressed) { change.consume(); update(change.position.x) }
                } while (event.changes.any { it.pressed })
            } finally { onDone() }
        }
    }) {
        val pad = 45.px.toPx()
        val cy = size.height / 2
        val x = pad + (size.width - 2 * pad) * fraction.coerceIn(0f, 1f)
        drawLine(Am.Well, Offset(pad, cy), Offset(size.width - pad, cy), 6.px.toPx(), StrokeCap.Round)
        drawLine(Am.AccentLit, Offset(pad, cy), Offset(x, cy), 6.px.toPx(), StrokeCap.Round)
        drawCircle(Am.AccentLit, 6.dp.toPx(), Offset(x, cy))
    }
}

private fun Modifier.semanticsSlider(fraction: Float, set: (Float) -> Unit): Modifier =
    sliderSemantics(fraction, 0f..1f, onSet = { set(it) })
