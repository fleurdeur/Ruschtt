package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.Expressions
import app.absentmotion.editor.PickBinding
import app.absentmotion.editor.expressionText
import app.absentmotion.editor.pickSourceValue
import app.absentmotion.model.PropRef
import app.absentmotion.model.shownName
import app.absentmotion.model.valueAt
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.theme.Am
import kotlin.math.max

/** Shared, app-styled editor for executable keyframe expressions. */
@Composable
internal fun ExpressionDialog(state: EditorState) {
    if (!state.expressionOpen) return
    val layer = state.selected
    val ref = state.expressionRef
    var value by remember { mutableStateOf(TextFieldValue(state.expressionText)) }
    val existing = remember(ref, layer?.id, layer?.t) {
        // Match baking (and the captured `value` input): read the value at
        // the playhead, not only the static `value` attribute — a keyframed
        // element has no `value` attribute and previously previewed as 0.
        val t = layer?.t ?: 0f
        val raw = ref?.let { layer?.element(it)?.valueAt(t) }?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }.orEmpty()
        // Match baking: rotation is stored negated, skew in radians.
        raw.map { v -> when (ref) {
            app.absentmotion.model.PropRef.Rotation -> -v
            app.absentmotion.model.PropRef.Skew -> Math.toDegrees(v.toDouble()).toFloat()
            else -> v
        } }
    }
    val stored = ref?.let { layer?.expressionText(it) }
    val pick = state.pickBinding
    val samples = remember(value.text, ref, layer?.id, state.scene.fps, pick, state.expressionLanguage) {
        val startMs = layer?.startTime ?: 0
        val spanMs = ((layer?.endTime ?: 1) - startMs).coerceAtLeast(1)
        // Preview uses the same time (seconds from the layer start) and frame
        // numbers as baking, so the live curve matches the baked result.
        fun frameAt(t: Float) = ((startMs + spanMs * t) * state.scene.fps / 1000f).toInt()
        fun pickAt(t: Float) = if (pick != null && Regex("\\b" + Regex.escape(pick.varName) + "\\b").containsMatchIn(value.text)) {
            state.scene.pickSourceValue(pick, 0, startMs + (spanMs * t).toInt())
        } else 0f
        if (state.expressionLanguage == "js") {
            val frames = (0..48).map { i ->
                val t = i / 48f
                floatArrayOf(
                    spanMs * t / 1000f, t, frameAt(t).toFloat(), state.scene.fps.toFloat(), state.scene.width.toFloat(),
                    state.scene.height.toFloat(), 0f, existing.firstOrNull() ?: 0f, pickAt(t),
                )
            }
            Expressions.evaluateJs(value.text, frames).toList()
        } else {
            val parts = Expressions.parts(value.text)
            (0..48).map { i ->
                val t = i / 48f
                val sources = if (pick != null) mapOf(pick.varName to pickAt(t)) else emptyMap()
                Expressions.evaluate(parts[0], spanMs * t / 1000f, t, frameAt(t), state.scene.fps, state.scene.width, state.scene.height, 0, existing.firstOrNull() ?: 0f, sources)
            }
        }
    }
    Dialog({ state.expressionOpen = false }, DialogProperties(usePlatformDefaultWidth = true)) {
        Column(
            Modifier.padding(14.dp).widthIn(min = 300.dp, max = 470.dp).clip(RoundedCornerShape(18.dp)).background(Am.Panel)
                .verticalScroll(rememberScrollState()),
        ) {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.clip(CircleShape).background(Am.Accent.copy(alpha = 0.15f)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                        Text("EXPRESSION", color = Am.Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("  ${state.expressionLabel}", Modifier.weight(1f), color = Am.OnDark, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Box(Modifier.clip(CircleShape).clickable { state.expressionOpen = false }.padding(6.dp), Alignment.Center) {
                        androidx.compose.material3.Icon(ChromeIcons.CloseThick, null, Modifier.height(15.dp), tint = Am.OnDarkDim)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    for ((lang, label) in listOf("simple" to "Simple", "js" to "JavaScript")) {
                        val on = state.expressionLanguage == lang
                        Row(
                            Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Am.Accent else Am.Button)
                                .clickable { state.expressionLanguage = lang }.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(label, color = if (on) Am.OnAccent else Am.OnDark, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            if (lang == "js") Box(
                                Modifier.clip(RoundedCornerShape(3.dp)).background(if (on) Am.OnAccent.copy(alpha = 0.2f) else Am.Accent.copy(alpha = 0.16f))
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                            ) { Text("ALPHA", color = if (on) Am.OnAccent else Am.Accent, fontSize = 7.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(Am.Field).padding(10.dp)) {
                        if (value.text.isBlank()) Text(if (state.expressionLanguage == "js") "Math.sin(t * 6.28) * 40" else "sin(t * 6.28) * 40", color = Am.Caption, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                        BasicTextField(
                            value = value,
                            onValueChange = { value = it; state.expressionText = it.text },
                            textStyle = TextStyle(color = Am.OnDark, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace),
                            cursorBrush = SolidColor(Am.Accent),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp),
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("LIVE CURVE", Modifier.weight(1f), color = Am.Caption, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    Text("component 1", color = Am.Caption, fontSize = 9.sp)
                }
                val lo = samples.minOrNull() ?: 0f
                val hi = samples.maxOrNull() ?: 1f
                Canvas(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp).height(72.dp).clip(RoundedCornerShape(8.dp)).background(Am.Field)) {
                    val span = max(1e-5f, hi - lo)
                    val pad = 6.dp.toPx()
                    val w = size.width - pad * 2
                    val h = size.height - pad * 2
                    for (i in 1 until samples.size) {
                        val x0 = pad + w * (i - 1) / (samples.size - 1)
                        val x1 = pad + w * i / (samples.size - 1)
                        val y0 = pad + h - h * ((samples[i - 1] - lo) / span)
                        val y1 = pad + h - h * ((samples[i] - lo) / span)
                        drawLine(Am.Accent, Offset(x0, y0), Offset(x1, y1), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    }
                    val zero = pad + h - h * ((0f - lo) / span)
                    if (zero in pad..(pad + h)) drawLine(Am.Caption.copy(alpha = 0.28f), Offset(pad, zero), Offset(pad + w, zero), strokeWidth = 1.dp.toPx())
                }
                Text(
                    if (state.expressionLanguage == "js") "JavaScript (QuickJS)  time · t · frame · value · index · pick · pi"
                    else "Variables  time · t · frame · value · index · pi",
                    Modifier.padding(horizontal = 14.dp, vertical = 3.dp), color = Am.OnDarkDim, fontSize = 10.sp,
                )
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val chips = if (state.expressionLanguage == "js") listOf(
                        "t", "time", "frame", "value", "index", "pick", "pi",
                        "Math.sin(t)", "Math.cos(t)", "Math.random()", "Math.max(0, t)", "Math.abs(t)",
                    ) else listOf(
                        "t", "time", "frame", "value", "sin()", "cos()", "wiggle(2, 20)", "noise(t, 1)", "clamp(x, 0, 1)",
                        "lerp(0, 1, t)", "smoothstep(0, 1, t)", "pingpong(t, 0, 1)", "random(t)", "if(t > .5, 1, 0)",
                    )
                    for (chip in chips) {
                        Box(
                            Modifier.clip(RoundedCornerShape(6.dp)).background(Am.Button).clickable {
                                val insert = chip.removeSuffix("()")
                                val text = value.text
                                val at = value.selection.end.coerceIn(0, text.length)
                                val next = text.substring(0, at) + insert + text.substring(at)
                                value = TextFieldValue(next, androidx.compose.ui.text.TextRange(at + insert.length))
                                state.expressionText = next
                            }.padding(horizontal = 8.dp, vertical = 5.dp),
                        ) { Text(chip, color = Am.OnDark, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                    }
                }
                Text(
                    "LINK PROPERTY (PICK WHIP)",
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = Am.Caption, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                )
                var mulText by remember(pick?.layerId, pick?.ref) { mutableStateOf((pick?.multiplier ?: 1f).toString()) }
                var offText by remember(pick?.layerId, pick?.ref) { mutableStateOf((pick?.offset ?: 0f).toString()) }
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    for (src in state.scene.layers) {
                        if (src.id == layer?.id) continue
                        val on = pick?.layerId == src.id
                        Box(
                            Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Am.Accent else Am.Button).clickable {
                                val cur = state.pickBinding
                                state.pickBinding = PickBinding(
                                    src.id, cur?.ref ?: PropRef.Location,
                                    mulText.toFloatOrNull() ?: cur?.multiplier ?: 1f,
                                    offText.toFloatOrNull() ?: cur?.offset ?: 0f,
                                )
                            }.padding(horizontal = 8.dp, vertical = 5.dp),
                        ) { Text(src.shownName(), color = if (on) Am.OnAccent else Am.OnDark, fontSize = 10.sp, maxLines = 1) }
                    }
                }
                Spacer(Modifier.height(5.dp))
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    for ((pref, label) in listOf(
                        PropRef.Location to "Position", PropRef.Scale to "Scale",
                        PropRef.Rotation to "Rotation", PropRef.Opacity to "Opacity",
                    )) {
                        val on = pick?.ref == pref
                        Box(
                            Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Am.Accent else Am.Button).clickable {
                                val cur = state.pickBinding
                                val targetId = cur?.layerId ?: state.scene.layers.firstOrNull { it.id != layer?.id }?.id ?: return@clickable
                                state.pickBinding = PickBinding(
                                    targetId, pref,
                                    mulText.toFloatOrNull() ?: cur?.multiplier ?: 1f,
                                    offText.toFloatOrNull() ?: cur?.offset ?: 0f,
                                )
                            }.padding(horizontal = 8.dp, vertical = 5.dp),
                        ) { Text(label, color = if (on) Am.OnAccent else Am.OnDark, fontSize = 10.sp, maxLines = 1) }
                    }
                }
                Spacer(Modifier.height(5.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("pick ×", color = Am.OnDarkDim, fontSize = 11.sp)
                    Box(Modifier.widthIn(min = 64.dp, max = 96.dp).clip(RoundedCornerShape(6.dp)).background(Am.Field).padding(horizontal = 8.dp, vertical = 6.dp)) {
                        BasicTextField(
                            value = mulText,
                            onValueChange = { mulText = it; state.pickBinding?.let { b -> state.pickBinding = b.copy(multiplier = it.toFloatOrNull() ?: b.multiplier) } },
                            textStyle = TextStyle(color = Am.OnDark, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                            cursorBrush = SolidColor(Am.Accent), singleLine = true,
                        )
                    }
                    Text(" + ", color = Am.OnDarkDim, fontSize = 11.sp)
                    Box(Modifier.widthIn(min = 64.dp, max = 96.dp).clip(RoundedCornerShape(6.dp)).background(Am.Field).padding(horizontal = 8.dp, vertical = 6.dp)) {
                        BasicTextField(
                            value = offText,
                            onValueChange = { offText = it; state.pickBinding?.let { b -> state.pickBinding = b.copy(offset = it.toFloatOrNull() ?: b.offset) } },
                            textStyle = TextStyle(color = Am.OnDark, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                            cursorBrush = SolidColor(Am.Accent), singleLine = true,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.clip(RoundedCornerShape(6.dp)).background(Am.Button).clickable {
                            val insert = "pick"
                            val text = value.text
                            val at = value.selection.end.coerceIn(0, text.length)
                            val next = text.substring(0, at) + insert + text.substring(at)
                            value = TextFieldValue(next, androidx.compose.ui.text.TextRange(at + insert.length))
                            state.expressionText = next
                        }.padding(horizontal = 8.dp, vertical = 5.dp),
                    ) { Text("insert pick", color = Am.OnDark, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                }
                Text(
                    "Link reads another layer's animated property while baking: pick is that value × multiplier + offset, per component.",
                    Modifier.padding(horizontal = 14.dp, vertical = 5.dp), color = Am.Caption, fontSize = 10.sp, lineHeight = 14.sp,
                )
                Text(
                    "The expression runs as soon as you add it. Its generated values stay hidden from the timeline so they never mix with your own keyframes. Clearing the text and adding removes the expression.",
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = Am.Caption, fontSize = 10.sp, lineHeight = 14.sp,
                )
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (stored != null) Text("REMOVE", Modifier.clickable { state.removeExpression() }.padding(horizontal = 12.dp, vertical = 9.dp), color = Am.OnDarkDim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    Text("CANCEL", Modifier.clip(RoundedCornerShape(7.dp)).clickable { state.expressionOpen = false }.padding(horizontal = 12.dp, vertical = 9.dp), color = Am.OnDarkDim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Box(Modifier.clip(RoundedCornerShape(7.dp)).background(Am.Accent).clickable { state.applyExpression() }.padding(horizontal = 13.dp, vertical = 9.dp)) {
                        Text("ADD EXPRESSION", color = Am.OnAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
        }
    }
}
