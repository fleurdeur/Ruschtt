package app.absentmotion.ui.adaptive

import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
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
private val LogoInk = Color(0xFFF3EBDD)
private val LogoOrange = Color(0xFFFF5A36)

// The Ruschtt mark: a cut monogram built from one continuous stroke.
private val LogoMark: ImageVector = ImageVector.Builder("SchnittLogo", 108.dp, 108.dp, 108f, 108f).apply {
    addPath(
        addPathNodes("M72,35 H47.5 A9.5,9.5 0 0 0 47.5,54 H60.5 A9.5,9.5 0 0 1 60.5,73 H36"),
        stroke = SolidColor(LogoInk), strokeLineWidth = 10f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    )
    addPath(addPathNodes("M79,25 L29,83"), stroke = SolidColor(LogoBack), strokeLineWidth = 12f, strokeLineCap = StrokeCap.Round)
    addPath(addPathNodes("M78,27 L31,81"), stroke = SolidColor(LogoOrange), strokeLineWidth = 4.5f, strokeLineCap = StrokeCap.Round)
}.build()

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
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).background(LogoBack)) {
        Image(LogoMark, null, Modifier.fillMaxSize())
    }
}

@Composable
fun adaptiveWindowIsWide(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    val width = with(LocalDensity.current) { size.width.toDp() }
    return size.width > size.height && width - 48.dp >= WideFrom
}
