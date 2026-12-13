package app.absentmotion.media

import android.content.SharedPreferences
import app.absentmotion.platform.Context
import app.absentmotion.platform.PlatformFeatures

internal const val FFAMP_PREF = "mediaFfamp"
internal const val PREVIEW_ENGINE_PREF = "previewEngine"

internal fun ffampChosen(settings: SharedPreferences): Boolean {
    val engine = runCatching { settings.getString(PREVIEW_ENGINE_PREF, null) }.getOrNull()
    if (engine != null) return engine != "Standard"
    return PlatformFeatures.desktop || settings.getBoolean(FFAMP_PREF, true)
}

object MediaReader {
    @Volatile private var chosen: Boolean? = null

    fun ffamp(context: Context): Boolean =
        chosen ?: (PlatformFeatures.ffamp && ffampChosen(context.getSharedPreferences("settings", Context.MODE_PRIVATE))).also { chosen = it }

    /** Drop the cached choice after the engine setting changes. */
    fun invalidate() { chosen = null }
}
