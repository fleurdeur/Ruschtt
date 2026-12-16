package app.absentmotion.ai

import android.content.Context
import android.net.Uri
import app.absentmotion.R
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.MotionBlur
import app.absentmotion.export.SmoothLevel
import app.absentmotion.export.Smoothing
import app.absentmotion.export.frameCount
import app.absentmotion.export.frameTimeMs
import app.absentmotion.i18n.AppText
import app.absentmotion.library.openableUri
import app.absentmotion.media.FrameSinkSpec
import app.absentmotion.media.MediaEngine
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.fpsText
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal suspend fun desktopClipSmooth(context: Context, layer: Layer, media: MediaDeclaration, projectFps: Int, smoothing: Smoothing,
                                       providedEngine: EngineThread? = null, progress: AiProgress): AiMedia {
    val fill = checkNotNull(layer.mediaFill?.takeIf { it.video }) { AppText.get(R.string.ai_select_video_layer) }
    val plan = checkNotNull(smoothPlan(layer, media, projectFps, smoothing)) { AppText.get(R.string.smooth_nothing) }
    check(plan.seconds <= MAX_MATTE_SECONDS) { AppText.get(R.string.ai_clip_too_long, (MAX_MATTE_SECONDS / 60).toString()) }
    check(plan.frames <= MAX_SMOOTH_FRAMES) { AppText.get(R.string.smooth_too_many_frames, MAX_SMOOTH_FRAMES.toString()) }
    check(plan.width.toLong() * plan.height <= 16_000_000L) { AppText.get(R.string.ai_unable_to_process) }
    val input = Uri.parse(openableUri(fill.uri)).toFile() ?: error(AppText.get(R.string.ai_unable_to_process))
    val start = String.format(Locale.US, "%.6f", plan.fromMs / 1000.0)
    val span = String.format(Locale.US, "%.6f", plan.seconds)
    val file = aiFile(context, "mp4")
    check(file.parentFile!!.usableSpace >= plan.bytes * 2) { AppText.get(R.string.ai_not_enough_storage, (plan.bytes * 2 / 1_000_000).toString()) }
    val scene = smoothScene(fill, media, plan)
    val frames = minOf(plan.frames, frameCount(scene, plan.fps))
    val engine = providedEngine ?: EngineThread(0xff000000.toInt(), context)
    var success = false
    try {
        progress(0f, AppText.get(R.string.ai_preparing))
        val sink = MediaEngine.current.frameSink(file, FrameSinkSpec(plan.width, plan.height, "rgba", "${plan.fps}", null, input, start, span, span))
        try {
            val output = sink.output.buffered(1 shl 20)
            engine.exportSession(scene, smoothing.copy(blurScale = plan.blurScale), plan.fps) {
                for (index in 0 until frames) {
                    currentCoroutineContext().ensureActive()
                    val pixels = checkNotNull(still(frameTimeMs(scene, plan.fps, index), plan.width, plan.height)) { AppText.get(R.string.ai_unable_to_process) }
                    output.write(pixels)
                    progress(0.98f * (index + 1) / frames, AppText.get(R.string.smooth_frame, (index + 1).toString(), frames.toString()))
                }
            }
            output.flush()
            check(runInterruptible(Dispatchers.IO) { sink.finish() }) { AppText.get(R.string.ai_unable_to_process) }
        } finally { sink.close() }
        progress(0.99f, AppText.get(R.string.smooth_saving))
        success = true
        return aiMedia(context, file, "video/mp4", mapOf("width" to "${plan.width}", "height" to "${plan.height}", "duration" to "${(plan.seconds * 1_000_000).toLong()}",
            "fps" to fpsText(plan.fps.toFloat()), "orientation" to "${media.orientation}"))
    } finally {
        if (providedEngine == null) engine.close()
        if (!success) file.delete()
    }
}

internal suspend fun desktopSlowmo(
    context: Context,
    uri: String,
    media: MediaDeclaration,
    fromMs: Int,
    spanMs: Int,
    options: SlowmoOptions,
    upright: Boolean,
    providedEngine: EngineThread? = null,
    progress: AiProgress,
): AiMedia {
    val plan = checkNotNull(slowmoPlan(media.width, media.height, media.orientation, fromMs, spanMs, options, upright)) { AppText.get(R.string.ai_unable_to_process) }
    check(plan.outputSeconds <= MAX_MATTE_SECONDS) { AppText.get(R.string.ai_clip_too_long, (MAX_MATTE_SECONDS / 60).toString()) }
    check(plan.frames <= MAX_SMOOTH_FRAMES) { AppText.get(R.string.smooth_too_many_frames, MAX_SMOOTH_FRAMES.toString()) }
    check(plan.width.toLong() * plan.height <= 16_000_000L) { AppText.get(R.string.ai_unable_to_process) }
    val file = aiFile(context, "mp4")
    check(file.parentFile!!.usableSpace >= plan.bytes * 2) { AppText.get(R.string.ai_not_enough_storage, (plan.bytes * 2 / 1_000_000).toString()) }
    val scene = slowmoScene(uri, media, plan)
    val frames = minOf(plan.frames, frameCount(scene, plan.fps))
    val engine = providedEngine ?: EngineThread(0xff000000.toInt(), context)
    var success = false
    try {
        progress(0f, AppText.get(R.string.ai_preparing))
        val sink = MediaEngine.current.frameSink(file, FrameSinkSpec(plan.width, plan.height, "rgba", "${plan.fps}", null, null, null, null, null))
        try {
            val output = sink.output.buffered(1 shl 20)
            engine.exportSession(scene, options.smoothing, plan.fps) {
                for (index in 0 until frames) {
                    currentCoroutineContext().ensureActive()
                    val pixels = checkNotNull(still(frameTimeMs(scene, plan.fps, index), plan.width, plan.height)) { AppText.get(R.string.ai_unable_to_process) }
                    output.write(pixels)
                    progress(0.98f * (index + 1) / frames, AppText.get(R.string.smooth_frame, (index + 1).toString(), frames.toString()))
                }
            }
            output.flush()
            check(runInterruptible(Dispatchers.IO) { sink.finish() }) { AppText.get(R.string.ai_unable_to_process) }
        } finally { sink.close() }
        progress(0.99f, AppText.get(R.string.smooth_saving))
        success = true
        return aiMedia(context, file, "video/mp4", mapOf(
            "width" to "${plan.width}", "height" to "${plan.height}",
            "duration" to "${(plan.outputSeconds * 1_000_000).toLong()}",
            "fps" to fpsText(plan.fps.toFloat()),
            "orientation" to "${if (upright) 0 else media.orientation}",
        ))
    } finally {
        if (providedEngine == null) engine.close()
        if (!success) file.delete()
    }
}

