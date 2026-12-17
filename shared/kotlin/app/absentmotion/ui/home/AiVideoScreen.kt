package app.absentmotion.ui.home

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.ai.AiEnhance
import app.absentmotion.ai.AiMedia
import app.absentmotion.ai.ClipSmooth
import app.absentmotion.ai.DeadFrameRemover
import app.absentmotion.ai.EnhanceMode
import app.absentmotion.ai.EnhanceOptions
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.MotionBlur
import app.absentmotion.export.SmoothLevel
import app.absentmotion.export.Smoothing
import app.absentmotion.export.formatBytes
import app.absentmotion.i18n.AppText
import app.absentmotion.library.AppSettings
import app.absentmotion.media.videoDeclaration
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.platform.LocalContext
import app.absentmotion.tools.Compressed
import app.absentmotion.editor.videoLayer
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class AiVideoMode(
    @StringRes val title: Int,
    @StringRes val about: Int,
    @StringRes val start: Int,
    @StringRes val running: Int,
    val icon: ImageVector,
) {
    Twixtor(R.string.tools_twixor, R.string.tools_twixor_about, R.string.tools_twixor_start, R.string.tools_making_twixor, HomeIcons.FrameRate),
    DeadFrames(R.string.tools_dfr, R.string.tools_dfr_about, R.string.tools_dfr_start, R.string.tools_removing_dead, HomeIcons.Trim),
    GmAnime(R.string.tools_gm_anime, R.string.tools_gm_anime_about, R.string.tools_upscale_start, R.string.tools_upscaling, HomeIcons.Resolution),
    GmSoul(R.string.tools_gm_soul, R.string.tools_gm_soul_about, R.string.tools_upscale_start, R.string.tools_upscaling, HomeIcons.Resolution),
}

