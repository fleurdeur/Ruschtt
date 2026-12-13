package app.absentmotion.ui.editor

import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.PathData
import androidx.compose.ui.unit.dp

/** Cubic-approximation circle outline inside a [PathBuilder] (clockwise). */
private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    val k = r * 0.5523f
    moveTo(cx, cy - r)
    curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy)
    curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r)
    curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy)
    curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r)
    close()
}

/** Counter-clockwise circle (punches a hole under NonZero fill). */
private fun PathBuilder.circleReversed(cx: Float, cy: Float, r: Float) {
    val k = r * 0.5523f
    moveTo(cx, cy - r)
    curveTo(cx - k, cy - r, cx - r, cy - k, cx - r, cy)
    curveTo(cx - r, cy + k, cx - k, cy + r, cx, cy + r)
    curveTo(cx + k, cy + r, cx + r, cy + k, cx + r, cy)
    curveTo(cx + r, cy - k, cx + k, cy - r, cx, cy - r)
    close()
}

private fun PathBuilder.rect(x: Float, y: Float, w: Float, h: Float) {
    moveTo(x, y)
    lineTo(x + w, y)
    lineTo(x + w, y + h)
    lineTo(x, y + h)
    close()
}

/** Counter-clockwise rect (punches a hole under NonZero fill). */
private fun PathBuilder.rectReversed(x: Float, y: Float, w: Float, h: Float) {
    moveTo(x, y)
    lineTo(x, y + h)
    lineTo(x + w, y + h)
    lineTo(x + w, y)
    close()
}

/** Closed polygon from x/y pairs: poly(x0,y0, x1,y1, ...). */
private fun PathBuilder.poly(vararg pts: Float) {
    require(pts.size >= 6 && pts.size % 2 == 0)
    moveTo(pts[0], pts[1])
    var i = 2
    while (i < pts.size) {
        lineTo(pts[i], pts[i + 1])
        i += 2
    }
    close()
}

/** Four-point sparkle/star centred at (cx,cy) with outer radius [r]. */
private fun PathBuilder.star4(cx: Float, cy: Float, r: Float) {
    val k = r * 0.28f
    poly(
        cx, cy - r, cx + k, cy - k, cx + r, cy, cx + k, cy + k,
        cx, cy + r, cx - k, cy + k, cx - r, cy, cx - k, cy - k,
    )
}

/**
 * Page/tool glyphs for the landscape Resolve-style editor layout, drawn in
 * the Material icon language (filled, 24dp viewport) to match the bundled
 * Material icons. Play/Pause/Search/Settings come from material-icons-core;
 * these fill the gaps (pages, mixer, scopes, media bin).
 */
internal val IconLayers: ImageVector by lazy {
    ImageVector.Builder("Layers", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(11.99f, 18.54f)
            lineTo(4.62f, 12.81f)
            lineTo(3f, 14.07f)
            lineTo(12f, 21.07f)
            lineTo(21f, 14.07f)
            lineTo(19.37f, 12.8f)
            lineTo(11.99f, 18.54f)
            close()
            moveTo(12f, 16f)
            lineTo(19.36f, 10.27f)
            lineTo(21f, 9f)
            lineTo(12f, 2f)
            lineTo(3f, 9f)
            lineTo(4.63f, 10.27f)
            lineTo(12f, 16f)
            close()
        },
    ).build()
}

internal val IconColorDrop: ImageVector by lazy {
    ImageVector.Builder("ColorDrop", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(12f, 2f)
            curveTo(12f, 2f, 6f, 9.5f, 6f, 14f)
            curveTo(6f, 17.87f, 8.69f, 21f, 12f, 21f)
            curveTo(15.31f, 21f, 18f, 17.87f, 18f, 14f)
            curveTo(18f, 9.5f, 12f, 2f, 12f, 2f)
            close()
        },
    ).build()
}

internal val IconAudioWave: ImageVector by lazy {
    ImageVector.Builder("AudioWave", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 10f); lineTo(5f, 10f); lineTo(5f, 14f); lineTo(3f, 14f); close()
            moveTo(7f, 6f); lineTo(9f, 6f); lineTo(9f, 18f); lineTo(7f, 18f); close()
            moveTo(11f, 9f); lineTo(13f, 9f); lineTo(13f, 15f); lineTo(11f, 15f); close()
            moveTo(15f, 4f); lineTo(17f, 4f); lineTo(17f, 20f); lineTo(15f, 20f); close()
            moveTo(19f, 8f); lineTo(21f, 8f); lineTo(21f, 16f); lineTo(19f, 16f); close()
        },
    ).build()
}

internal val IconMediaGrid: ImageVector by lazy {
    ImageVector.Builder("MediaGrid", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 3f); lineTo(10f, 3f); lineTo(10f, 10f); lineTo(3f, 10f); close()
            moveTo(14f, 3f); lineTo(21f, 3f); lineTo(21f, 10f); lineTo(14f, 10f); close()
            moveTo(3f, 14f); lineTo(10f, 14f); lineTo(10f, 21f); lineTo(3f, 21f); close()
            moveTo(14f, 14f); lineTo(21f, 14f); lineTo(21f, 21f); lineTo(14f, 21f); close()
        },
    ).build()
}

