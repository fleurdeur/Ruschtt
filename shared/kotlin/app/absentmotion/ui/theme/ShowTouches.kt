package app.absentmotion.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.absentmotion.globalState
import kotlinx.coroutines.isActive

/**
 * "Show touches" (Aurea-style): a white dot with a thin black outer ring
 * follows each finger, then fades and expands over 280 ms after release.
 * Touches are fed from `MainActivity.dispatchTouchEvent`, so the overlay
 * never consumes input and costs nothing while disabled.
 */
object SchnittTouches {
    class Touch(val pointerId: Int) {
        var x by mutableFloatStateOf(0f)
        var y by mutableFloatStateOf(0f)
        var released by mutableStateOf(false)
        var releasedAtNanos by mutableLongStateOf(0L)
    }

    val touches = mutableStateListOf<Touch>()

    /** Frame clock for release fades, stamped by the overlay's frame loop. */
    var frameNanos by globalState { mutableLongStateOf(0L) }

    fun down(pointerId: Int, x: Float, y: Float) {
        touches.removeAll { it.pointerId == pointerId }
        touches.add(Touch(pointerId).apply { this.x = x; this.y = y })
    }

    fun move(pointerId: Int, x: Float, y: Float) {
        touches.firstOrNull { it.pointerId == pointerId }?.let { it.x = x; it.y = y }
    }

    fun up(pointerId: Int) {
        val touch = touches.firstOrNull { it.pointerId == pointerId } ?: return
        if (!touch.released) {
            touch.released = true
            // withFrameNanos stamps share the uptime clock; fall back before the
            // overlay's first frame so a release is never stuck unstamped.
            touch.releasedAtNanos = frameNanos.takeIf { it != 0L } ?: System.nanoTime()
        }
    }

    fun clear() {
        touches.clear()
    }

    fun prune(nowNanos: Long) {
        touches.removeAll { it.released && it.releasedAtNanos != 0L && nowNanos - it.releasedAtNanos > 280_000_000L }
    }
}

private const val TOUCH_FADE_NANOS = 280_000_000L

@Composable
fun SchnittTouchesOverlay() {
    // The frame loop runs only while a touch is down or fading out. Running
    // it unconditionally stamped frameNanos every frame, and reading that
    // stamp in composition recomposed this overlay (and redrew the window)
    // at full frame rate forever — every screen lagged with the setting on.
    LaunchedEffect(SchnittTouches.touches.isNotEmpty()) {
        if (SchnittTouches.touches.isEmpty()) return@LaunchedEffect
        while (isActive) {
            withFrameNanosCompat { now -> SchnittTouches.frameNanos = now }
            SchnittTouches.prune(SchnittTouches.frameNanos)
        }
    }
    val radiusBase = 22.dp
    val ring = 2.dp
    Canvas(Modifier.fillMaxSize()) {
        // Read in draw phase so clock ticks invalidate only this Canvas.
        val now = SchnittTouches.frameNanos
        val basePx = radiusBase.toPx()
        val ringPx = ring.toPx()
        for (touch in SchnittTouches.touches) {
            val progress = if (!touch.released || touch.releasedAtNanos == 0L) 0f
            else ((now - touch.releasedAtNanos).toFloat() / TOUCH_FADE_NANOS).coerceIn(0f, 1f)
            val alphaScale = 1f - progress
            if (alphaScale <= 0f) continue
            val radius = basePx * (1f + 0.35f * progress)
            val center = Offset(touch.x, touch.y)
            drawCircle(Color.White.copy(alpha = 0.30f * alphaScale), radius, center)
            drawCircle(Color.Black.copy(alpha = 0.35f * alphaScale), radius + ringPx, center, style = Stroke(ringPx))
            drawCircle(Color.White.copy(alpha = 0.90f * alphaScale), radius, center, style = Stroke(ringPx))
        }
    }
}

/** Small wrapper so the frame loop reads naturally at the call site. */
private suspend fun withFrameNanosCompat(block: (Long) -> Unit) {
    androidx.compose.runtime.withFrameNanos { block(it) }
}
