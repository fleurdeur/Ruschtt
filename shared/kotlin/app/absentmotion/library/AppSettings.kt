package app.absentmotion.library

import app.absentmotion.R
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import app.absentmotion.platform.Context
import app.absentmotion.ui.theme.Accents
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Palette
import app.absentmotion.ui.theme.Themes
import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class AppSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val demoModeShown = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    private var adaptivePreviewState by mutableStateOf(prefs.getBoolean("adaptivePreview", true))
    private var previewQualityState by mutableStateOf(PreviewQuality.chosen(prefs.getString("previewQuality", null), prefs.getBoolean("lowQualityPreview", false)))
    private var defaultLayerDurationState by mutableIntStateOf(prefs.getInt("defaultLayerDuration", 2))
    private var sortByState by mutableStateOf(prefs.getString("sortBy", "date")!!)
    private var audioResamplingState by mutableStateOf(if (prefs.contains("audioResampling")) prefs.getInt("audioResampling", 2) else null)
    private var lighterPreviewState by mutableStateOf(if (prefs.contains(LIGHTER_PREVIEW)) prefs.getBoolean(LIGHTER_PREVIEW, false) else null)
    private var demoModeState by mutableStateOf(prefs.getBoolean("demoMode", false))
    private var loopingPlayState by mutableStateOf(prefs.getBoolean("loopingPlay", false))
    private var countInState by mutableIntStateOf(prefs.getInt("playCountIn", 0).coerceIn(0, 3))
    private var overwriteRecordingState by mutableStateOf(prefs.getBoolean("overwriteRecording", false))
    private var askMobileDataState by mutableStateOf(prefs.getBoolean(app.absentmotion.platform.MobileData.KEY, true))

    var askMobileData: Boolean
        get() = askMobileDataState
        set(value) { askMobileDataState = value; prefs.edit().putBoolean(app.absentmotion.platform.MobileData.KEY, value).apply() }
    private var playbackSpeedState by mutableIntStateOf(prefs.getInt("playbackSpeed", 4).takeIf { it in listOf(1, 2, 4) } ?: 4)
    private var xmlUploadState by mutableStateOf(prefs.getBoolean("xmlUpload", true))
    private var vibrationState by mutableStateOf(prefs.getBoolean("trimLimitVibration", true))
    private var basicTransformState by mutableStateOf(prefs.getBoolean("basicTransform", true))
    private var rotate3dState by mutableStateOf(prefs.getBoolean("rotate3d", false))
    private var rotateFreeState by mutableStateOf(prefs.getBoolean("rotateFree", false))
    private var moveXyzRotationState by mutableStateOf(prefs.getBoolean("moveXyzRotation", false))
    private var legacyRotationDialState by mutableStateOf(prefs.getBoolean("legacyRotationDial", false))
    init { app.absentmotion.tools.custom.ToolVerification.unsignedAllowed = prefs.getBoolean("allowUnsignedTools", false) }
    private var openGlState by mutableStateOf(prefs.getBoolean("graphicsOpenGl", false))
    private var previewEngineState by mutableStateOf(
        PreviewEngine.entries.firstOrNull { it.name == prefs.getString("previewEngine", null) }
            ?: if (prefs.contains(app.absentmotion.media.FFAMP_PREF)) {
                if (prefs.getBoolean(app.absentmotion.media.FFAMP_PREF, true)) PreviewEngine.Ffamp else PreviewEngine.Standard
            } else PreviewEngine.Ffamp
    )

    private var mcpEnabledState by mutableStateOf(prefs.getBoolean("mcpEnabled", false))
    private var mcpPortState by mutableIntStateOf(prefs.getInt("mcpPort", 8765))
    private var mcpTokenState by mutableStateOf(prefs.getString("mcpToken", "").orEmpty())
    private var geminiModelState by mutableStateOf(prefs.getString("geminiModel", app.absentmotion.ai.GeminiClient.DEFAULT_MODEL).orEmpty())

    private var themeState by mutableStateOf(Themes.firstChoice(prefs.getString("theme", null), prefs.getInt("onboarding", 0), prefs.getBoolean("lookChosen", false)))
    private var systemDarkState by mutableStateOf(app.absentmotion.platform.systemDark(context))
    private var customThemeState by mutableStateOf(Themes.custom(context)?.let { it.name ?: "" })
    private var accentState by mutableStateOf(prefs.getString("accent", null)?.toLongOrNull(16)?.toInt())
    private var uiFontState by mutableStateOf(prefs.getString("uiFont", null))

    private fun look(accent: Int? = accentState) = Accents.apply(Themes.palette(context, themeState, systemDarkState), accent)

    init {
        if (!prefs.contains("theme")) prefs.edit().putString("theme", themeState).apply()
        Am.palette = look()
        app.absentmotion.extensions.ExtensionRuntime.attach(context)
    }

    var accent: Int?
        get() = accentState
        set(value) {
            accentState = value
            prefs.edit().putString("accent", value?.let(Integer::toHexString)).apply()
            Am.palette = look()
        }

    fun showAccent(value: Int) { Am.palette = look(value) }

    fun restoreLook() { Am.palette = look() }

    val themeAccent: androidx.compose.ui.graphics.Color get() = Themes.palette(context, themeState, systemDarkState).HomeAccent

    var uiFont: String?
        get() = uiFontState
        set(value) { uiFontState = value; prefs.edit().putString("uiFont", value).apply() }

    private var homePictureState by mutableStateOf(prefs.getString("homePicture", null))
    private var homePictureOpacityState by mutableIntStateOf(prefs.getInt("homePictureOpacity", 30).coerceIn(0, 100))

    val homePicture: java.io.File? get() = homePictureState?.let { java.io.File(context.filesDir, it) }

    fun chooseHomePicture(name: String?) {
        val old = homePicture
        homePictureState = name
        prefs.edit().putString("homePicture", name).apply()
        if (old != null && old != homePicture) old.delete()
    }

    fun copyHomePicture(uri: android.net.Uri): String? {
        val name = "home/background-${System.currentTimeMillis()}"
        val file = java.io.File(context.filesDir, name).apply { parentFile?.mkdirs() }
        val copied = runCatching { context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } != null }.getOrDefault(false)
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (copied) android.graphics.BitmapFactory.decodeFile(file.path, bounds)
        if (copied && bounds.outWidth > 0) return name
        file.delete()
        return null
    }

    var homePictureOpacity: Int
        get() = homePictureOpacityState
        set(value) {
            val percent = value.coerceIn(0, 100)
            if (percent != homePictureOpacityState) { homePictureOpacityState = percent; prefs.edit().putInt("homePictureOpacity", percent).apply() }
        }

    private var savedColoursState by mutableStateOf(
        prefs.getString("savedColours", null)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: listOf(0x264653, 0x2A9D8F, 0xE9C46A, 0xE76F51),
    )

    val weakComputer: Boolean get() = isWeakDevice()

    var lighterPreview: Boolean
        get() = lighterPreviewState ?: weakComputer
        set(value) {
            lighterPreviewState = value
            prefs.edit().putBoolean(LIGHTER_PREVIEW, value).apply()
            app.absentmotion.media.VideoProxies.settingChanged()
        }

    val quickerWhileMoving: Boolean get() = previewQualityState == null && lighterPreview

    var adaptivePreview: Boolean
        get() = adaptivePreviewState
        set(value) { adaptivePreviewState = value; prefs.edit().putBoolean("adaptivePreview", value).apply() }

    var previewQuality: PreviewQuality
        get() = previewQualityState ?: PreviewQuality.Full
        set(value) { previewQualityState = value; prefs.edit().putString("previewQuality", value.name).apply() }

    var defaultLayerDuration: Int
        get() = defaultLayerDurationState
        set(value) { defaultLayerDurationState = value; prefs.edit().putInt("defaultLayerDuration", value).apply() }

    var audioResampling: Int
        get() = audioResamplingState ?: if (lighterPreview) app.absentmotion.audio.Resampler.LOW else app.absentmotion.audio.Resampler.ULTRA
        set(value) { audioResamplingState = value; prefs.edit().putInt("audioResampling", value).apply() }

    var demoMode: Boolean
        get() = demoModeState && demoModeShown
        set(value) { demoModeState = value; prefs.edit().putBoolean("demoMode", value).apply() }

    var loopingPlay: Boolean
        get() = loopingPlayState
        set(value) { loopingPlayState = value; prefs.edit().putBoolean("loopingPlay", value).apply() }

    var overwriteRecording: Boolean
        get() = overwriteRecordingState
        set(value) { overwriteRecordingState = value; prefs.edit().putBoolean("overwriteRecording", value).apply() }

    var countIn: Int
        get() = countInState
        set(value) { countInState = value.coerceIn(0, 3); prefs.edit().putInt("playCountIn", countInState).apply() }

    var playbackSpeed: Int
        get() = playbackSpeedState
        set(value) { playbackSpeedState = value.takeIf { it in listOf(1, 2, 4) } ?: 4; prefs.edit().putInt("playbackSpeed", playbackSpeedState).apply() }

    var xmlUpload: Boolean
        get() = xmlUploadState
        set(value) { xmlUploadState = value; prefs.edit().putBoolean("xmlUpload", value).apply() }

    var basicTransform: Boolean
        get() = basicTransformState
        set(value) { basicTransformState = value; prefs.edit().putBoolean("basicTransform", value).apply() }

    var rotate3d: Boolean
        get() = rotate3dState
        set(value) { rotate3dState = value; prefs.edit().putBoolean("rotate3d", value).apply() }

    var rotateFree: Boolean
        get() = rotateFreeState
        set(value) { rotateFreeState = value; prefs.edit().putBoolean("rotateFree", value).apply() }

    var moveXyzRotation: Boolean
        get() = moveXyzRotationState
        set(value) { moveXyzRotationState = value; prefs.edit().putBoolean("moveXyzRotation", value).apply() }

    var legacyRotationDial: Boolean
        get() = legacyRotationDialState
        set(value) { legacyRotationDialState = value; prefs.edit().putBoolean("legacyRotationDial", value).apply() }

    var allowUnsignedTools: Boolean
        get() = app.absentmotion.tools.custom.ToolVerification.unsignedAllowed
        set(value) { app.absentmotion.tools.custom.ToolVerification.unsignedAllowed = value; prefs.edit().putBoolean("allowUnsignedTools", value).apply() }

    var openGl: Boolean
        get() = openGlState
        set(value) { openGlState = value; prefs.edit().putBoolean("graphicsOpenGl", value).apply() }

    /** Opt-in Filament-rendered 3D model preview (the main canvas stays on Skia). */
    private var filament3dState by mutableStateOf(prefs.getBoolean("graphicsFilament", false))
    var filament3d: Boolean
        get() = filament3dState
        set(value) { filament3dState = value; prefs.edit().putBoolean("graphicsFilament", value).apply() }

    /** Use the same preview sampling scale as the starting size for video exports. */
    private var samplesInExportState by mutableStateOf(prefs.getBoolean("samplesInExport", false))
    var samplesInExport: Boolean
        get() = samplesInExportState
        set(value) { samplesInExportState = value; prefs.edit().putBoolean("samplesInExport", value).apply() }

    /**
     * Samples: shader-internal scaling for every effect in the preview - lower
     * divisors shrink an effect's shader work and texture sampling. This is a
     * separate control from [previewQuality], which only lowers output
     * resolution; neither reuses the other.
     */
    private var samplesDivisorState by mutableStateOf(prefs.getInt("samplesDivisor", 1))
    var samplesDivisor: Int
        get() = samplesDivisorState
        set(value) { samplesDivisorState = value.coerceIn(1, 32); prefs.edit().putInt("samplesDivisor", samplesDivisorState).apply() }

    // Preview/media engine: Standard (system decoders), FFamp (native
    // readers), or Hone — FFamp readers with Standard fallback plus an
    // optimized preview path (stronger preview divisor; exports untouched).
    var previewEngine: PreviewEngine
        get() = previewEngineState
        set(value) {
            previewEngineState = value
            prefs.edit()
                .putString("previewEngine", value.name)
                .putBoolean(app.absentmotion.media.FFAMP_PREF, value != PreviewEngine.Standard)
                .apply()
            app.absentmotion.media.MediaReader.invalidate()
            app.absentmotion.media.VideoProxies.settingChanged()
        }

    var ffamp: Boolean
        get() = previewEngineState != PreviewEngine.Standard
        set(value) { previewEngine = if (value) PreviewEngine.Ffamp else PreviewEngine.Standard }

    val honePreview: Boolean get() = previewEngineState == PreviewEngine.Hone

    /** Extra preview reduction in Hone mode; export always renders full quality. */
    val honeDivisorBoost: Int get() = if (honePreview) 2 else 1

    /** Dynamic-resolution boost (1/2/4/8), driven by measured frame times
     *  when adaptive preview is on; 1 means purely=user settings. */
    var autoPreviewBoostState by mutableStateOf(1)

    var autoPreviewBoost: Int
        get() = autoPreviewBoostState
        set(value) { autoPreviewBoostState = value.coerceIn(1, 8) }

    /** Output (raster) divisor only: Preview Quality x Hone boost. Samples never reuse this. */
    fun effectivePreviewDivisor(quality: PreviewQuality = previewQuality): Int =
        quality.divisor * honeDivisorBoost

    /** Samples divisor for effect maths only: user Samples x dynamic boost (live preview). */
    fun effectiveSamplesDivisor(boost: Int = autoPreviewBoost): Int =
        (samplesDivisor * boost).coerceAtMost(32)

    var vibration: Boolean
        get() = vibrationState
        set(value) { vibrationState = value; prefs.edit().putBoolean("trimLimitVibration", value).apply() }

    private var scrubSnapState by mutableStateOf(prefs.getBoolean("scrubSnapBookmarks", false))

    var scrubSnap: Boolean
        get() = scrubSnapState
        set(value) { scrubSnapState = value; prefs.edit().putBoolean("scrubSnapBookmarks", value).apply() }

    // Timeline trim mode: 0 Standard, 1 Ripple, 2 Rolling, 3 Slip.
    private var trimModeState by mutableIntStateOf(prefs.getInt("trimMode", 0).coerceIn(0, 3))
    var trimMode: Int
        get() = trimModeState
        set(value) { trimModeState = value.coerceIn(0, 3); prefs.edit().putInt("trimMode", trimModeState).apply() }

    // Magnetic snapping to beat-link markers on the ruler.
    private var beatSnapState by mutableStateOf(prefs.getBoolean("beatSnap", true))
    var beatSnap: Boolean
        get() = beatSnapState
        set(value) { beatSnapState = value; prefs.edit().putBoolean("beatSnap", value).apply() }

    /** Master switch for snapping while trimming, moving or keying in the timeline. */
    private var timelineSnapState by mutableStateOf(prefs.getBoolean("timelineSnap", true))
    var timelineSnap: Boolean
        get() = timelineSnapState
        set(value) { timelineSnapState = value; prefs.edit().putBoolean("timelineSnap", value).apply() }

    private var transitionInPreviewState by mutableStateOf(prefs.getBoolean("transitionInPreview", false))

    var transitionInPreview: Boolean
        get() = transitionInPreviewState
        set(value) { transitionInPreviewState = value; prefs.edit().putBoolean("transitionInPreview", value).apply() }

    private var discordStatusState by mutableStateOf(prefs.getBoolean("discordStatus", true))

    var discordStatus: Boolean
        get() = discordStatusState
        set(value) { discordStatusState = value; prefs.edit().putBoolean("discordStatus", value).apply() }

    private var timelineDeckSwitchState by mutableStateOf(prefs.getBoolean("timelineDeckSwitch", true))

    /** Show the Layers/Color/Audio deck switcher above the timeline. */
    var timelineDeckSwitch: Boolean
        get() = timelineDeckSwitchState
        set(value) { timelineDeckSwitchState = value; prefs.edit().putBoolean("timelineDeckSwitch", value).apply() }

    private var forceLandscapeState by mutableStateOf(prefs.getBoolean("forceLandscape", false))

    /** Force the landscape editor layout even in portrait (top-bar toggle). */
    var forceLandscape: Boolean
        get() = forceLandscapeState
        set(value) { forceLandscapeState = value; prefs.edit().putBoolean("forceLandscape", value).apply() }

    private var deckDockRightState by mutableStateOf(prefs.getBoolean("deckDockRight", true))

    /** Dock the Color/Audio decks into the landscape right panel (full
     *  height) instead of the bottom timeline strip. Changeable from the
     *  deck headers; portrait/bottom layouts are unaffected. */
    var deckDockRight: Boolean
        get() = deckDockRightState
        set(value) { deckDockRightState = value; prefs.edit().putBoolean("deckDockRight", value).apply() }

    private var discordAppIdState by mutableStateOf(prefs.getString("discordAppId", "") ?: "")

    /** Discord Application ID for Rich Presence (no bot token/secret). Empty disables. */
    var discordAppId: String
        get() = discordAppIdState
        set(value) { discordAppIdState = value.trim(); prefs.edit().putString("discordAppId", value.trim()).apply() }

    private var discordDetailsState by mutableStateOf(prefs.getString("discordDetails", "") ?: "")

    /** Custom Discord activity title; blank uses the default. */
    var discordDetails: String
        get() = discordDetailsState
        set(value) { discordDetailsState = value; prefs.edit().putString("discordDetails", value).apply() }

    private var discordStateTextState by mutableStateOf(prefs.getString("discordStateText", "") ?: "")

    /** Custom Discord activity state line; blank uses the project title. */
    var discordStateText: String
        get() = discordStateTextState
        set(value) { discordStateTextState = value; prefs.edit().putString("discordStateText", value).apply() }

    private var discordElapsedState by mutableStateOf(prefs.getBoolean("discordElapsed", true))

    var discordElapsed: Boolean
        get() = discordElapsedState
        set(value) { discordElapsedState = value; prefs.edit().putBoolean("discordElapsed", value).apply() }

    private var discordSessionStartState by mutableLongStateOf(prefs.getLong("discordSessionStart", 0L))

    /** When presence was first enabled (elapsed-time base). */
    var discordSessionStart: Long
        get() = discordSessionStartState
        set(value) { discordSessionStartState = value; prefs.edit().putLong("discordSessionStart", value).apply() }

    private var appIconVariantState by mutableStateOf(prefs.getString("appIconVariant", "original") ?: "original")

    var appIconVariant: String
        get() = appIconVariantState
        set(value) { appIconVariantState = value; prefs.edit().putString("appIconVariant", value).apply() }

    private var collabNameState by mutableStateOf(prefs.getString("collabName", "") ?: "")

    var collabName: String
        get() = collabNameState
        set(value) { collabNameState = value.trim(); prefs.edit().putString("collabName", value.trim()).apply() }

    private var christmasSnowState by mutableStateOf(prefs.getBoolean("christmasSnow", true))

    var christmasSnow: Boolean
        get() = christmasSnowState
        set(value) { christmasSnowState = value; prefs.edit().putBoolean("christmasSnow", value).apply() }

    private var showTouchesState by mutableStateOf(prefs.getBoolean("showTouches", false))

    var showTouches: Boolean
        get() = showTouchesState
        set(value) { showTouchesState = value; prefs.edit().putBoolean("showTouches", value).apply() }

    private var timelineHeightState by mutableIntStateOf(prefs.getInt("timelineHeightDp", 0))

    /** Custom timeline height in dp from dragging the divider; 0 means automatic. */
    var timelineHeightDp: Int
        get() = timelineHeightState
        set(value) { timelineHeightState = value.coerceIn(0, 560); prefs.edit().putInt("timelineHeightDp", timelineHeightState).apply() }

    private var dragPastEdgeState by mutableStateOf(prefs.getBoolean("dragPastEdge", true))

    var dragPastEdge: Boolean
        get() = dragPastEdgeState
        set(value) { dragPastEdgeState = value; prefs.edit().putBoolean("dragPastEdge", value).apply() }

    private var packsInCategoriesState by mutableStateOf(prefs.getBoolean("packsInCategories", false))

    var packsInCategories: Boolean
        get() = packsInCategoriesState
        set(value) { packsInCategoriesState = value; prefs.edit().putBoolean("packsInCategories", value).apply() }

    private var emojiStyleState by mutableIntStateOf(
        if (prefs.contains(app.absentmotion.fonts.FontLibrary.EMOJI_STYLE)) prefs.getInt(app.absentmotion.fonts.FontLibrary.EMOJI_STYLE, 0).coerceIn(0, 2)
        else if (prefs.getBoolean(app.absentmotion.fonts.FontLibrary.ANDROID_EMOJI, false)) 1 else 0
    )

    /** 0 = system, 1 = Android, 2 = iOS style. */
    var emojiStyle: Int
        get() = emojiStyleState
        set(value) { emojiStyleState = value.coerceIn(0, 2); prefs.edit().putInt(app.absentmotion.fonts.FontLibrary.EMOJI_STYLE, emojiStyleState).apply() }

    var androidEmoji: Boolean
        get() = emojiStyleState == 1
        set(value) { emojiStyle = if (value) 1 else 0 }

    // Screen recorder (Settings > Advanced): 0 = native size, else the
    // short side in pixels (480/720/1080/1440).
    private var recorderResolutionState by mutableIntStateOf(prefs.getInt("recorderResolution", 720))
    var recorderResolution: Int
        get() = recorderResolutionState
        set(value) { recorderResolutionState = value; prefs.edit().putInt("recorderResolution", value).apply() }
    private var recorderFpsState by mutableIntStateOf(prefs.getInt("recorderFps", 30))
    var recorderFps: Int
        get() = recorderFpsState
        set(value) { recorderFpsState = value; prefs.edit().putInt("recorderFps", value).apply() }
    private var recorderBitrateState by mutableIntStateOf(prefs.getInt("recorderBitrateMbps", 8))
    var recorderBitrateMbps: Int
        get() = recorderBitrateState
        set(value) { recorderBitrateState = value.coerceIn(1, 25); prefs.edit().putInt("recorderBitrateMbps", recorderBitrateState).apply() }
    private var recorderAudioState by mutableStateOf(prefs.getBoolean("recorderAudio", false))
    var recorderAudio: Boolean
        get() = recorderAudioState
        set(value) { recorderAudioState = value; prefs.edit().putBoolean("recorderAudio", value).apply() }

    private var previewCopiesState by mutableStateOf(prefs.getBoolean(app.absentmotion.media.VideoProxies.SETTING, true))

    var previewCopies: Boolean
        get() = previewCopiesState
        set(value) {
            previewCopiesState = value
            prefs.edit().putBoolean(app.absentmotion.media.VideoProxies.SETTING, value).apply()
            app.absentmotion.media.VideoProxies.settingChanged()
        }

    private var useProxiesState by mutableStateOf(prefs.getBoolean(app.absentmotion.media.VideoProxies.USE, previewCopiesState))

    var useProxies: Boolean
        get() = useProxiesState
        set(value) {
            useProxiesState = value
            prefs.edit().putBoolean(app.absentmotion.media.VideoProxies.USE, value).apply()
            app.absentmotion.media.VideoProxies.settingChanged()
        }

    private var proxySizeState by mutableIntStateOf(prefs.getInt(app.absentmotion.media.VideoProxies.SIZE, app.absentmotion.media.ProxyRules.SHORT_SIDE))

    var proxySize: Int
        get() = proxySizeState
        set(value) {
            proxySizeState = value
            prefs.edit().putInt(app.absentmotion.media.VideoProxies.SIZE, value).apply()
            app.absentmotion.media.VideoProxies.settingChanged()
        }

    private var proxyLimitState by mutableIntStateOf(app.absentmotion.media.VideoProxies.limitGb(context))

    var proxyLimitGb: Int
        get() = proxyLimitState
        set(value) {
            proxyLimitState = value
            prefs.edit().putInt(app.absentmotion.media.VideoProxies.LIMIT, value).apply()
            app.absentmotion.media.VideoProxies.limitChanged(context)
        }

    /** Extra online sources for TikTok/audio/Pinterest discovery. Default on;
     *  turn off from Settings > Extras if a source is slow or blocked. */
    private var extrasState by mutableStateOf(prefs.getBoolean("extras", true))
    var extras: Boolean
        get() = extrasState
        set(value) { extrasState = value; prefs.edit().putBoolean("extras", value).apply() }

    private var backgroundPreviewState by mutableStateOf(if (prefs.contains("backgroundPreview")) prefs.getBoolean("backgroundPreview", true) else null)

    /* Preview blur: 0 = off, 1 = fast, 2 = full. Only ever affects the live
     * preview; export renders its own shutter sampling at full quality.
     * Older builds stored a boolean "fullMotionBlur"; it is still written so a
     * downgrade keeps working, and read when no explicit mode is stored. */
    private var motionBlurModeState by mutableIntStateOf(
        if (prefs.contains("motionBlurMode")) prefs.getInt("motionBlurMode", 1).coerceIn(0, 2)
        else if (prefs.getBoolean("fullMotionBlur", false)) 2 else 1,
    )

    /** 0 none, 1 fast, 2 full. */
    var motionBlurMode: Int
        get() = motionBlurModeState
        set(value) {
            val mode = value.coerceIn(0, 2)
            motionBlurModeState = mode
            prefs.edit().putInt("motionBlurMode", mode).putBoolean("fullMotionBlur", mode == 2).apply()
        }

    /** True only in full-blur mode, as before. */
    var fullMotionBlur: Boolean
        get() = motionBlurModeState == 2
        set(value) { motionBlurMode = if (value) 2 else 1 }

    /** Blur is drawn at all. */
    val previewBlur: Boolean get() = motionBlurModeState != 0

    var backgroundPreview: Boolean
        get() = backgroundPreviewState ?: !lighterPreview
        set(value) { backgroundPreviewState = value; prefs.edit().putBoolean("backgroundPreview", value).apply() }

    private var highDetailModelsState by mutableStateOf(prefs.getBoolean("highDetailModels", false).also(::useModelDetail))

    var highDetailModels: Boolean
        get() = highDetailModelsState
        set(value) { highDetailModelsState = value; useModelDetail(value); prefs.edit().putBoolean("highDetailModels", value).apply() }

    private fun useModelDetail(high: Boolean) {
        app.absentmotion.media.ModelDetail.budget.value = if (high) app.absentmotion.media.MODEL_HIGH_DETAIL_BUDGET else app.absentmotion.media.MODEL_TRIANGLE_BUDGET
    }



    private var keepMediaCopiesState by mutableStateOf(prefs.getBoolean("keepMediaCopies", true))
    private var bundlesFolderState by mutableStateOf(prefs.getString("bundlesFolder", null))
    private var videoFolderState by mutableStateOf(prefs.getString("videoFolder", null))
    private var soundFolderState by mutableStateOf(prefs.getString("soundFolder", null))

    var communityCreator: String
        get() = prefs.getString("communityCreator", "").orEmpty()
        set(value) { prefs.edit().putString("communityCreator", value).apply() }

    var bundlesFolder: String?
        get() = bundlesFolderState
        set(value) { bundlesFolderState = value; prefs.edit().putString("bundlesFolder", value).apply() }

    var mcpEnabled: Boolean
        get() = mcpEnabledState
        set(value) { mcpEnabledState = value; prefs.edit().putBoolean("mcpEnabled", value).apply() }

    var mcpPort: Int
        get() = mcpPortState
        set(value) { mcpPortState = value.coerceIn(1024, 65535); prefs.edit().putInt("mcpPort", mcpPortState).apply() }

    var mcpToken: String
        get() = mcpTokenState
        set(value) { mcpTokenState = value.trim(); prefs.edit().putString("mcpToken", mcpTokenState).apply() }

    // Zernio (TikTok upload tool): API key + profile/account ids typed by the user.
    private var zernioApiKeyState by mutableStateOf(prefs.getString("zernioApiKey", "").orEmpty())
    var zernioApiKey: String
        get() = zernioApiKeyState
        set(value) { zernioApiKeyState = value.trim(); prefs.edit().putString("zernioApiKey", zernioApiKeyState).apply() }
    private var zernioProfileIdState by mutableStateOf(prefs.getString("zernioProfileId", "").orEmpty())
    var zernioProfileId: String
        get() = zernioProfileIdState
        set(value) { zernioProfileIdState = value.trim(); prefs.edit().putString("zernioProfileId", zernioProfileIdState).apply() }
    private var zernioAccountIdState by mutableStateOf(prefs.getString("zernioAccountId", "").orEmpty())
    var zernioAccountId: String
        get() = zernioAccountIdState
        set(value) { zernioAccountIdState = value.trim(); prefs.edit().putString("zernioAccountId", zernioAccountIdState).apply() }

    // Self-hosted upscale server (Tools → AI upscale → Cloud): base URL + token.
    private var upscaleServerUrlState by mutableStateOf(prefs.getString("upscaleServerUrl", "").orEmpty())
    var upscaleServerUrl: String
        get() = upscaleServerUrlState
        set(value) { upscaleServerUrlState = value.trim(); prefs.edit().putString("upscaleServerUrl", upscaleServerUrlState).apply() }
    private var upscaleServerTokenState by mutableStateOf(prefs.getString("upscaleServerToken", "").orEmpty())
    var upscaleServerToken: String
        get() = upscaleServerTokenState
        set(value) { upscaleServerTokenState = value.trim(); prefs.edit().putString("upscaleServerToken", upscaleServerTokenState).apply() }

    // Learned from the last served-spec check: TikTok laddered an API post
    // down, so future uploads default to the inbox-draft route.
    private var tiktokPreferDraftState by mutableStateOf(prefs.getBoolean("tiktokPreferDraft", false))
    var tiktokPreferDraft: Boolean
        get() = tiktokPreferDraftState
        set(value) { tiktokPreferDraftState = value; prefs.edit().putBoolean("tiktokPreferDraft", value).apply() }

    // Ladder fingerprint read back from TikTok's own delivered file data
    // (hydration fields + served-file container traits): original passthrough
    // vs re-encoded ladder, top rung, GOP, hash verification. The upload
    // optimizer adapts to whatever the current pipeline actually serves.
    private var tiktokFingerprintState by mutableStateOf(prefs.getString("tiktokFingerprint", "").orEmpty())
    var tiktokFingerprint: String
        get() = tiktokFingerprintState
        set(value) { tiktokFingerprintState = value; prefs.edit().putString("tiktokFingerprint", value).apply() }

    // Server-side TikTok pipeline profile (Community worker /api/tiktok-profile):
    // consensus traits aggregated from many devices' readbacks, refreshed in
    // the background so the optimizer adapts even when TikTok patches a lane.
    private var tiktokServerProfileState by mutableStateOf(prefs.getString("tiktokServerProfile", "").orEmpty())
    var tiktokServerProfile: String
        get() = tiktokServerProfileState
        set(value) { tiktokServerProfileState = value; prefs.edit().putString("tiktokServerProfile", value).apply() }

    // TikTok optimizer source: server-assisted (profile worker traits +
    // readback reporting) or local-only (this device's fingerprint + seed).
    private var tiktokOptimizerServerState by mutableStateOf(prefs.getBoolean("tiktokOptimizerServer", true))
    var tiktokOptimizerServer: Boolean
        get() = tiktokOptimizerServerState
        set(value) { tiktokOptimizerServerState = value; prefs.edit().putBoolean("tiktokOptimizerServer", value).apply() }

    // MCP permission groups (AureaMCP-style): groups the agent may use.
    // Stored as the comma-separated list of *disabled* groups; when the
    // preference is absent, only device_media starts disabled.
    private var mcpDisabledGroupsState by mutableStateOf(prefs.getString("mcpDisabledGroups", null))

    var mcpDisabledGroups: String?
        get() = mcpDisabledGroupsState
        set(value) { mcpDisabledGroupsState = value; prefs.edit().putString("mcpDisabledGroups", value).apply() }

    fun mcpGroupAllowed(group: String): Boolean {
        val disabled = mcpDisabledGroupsState?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: listOf("device_media")
        return group !in disabled
    }

    fun setMcpGroup(group: String, allowed: Boolean) {
        val current = mcpDisabledGroupsState?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toMutableSet()
            ?: mutableSetOf("device_media")
        if (allowed) current.remove(group) else current.add(group)
        mcpDisabledGroups = current.joinToString(",")
    }

    private var mcpAskEveryEditState by mutableStateOf(prefs.getBoolean("mcpAskEveryEdit", false))

    var mcpAskEveryEdit: Boolean
        get() = mcpAskEveryEditState
        set(value) { mcpAskEveryEditState = value; prefs.edit().putBoolean("mcpAskEveryEdit", value).apply() }

    /** The key is kept encrypted by Android Keystore, never in this preference file. */
    var geminiKey: String
        get() = app.absentmotion.ai.AgentSecrets.read(context)
        set(value) { app.absentmotion.ai.AgentSecrets.write(context, value) }

    var geminiModel: String
        get() = geminiModelState
        set(value) {
            geminiModelState = value.trim().ifBlank { app.absentmotion.ai.GeminiClient.DEFAULT_MODEL }
            prefs.edit().putString("geminiModel", geminiModelState).apply()
        }

    // Agent provider: gemini | claude | deepseek | openai | custom (the same
    // encrypted API key field is used for whichever provider is selected).
    private var agentProviderState by mutableStateOf(prefs.getString("agentProvider", "gemini").orEmpty().ifBlank { "gemini" })
    var agentProvider: String
        get() = agentProviderState
        set(value) { agentProviderState = value.trim().ifBlank { "gemini" }; prefs.edit().putString("agentProvider", agentProviderState).apply() }

    private var agentBaseUrlState by mutableStateOf(prefs.getString("agentBaseUrl", "").orEmpty())
    var agentBaseUrl: String
        get() = agentBaseUrlState
        set(value) { agentBaseUrlState = value.trim(); prefs.edit().putString("agentBaseUrl", agentBaseUrlState).apply() }

    // Simple MCP connect: plain HTTP on the LAN with the token in the URL
    // (no certificate or bearer-header setup in the client). Off = HTTPS.
    private var mcpSimpleState by mutableStateOf(prefs.getBoolean("mcpSimple", false))
    var mcpSimple: Boolean
        get() = mcpSimpleState
        set(value) { mcpSimpleState = value; prefs.edit().putBoolean("mcpSimple", value).apply() }

    var ignoredUpdate: String?
        get() = prefs.getString("ignoredUpdate", null)
        set(value) { prefs.edit().putString("ignoredUpdate", value).apply() }

    var videoFolder: String?
        get() = videoFolderState
        set(value) { videoFolderState = value; prefs.edit().putString("videoFolder", value).apply() }

    var soundFolder: String?
        get() = soundFolderState
        set(value) { soundFolderState = value; prefs.edit().putString("soundFolder", value).apply() }

    var keepMediaCopies: Boolean
        get() = keepMediaCopiesState
        set(value) { keepMediaCopiesState = value; prefs.edit().putBoolean("keepMediaCopies", value).apply() }

    var soundView: app.absentmotion.audio.SoundView
        get() = app.absentmotion.audio.SoundView.parse(prefs.getString("soundView", null))
        set(value) { prefs.edit().putString("soundView", value.text).apply() }

    private var weeklyBackupState by mutableStateOf(prefs.getBoolean("weeklyBackup", false))

    var weeklyBackup: Boolean
        get() = weeklyBackupState
        set(value) { weeklyBackupState = value; prefs.edit().putBoolean("weeklyBackup", value).apply() }

    private var checkUpdatesState by mutableStateOf(prefs.getBoolean("checkUpdates", true))
    private var updatesAskedState by mutableStateOf(prefs.getBoolean("updatesAsked", false))

    val checkUpdates: Boolean get() = checkUpdatesState
    val updatesAsked: Boolean get() = updatesAskedState
    val autoUpdateCheck: Boolean get() = updatesAskedState && checkUpdatesState

    fun chooseUpdates(on: Boolean) {
        checkUpdatesState = on
        updatesAskedState = true
        prefs.edit().putBoolean("checkUpdates", on).putBoolean("updatesAsked", true).apply()
    }

    private var newestVersionState by mutableStateOf(prefs.getString("newestVersion", null))
    private var newestLinkState by mutableStateOf(prefs.getString("newestLink", null))

    val newestVersion: String? get() = newestVersionState
    val newestLink: String? get() = newestLinkState

    fun rememberNewest(version: String, link: String) {
        newestVersionState = version
        newestLinkState = link
        prefs.edit().putString("newestVersion", version).putString("newestLink", link).apply()
    }

    var lastAutoBackup: Long
        get() = prefs.getLong("lastAutoBackup", 0L)
        set(value) { prefs.edit().putLong("lastAutoBackup", value).apply() }

    var autoBackupUri: String?
        get() = prefs.getString("autoBackupUri", null)
        set(value) { prefs.edit().putString("autoBackupUri", value).apply() }

    var autoBackupFailed: Boolean
        get() = prefs.getBoolean("autoBackupFailed", false)
        set(value) { prefs.edit().putBoolean("autoBackupFailed", value).apply() }

    var theme: String
        get() = themeState
        set(value) {
            themeState = value
            prefs.edit().putString("theme", value).apply()
            if (value == Themes.SYSTEM) systemDarkState = app.absentmotion.platform.systemDark(context)
            Am.palette = look()
        }

    var systemDark: Boolean
        get() = systemDarkState
        set(value) {
            systemDarkState = value
            if (themeState == Themes.SYSTEM) Am.palette = look()
        }

    val themes: List<Pair<String, UiText>>
        get() = listOf(Themes.SYSTEM to txt(R.string.theme_system)) + Palette.BuiltIn.map { it.first to builtInThemeName(it.first) } +
            listOfNotNull(customThemeState?.let { Themes.CUSTOM to if (it.isEmpty()) txt(R.string.theme_custom) else txt(R.string.theme_custom_named, it) })

    val themeLabel: UiText get() = themes.firstOrNull { it.first == themeState }?.second ?: builtInThemeName(Themes.DEFAULT)

    private fun builtInThemeName(id: String) = when (id) {
        "Daylight" -> txt(R.string.theme_daylight)
        "LightGreen" -> txt(R.string.theme_light_green)
        "Dark" -> txt(R.string.theme_dark)
        "Christmas" -> txt(R.string.theme_christmas)
        else -> txt(R.string.theme_light)
    }

    fun importTheme(text: String) {
        val imported = Themes.import(context, text)
        customThemeState = imported.name ?: ""
        theme = Themes.CUSTOM
    }

    private var savedSizesState by mutableStateOf(SavedSizes.decode(prefs.getString("savedSizes", null)))
    private var toolOrderState by mutableStateOf(app.absentmotion.ui.home.toolOrder(prefs.getString("toolOrder", null)?.split(',').orEmpty()))

    var savedSizes: List<SavedSize>
        get() = savedSizesState
        set(value) { savedSizesState = value; prefs.edit().putString("savedSizes", SavedSizes.encode(value)).apply() }

    var savedColours: List<Int>
        get() = savedColoursState
        set(value) { savedColoursState = value; prefs.edit().putString("savedColours", value.joinToString(",")).apply() }

    var toolOrder: List<String>
        get() = toolOrderState
        set(value) {
            val normalized = app.absentmotion.ui.home.toolOrder(value)
            toolOrderState = normalized
            prefs.edit().putString("toolOrder", normalized.joinToString(",")).apply()
        }

    private fun savedTools(key: String) = prefs.getString(key, null)?.split(',').orEmpty()
    private fun knownTools(): Set<String> = if (prefs.contains("toolsKnown")) savedTools("toolsKnown").toSet() else app.absentmotion.ui.home.DefaultToolOrder.toSet() - "merge"
    private var toolsHiddenState by mutableStateOf(
        if (prefs.contains("toolsHidden")) app.absentmotion.ui.home.toolSet(savedTools("toolsHidden") + (app.absentmotion.ui.home.DefaultHiddenTools - knownTools()))
        else app.absentmotion.ui.home.DefaultHiddenTools,
    )
    private var projectToolOrderState by mutableStateOf(app.absentmotion.ui.home.toolOrder(savedTools("projectToolOrder")))
    private var projectToolsHiddenState by mutableStateOf(app.absentmotion.ui.home.toolSet(savedTools("projectToolsHidden")))

    var toolsHidden: Set<String>
        get() = toolsHiddenState
        set(value) {
            toolsHiddenState = app.absentmotion.ui.home.toolSet(value)
            prefs.edit().putString("toolsHidden", toolsHiddenState.joinToString(",")).putString("toolsKnown", app.absentmotion.ui.home.DefaultToolOrder.joinToString(",")).apply()
        }

    var projectToolOrder: List<String>
        get() = projectToolOrderState
        set(value) { projectToolOrderState = app.absentmotion.ui.home.toolOrder(value); prefs.edit().putString("projectToolOrder", projectToolOrderState.joinToString(",")).apply() }

    var projectToolsHidden: Set<String>
        get() = projectToolsHiddenState
        set(value) { projectToolsHiddenState = app.absentmotion.ui.home.toolSet(value); prefs.edit().putString("projectToolsHidden", projectToolsHiddenState.joinToString(",")).apply() }

    private var quickSettingsState by mutableStateOf(app.absentmotion.ui.home.quickSettings(prefs.getString("quickSettings", null)?.split(',')))

    var quickSettings: List<String>
        get() = quickSettingsState
        set(value) { quickSettingsState = app.absentmotion.ui.home.quickSettings(value); prefs.edit().putString("quickSettings", quickSettingsState.joinToString(",")).apply() }

    var templateHints: Int
        get() = prefs.getInt("templateHints", 0)
        set(value) { prefs.edit().putInt("templateHints", value).apply() }

    var lookChosen: Boolean
        get() = prefs.getBoolean("lookChosen", false) || themeState != Themes.DEFAULT && themeState != Themes.SYSTEM
        set(value) { prefs.edit().putBoolean("lookChosen", value).apply() }

    var onboarding: Int
        get() = prefs.getInt("onboarding", 0)
        set(value) { prefs.edit().putInt("onboarding", value).apply() }

    private var whatsNewSeenState by mutableStateOf(prefs.getString("whatsNewSeen", null))

    var whatsNewSeen: String?
        get() = whatsNewSeenState
        set(value) { whatsNewSeenState = value; prefs.edit().putString("whatsNewSeen", value).apply() }

    private var tutorialStepState by mutableStateOf(prefs.getString("tutorialStep", null))

    var tutorialStep: String?
        get() = tutorialStepState
        set(value) { tutorialStepState = value; prefs.edit().putString("tutorialStep", value).apply() }

    var tutorialProject: String?
        get() = prefs.getString("tutorialProject", null)
        set(value) { prefs.edit().putString("tutorialProject", value).apply() }

    var tutorialAsk: Int
        get() = prefs.getInt("tutorialAsk", 0)
        set(value) { prefs.edit().putInt("tutorialAsk", value).apply() }

    var sortBy: String
        get() = sortByState
        set(value) { sortByState = value; prefs.edit().putString("sortBy", value).apply() }

    var newProject: NewProjectChoice
        get() = NewProjectChoice(
            prefs.getString("np.aspect", "1:1")!!, prefs.getInt("np.resolution", 1080),
            prefs.getInt("np.customWidth", 1280), prefs.getInt("np.customHeight", 720),
            prefs.getInt("np.fps", 60), prefs.getInt("np.background", 0),
        )
        set(v) = prefs.edit().putString("np.aspect", v.aspect).putInt("np.resolution", v.resolution)
            .putInt("np.customWidth", v.customWidth).putInt("np.customHeight", v.customHeight)
            .putInt("np.fps", v.fps).putInt("np.background", v.background).apply()

    companion object {
        const val LIGHTER_PREVIEW = "lighterPreview"

        /** Total device RAM from /proc/meminfo (0 when unavailable, e.g. desktop). */
        val ramBytes: Long by lazy {
            runCatching {
                java.io.File("/proc/meminfo").bufferedReader().useLines { lines ->
                    lines.firstOrNull { it.startsWith("MemTotal:") }
                        ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()
                }?.let { it * 1024L } ?: 0L
            }.getOrDefault(0L)
        }

        /** Phones with ~6 GB RAM or less (Helio G85 class and below) count as
         *  weak devices: lighter preview defaults, cheaper audio resampling,
         *  and no background preview cache by default. */
        fun isWeakDevice(): Boolean =
            app.absentmotion.platform.weakComputer() || ramBytes in 1..(6500L * 1024 * 1024)

        fun lighterPreview(context: Context): Boolean = context.getSharedPreferences("settings", Context.MODE_PRIVATE).let { prefs ->
            if (prefs.contains(LIGHTER_PREVIEW)) prefs.getBoolean(LIGHTER_PREVIEW, false) else isWeakDevice()
        }
        val LAYER_DURATIONS = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 20, 25, 30, 45, 60)
        fun vibrates(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("trimLimitVibration", true)
    }
}