internal val IconMatch: ImageVector by lazy {
    ImageVector.Builder("Match", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(7f, 12f, 4f)
            circleReversed(7f, 12f, 1.8f)
            moveTo(12f, 10f); lineTo(19f, 10f); lineTo(19f, 14f); lineTo(12f, 14f); close()
            moveTo(17f, 7f); lineTo(20f, 11f); lineTo(14f, 11f); close()
            moveTo(17f, 17f); lineTo(20f, 13f); lineTo(14f, 13f); close()
        },
    ).build()
}

internal val IconMaskWindow: ImageVector by lazy {
    ImageVector.Builder("MaskWindow", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 6f, 2.4f); rect(3f, 4f, 2.4f, 6f)
            rect(15f, 4f, 6f, 2.4f); rect(18.6f, 4f, 2.4f, 6f)
            rect(3f, 17.6f, 6f, 2.4f); rect(3f, 14f, 2.4f, 6f)
            rect(15f, 17.6f, 6f, 2.4f); rect(18.6f, 14f, 2.4f, 6f)
            circle(12f, 12f, 3.2f)
        },
    ).build()
}

internal val IconDockRight: ImageVector by lazy {
    ImageVector.Builder("DockRight", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 11f, 16f)
            rect(16f, 4f, 5f, 16f)
        },
    ).build()
}

internal val IconDockBottom: ImageVector by lazy {
    ImageVector.Builder("DockBottom", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 18f, 11f)
            rect(3f, 17f, 18f, 4f)
        },
    ).build()
}

internal val IconMixer: ImageVector by lazy {
    ImageVector.Builder("Mixer", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            // three fader rows, each split around its knob
            moveTo(3f, 6f); lineTo(10f, 6f); lineTo(10f, 8f); lineTo(3f, 8f); close()
            moveTo(14f, 6f); lineTo(21f, 6f); lineTo(21f, 8f); lineTo(14f, 8f); close()
            moveTo(10f, 4.5f); lineTo(14f, 4.5f); lineTo(14f, 9.5f); lineTo(10f, 9.5f); close()
            moveTo(3f, 11f); lineTo(16f, 11f); lineTo(16f, 13f); lineTo(3f, 13f); close()
            moveTo(20f, 11f); lineTo(21f, 11f); lineTo(21f, 13f); lineTo(20f, 13f); close()
            moveTo(16f, 9.5f); lineTo(20f, 9.5f); lineTo(20f, 14.5f); lineTo(16f, 14.5f); close()
            moveTo(3f, 16f); lineTo(6f, 16f); lineTo(6f, 18f); lineTo(3f, 18f); close()
            moveTo(10f, 16f); lineTo(21f, 16f); lineTo(21f, 18f); lineTo(10f, 18f); close()
            moveTo(6f, 14.5f); lineTo(10f, 14.5f); lineTo(10f, 19.5f); lineTo(6f, 19.5f); close()
        },
    ).build()
}

internal val IconScopes: ImageVector by lazy {
    ImageVector.Builder("Scopes", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            // Outer ring clockwise, inner ring counter-clockwise (donut),
            // plus a filled center dot. Circles are cubic approximations.
            moveTo(12f, 2.5f)
            curveTo(17.25f, 2.5f, 21.5f, 6.75f, 21.5f, 12f)
            curveTo(21.5f, 17.25f, 17.25f, 21.5f, 12f, 21.5f)
            curveTo(6.75f, 21.5f, 2.5f, 17.25f, 2.5f, 12f)
            curveTo(2.5f, 6.75f, 6.75f, 2.5f, 12f, 2.5f)
            close()
            moveTo(12f, 8f)
            curveTo(9.79f, 8f, 8f, 9.79f, 8f, 12f)
            curveTo(8f, 14.21f, 9.79f, 16f, 12f, 16f)
            curveTo(14.21f, 16f, 16f, 14.21f, 16f, 12f)
            curveTo(16f, 9.79f, 14.21f, 8f, 12f, 8f)
            close()
            moveTo(12f, 10.5f)
            curveTo(12.83f, 10.5f, 13.5f, 11.17f, 13.5f, 12f)
            curveTo(13.5f, 12.83f, 12.83f, 13.5f, 12f, 13.5f)
            curveTo(11.17f, 13.5f, 10.5f, 12.83f, 10.5f, 12f)
            curveTo(10.5f, 11.17f, 11.17f, 10.5f, 12f, 10.5f)
            close()
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconWheel: ImageVector by lazy {
    ImageVector.Builder("Wheel", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 9.5f)
            circleReversed(12f, 12f, 5.5f)
            circle(12f, 12f, 2f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconCurve: ImageVector by lazy {
    ImageVector.Builder("Curve", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            // bezier band
            moveTo(3f, 19f)
            curveTo(8f, 19f, 9f, 6f, 14f, 6f)
            curveTo(17f, 6f, 18f, 10f, 21f, 10f)
            lineTo(21f, 12.5f)
            curveTo(17.5f, 12.5f, 16.5f, 8.5f, 14f, 8.5f)
            curveTo(10f, 8.5f, 9.5f, 21f, 3f, 21f)
            close()
            circle(3.5f, 20f, 1.6f)
            circle(14f, 7f, 1.6f)
            circle(20.5f, 11f, 1.6f)
        },
    ).build()
}

internal val IconQualifier: ImageVector by lazy {
    ImageVector.Builder("Qualifier", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 8.5f)
            circleReversed(12f, 12f, 4.5f)
            circle(12f, 12f, 1.5f)
            // crosshair ticks
            rect(11.2f, 1f, 1.6f, 3f)
            rect(11.2f, 20f, 1.6f, 3f)
            rect(1f, 11.2f, 3f, 1.6f)
            rect(20f, 11.2f, 3f, 1.6f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconWarp: ImageVector by lazy {
    ImageVector.Builder("Warp", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(4.5f, 5f, 1.7f)
            circle(12f, 4f, 1.7f)
            circle(19.5f, 6f, 1.7f)
            circle(6f, 12f, 1.7f)
            circle(18f, 13f, 1.7f)
            circle(4.5f, 19f, 1.7f)
            circle(12f, 20f, 1.7f)
            circle(19.5f, 19f, 1.7f)
            circle(12f, 12f, 2.1f)
        },
    ).build()
}

internal val IconNodes: ImageVector by lazy {
    ImageVector.Builder("Nodes", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(2.5f, 8f, 7f, 8f)
            rect(14.5f, 8f, 7f, 8f)
            rect(9.5f, 11f, 5f, 2f)
        },
    ).build()
}

internal val IconLut: ImageVector by lazy {
    ImageVector.Builder("Lut", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 3f, 5.3f, 5.3f)
            rect(9.3f, 3f, 5.3f, 5.3f)
            rect(15.7f, 3f, 5.3f, 5.3f)
            rect(3f, 9.3f, 5.3f, 5.3f)
            rect(9.3f, 9.3f, 5.3f, 5.3f)
            rect(15.7f, 9.3f, 5.3f, 5.3f)
            rect(3f, 15.7f, 5.3f, 5.3f)
            rect(9.3f, 15.7f, 5.3f, 5.3f)
            rect(15.7f, 15.7f, 5.3f, 5.3f)
        },
    ).build()
}

internal val IconFilm: ImageVector by lazy {
    ImageVector.Builder("Film", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 18f, 16f)
            rect(8f, 4f, 1.8f, 16f)
            rect(14.2f, 4f, 1.8f, 16f)
        },
        pathFillType = PathFillType.EvenOdd,
    ).addPath(
        PathData {
            rect(9.8f, 4f, 4.4f, 16f)
        },
    ).build()
}

