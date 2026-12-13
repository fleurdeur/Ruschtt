package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.library.PreviewQuality
import app.absentmotion.ui.editor.panels.ThinSwitch
import app.absentmotion.ui.home.ToolCaption
import app.absentmotion.ui.home.ToolGap
import app.absentmotion.ui.home.ToolNote
import app.absentmotion.ui.home.ToolSegments
import app.absentmotion.ui.theme.Am

/**
 * Samples: one global scale for every effect's maths in the preview (the same
 * divisor the preview already renders at), plus an option to start video
 * exports at that scale. Nothing here is per-effect - no effect is exempt.
 */
@Composable
internal fun SamplesDialog(state: EditorState) {
    if (!state.samplesOpen) return
    val samplesDivisor = state.settings.samplesDivisor
    // Sample presets, including 1/32; separate from Preview Quality output scaling.
    val sampleScales = listOf(
        1 to stringResource(R.string.settings_preview_full),
        2 to stringResource(R.string.settings_preview_half),
        4 to stringResource(R.string.settings_preview_quarter),
        8 to stringResource(R.string.settings_preview_eighth),
        16 to stringResource(R.string.settings_preview_sixteenth),
        32 to stringResource(R.string.samples_thirty_second),
    )
    Dialog(onDismissRequest = { state.samplesOpen = false }) {
        Column(
            Modifier.padding(16.dp).widthIn(min = 300.dp, max = 440.dp).clip(RoundedCornerShape(18.dp))
                .background(Am.Card).verticalScroll(rememberScrollState()),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.samples_title), Modifier.weight(1f), color = Am.HomeInk, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(
                    "÷${samplesDivisor}", Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                )
            }
            ToolCaption(stringResource(R.string.samples_effect))
            ToolSegments(sampleScales.map { it.second }, sampleScales.indexOfFirst { it.first == samplesDivisor }.coerceAtLeast(0), true) {
                state.settings.samplesDivisor = sampleScales[it].first
            }
            ToolNote(stringResource(R.string.samples_note))
            ToolGap(6.dp)
            Row(
                Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 15.dp)
                    .clickable { state.settings.samplesInExport = !state.settings.samplesInExport },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.samples_export), Modifier.weight(1f), color = Am.HomeInk, fontSize = 13.sp)
                ThinSwitch(
                    state.settings.samplesInExport, offTrack = Am.SwitchOff, onTrack = Am.HomeAccent.copy(alpha = 0.5f),
                    onThumb = Am.HomeAccent,
                ) { state.settings.samplesInExport = it }
            }
            ToolNote(stringResource(R.string.samples_export_note))
            ToolGap(10.dp)
            Text(
                stringResource(R.string.samples_done),
                Modifier.align(Alignment.End).clip(RoundedCornerShape(7.dp)).background(Am.Accent)
                    .clickable { state.samplesOpen = false }.padding(horizontal = 14.dp, vertical = 9.dp),
                color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(14.dp))
        }
    }
}

