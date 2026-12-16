package androidx.media3.transformer

import android.content.Context
import app.absentmotion.desk.DeskProbe
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.Smoothing
import app.absentmotion.export.frameCount
import app.absentmotion.export.frameTimeMs
import app.absentmotion.media.FrameSinkSpec
import app.absentmotion.media.MediaEngine
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

class Composition
class ExportResult
class ExportException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)
class ProgressHolder {
    var progress: Int = 0
}

class Effects(val audioEffects: List<Any>, val videoEffects: List<Any>)

class VideoEncoderSettings(
    val bitrate: Int = 0,
    val iFrameIntervalSeconds: Float = 1f,
    val profile: Int = 0,
    val level: Int = 0,
) {
    class Builder {
        private var bitrate = 0
        private var iFrame = 1f
        private var profile = 0
        private var level = 0
        fun setBitrate(bitrate: Int): Builder = apply { this.bitrate = bitrate }
        fun setiFrameIntervalSeconds(seconds: Float): Builder = apply { iFrame = seconds }
        fun setEncodingProfileLevel(profile: Int, level: Int): Builder = apply { this.profile = profile; this.level = level }
        fun build(): VideoEncoderSettings = VideoEncoderSettings(bitrate, iFrame, profile, level)
    }
}

class AudioEncoderSettings(val bitrate: Int = 0) {
    class Builder {
        private var bitrate = 0
        fun setBitrate(bitrate: Int): Builder = apply { this.bitrate = bitrate }
        fun build(): AudioEncoderSettings = AudioEncoderSettings(bitrate)
    }
}

class DefaultEncoderFactory(
    val context: Context,
    val videoSettings: VideoEncoderSettings,
    val audioSettings: AudioEncoderSettings,
) {
    class Builder(private val context: Context) {
        private var video = VideoEncoderSettings()
        private var audio = AudioEncoderSettings()
        fun setRequestedVideoEncoderSettings(settings: VideoEncoderSettings): Builder = apply { video = settings }
        fun setRequestedAudioEncoderSettings(settings: AudioEncoderSettings): Builder = apply { audio = settings }
        fun build(): DefaultEncoderFactory = DefaultEncoderFactory(context, video, audio)
    }
}

class EditedMediaItem(
    val mediaItem: androidx.media3.common.MediaItem,
    val effects: Effects?,
    val frameRate: Int?,
) {
    class Builder(private val mediaItem: androidx.media3.common.MediaItem) {
        private var effects: Effects? = null
        private var frameRate: Int? = null
        fun setEffects(effects: Effects): Builder = apply { this.effects = effects }
        fun setFrameRate(frameRate: Int): Builder = apply { this.frameRate = frameRate }
        fun build(): EditedMediaItem = EditedMediaItem(mediaItem, effects, frameRate)
    }
}

/**
 * Desktop Transformer backed by the FFamp engine: renders the source through
 * a one-layer scene (presentation fit + optional rotation) into the FFamp
 * frame sink, mirroring the media3 pipeline the shared code drives.
 */
