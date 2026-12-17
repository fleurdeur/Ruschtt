package app.absentmotion.ui.adaptive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.absentmotion.ui.editor.LocalWide

class AdaptiveSpace(val width: Dp, val height: Dp) {
    val landscape: Boolean get() = width > height
    val wide: Boolean get() = width >= WideFrom
    val columns: Int get() = ((width + Gap) / (ColumnMin + Gap)).toInt().coerceIn(1, 3)
}

val LocalAdaptiveSpace = staticCompositionLocalOf<AdaptiveSpace?> { null }

val WideFrom = 720.dp
private val ColumnMin = 340.dp
private val Gap = 24.dp
private val CardMaxWidth = 1100.dp
private val CardMaxHeight = 800.dp

fun adaptiveWindowSize(width: Dp, height: Dp): DpSize = DpSize(minOf(width, CardMaxWidth), minOf(height, CardMaxHeight))

@Composable
fun AdaptiveWindow(content: @Composable () -> Unit) {
    AdaptiveWindow(CardMaxWidth, CardMaxHeight, content = content)
}

@Composable
internal fun Modifier.scrimTap(onTap: () -> Unit): Modifier {
    val tap by rememberUpdatedState(onTap)
    return pointerInput(Unit) { detectTapGestures(onLongPress = {}) { tap() } }
}

@Composable
fun AdaptiveWindow(maxCardWidth: Dp, maxCardHeight: Dp, heightRatio: Float? = null, corner: Dp = 16.dp, onDismiss: (() -> Unit)? = null, content: @Composable () -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            .then(if (onDismiss != null) Modifier.scrimTap(onDismiss) else Modifier.pointerInput(Unit) { detectTapGestures { } })
            .systemBarsPadding().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val width = minOf(maxWidth, maxCardWidth)
        val height = minOf(maxHeight, maxCardHeight, heightRatio?.let { width * it } ?: maxCardHeight)
        Box(
            Modifier.size(width, height).shadow(24.dp, RoundedCornerShape(corner)).clip(RoundedCornerShape(corner))
                .then(if (onDismiss != null) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier),
        ) {
            CompositionLocalProvider(LocalWide provides false, LocalAdaptiveSpace provides AdaptiveSpace(width, height)) { content() }
        }
    }
}

@Composable
fun AdaptivePanes(
    modifier: Modifier = Modifier,
    sideWeight: Float = 0.42f,
    side: @Composable ColumnScope.() -> Unit,
    main: @Composable ColumnScope.() -> Unit,
) {
    val space = LocalAdaptiveSpace.current
    if (space != null && space.wide) Row(modifier, horizontalArrangement = Arrangement.spacedBy(Gap)) {
        Column(Modifier.weight(1f - sideWeight).fillMaxHeight(), content = main)
        Column(Modifier.weight(sideWeight).fillMaxHeight(), content = side)
    } else Column(modifier) {
        main()
        side()
    }
}

@Composable
fun AdaptiveSections(sections: List<@Composable ColumnScope.() -> Unit>, modifier: Modifier = Modifier) {
    val columns = LocalAdaptiveSpace.current?.columns ?: 1
    if (columns <= 1 || sections.size <= 1) Column(modifier) { sections.forEach { it() } }
    else Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Gap)) {
        val perColumn = (sections.size + columns - 1) / columns
        sections.chunked(perColumn).forEach { part -> Column(Modifier.weight(1f)) { part.forEach { it() } } }
        repeat(columns - (sections.size + perColumn - 1) / perColumn) { Box(Modifier.weight(1f)) }
    }
}

private val LogoBack = Color(0xFF171B20)

