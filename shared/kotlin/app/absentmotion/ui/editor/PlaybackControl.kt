package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.PreviewCache
import app.absentmotion.editor.isPlainGroup
import app.absentmotion.library.PreviewQuality
import app.absentmotion.ui.theme.Am

@Composable
internal fun PlaybackControl(state: EditorState, modifier: Modifier = Modifier, desktop: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    val settings = state.settings
    val context = LocalContext.current
    val scope = LocalEditorScope.current
    val active = state.playing || state.countInRemaining > 0
    val secondary = if (desktop) Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type == PointerEventType.Press && (event.buttons.isSecondaryPressed || mac && event.keyboardModifiers.isCtrlPressed)) {
                    open = true
                    event.changes.forEach { it.consume() }
                }
            }
        }
    } else Modifier
    Box(modifier.then(secondary)) {
        BarButton(
            if (active) ChromeIcons.Pause else if (settings.loopingPlay) ChromeIcons.PlayRepeat else ChromeIcons.Play,
            stringResource(if (active) R.string.play_pause else R.string.play_play), Modifier.fillMaxSize(),
            onLongClick = { open = true },
        ) { state.togglePlayback() }
        if (settings.countIn != 0 || settings.playbackSpeed != 4) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(6.dp).background(Am.Accent, CircleShape))
        val colors = MenuDefaults.itemColors(textColor = Am.OnDark)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Am.Field) {
            PrerenderSection(state, context, close = { open = false }, renderAll = {
                state.playing = false
                // Pre-export warms the real export pipeline; it must not reuse
                // the pre-render path (which caches preview-quality frames).
                app.absentmotion.export.PreExport.start(state, scope)
                open = false
            }) { grouped ->
                state.playing = false
                var entered = true
                if (grouped && !state.inGroup) {
                    val id = state.selectedId
                    val before = state.groupPath.size
                    if (id != null && state.scene.layer(id)?.isPlainGroup == true) state.enterGroup(id)
                    entered = state.groupPath.size > before
                }
                if (entered) {
                    PreviewCache.render(state, context, scope)
                } else {
                    // enterGroup refuses locked / master-instance / matted
                    // groups. Previously nothing happened and the root scene
                    // was cached while the UI said "grouped".
                    android.widget.Toast.makeText(context, context.getString(R.string.prerender_group_cant_enter), android.widget.Toast.LENGTH_LONG).show()
                }
                open = false
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.play_count_in), color = Am.OnDarkDim, fontSize = 12.sp) }, onClick = {}, enabled = false)
            listOf(0 to R.string.play_count_off, 1 to R.string.play_count_one, 2 to R.string.play_count_two, 3 to R.string.play_count_three).forEach { (value, label) ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, trailingIcon = { if (settings.countIn == value) Text("✓", color = Am.Accent) }, colors = colors, onClick = { settings.countIn = value; open = false })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.a11y_speed), color = Am.OnDarkDim, fontSize = 12.sp) }, onClick = {}, enabled = false)
            listOf(1 to R.string.play_speed_quarter, 2 to R.string.play_speed_half, 4 to R.string.play_speed_normal).forEach { (value, label) ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, trailingIcon = { if (settings.playbackSpeed == value) Text("✓", color = Am.Accent) }, colors = colors, onClick = { settings.playbackSpeed = value; open = false })
            }
            if (!desktop) DropdownMenuItem(text = { Text(stringResource(R.string.desk_loop)) }, trailingIcon = { if (settings.loopingPlay) Text("✓", color = Am.Accent) }, colors = colors, onClick = { settings.loopingPlay = !settings.loopingPlay; open = false })
            if (desktop && app.absentmotion.ui.adaptive.deskLayout) ShortcutItems(app.absentmotion.desk.Shortcut.PlayPause, divider = true) { open = false }
        }
    }
}

@Composable
private fun PrerenderSection(state: EditorState, context: android.content.Context, close: () -> Unit, renderAll: () -> Unit, render: (Boolean) -> Unit) {
    val grouped = state.inGroup || state.selected?.isPlainGroup == true
    val rendering = PreviewCache.phase == PreviewCache.Phase.Rendering
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.prerender_hold_title), Modifier.weight(1f), color = Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.action_close), Modifier.clickable(onClick = close).padding(horizontal = 6.dp, vertical = 2.dp), color = Am.OnDarkDim, fontSize = 11.sp)
    }
    Text(
        stringResource(if (grouped) R.string.prerender_hold_grouped_hint else R.string.prerender_hold_active),
        Modifier.padding(horizontal = 12.dp), color = Am.OnDarkDim, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 2,
    )
    Spacer(Modifier.height(7.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        PreviewQuality.entries.forEach { quality ->
            val active = state.settings.previewQuality == quality
            Box(
                Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(14.dp)).background(if (active) Am.Accent else Am.Well)
                    .clickable { state.settings.previewQuality = quality }.padding(horizontal = 2.dp),
                Alignment.Center,
            ) {
                Text(
                    stringResource(quality.label), color = if (active) Am.OnAccent else Am.OnDark, fontSize = 9.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
                )
            }
        }
        val adaptive = state.settings.adaptivePreview
        Box(
            Modifier.height(28.dp).clip(RoundedCornerShape(14.dp)).background(if (adaptive) Am.Accent else Am.Well)
                .clickable { state.settings.adaptivePreview = !adaptive }.padding(horizontal = 8.dp),
            Alignment.Center,
        ) { Text("Adaptive", color = if (adaptive) Am.OnAccent else Am.OnDark, fontSize = 9.sp, fontWeight = FontWeight.Bold) }
        val loop = state.settings.loopingPlay
        Box(
            Modifier.height(28.dp).clip(RoundedCornerShape(14.dp)).background(if (loop) Am.Accent else Am.Well)
                .clickable { state.settings.loopingPlay = !loop }.padding(horizontal = 8.dp),
            Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(ChromeIcons.PlayRepeat, null, Modifier.size(13.dp), tint = if (loop) Am.OnAccent else Am.OnDark)
                Spacer(Modifier.width(3.dp))
                Text(stringResource(R.string.element_retime_loop), color = if (loop) Am.OnAccent else Am.OnDark, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    Spacer(Modifier.height(7.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(18.dp)).background(Am.Accent)
                .clickable { if (rendering) PreviewCache.cancel() else render(grouped) },
            Alignment.Center,
        ) {
            Text(
                if (rendering) "${(PreviewCache.progress * 100).toInt()}% - ${context.getString(R.string.preview_cache_cancel_render)}"
                else if (grouped) stringResource(R.string.prerender_hold_grouped) else stringResource(R.string.prerender),
                color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            )
        }
        val preExporting = app.absentmotion.export.PreExport.running
        Box(
            Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(18.dp)).background(if (rendering || preExporting) Am.Well else Am.Accent)
                .clickable(enabled = !rendering) { if (preExporting) app.absentmotion.export.PreExport.cancel() else renderAll() },
            Alignment.Center,
        ) {
            Text(
                if (preExporting) "${(app.absentmotion.export.PreExport.progress * 100).toInt()}% - ${context.getString(R.string.preview_cache_cancel_render)}"
                else stringResource(R.string.preexport),
                color = if (rendering) Am.OnDarkDim else Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            )
        }
    }
    Text(
        stringResource(R.string.preexport_hint),
        Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = Am.OnDarkDim, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 2,
    )
    Spacer(Modifier.height(6.dp))
}