class Transformer private constructor(
    private val context: Context,
    private val factory: DefaultEncoderFactory?,
    private val listener: Listener?,
) {
    interface Listener {
        fun onCompleted(composition: Composition, exportResult: ExportResult)
        fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException)
        fun onFallbackApplied(composition: Composition, fallbackComposition: Composition) {}
    }

    class Builder(private val context: Context) {
        private var factory: DefaultEncoderFactory? = null
        private var listener: Listener? = null
        fun setVideoMimeType(mimeType: String): Builder = this
        fun setAudioMimeType(mimeType: String): Builder = this
        fun setEncoderFactory(factory: DefaultEncoderFactory): Builder = apply { this.factory = factory }
        fun addListener(listener: Listener): Builder = apply { this.listener = listener }
        fun build(): Transformer = Transformer(context, factory, listener)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var percent = 0

    fun start(item: EditedMediaItem, outputPath: String) {
        job?.cancel()
        percent = 0
        job = scope.launch {
            try {
                transcode(item, File(outputPath))
                percent = 100
                listener?.onCompleted(Composition(), ExportResult())
            } catch (e: Exception) {
                listener?.onError(Composition(), ExportResult(), ExportException(e.message, e))
            }
        }
    }

    fun getProgress(holder: ProgressHolder): Int {
        holder.progress = percent
        return 0
    }

    fun cancel() {
        job?.cancel()
    }

    private suspend fun transcode(item: EditedMediaItem, output: File) {
        val input = item.mediaItem.uri.toFile() ?: throw IllegalArgumentException("Unreadable input")
        val probe = DeskProbe.of(input)
        val video = probe.video ?: throw IllegalArgumentException("No video track")
        val presentation = item.effects?.videoEffects?.filterIsInstance<androidx.media3.effect.Presentation>()?.firstOrNull()
        val rotation = item.effects?.videoEffects?.filterIsInstance<androidx.media3.effect.ScaleAndRotateTransformation>()?.firstOrNull()?.degrees?.toInt() ?: 0
        val targetW = presentation?.width ?: video.width
        val targetH = presentation?.height ?: video.height
        val fps = (item.frameRate?.toDouble() ?: video.fps.takeIf { it > 0.0 } ?: 30.0).coerceIn(1.0, 240.0)
        val swapped = rotation == 90 || rotation == 270
        val srcW = if (swapped) video.height else video.width
        val srcH = if (swapped) video.width else video.height
        val fit = minOf(targetW.toDouble() / max(srcW, 1), targetH.toDouble() / max(srcH, 1))
        fun even(v: Double) = max(2, (v / 2).roundToInt() * 2)
        val dw = even(srcW * fit)
        val dh = even(srcH * fit)
        val durMs = (probe.durationUs / 1000).toInt().coerceAtLeast(1)
        val uri = input.toURI().toString()
        val media = MediaDeclaration(XmlNode("media", linkedMapOf(
            "uri" to uri, "type" to "video/mp4",
            "width" to "${video.width}", "height" to "${video.height}",
            "duration" to "$durMs", "orientation" to "0",
            "fps" to app.absentmotion.model.fpsText(fps.toFloat()),
        )))
        val transforms = buildList {
            add(XmlNode("location", mapOf("value" to "${targetW / 2f},${targetH / 2f},0")))
            if (rotation != 0) add(XmlNode("rotation", mapOf("value" to "$rotation")))
        }
        val clip = XmlNode("shape", linkedMapOf(
            "id" to "1", "startTime" to "0", "endTime" to "$durMs",
            "fillType" to "media", "mediaFillMode" to "stretch", "s" to ".rect",
            "fillVideo" to uri, "inTime" to "0", "outTime" to "$durMs",
        ), listOf(
            XmlNode("transform", children = transforms),
            XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to "${dw / 2f},${dh / 2f}")),
        ))
        val scene = Scene.create("tiktok-transcode", targetW, targetH, fps.roundToInt().coerceAtLeast(1), 0xFF000000.toInt())
            .withMedia(media).add(Layer(clip))
        val frames = minOf((durMs / 1000.0 * fps).roundToInt().coerceAtLeast(1), frameCount(scene, fps.roundToInt()))
        val engine = EngineThread(0xFF000000.toInt(), context)
        try {
            val sink = MediaEngine.current.frameSink(
                output,
                FrameSinkSpec(targetW, targetH, "rgba", "${fps.roundToInt()}", null, input, "0", "${durMs / 1000.0}", null),
            )
            try {
                val stream = sink.output.buffered(1 shl 20)
                engine.exportSession(scene, Smoothing(), fps.roundToInt()) {
                    for (index in 0 until frames) {
                        currentCoroutineContext().ensureActive()
                        val pixels = checkNotNull(still(frameTimeMs(scene, fps.roundToInt(), index), targetW, targetH)) { "frame render failed" }
                        stream.write(pixels)
                        percent = (100L * (index + 1) / frames).toInt()
                    }
                }
                stream.flush()
                check(runInterruptible(Dispatchers.IO) { sink.finish() }) { "encode failed" }
            } finally {
                sink.close()
            }
        } finally {
            engine.close()
        }
    }
}
