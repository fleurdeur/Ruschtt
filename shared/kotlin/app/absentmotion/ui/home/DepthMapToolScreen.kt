package app.absentmotion.ui.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.ai.DepthAnything
import app.absentmotion.ai.MatteEncoder
import app.absentmotion.ai.aiFile
import app.absentmotion.ai.aiMedia
import app.absentmotion.ai.argb
import app.absentmotion.ai.matteSize
import app.absentmotion.ai.matteStamps
import app.absentmotion.media.decodePicture
import app.absentmotion.editor.imageLayer
import app.absentmotion.editor.videoLayer
import app.absentmotion.export.ExportKind
import app.absentmotion.export.formatBytes
import app.absentmotion.library.ProjectInfo
import app.absentmotion.library.ProjectStore
import app.absentmotion.media.FrameReader
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Toast
import app.absentmotion.platform.rememberMediaPicker
import app.absentmotion.tools.Compressed
import app.absentmotion.tools.PickedMedia
import app.absentmotion.tools.readPicked
import app.absentmotion.tools.saveToGallery
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private class DepthResult(val file: File, val video: Boolean, val width: Int, val height: Int, val frames: Int)

/**
 * Home tool: depth maps from a picture or a video with the Depth Anything V2
 * checkpoints. Models are downloaded on request; output can be saved or added
 * to any project.
 */