@Composable
internal fun AiVideoScreen(mode: AiVideoMode, initial: Uri? = null, onClose: () -> Unit) {
    val context = LocalContext.current
    val work = rememberToolWork()
    val pick = rememberVideoPick(initial) { work.cancel(); work.reset() }
    val picked = pick.picked
    var factor by rememberSaveable { mutableIntStateOf(if (mode == AiVideoMode.Twixtor) 2 else 1) }
    val settings = remember(context) { AppSettings(context.applicationContext) }
    // The last report from the running job. ToolBar's running row only takes a
    // percentage, so the job's own status (dead-frame count, ETA, cooling) is
    // shown on the hint line instead of being thrown away.
    // rememberSaveable would keep a stale "40%" after the sheet is recreated.
    var status by remember(mode) { mutableStateOf("") }
    var cloudUpscale by rememberSaveable { mutableStateOf(false) }
    var serverUrl by rememberSaveable { mutableStateOf(settings.upscaleServerUrl) }
    var serverToken by rememberSaveable { mutableStateOf(settings.upscaleServerToken) }
    var serverStatus by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val upscaleMode = mode == AiVideoMode.GmAnime || mode == AiVideoMode.GmSoul
    val media by produceState<MediaDeclaration?>(null, picked?.uri) {
        value = picked?.let { withContext(Dispatchers.IO) { videoDeclaration(context, it.uri) } }
    }
    val engine = remember(mode) {
        if (mode == AiVideoMode.Twixtor) EngineThread(background = Am.PreviewBg.toArgb(), context = context.applicationContext) else null
    }
    DisposableEffect(engine) { onDispose { engine?.close() } }
    val back = { if (work.running) work.cancel() else onClose() }
    val hint = when {
        picked == null -> stringResource(R.string.tools_ai_pick_first)
        media == null -> stringResource(R.string.compress_unreadable)
        mode == AiVideoMode.Twixtor -> stringResource(R.string.tools_twixor_hint, "${media!!.fps?.roundToInt()?.coerceAtLeast(1) ?: 30}", factor)
        mode == AiVideoMode.DeadFrames -> stringResource(R.string.tools_dfr_hint)
        else -> stringResource(R.string.tools_upscale_hint, (media!!.width * 4).coerceAtLeast(2), (media!!.height * 4).coerceAtLeast(2))
    }
    ToolSheet(stringResource(mode.title), back, bottom = {
        ToolBar(
            work, status.ifBlank { hint }, false,
            (work.step as? ToolStep.Done)?.let { stringResource(R.string.tools_done_facts, formatBytes(it.bytes), "video") }.orEmpty(),
            mode.running, stringResource(mode.start), mode.icon,
            picked != null && media != null,
        ) {
            val found = picked ?: return@ToolBar
            val source = media ?: return@ToolBar
            status = ""
            work.start { progress ->
                // AiProgress is (fraction, optional status text).
                val report: suspend (Float, String) -> Unit = { value, text ->
                    progress(value)
                    if (text.isNotBlank()) status = text
                }
                val output = if (cloudUpscale && upscaleMode) {
                    val url = serverUrl.trim()
                    require(url.isNotBlank()) { context.getString(R.string.tools_upscale_need_server) }
                    // Server-first with automatic local fallback: a down or
                    // unreachable server never blocks the upscale.
                    val cloudFile = runCatching {
                        UpscaleCloud.upscale(context, found.uri, url, serverToken) { value -> progress(value) }
                    }.getOrNull()
                    if (cloudFile != null) AiMedia(cloudFile, source)
                    else runAiVideo(context, mode, engine, found.uri, source, factor, report)
                } else {
                    runAiVideo(context, mode, engine, found.uri, source, factor, report)
                }
                Compressed(output.file, output.declaration.type.ifBlank { "video/mp4" }, true)
            }
        }
    }) {
        ToolGap(8.dp)
        ToolHero(mode.icon, stringResource(mode.title), stringResource(mode.about))
        ToolCaption(stringResource(R.string.tools_ai_pick))
        PickCard(picked, pick.problem != null, !work.running, R.string.tools_ai_pick, pick.problem ?: R.string.compress_unreadable) { pick.launch() }
        if (mode == AiVideoMode.Twixtor) {
            ToolCaption(stringResource(R.string.tools_twixor_frames))
            ToolSegments(listOf("2x", "3x", "4x"), (factor - 2).coerceIn(0, 2), !work.running) { i -> work.change { factor = i + 2 } }
        }
        if (upscaleMode) {
            ToolCaption(stringResource(R.string.tools_upscale_place))
            ToolSegments(
                listOf(stringResource(R.string.tools_upscale_local), stringResource(R.string.tools_upscale_cloud)),
                if (cloudUpscale) 1 else 0, !work.running,
            ) { i -> work.change { cloudUpscale = i == 1 } }
            if (cloudUpscale) {
                ToolCard {
                    ToolFieldRow(stringResource(R.string.tools_upscale_server_url), serverUrl, !work.running) { serverUrl = it; settings.upscaleServerUrl = it }
                    ToolFieldRow(stringResource(R.string.tools_upscale_server_token), serverToken, !work.running) { serverToken = it; settings.upscaleServerToken = it }
                    ToolActionRow(stringResource(R.string.tools_upscale_test_server), !work.running) {
                        serverStatus = context.getString(R.string.tools_upscale_checking_server)
                        scope.launch {
                            serverStatus = runCatching {
                                UpscaleCloud.ping(serverUrl, serverToken)
                            }.getOrElse { context.getString(R.string.tools_upscale_server_unreachable) }
                        }
                    }
                }
                if (serverStatus.isNotBlank()) {
                    ToolGap(6.dp)
                    ToolNote(serverStatus)
                }
            }
        }
        ToolCaption(stringResource(R.string.tools_ai_about))
        ToolNote(when (mode) {
            AiVideoMode.Twixtor -> stringResource(R.string.tools_twixor_note)
            AiVideoMode.DeadFrames -> stringResource(R.string.tools_dfr_note)
            AiVideoMode.GmAnime -> stringResource(R.string.tools_gm_anime_note)
            AiVideoMode.GmSoul -> stringResource(R.string.tools_gm_soul_note)
        })
        val done = work.step as? ToolStep.Done
        if (done != null) ToolResult(done.result, app.absentmotion.export.ExportKind.Video)
        ToolGap(24.dp)
    }
}

private suspend fun runAiVideo(
    context: android.content.Context, mode: AiVideoMode, engine: EngineThread?, uri: Uri, media: MediaDeclaration,
    factor: Int, progress: suspend (Float, String) -> Unit,
): AiMedia = withContext(Dispatchers.IO) {
    // The whole decode/analyse/encode pipeline must stay off the main thread:
    // the dead-frame remover runs MediaCodec frame by frame, so running it on
    // the UI dispatcher freezes the app until the system kills it.
    val fps = (media.fps ?: 30f).roundToInt().coerceAtLeast(1)
    val scene = Scene.create("AI Video", media.width.coerceAtLeast(2), media.height.coerceAtLeast(2), fps, 0xFF000000.toInt())
    val layer = scene.videoLayer(media, 0) ?: error(AppText.get(R.string.compress_unreadable))
    val report: app.absentmotion.ai.AiProgress = progress
    when (mode) {
        AiVideoMode.Twixtor -> {
            val target = (fps * factor).coerceIn(12, 240)
            ClipSmooth.run(context, checkNotNull(engine), layer, media, target,
                Smoothing(FrameInterpolation.Flow, SmoothLevel.High, MotionBlur.Off), report)
        }
        AiVideoMode.DeadFrames -> DeadFrameRemover.run(context, layer, media, report).media
        AiVideoMode.GmAnime -> AiEnhance.run(context, layer, media, EnhanceOptions(mode = EnhanceMode.GmAnime), report)
        AiVideoMode.GmSoul -> AiEnhance.run(context, layer, media, EnhanceOptions(mode = EnhanceMode.GmSoul), report)
    }
}
