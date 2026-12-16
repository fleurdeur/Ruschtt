package androidx.compose.ui.viewinterop

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Desktop stand-in: Android views have no desktop counterpart, so the
 * factory view is never created and the modifier box renders empty.
 */
@Composable
fun <T : View> AndroidView(
    modifier: Modifier = Modifier,
    factory: (Context) -> T,
    onRelease: (T) -> Unit = {},
    update: (T) -> Unit = {},
) {
    Box(modifier)
}