// Slowmo planning for the standalone clip tool. Ruschtt's shared ClipSmooth
// carries the in-project smoothing plan; these mirror the upstream helpers
// the desktop tool was written against.
internal enum class SlowmoModel(val level: SmoothLevel) {
    Fast(SmoothLevel.Low), Best(SmoothLevel.High)
}

internal data class SlowmoOptions(
    val speed: Float = 0.5f,
    val fps: Int = 60,
    val model: SlowmoModel = SlowmoModel.Fast,
    val blur: MotionBlur = MotionBlur.Off,
) {
    val smoothing: Smoothing get() = Smoothing(FrameInterpolation.Ai, model.level, blur)
}

internal data class SlowmoPlan(
    val fps: Int,
    val frames: Int,
    val width: Int,
    val height: Int,
    val sourceSeconds: Double,
    val outputSeconds: Double,
    val fromMs: Int,
    val speed: Float,
    val orientation: Int,
) {
    val bitrate: Int get() = (width.toLong() * height * fps / 5).coerceIn(2_000_000, 120_000_000).toInt()
    val bytes: Long get() = (bitrate / 8.0 * outputSeconds).roundToLong() + 1_000_000
}

private const val DESK_MAX_SMOOTH_SIDE = 1080

internal fun slowmoPlan(mediaWidth: Int, mediaHeight: Int, orientation: Int, fromMs: Int, spanMs: Int, options: SlowmoOptions, upright: Boolean): SlowmoPlan? {
    if (mediaWidth <= 0 || mediaHeight <= 0 || spanMs <= 0) return null
    val turn = ((orientation % 360) + 360) % 360
    val swapped = upright && (turn == 90 || turn == 270)
    val rawW = if (swapped) mediaHeight else mediaWidth
    val rawH = if (swapped) mediaWidth else mediaHeight
    val k = min(1.0, DESK_MAX_SMOOTH_SIDE.toDouble() / min(rawW, rawH))
    fun even(v: Double) = max(2, (v / 2).roundToInt() * 2)
    val speed = options.speed.coerceIn(0.05f, 1f)
    val srcSec = (spanMs / 1000.0).coerceAtLeast(0.05)
    val outSec = srcSec / speed
    val fps = options.fps.coerceIn(1, 240)
    val frames = (outSec * fps).roundToInt().coerceAtLeast(2)
    return SlowmoPlan(fps, frames, even(rawW * k), even(rawH * k), srcSec, outSec, fromMs.coerceAtLeast(0), speed, if (upright) turn else 0)
}

internal fun slowmoScene(uri: String, media: MediaDeclaration, plan: SlowmoPlan): Scene {
    val srcSpan = (plan.sourceSeconds * 1000.0).roundToInt().coerceAtLeast(1)
    val outSpan = (plan.outputSeconds * 1000.0).roundToInt().coerceAtLeast(1)
    val swapped = plan.orientation == 90 || plan.orientation == 270
    val shapeW = if (swapped) plan.height / 2f else plan.width / 2f
    val shapeH = if (swapped) plan.width / 2f else plan.height / 2f
    val transforms = buildList {
        add(XmlNode("location", mapOf("value" to "${plan.width / 2f},${plan.height / 2f},0")))
        if (plan.orientation != 0) add(XmlNode("rotation", mapOf("value" to "${plan.orientation}")))
    }
    val speedAttr = String.format(Locale.US, "%.4f", plan.speed)
    val clip = XmlNode("shape", linkedMapOf(
        "id" to "1", "startTime" to "0", "endTime" to "$outSpan", "speed" to speedAttr,
        "fillType" to "media", "mediaFillMode" to "stretch", "s" to ".rect",
        "fillVideo" to uri, "inTime" to "${plan.fromMs}", "outTime" to "${plan.fromMs + srcSpan}",
    ), listOf(
        XmlNode("transform", children = transforms),
        XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to "$shapeW,$shapeH")),
    ))
    return Scene.create("slowmo", plan.width, plan.height, plan.fps, 0xFF000000.toInt()).withMedia(media).add(Layer(clip))
}