internal val IconLandscape: ImageVector by lazy {
    ImageVector.Builder("Landscape", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(2f, 6f, 20f, 12f)
            rect(4.5f, 8.5f, 15f, 7f)
            circle(12f, 12f, 1.7f)
        },
        pathFillType = PathFillType.EvenOdd,
    ).build()
}

internal val IconLevels: ImageVector by lazy {
    ImageVector.Builder("Levels", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 17f, 7f, 2f)
            rect(12f, 17f, 9f, 2f)
            rect(3f, 11f, 12f, 2f)
            rect(17f, 11f, 4f, 2f)
            rect(3f, 5f, 18f, 2f)
        },
    ).build()
}

/** Shapes section glyph: filled triangle/square/circle (the filled counterpart of the phone add-popup shape tab). */
internal val IconShapes: ImageVector by lazy {
    ImageVector.Builder("Shapes", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(12f, 3f); lineTo(16.8f, 10.5f); lineTo(7.2f, 10.5f); close()
            rect(3f, 13.5f, 7f, 7f)
            circle(17.5f, 17f, 3.5f)
        },
    ).build()
}

/** Audio section glyph: Material music-note recreation. */
internal val IconMusicNote: ImageVector by lazy {
    ImageVector.Builder("MusicNote", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(12f, 3f)
            lineTo(12f, 13.55f)
            curveTo(11.41f, 13.21f, 10.73f, 13f, 10f, 13f)
            curveTo(7.79f, 13f, 6f, 14.79f, 6f, 17f)
            curveTo(6f, 19.21f, 7.79f, 21f, 10f, 21f)
            curveTo(12.21f, 21f, 14f, 19.21f, 14f, 17f)
            lineTo(14f, 7f)
            lineTo(18f, 7f)
            lineTo(18f, 3f)
            lineTo(12f, 3f)
            close()
        },
    ).build()
}

/** Text quick-add glyph: a bold "T" (top bar plus stem). */
internal val IconTextTitle: ImageVector by lazy {
    ImageVector.Builder("TextTitle", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 18f, 3.2f)
            rect(10.4f, 4f, 3.2f, 16f)
        },
    ).build()
}

// ---------------------------------------------------------------------------
// Deck glyphs (Color / Fairlight): Material-language filled icons, added for
// graphical section headers, FX tiles and transport/mixer affordances.
// ---------------------------------------------------------------------------

internal val IconSun: ImageVector by lazy {
    ImageVector.Builder("Sun", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 4.4f)
            rect(11f, 1.8f, 2f, 3f); rect(11f, 19.2f, 2f, 3f)
            rect(1.8f, 11f, 3f, 2f); rect(19.2f, 11f, 3f, 2f)
            rect(4.1f, 4.1f, 2.1f, 2.1f); rect(17.8f, 4.1f, 2.1f, 2.1f)
            rect(4.1f, 17.8f, 2.1f, 2.1f); rect(17.8f, 17.8f, 2.1f, 2.1f)
        },
    ).build()
}

