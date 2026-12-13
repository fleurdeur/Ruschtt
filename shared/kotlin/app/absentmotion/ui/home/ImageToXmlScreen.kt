package app.absentmotion.ui.home

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.importSvg
import app.absentmotion.tools.ImageVectorizer
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/** Experimental bitmap tracer: flat colours become SVG paths and a project. */
@Composable
internal fun ImageToXmlScreen(store: ProjectStore, onClose: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
    var uri by remember { mutableStateOf<Uri?>(null) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var result by remember { mutableStateOf<ImageVectorizer.Result?>(null) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var colors by rememberSaveable { mutableIntStateOf(32) }
    var tolerance by rememberSaveable { mutableFloatStateOf(1.1f) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri = it }
    LaunchedEffect(uri) {
        val source = uri ?: return@LaunchedEffect
        busy = true; result = null; error = false
        val loaded = withContext(Dispatchers.IO) { load(source, context) }
        bitmap = loaded; error = loaded == null; busy = false
    }
    LaunchedEffect(bitmap, colors, tolerance) {
        val source = bitmap ?: return@LaunchedEffect
        busy = true
        delay(180)
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        result = withContext(Dispatchers.Default) {
            ImageVectorizer.convert(pixels, source.width, source.height, ImageVectorizer.Options(colors, tolerance))
        }
        busy = false
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/svg+xml")) { target ->
        val svg = result?.svg ?: return@rememberLauncherForActivityResult
        if (target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(target)?.use { it.write(svg.toByteArray()) } != null }.getOrDefault(false)
            }
            if (ok) android.widget.Toast.makeText(context, context.getString(R.string.imagetoxml_saved, target.lastPathSegment ?: "SVG"), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    ToolSheet(stringResource(R.string.tools_imagetoxml), onClose) {
        ToolGap(8.dp)
        ToolHero(HomeIcons.Notes, stringResource(R.string.tools_imagetoxml), stringResource(R.string.tools_imagetoxml_about))
        ToolCaption(stringResource(R.string.imagetoxml_pick))
        ToolCard { ToolActionRow(stringResource(R.string.imagetoxml_pick)) { pick.launch("image/*") } }
        ToolNote(stringResource(R.string.imagetoxml_pick_hint))
        bitmap?.let { picture ->
            ToolGap(10.dp)
            Image(picture.asImageBitmap(), null, Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(12.dp)).background(Am.Card), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        }
        if (error) Text(stringResource(R.string.imagetoxml_failed), color = Am.Warning, fontSize = 14.sp, modifier = Modifier.padding(start = 9.dp, top = 12.dp))
        ToolCaption(stringResource(R.string.imagetoxml_colors))
        ToolSegments(listOf("10", "16", "24", "32", "48", "64"), listOf(10, 16, 24, 32, 48, 64).indexOf(colors).coerceAtLeast(0), !busy) { colors = listOf(10, 16, 24, 32, 48, 64)[it] }
        ToolCaption(stringResource(R.string.imagetoxml_detail))
        ToolSegments(listOf("Coarse", "Balanced", "Fine"), listOf(2.2f, 1.1f, 0.55f).indexOf(tolerance).coerceAtLeast(0), !busy) { tolerance = listOf(2.2f, 1.1f, 0.55f)[it] }
        ToolGap(10.dp)
        Text(if (busy) stringResource(R.string.imagetoxml_tracing) else result?.let { stringResource(R.string.imagetoxml_result, it.shapes, it.palette) }.orEmpty(), color = Am.HomeDim, fontSize = 14.sp)
        result?.takeIf { it.shapes > 0 }?.let { traced ->
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ save.launch("image-trace.svg") }) { Text(stringResource(R.string.imagetoxml_save), color = Am.Navy) }
                TextButton({
                    clipboard.setText(AnnotatedString(traced.svg))
                    android.widget.Toast.makeText(context, context.getString(R.string.imagetoxml_copied), android.widget.Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.imagetoxml_copy), color = Am.Navy) }
            }
            TextButton({
                val picture = bitmap ?: return@TextButton
                val host = Scene.create("Image to XML", picture.width, picture.height, 30, 0)
                val imported = runCatching { importSvg(traced.svg, "Vector trace", host, 0, 5000) }.getOrNull()
                val layer = imported?.layer
                if (layer == null) {
                    android.widget.Toast.makeText(context, context.getString(R.string.imagetoxml_no_shapes), android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    // Keep the traced colours as separate, independently
                    // editable layers instead of one opaque vector blob.
                    val built = layer.node
                    val parts = built.children.firstOrNull { it.name == "scene" }?.children
                        ?.filter { it.name == "embedScene" || it.name == "shape" }
                        ?.takeIf { it.isNotEmpty() }
                        ?: listOf(built)
                    var project = host
                    for (part in parts) project = project.add(Layer(part))
                    val id = store.create(project)
                    onOpen(id)
                }
            }) { Text(stringResource(R.string.imagetoxml_project), color = Am.Accent) }
        }
        Spacer(Modifier.height(28.dp))
    }
}

/** Enough detail for phone screenshots and 4K crops without exhausting
 *  low-end devices. 1200px made every import look soft when exported. */
private const val MAX_EDGE = 2048

private fun load(uri: Uri, context: android.content.Context): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_EDGE) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    val longest = max(decoded.width, decoded.height)
    return if (longest <= MAX_EDGE) decoded else {
        val scale = MAX_EDGE.toFloat() / longest
        Bitmap.createScaledBitmap(decoded, max(1, (decoded.width * scale).toInt()), max(1, (decoded.height * scale).toInt()), true).also { decoded.recycle() }
    }
}