@Composable
fun AppLogo(size: Dp, modifier: Modifier = Modifier) {
    if (app.absentmotion.ui.theme.Am.palette.christmas) {
        androidx.compose.foundation.Canvas(modifier.size(size).clip(RoundedCornerShape(size * 0.22f))) {
            val w = this.size.width
            val h = this.size.height
            drawRect(Color(0xFF12271A))
            drawRect(Color(0xFF6B4A2F), androidx.compose.ui.geometry.Offset(w * 0.46f, h * 0.78f), androidx.compose.ui.geometry.Size(w * 0.08f, h * 0.14f))
            fun tier(apexY: Float, halfW: Float, baseY: Float, color: Color) {
                val p = androidx.compose.ui.graphics.Path()
                p.moveTo(w / 2f, apexY)
                p.lineTo(w / 2f + halfW, baseY)
                p.lineTo(w / 2f - halfW, baseY)
                p.close()
                drawPath(p, color)
            }
            tier(h * 0.24f, w * 0.13f, h * 0.52f, Color(0xFF57B06A))
            tier(h * 0.42f, w * 0.19f, h * 0.70f, Color(0xFF3E9B57))
            tier(h * 0.60f, w * 0.25f, h * 0.88f, Color(0xFF2E7D46))
            val star = androidx.compose.ui.graphics.Path()
            val cx = w / 2f
            val cy = h * 0.20f
            val r = w * 0.085f
            for (i in 0 until 8) {
                val ang = -kotlin.math.PI / 2.0 + i * kotlin.math.PI / 4.0
                val rad = if (i % 2 == 0) r else r * 0.42f
                val px = cx + (kotlin.math.cos(ang) * rad).toFloat()
                val py = cy + (kotlin.math.sin(ang) * rad).toFloat()
                if (i == 0) star.moveTo(px, py) else star.lineTo(px, py)
            }
            star.close()
            drawPath(star, Color(0xFFE8C979))
            val dots = listOf(
                Triple(0.42f, 0.48f, Color(0xFFE5735F)), Triple(0.58f, 0.55f, Color(0xFFE8C979)),
                Triple(0.38f, 0.66f, Color(0xFFFFF3D6)), Triple(0.62f, 0.72f, Color(0xFFE5735F)),
                Triple(0.50f, 0.80f, Color(0xFFE8C979)),
            )
            for ((fx, fy, c) in dots) drawCircle(c, w * 0.035f, androidx.compose.ui.geometry.Offset(w * fx, h * fy))
        }
        return
    }
    val accent = app.absentmotion.ui.theme.Am.Accent
    Canvas(modifier.size(size).clip(RoundedCornerShape(size * 0.22f))) {
        drawRect(LogoBack)
        // Same 108-unit geometry as the launcher icon, so the two never drift.
        val u = this.size.minDimension / 108f
        fun path(data: String): Path = PathParser().parsePathString(data).toPath()
        val head = path("M 54 83 C 56.33 83 58.87 83.15 61 82.8 C 63.13 82.45 65.97 81.5 66.8 80.9 C 67.63 80.3 65.1 79.85 66 79.2 C 66.9 78.55 71.3 77.73 72.2 77 C 73.1 76.27 70.67 75.87 71.4 74.8 C 72.13 73.73 75.33 72.9 76.6 70.6 C 77.87 68.3 78.77 65.27 79 61 C 79.23 56.73 78.67 50 78 45 C 77.33 40 76 34.83 75 31 C 74 27.17 73.67 23.92 72 22 C 70.33 20.08 66.92 18.5 65 19.5 C 63.08 20.5 62 25.95 60.5 28 C 59 30.05 57.08 31.27 56 31.8 C 54.92 32.33 54.67 31.2 54 31.2 C 53.33 31.2 53.08 32.33 52 31.8 C 50.92 31.27 49 30.05 47.5 28 C 46 25.95 44.92 20.5 43 19.5 C 41.08 18.5 37.67 20.08 36 22 C 34.33 23.92 34 27.17 33 31 C 32 34.83 30.67 40 30 45 C 29.33 50 28.77 56.73 29 61 C 29.23 65.27 30.13 68.3 31.4 70.6 C 32.67 72.9 35.87 73.73 36.6 74.8 C 37.33 75.87 34.9 76.27 35.8 77 C 36.7 77.73 41.1 78.55 42 79.2 C 42.9 79.85 40.37 80.3 41.2 80.9 C 42.03 81.5 44.87 82.45 47 82.8 C 49.13 83.15 51.67 83 54 83 Z")
        val inner = path("M69.6,23 L65.5,21.1 L63.3,25.7 Z M38.4,23 L42.5,21.1 L44.7,25.7 Z")
        val eyes = path("M37.9,50 C40.5,45.4 46.5,45.4 49.1,50 C46.5,47.7 40.5,47.7 37.9,50 Z M58.9,50 C61.5,45.4 67.5,45.4 70.1,50 C67.5,47.7 61.5,47.7 58.9,50 Z")
        val nose = path("M51.3,60.6 Q54,59.2 56.7,60.6 Q56.2,62.4 54,63 Q51.8,62.4 51.3,60.6 Z")
        val mouth = path("M47.1,65.2 Q50.6,70.6 54,66.1 Q57.4,70.6 60.9,65.2")
        val tag = path("M52.2,76.6 H55.8 A3,3 0 0 1 58.8,79.6 V82.6 A3,3 0 0 1 55.8,85.6 H52.2 A3,3 0 0 1 49.2,82.6 V79.6 A3,3 0 0 1 52.2,76.6 Z")
        val dot = path("M52.4,80.4 A1.6,1.6 0 1 0 55.6,80.4 A1.6,1.6 0 1 0 52.4,80.4 Z")
        scale(u, scaleY = u, pivot = Offset.Zero) {
            drawPath(head, accent)
            drawPath(inner, accent)
            drawPath(eyes, LogoBack)
            drawPath(nose, LogoBack)
            drawPath(mouth, LogoBack, style = Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(tag, LogoBack)
            drawPath(dot, accent)
        }
    }
}

@Composable
fun adaptiveWindowIsWide(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    val width = with(LocalDensity.current) { size.width.toDp() }
    return size.width > size.height && width - 48.dp >= WideFrom
}