internal val IconTune: ImageVector by lazy {
    ImageVector.Builder("Tune", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 6f); lineTo(14f, 6f); lineTo(14f, 8f); lineTo(3f, 8f); close()
            moveTo(18f, 6f); lineTo(21f, 6f); lineTo(21f, 8f); lineTo(18f, 8f); close()
            moveTo(14f, 4.5f); lineTo(18f, 4.5f); lineTo(18f, 9.5f); lineTo(14f, 9.5f); close()
            moveTo(3f, 12f); lineTo(8f, 12f); lineTo(8f, 14f); lineTo(3f, 14f); close()
            moveTo(12f, 12f); lineTo(21f, 12f); lineTo(21f, 14f); lineTo(12f, 14f); close()
            moveTo(8f, 10.5f); lineTo(12f, 10.5f); lineTo(12f, 15.5f); lineTo(8f, 15.5f); close()
            moveTo(3f, 18f); lineTo(17f, 18f); lineTo(17f, 20f); lineTo(3f, 20f); close()
            moveTo(11f, 16.5f); lineTo(15f, 16.5f); lineTo(15f, 21.5f); lineTo(11f, 21.5f); close()
            moveTo(17f, 18f); lineTo(21f, 18f); lineTo(21f, 20f); lineTo(17f, 20f); close()
        },
    ).build()
}

internal val IconHistogram: ImageVector by lazy {
    ImageVector.Builder("Histogram", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3.5f, 13f, 3.4f, 8f)
            rect(8.6f, 8f, 3.4f, 13f)
            rect(13.7f, 11f, 3.4f, 10f)
            rect(18.8f, 4.5f, 3.4f, 16.5f)
            rect(2.5f, 20.6f, 19f, 1.2f)
        },
    ).build()
}

internal val IconWaveScope: ImageVector by lazy {
    ImageVector.Builder("WaveScope", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 12f)
            curveTo(6f, 6.5f, 9f, 6.5f, 12f, 12f)
            curveTo(15f, 17.5f, 18f, 17.5f, 21f, 12f)
            lineTo(21f, 15f)
            curveTo(18f, 20.5f, 15f, 20.5f, 12f, 15f)
            curveTo(9f, 9.5f, 6f, 9.5f, 3f, 15f)
            close()
            circle(3.2f, 13.4f, 1.5f)
            circle(12f, 12f, 1.5f)
            circle(20.8f, 13.4f, 1.5f)
        },
    ).build()
}

internal val IconParade: ImageVector by lazy {
    ImageVector.Builder("Parade", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3.5f, 8f, 4.4f, 13f)
            rect(9.8f, 4f, 4.4f, 17f)
            rect(16.1f, 10f, 4.4f, 11f)
            rect(2.5f, 20.6f, 19f, 1.2f)
        },
    ).build()
}

internal val IconPalette: ImageVector by lazy {
    ImageVector.Builder("Palette", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 9f)
            circleReversed(12f, 12f, 5.2f)
            circleReversed(15.5f, 14.5f, 2.1f)
            circle(7.8f, 9.2f, 1.5f)
            circle(12f, 7f, 1.5f)
            circle(16.2f, 9.2f, 1.5f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconWand: ImageVector by lazy {
    ImageVector.Builder("Wand", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(3.5f, 20.5f, 5.2f, 18.8f, 13.5f, 10.5f, 11.8f, 8.8f)
            star4(17.5f, 6f, 4.2f)
            star4(20.5f, 12.5f, 2.6f)
            circle(8.5f, 8f, 1.4f)
            circle(13f, 3.8f, 1.1f)
        },
    ).build()
}

internal val IconMic: ImageVector by lazy {
    ImageVector.Builder("Mic", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(9f, 11f); lineTo(9f, 6f)
            curveTo(9f, 3f, 15f, 3f, 15f, 6f)
            lineTo(15f, 11f)
            curveTo(15f, 14.5f, 9f, 14.5f, 9f, 11f)
            close()
            rect(5.8f, 12.5f, 1.8f, 5f)
            rect(16.4f, 12.5f, 1.8f, 5f)
            rect(5.8f, 16.2f, 12.4f, 1.8f)
            rect(11f, 18f, 2f, 3f)
            rect(7.5f, 20.6f, 9f, 1.9f)
        },
    ).build()
}

internal val IconScissors: ImageVector by lazy {
    ImageVector.Builder("Scissors", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(6f, 6.8f, 2.7f)
            circleReversed(6f, 6.8f, 1.2f)
            circle(6f, 17.2f, 2.7f)
            circleReversed(6f, 17.2f, 1.2f)
            poly(8.2f, 8f, 20f, 4.8f, 20.6f, 7f, 8.6f, 9.8f)
            poly(8.2f, 16f, 20f, 19.2f, 20.6f, 17f, 8.6f, 14.2f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconFade: ImageVector by lazy {
    ImageVector.Builder("Fade", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(3f, 18.5f, 21f, 6f, 21f, 18.5f)
            rect(3f, 19.6f, 18f, 1.7f)
            circle(6.5f, 15.2f, 1.3f)
            circle(11f, 12.2f, 1.3f)
            circle(15.5f, 9.2f, 1.3f)
        },
    ).build()
}

internal val IconTransient: ImageVector by lazy {
    ImageVector.Builder("Transient", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 10f, 2f, 4f)
            rect(6.8f, 7f, 2f, 10f)
            rect(10.8f, 3.5f, 2.6f, 17f)
            rect(15.2f, 8f, 2f, 8f)
            rect(19f, 11f, 2f, 2f)
        },
    ).build()
}

