package androidx.compose.ui.graphics

/**
 * quadraticTo exists as a member on Android's Path; the desktop Path only
 * exposes quadraticBezierTo. This delegate keeps shared call sites working
 * on both (the member wins where it exists).
 */
@Suppress("EXTENSION_SHADOWED_BY_MEMBER", "DEPRECATION")
fun Path.quadraticTo(x1: Float, y1: Float, x2: Float, y2: Float) {
    quadraticBezierTo(x1, y1, x2, y2)
}
