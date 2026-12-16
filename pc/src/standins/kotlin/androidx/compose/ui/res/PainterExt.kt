package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter

/** Desktop stand-in: Android drawable resources have no desktop equivalent. */
@Composable
fun painterResource(id: Int): Painter = ColorPainter(Color.Transparent)