internal val IconGauge: ImageVector by lazy {
    ImageVector.Builder("Gauge", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(12f, 3.5f, 13.4f, 6.5f, 11f, 7f)
            poly(5f, 6f, 7.4f, 7.2f, 6.2f, 9.2f)
            poly(19f, 6f, 17.8f, 9.2f, 16.6f, 7.2f)
            poly(11.2f, 14.5f, 17f, 7.5f, 18.4f, 8.9f, 13f, 15.8f)
            circle(12f, 15f, 2.1f)
            rect(4f, 17f, 16f, 2f)
            rect(6.5f, 19.4f, 11f, 1.6f)
        },
    ).build()
}

internal val IconRecord: ImageVector by lazy {
    ImageVector.Builder("Record", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { circle(12f, 12f, 6.5f) },
    ).build()
}

internal val IconEqBands: ImageVector by lazy {
    ImageVector.Builder("EqBands", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(5.2f, 10f, 2f, 9f)
            rect(9.7f, 6.5f, 2f, 12.5f)
            rect(14.2f, 13.5f, 2f, 5.5f)
            rect(18.7f, 8.5f, 2f, 10.5f)
            circle(6.2f, 9f, 2.1f)
            circle(10.7f, 5.5f, 2.1f)
            circle(15.2f, 12.5f, 2.1f)
            circle(19.7f, 7.5f, 2.1f)
            rect(3f, 19.4f, 18f, 1.8f)
        },
    ).build()
}

internal val IconCompressor: ImageVector by lazy {
    ImageVector.Builder("Compressor", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 16.8f); lineTo(9f, 16.8f)
            curveTo(13f, 16.8f, 14.5f, 12.5f, 21f, 6f)
            lineTo(21f, 9.2f)
            curveTo(15.5f, 14.8f, 13.5f, 19.8f, 9f, 19.8f)
            lineTo(3f, 19.8f); close()
            rect(3f, 20.6f, 18f, 1.4f)
        },
    ).build()
}

internal val IconReverbWaves: ImageVector by lazy {
    ImageVector.Builder("ReverbWaves", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(10f, 12f, 8.5f)
            circleReversed(10f, 12f, 6.4f)
            circle(10f, 12f, 5f)
            circleReversed(10f, 12f, 3.1f)
            circle(10f, 12f, 1.8f)
            circle(20.5f, 12f, 1.4f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconEchoRepeat: ImageVector by lazy {
    ImageVector.Builder("EchoRepeat", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(3.5f, 7f, 8f, 12f, 3.5f, 17f, 6.2f, 17f, 10.7f, 12f, 6.2f, 7f)
            poly(10f, 7f, 14.5f, 12f, 10f, 17f, 12.7f, 17f, 17.2f, 12f, 12.7f, 7f)
            poly(16.5f, 7f, 21f, 12f, 16.5f, 17f, 19.2f, 17f, 23.7f, 12f, 19.2f, 7f)
        },
    ).build()
}

internal val IconGateStep: ImageVector by lazy {
    ImageVector.Builder("GateStep", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 17f); lineTo(10f, 17f); lineTo(10f, 10f); lineTo(21f, 10f)
            lineTo(21f, 13f); lineTo(12.8f, 13f); lineTo(12.8f, 20f); lineTo(3f, 20f); close()
            rect(9.2f, 3.5f, 1.8f, 3.5f)
            circle(10.1f, 8.5f, 1.4f)
        },
    ).build()
}

internal val IconFilterDown: ImageVector by lazy {
    ImageVector.Builder("FilterDown", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(4f, 4f, 20f, 4f, 14f, 12f, 14f, 20f, 10f, 20f, 10f, 12f) },
    ).build()
}

internal val IconFilterUp: ImageVector by lazy {
    ImageVector.Builder("FilterUp", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(4f, 20f, 20f, 20f, 14f, 12f, 14f, 4f, 10f, 4f, 10f, 12f) },
    ).build()
}

internal val IconArrowUp: ImageVector by lazy {
    ImageVector.Builder("ArrowUp", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(12f, 3f, 19f, 11f, 15f, 11f, 15f, 21f, 9f, 21f, 9f, 11f, 5f, 11f) },
    ).build()
}

internal val IconArrowDown: ImageVector by lazy {
    ImageVector.Builder("ArrowDown", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(12f, 21f, 5f, 13f, 9f, 13f, 9f, 3f, 15f, 3f, 15f, 13f, 19f, 13f) },
    ).build()
}