enum class PreviewQuality(val divisor: Int, @StringRes val label: Int) {
    Full(1, R.string.settings_preview_full), Half(2, R.string.settings_preview_half), Quarter(4, R.string.settings_preview_quarter),
    Eighth(8, R.string.settings_preview_eighth), Sixteenth(16, R.string.settings_preview_sixteenth);

    companion object {
        fun of(stored: String?, draft: Boolean): PreviewQuality = chosen(stored, draft) ?: Full
        fun chosen(stored: String?, draft: Boolean): PreviewQuality? = entries.firstOrNull { it.name == stored } ?: if (draft) Half else null
    }
}

/** Preview/media engine: system decoders, FFamp native readers, or Hone
 *  (FFamp-first with Standard fallback + optimized preview; export unchanged). */
enum class PreviewEngine { Standard, Ffamp, Hone }

data class NewProjectChoice(
    val aspect: String,
    val resolution: Int,
    val customWidth: Int,
    val customHeight: Int,
    val fps: Int,
    val background: Int,
)

data class SavedSize(val name: String, val width: Int, val height: Int) {
    val label get() = "$width × $height"
}

object SavedSizes {
    const val MAX_NAME = 40

    fun with(list: List<SavedSize>, name: String, width: Int, height: Int): List<SavedSize> {
        val clean = name.trim().take(MAX_NAME).ifEmpty { "$width × $height" }
        val size = SavedSize(clean, width, height)
        return listOf(size) + list.filterNot { it == size }
    }

    fun renamed(list: List<SavedSize>, size: SavedSize, name: String): List<SavedSize> {
        val clean = name.trim().take(MAX_NAME).ifEmpty { return list }
        return list.map { if (it == size) it.copy(name = clean) else it }
    }

    fun without(list: List<SavedSize>, size: SavedSize): List<SavedSize> = list.filterNot { it == size }

    fun encode(list: List<SavedSize>): String = JSONArray().also { array ->
        list.forEach { array.put(JSONObject().put("n", it.name).put("w", it.width).put("h", it.height)) }
    }.toString()

    fun decode(text: String?): List<SavedSize> = runCatching {
        val array = JSONArray(text ?: return emptyList())
        (0 until array.length()).mapNotNull { i ->
            runCatching {
                val o = array.getJSONObject(i)
                val w = o.getInt("w")
                val h = o.getInt("h")
                if (w in 1..8192 && h in 1..8192) SavedSize(o.getString("n"), w, h) else null
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
}