@Composable
internal fun DepthMapToolScreen(store: ProjectStore, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<PickedMedia?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(DepthAnything.Default) }
    var installedTick by remember { mutableIntStateOf(0) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var asking by remember { mutableStateOf<DepthAnything.Model?>(null) }
    var working by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<DepthResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var pickingProject by remember { mutableStateOf(false) }
    var projects by remember { mutableStateOf<List<ProjectInfo>>(emptyList()) }
    // The ONNX session can be gigabytes: free it when the tool closes.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { DepthAnything.close() } }
    val picker = rememberMediaPicker { uri ->
        if (uri != null) scope.launch {
            val media = withContext(Dispatchers.IO) { readPicked(context, uri) }
                ?.takeIf { it.source.width > 0 && it.source.height > 0 }
            picked = media
            unreadable = media == null
            result = null
            error = null
        }
    }
    fun download(m: DepthAnything.Model) {
        if (downloading) return
        val free = context.filesDir.usableSpace
        if (free < m.bytes + 200L * 1024 * 1024) {
            error = context.getString(R.string.ai_not_enough_storage, formatBytes(m.bytes))
            return
        }
        downloading = true
        downloadProgress = 0f
        error = null
        scope.launch {
            try {
                DepthAnything.download(context, m) { downloadProgress = it }
                model = m
                installedTick++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                downloading = false
            }
        }
    }
    fun generate() {
        val media = picked ?: return
        working = true
        progress = 0f
        result = null
        error = null
        job = scope.launch {
            try {
                result = if (media.source.video) depthVideo(context, media, model) { progress = it }
                else depthImage(context, media, model) { progress = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                error = context.getString(R.string.tools_too_big)
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                working = false
            }
        }
    }
    fun importTo(id: String) {
        val r = result ?: return
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val scene = store.load(id) ?: error("the project could not be opened")
                    val media = aiMedia(
                        context, r.file, if (r.video) "video/mp4" else "image/png",
                        mapOf("width" to "${r.width}", "height" to "${r.height}") +
                            if (r.video) mapOf("duration" to "${r.frames * 1000 / 24}", "fps" to "24") else emptyMap(),
                    )
                    val layer = if (r.video) scene.videoLayer(media.declaration, 0) else scene.imageLayer(media.declaration, 0, 5)
                    if (layer == null) error("the depth map could not be added")
                    store.save(id, scene.add(layer, listOf(media.declaration)))
                }
                Toast.makeText(context, context.getString(R.string.depth_map_done), Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
        }
    }
    LaunchedEffect(pickingProject) { if (pickingProject) projects = withContext(Dispatchers.IO) { store.list() } }
    val installed = remember(model, installedTick) { DepthAnything.installed(context, model) }
    ToolSheet(stringResource(R.string.depth_map), onClose, bottom = {
        Column(Modifier.fillMaxWidth().background(Am.Card).padding(16.dp)) {
            if (working) {
                LinearProgressIndicator(
                    progress = { progress }, Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = Am.Accent, trackColor = Am.Navy.copy(alpha = 0.12f),
                )
                Spacer(Modifier.height(10.dp))
                BigButton(stringResource(R.string.cancel), Modifier.fillMaxWidth(), primary = false) { job?.cancel() }
            } else if (result != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigButton(stringResource(R.string.tools_save), Modifier.weight(1f), HomeIcons.Download, enabled = !saving) {
                        val r = result ?: return@BigButton
                        saving = true
                        scope.launch {
                            try {
                                val where = saveToGallery(context, Compressed(r.file, if (r.video) "video/mp4" else "image/png", r.video, r.frames))
                                Toast.makeText(context, context.getString(R.string.compress_saved_to, where), Toast.LENGTH_SHORT).show()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: e.javaClass.simpleName
                            } finally {
                                saving = false
                            }
                        }
                    }
                    BigButton(stringResource(R.string.tools_add_to_project), Modifier.weight(1f), HomeIcons.Plus, primary = false) { pickingProject = true }
                }
            } else {
                BigButton(
                    stringResource(R.string.depth_generate), Modifier.fillMaxWidth(), HomeIcons.Resolution,
                    enabled = picked != null && installed && !downloading, onClick = ::generate,
                )
            }
            error?.let { Text(it, Modifier.padding(top = 8.dp), color = Am.Accent, fontSize = 13.sp) }
        }
    }) {
        ToolGap(8.dp)
        ToolHero(HomeIcons.Resolution, stringResource(R.string.depth_map), stringResource(R.string.depth_tool_about))
        ToolCaption(stringResource(R.string.tools_choose_video))
        PickCard(picked, unreadable, !working && !downloading, R.string.compress_pick) { picker.launch() }
        ToolCaption(stringResource(R.string.depth_download))
        ToolCard {
            for (m in DepthAnything.Model.entries) {
                val have = remember(m, installedTick) { DepthAnything.installed(context, m) }
                val speed = when (m) {
                    DepthAnything.Model.Small -> "Fast"
                    DepthAnything.Model.Base -> "Balanced"
                    DepthAnything.Model.Large -> "Best detail"
                }
                ToolRadioRow(
                    "Depth Anything V2 ${m.name}",
                    "${formatBytes(m.bytes)} · $speed" + if (have) " · Installed" else "",
                    selected = model == m, enabled = !working && !downloading,
                ) { if (have) { model = m; result = null } else asking = m }
            }
        }
        if (downloading) {
            ToolGap(6.dp)
            ToolNote("${stringResource(R.string.depth_downloading)} ${(downloadProgress * 100).roundToInt()}%")
        }
        result?.let { r ->
            ToolGap(6.dp)
            ToolResult(Compressed(r.file, if (r.video) "video/mp4" else "image/png", r.video, r.frames), if (r.video) ExportKind.Video else ExportKind.FrameAs)
        }
        ToolGap(24.dp)
    }
    asking?.let { m ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(R.string.depth_download), color = Am.Navy) },
            text = { Text("Depth Anything V2 ${m.name} · ${formatBytes(m.bytes)}", color = Am.Navy) },
            confirmButton = { DialogPill(stringResource(R.string.update_download)) { asking = null; download(m) } },
            dismissButton = { DialogPill(stringResource(R.string.home_back), primary = false) { asking = null } },
            containerColor = Am.Card,
        )
    }
    if (pickingProject) Dialog(onDismissRequest = { pickingProject = false }) {
        Column(
            Modifier.padding(14.dp).widthIn(max = 470.dp).clip(RoundedCornerShape(18.dp)).background(Am.Card)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                stringResource(R.string.tools_add_to_project), Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                color = Am.Navy, fontSize = 17.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            )
            if (projects.isEmpty()) Text(
                stringResource(R.string.home_empty_projects), Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                color = Am.HomeDim, fontSize = 14.sp,
            )
            for (p in projects) ToolActionRow(p.title.ifBlank { p.id }) { pickingProject = false; importTo(p.id) }
            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun sampleStamps(stamps: List<Long>, seconds: Double): List<Long> {
    if (stamps.size < 2) return stamps
    val target = when {
        seconds <= 20.0 -> 24
        seconds <= 60.0 -> 18
        seconds <= 180.0 -> 15
        else -> 12
    }
    val gap = 1_000_000L / target
    val out = ArrayList<Long>()
    var previous = Long.MIN_VALUE / 2
    for (stamp in stamps) if (stamp - previous >= gap) { out += stamp; previous = stamp }
    if (out.lastOrNull() != stamps.last()) out += stamps.last()
    return out
}

private suspend fun depthImage(context: Context, picked: PickedMedia, model: DepthAnything.Model, progress: (Float) -> Unit): DepthResult =
    withContext(Dispatchers.IO) {
        val bitmap = decodePicture(context.contentResolver, picked.uri, 1024)
            ?: error(context.getString(R.string.compress_unreadable))
        val turned = if (picked.rotation % 360 != 0) {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(picked.rotation.toFloat()) }, true)
                .also { if (it !== bitmap) bitmap.recycle() }
        } else bitmap
        try {
            val width = turned.width
            val height = turned.height
            progress(0.1f)
            val depth = DepthAnything.depthGray(context, turned, width, height, model)
            progress(0.95f)
            val file = aiFile(context, "png")
            val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val pixels = IntArray(width * height) { i ->
                    val gray = depth[i].toInt() and 0xFF
                    (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                }
                picture.setPixels(pixels, 0, width, 0, 0, width, height)
                file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                picture.recycle()
            }
            progress(1f)
            DepthResult(file, video = false, width, height, frames = 1)
        } finally {
            turned.recycle()
        }
    }