internal val IconOrbit: ImageVector by lazy {
    ImageVector.Builder("Orbit", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(11f, 13f, 5.2f)
            circleReversed(11f, 13f, 3.4f)
            circle(11f, 13f, 1.7f)
            circle(19.5f, 6.5f, 2.3f)
            circle(4.5f, 19f, 1.3f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconRingMod: ImageVector by lazy {
    ImageVector.Builder("RingMod", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 9f)
            circleReversed(12f, 12f, 6.6f)
            circle(12f, 12f, 4.2f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconChorusRings: ImageVector by lazy {
    ImageVector.Builder("ChorusRings", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(9f, 12f, 5.4f)
            circleReversed(9f, 12f, 3.4f)
            circle(15f, 12f, 5.4f)
            circleReversed(15f, 12f, 3.4f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconLimiterCeiling: ImageVector by lazy {
    ImageVector.Builder("LimiterCeiling", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 18f)
            curveTo(8f, 18f, 10f, 9.5f, 15f, 8.5f)
            lineTo(21f, 8.5f); lineTo(21f, 11.5f); lineTo(15f, 11.5f)
            curveTo(11f, 12.5f, 9.5f, 20.5f, 3f, 20.5f); close()
            rect(3f, 5f, 18f, 1.8f)
        },
    ).build()
}

internal val IconExpander: ImageVector by lazy {
    ImageVector.Builder("Expander", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 19f); lineTo(8f, 19f)
            curveTo(11f, 19f, 13f, 12f, 21f, 4f)
            lineTo(21f, 7.5f)
            curveTo(14f, 14f, 12f, 21f, 8f, 21f)
            lineTo(3f, 21f); close()
        },
    ).build()
}

internal val IconVibratoWave: ImageVector by lazy {
    ImageVector.Builder("VibratoWave", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 12f)
            curveTo(6f, 7f, 9f, 7f, 12f, 12f)
            curveTo(15f, 17f, 18f, 17f, 21f, 12f)
            lineTo(21f, 15f)
            curveTo(18f, 20f, 15f, 20f, 12f, 15f)
            curveTo(9f, 10f, 6f, 10f, 3f, 15f)
            close()
        },
    ).build()
}

internal val IconDeHum: ImageVector by lazy {
    ImageVector.Builder("DeHum", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(4f, 9f, 2f, 6f)
            rect(8f, 7f, 2f, 10f)
            rect(12f, 10f, 2f, 4f)
            rect(16f, 8f, 2f, 8f)
            poly(18.5f, 2.5f, 21.5f, 2.5f, 5.5f, 21.5f, 2.5f, 21.5f)
        },
    ).build()
}

internal val IconSpeaker: ImageVector by lazy {
    ImageVector.Builder("Speaker", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(3.5f, 9.5f, 7.5f, 9.5f, 12.5f, 5f, 12.5f, 19f, 7.5f, 14.5f, 3.5f, 14.5f)
            rect(15.5f, 9.5f, 1.7f, 5f)
            rect(18.4f, 7.5f, 1.7f, 9f)
            rect(21f, 5.5f, 1.4f, 13f)
        },
    ).build()
}

/** Material "volume_down" recreation: speaker cone + single low-volume arc.
 *  (The previous path drew a clipped speaker half and a stray triangle.) */
internal val IconVolumeDown: ImageVector by lazy {
    ImageVector.Builder("VolumeDown", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 9f)
            lineTo(7f, 9f)
            lineTo(12f, 4f)
            lineTo(12f, 20f)
            lineTo(7f, 15f)
            lineTo(3f, 15f)
            close()
            moveTo(16.5f, 12f)
            curveTo(16.5f, 10.23f, 15.48f, 8.71f, 14f, 7.97f)
            lineTo(14f, 16.02f)
            curveTo(15.48f, 15.29f, 16.5f, 13.77f, 16.5f, 12f)
            close()
        },
    ).build()
}

internal val IconMuteX: ImageVector by lazy {
    ImageVector.Builder("MuteX", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(3.5f, 9.5f, 7.5f, 9.5f, 12.5f, 5f, 12.5f, 19f, 7.5f, 14.5f, 3.5f, 14.5f)
            poly(15.8f, 8f, 18f, 8f, 21f, 16.5f, 18.8f, 16.5f)
            poly(18.8f, 8f, 21f, 8f, 15.8f, 16.5f, 13.6f, 16.5f)
        },
    ).build()
}

internal val IconBusFork: ImageVector by lazy {
    ImageVector.Builder("BusFork", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 5f, 2.2f)
            rect(11f, 6.5f, 2f, 4f)
            poly(11.4f, 10f, 13.2f, 10f, 8.2f, 16.5f, 6.4f, 15.4f)
            poly(10.8f, 10f, 12.6f, 10f, 17.6f, 15.4f, 15.8f, 16.5f)
            circle(6.5f, 19f, 2.5f)
            circle(17.5f, 19f, 2.5f)
        },
    ).build()
}

internal val IconMidiKeys: ImageVector by lazy {
    ImageVector.Builder("MidiKeys", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 6.5f, 18f, 11.5f)
            rectReversed(7.4f, 6.5f, 1.2f, 11.5f)
            rectReversed(11.4f, 6.5f, 1.2f, 11.5f)
            rectReversed(15.4f, 6.5f, 1.2f, 11.5f)
        },
        pathFillType = PathFillType.NonZero,
    ).addPath(
        PathData {
            rect(6f, 6.5f, 1.9f, 6.5f)
            rect(10f, 6.5f, 1.9f, 6.5f)
            rect(14f, 6.5f, 1.9f, 6.5f)
            rect(18f, 6.5f, 1.9f, 6.5f)
        },
    ).build()
}

