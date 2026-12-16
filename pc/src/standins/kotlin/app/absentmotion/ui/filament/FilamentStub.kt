package app.absentmotion.ui.filament

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import app.absentmotion.engine.EngineThread
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Desktop model preview: renders the layer on its own through the engine
 * (the Android Filament GL view has no desktop equivalent) and shows the
 * still. Falls back to an empty box when the model cannot render.
 */
@Composable
internal fun FilamentModelPreview(layer: Layer, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, layer.id) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val engine = EngineThread(0xFF000000.toInt(), context)
                try {
                    val centered = layer.withTransform("location", 540f, 540f, 0f)
                    val scene = Scene.create("", 1080, 1080, 30, 0xFF000000.toInt()).add(centered)
                    val mid = (layer.startTime + layer.endTime) / 2
                    val out = File(context.cacheDir, "filament-preview.png")
                    if (engine.stillPng(scene, mid, 512, 512, out)) {
                        BitmapFactory.decodeFile(out.path)?.asImageBitmap()
                    } else {
                        null
                    }
                } finally {
                    engine.close()
                }
            }.getOrNull()
        }
    }
    val bmp = image
    if (bmp != null) {
        Image(bmp, null, modifier, contentScale = ContentScale.Fit)
    } else {
        Box(modifier)
    }
}