private suspend fun depthVideo(context: Context, picked: PickedMedia, model: DepthAnything.Model, progress: (Float) -> Unit): DepthResult =
    withContext(Dispatchers.IO) {
        val source = picked.source
        val seconds = source.durationUs / 1_000_000.0
        val (width, height) = matteSize(source.width, source.height, 518)
        val file = aiFile(context, "mp4")
        val fps = (source.fps.takeIf { it > 0f } ?: 30f).roundToInt().coerceIn(1, 60)
        var actual = width to height
        var written = 0
        try {
            FrameReader(context, picked.uri.toString()).use { reader ->
                val all = matteStamps(reader.timestamps, 0, (source.durationUs / 1000).toInt())
                val wanted = sampleStamps(all, seconds)
                check(wanted.isNotEmpty()) { context.getString(R.string.ai_no_video_frames) }
                MatteEncoder.open(file, width, height, fps).use { encoder ->
                    actual = encoder.width to encoder.height
                    for (batch in wanted.chunked(4)) {
                        val frames = ArrayList<Pair<Long, Bitmap>>(batch.size)
                        try {
                            reader.read(batch) { pts, yuv ->
                                val pixels = yuv.argb(encoder.width, encoder.height, reader.colorStandard, reader.fullRange)
                                frames += pts to Bitmap.createBitmap(pixels, encoder.width, encoder.height, Bitmap.Config.ARGB_8888)
                            }
                            for ((pts, bitmap) in frames) {
                                val depth = DepthAnything.depthGray(context, bitmap, encoder.width, encoder.height, model)
                                encoder.write(pts, depth)
                                written++
                                progress(0.05f + 0.93f * written / wanted.size)
                            }
                        } finally {
                            frames.forEach { it.second.recycle() }
                        }
                    }
                    encoder.finish()
                }
            }
            progress(1f)
            DepthResult(file, video = true, actual.first, actual.second, written)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }
