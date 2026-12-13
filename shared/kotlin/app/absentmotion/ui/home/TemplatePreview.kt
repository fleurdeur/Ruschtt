package app.absentmotion.ui.home

import androidx.compose.ui.unit.IntSize
import app.absentmotion.editor.previewComplexityDivisor
import app.absentmotion.engine.PreviewView
import app.absentmotion.model.Scene
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Resolution cap for the template/import preview. The preview is drawn on a
 * SurfaceView that is smaller than the screen and scaled back up by the
 * compositor, so the project itself stays untouched and opens at full quality.
 */
internal fun templatePreviewDivisor(scene: Scene, box: IntSize): Int {
    if (box.width <= 0 || box.height <= 0) return 1
    val width = scene.width.coerceAtLeast(1).toFloat()
    val height = scene.height.coerceAtLeast(1).toFloat()
    val fit = min(box.width / width, box.height / height)
    if (!fit.isFinite() || fit <= 0f) return 1
    // Keep roughly 1.2 megapixels on screen: a 1080x1920 project previews at
    // half resolution, while a small landscape project stays full quality.
    val shownPixels = width * fit * height * fit
    val pixels = ceil(sqrt(shownPixels / 1_200_000f)).toInt().coerceAtLeast(1)
    val cost = previewComplexityDivisor(scene)
    return maxOf(pixels, cost).coerceIn(1, 8)
}

internal data class TemplatePreviewFrame(val scale: Float, val dx: Float, val dy: Float)

/** Fits [scene] inside a [boxWidth] x [boxHeight] viewport at a reduced [divisor]. */
internal fun templatePreviewFrame(scene: Scene, boxWidth: Int, boxHeight: Int, divisor: Int): TemplatePreviewFrame? {
    if (boxWidth <= 0 || boxHeight <= 0) return null
    val width = scene.width.coerceAtLeast(1).toFloat()
    val height = scene.height.coerceAtLeast(1).toFloat()
    val d = divisor.coerceAtLeast(1)
    val fit = min(boxWidth / width, boxHeight / height)
    val quality = 1f / d
    return TemplatePreviewFrame(fit * quality, ((boxWidth - width * fit) / 2f) * quality, ((boxHeight - height * fit) / 2f) * quality)
}

/** Fits [scene] inside [box] while keeping the render buffer at [divisor]. */
internal fun templatePreviewView(scene: Scene, box: IntSize, timeMs: Int, divisor: Int, samples: Int = 1): PreviewView? {
    val frame = templatePreviewFrame(scene, box.width, box.height, divisor) ?: return null
    return PreviewView(timeMs, frame.scale, frame.dx, frame.dy, 0, -1, divisor = samples.coerceAtLeast(1))
}