internal val IconResetArrow: ImageVector by lazy {
    ImageVector.Builder("ResetArrow", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 8.2f)
            circleReversed(12f, 12f, 5.6f)
            rectReversed(16.5f, 2.5f, 6f, 6f)
            poly(21.5f, 3f, 21.5f, 9.5f, 15f, 5.5f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconKeyframe: ImageVector by lazy {
    ImageVector.Builder("Keyframe", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(12f, 3f, 21f, 12f, 12f, 21f, 3f, 12f) },
    ).build()
}

internal val IconChevronLeft: ImageVector by lazy {
    ImageVector.Builder("ChevronLeft", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(16f, 4f, 8.8f, 12f, 16f, 20f, 19f, 17f, 11.8f, 12f, 19f, 7f) },
    ).build()
}

internal val IconChevronRight: ImageVector by lazy {
    ImageVector.Builder("ChevronRight", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(8f, 4f, 15.2f, 12f, 8f, 20f, 5f, 17f, 12.2f, 12f, 5f, 7f) },
    ).build()
}

internal val IconTrash: ImageVector by lazy {
    ImageVector.Builder("Trash", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(9.8f, 3f, 4.4f, 1.9f)
            rect(4f, 5.8f, 16f, 2.2f)
            poly(6f, 9f, 18f, 9f, 17f, 21f, 7f, 21f)
            rectReversed(9.4f, 12f, 1.6f, 6f)
            rectReversed(12.7f, 12f, 1.6f, 6f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconCheckMark: ImageVector by lazy {
    ImageVector.Builder("CheckMark", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(9f, 13.2f, 11.2f, 15.4f, 17.2f, 8.2f, 19.4f, 10.4f, 11.2f, 18.5f, 7.6f, 14.8f) },
    ).build()
}

internal val IconPlusMark: ImageVector by lazy {
    ImageVector.Builder("PlusMark", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(10.9f, 4.5f, 2.2f, 15f)
            rect(4.5f, 10.9f, 15f, 2.2f)
        },
    ).build()
}

internal val IconEyeView: ImageVector by lazy {
    ImageVector.Builder("EyeView", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(2.5f, 12f)
            curveTo(6f, 6.5f, 18f, 6.5f, 21.5f, 12f)
            curveTo(18f, 17.5f, 6f, 17.5f, 2.5f, 12f)
            close()
            moveTo(5.5f, 12f)
            curveTo(8f, 9f, 16f, 9f, 18.5f, 12f)
            curveTo(16f, 15f, 8f, 15f, 5.5f, 12f)
            close()
        },
        pathFillType = PathFillType.EvenOdd,
    ).addPath(
        PathData { circle(12f, 12f, 2.7f) },
    ).build()
}

internal val IconShareNodes: ImageVector by lazy {
    ImageVector.Builder("ShareNodes", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(8f, 10.8f, 15.2f, 6.8f, 16.4f, 8.8f, 9.2f, 12.8f)
            poly(8f, 13.2f, 15.2f, 17.2f, 16.4f, 15.2f, 9.2f, 11.2f)
            circle(6f, 12f, 2.6f)
            circle(17.5f, 6.5f, 2.6f)
            circle(17.5f, 17.5f, 2.6f)
        },
    ).build()
}

