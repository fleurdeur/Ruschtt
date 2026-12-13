package app.absentmotion.recorder

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Android placeholder: screen recording on Android goes through the
 * MediaProjection service above; this desktop recorder is never used here.
 */
object DesktopScreenRecorder {
    val recording = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)

    fun start(context: Context): Boolean = false
    fun stop() {}
}