internal val IconInfoBadge: ImageVector by lazy {
    ImageVector.Builder("InfoBadge", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 9.2f)
            circleReversed(12f, 12f, 7.2f)
            rect(11f, 10.8f, 2f, 6f)
            rect(11f, 6.6f, 2f, 2f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconSearchBadge: ImageVector by lazy {
    ImageVector.Builder("SearchBadge", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(10.5f, 10.5f, 6.2f)
            circleReversed(10.5f, 10.5f, 4f)
            poly(14.8f, 14.2f, 16.8f, 12.2f, 21f, 17.5f, 19f, 20f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconVideoCamera: ImageVector by lazy {
    ImageVector.Builder("VideoCamera", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 7f, 12f, 10f)
            poly(15f, 10f, 21f, 6f, 21f, 18f, 15f, 14f)
        },
    ).build()
}

internal val IconTargetTrack: ImageVector by lazy {
    ImageVector.Builder("TargetTrack", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 7.8f)
            circleReversed(12f, 12f, 5.6f)
            circle(12f, 12f, 2f)
            rect(11f, 1f, 2f, 2.6f); rect(11f, 20.4f, 2f, 2.6f)
            rect(1f, 11f, 2.6f, 2f); rect(20.4f, 11f, 2.6f, 2f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconStabilizeFrame: ImageVector by lazy {
    ImageVector.Builder("StabilizeFrame", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 3.5f, 7f, 2f); rect(3f, 3.5f, 2f, 7f)
            rect(14f, 3.5f, 7f, 2f); rect(19f, 3.5f, 2f, 7f)
            rect(3f, 18.5f, 7f, 2f); rect(3f, 13.5f, 2f, 7f)
            rect(14f, 18.5f, 7f, 2f); rect(19f, 13.5f, 2f, 7f)
            circle(12f, 12f, 2.3f)
        },
    ).build()
}

internal val IconRepairCross: ImageVector by lazy {
    ImageVector.Builder("RepairCross", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 9f)
            circleReversed(12f, 12f, 6.9f)
            rect(11f, 8f, 2f, 8f)
            rect(8f, 11f, 8f, 2f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconDialogueBubble: ImageVector by lazy {
    ImageVector.Builder("DialogueBubble", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 18f, 12f)
            poly(7f, 16f, 12.5f, 16f, 7f, 21f)
            circleReversed(8f, 10f, 1.4f)
            circleReversed(12f, 10f, 1.4f)
            circleReversed(16f, 10f, 1.4f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconMusicNotes: ImageVector by lazy {
    ImageVector.Builder("MusicNotes", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(8.5f, 4f, 20f, 3f, 20f, 7f, 8.5f, 8f)
            rect(7.8f, 7.5f, 2f, 10.5f)
            rect(18.2f, 6.5f, 2f, 10.5f)
            circle(7f, 18.2f, 2.7f)
            circle(17.4f, 17.2f, 2.7f)
        },
    ).build()
}

internal val IconPlugConnect: ImageVector by lazy {
    ImageVector.Builder("PlugConnect", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(8f, 3f, 2f, 5f)
            rect(14f, 3f, 2f, 5f)
            rect(7f, 8f, 10f, 7f)
            rect(11f, 15f, 2f, 6f)
        },
    ).build()
}

internal val IconStarPreset: ImageVector by lazy {
    ImageVector.Builder("StarPreset", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(
                12f, 3f, 14.4f, 9f, 21f, 9.4f, 16f, 13.4f, 17.6f, 20f,
                12f, 16.4f, 6.4f, 20f, 8f, 13.4f, 3f, 9.4f, 9.6f, 9f,
            )
        },
    ).build()
}

internal val IconSaveDisk: ImageVector by lazy {
    ImageVector.Builder("SaveDisk", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(4f, 4f, 16f, 16f)
            rectReversed(7.5f, 13f, 9f, 5f)
            rectReversed(8f, 4f, 8f, 3f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconSwapHoriz: ImageVector by lazy {
    ImageVector.Builder("SwapHoriz", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(3f, 7f, 16f, 7f, 16f, 4.5f, 21f, 9.5f, 16f, 14.5f, 16f, 12f, 3f, 12f)
            poly(21f, 17f, 8f, 17f, 8f, 14.5f, 3f, 19.5f, 8f, 24f, 8f, 21.5f, 21f, 21.5f)
        },
    ).build()
}

internal val IconGradientColumns: ImageVector by lazy {
    ImageVector.Builder("GradientColumns", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 5f, 3.8f, 14f)
            rect(7.8f, 5f, 3.8f, 14f)
            rect(12.6f, 5f, 3.8f, 14f)
            rect(17.4f, 5f, 3.8f, 14f)
        },
    ).build()
}

/** Material "close" glyph (X) — replaces text "×" close buttons in the decks. */
internal val IconCloseMark: ImageVector by lazy {
    ImageVector.Builder("CloseMark", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(
                19f, 6.41f, 17.59f, 5f, 12f, 10.59f, 6.41f, 5f, 5f, 6.41f,
                10.59f, 12f, 5f, 17.59f, 6.41f, 19f, 12f, 13.41f, 17.59f, 19f,
                19f, 17.59f, 13.41f, 12f,
            )
        },
    ).build()
}

/** Material "expand_more" glyph — replaces the text "▾" deck-switch chevron. */
internal val IconExpandMore: ImageVector by lazy {
    ImageVector.Builder("ExpandMore", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData { poly(7.41f, 8.59f, 12f, 13.17f, 16.59f, 8.59f, 18f, 10f, 12f, 16f, 6f, 10f) },
    ).build()
}

/** Balance/pan glyph: centre knob on a beam with left/right pans. */
internal val IconPanBalance: ImageVector by lazy {
    ImageVector.Builder("PanBalance", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(3.8f, 6.5f, 8.2f, 12f, 3.8f, 17.5f)
            poly(20.2f, 6.5f, 15.8f, 12f, 20.2f, 17.5f)
            rect(3f, 10.8f, 18f, 2.2f)
            circle(12f, 12f, 2.4f)
            rect(11.1f, 13.5f, 1.8f, 5f)
            rect(7f, 18.8f, 10f, 2f)
        },
    ).build()
}

/** Eyedropper/pipette glyph for the HSL frame picker. */
internal val IconEyedropper: ImageVector by lazy {
    ImageVector.Builder("Eyedropper", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            poly(15.84f, 1.55f, 18.16f, 3.45f, 12.16f, 9.45f, 9.84f, 7.55f)
            poly(9.21f, 7.05f, 12.79f, 9.95f, 10.29f, 12.45f, 6.71f, 9.55f)
            poly(7.46f, 10.15f, 9.54f, 11.85f, 4.6f, 18.3f, 3.8f, 17.3f)
            circle(6.5f, 20.8f, 1.1f)
        },
    ).build()
}

/** Visibility-off glyph (eye with slash) for FX bypass toggles. */
internal val IconEyeOff: ImageVector by lazy {
    ImageVector.Builder("EyeOff", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(2.5f, 12f)
            curveTo(6f, 6.5f, 18f, 6.5f, 21.5f, 12f)
            curveTo(18f, 17.5f, 6f, 17.5f, 2.5f, 12f)
            close()
            moveTo(5.5f, 12f)
            curveTo(8f, 9f, 16f, 9f, 18.5f, 12f)
            curveTo(16f, 15f, 8f, 15f, 5.5f, 12f)
            close()
        },
        pathFillType = PathFillType.EvenOdd,
    ).addPath(
        PathData { poly(3.5f, 4.5f, 5.5f, 2.5f, 20.5f, 17.5f, 18.5f, 19.5f) },
    ).build()
}
