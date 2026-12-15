package app.absentmotion.audio

import app.absentmotion.model.finiteFloat
import app.absentmotion.model.finiteDouble
import app.absentmotion.model.Layer
import app.absentmotion.model.remapped
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.XmlNode
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.loopStart
import app.absentmotion.model.valueAt
import kotlin.math.ceil
import kotlin.math.abs
import app.absentmotion.model.LayerTrack
import app.absentmotion.model.layerTracks

val GainRef = PropRef(PropRef.Kind.Child, "gain")

const val MAX_GAIN = 5f

const val STEREO_LEVEL_MAX = 10f

val StereoLeftLevelRef = PropRef(PropRef.Kind.Property, "stereoLeftLevel")
val StereoRightLevelRef = PropRef(PropRef.Kind.Property, "stereoRightLevel")
val StereoLeftPanRef = PropRef(PropRef.Kind.Property, "stereoLeftPan")
val StereoRightPanRef = PropRef(PropRef.Kind.Property, "stereoRightPan")
val StereoInvertRef = PropRef(PropRef.Kind.Property, "stereoInvertPhase")

/** One stereo-mixer pose. Levels are linear gain (100% = 1), pans are -1..1. */
data class StereoMix(
    val leftLevel: Float = 1f,
    val rightLevel: Float = 1f,
    val leftPan: Float = -1f,
    val rightPan: Float = 1f,
    val invert: Boolean = false,
) {
    val leftLevelPercent: Float get() = leftLevel * 100f
    val rightLevelPercent: Float get() = rightLevel * 100f
    val leftPanPercent: Float get() = leftPan * 100f
    val rightPanPercent: Float get() = rightPan * 100f

    /** Input-to-output coefficients for the left and right input channels. */
    fun gains(): FloatArray {
        val ll = leftLevel.coerceIn(0f, STEREO_LEVEL_MAX) * (1f - leftPan.coerceIn(-1f, 1f).coerceAtLeast(0f))
        val lr = leftLevel.coerceIn(0f, STEREO_LEVEL_MAX) * (1f + leftPan.coerceIn(-1f, 1f).coerceAtMost(0f))
        val rl = rightLevel.coerceIn(0f, STEREO_LEVEL_MAX) * (1f - rightPan.coerceIn(-1f, 1f).coerceAtLeast(0f))
        val rr = rightLevel.coerceIn(0f, STEREO_LEVEL_MAX) * (1f + rightPan.coerceIn(-1f, 1f).coerceAtMost(0f))
        return if (invert) floatArrayOf(ll, -lr, rl, -rr) else floatArrayOf(ll, lr, rl, rr)
    }
}

val Layer.stereoMix: StereoMix get() = StereoMix(
    leftLevel = element(StereoLeftLevelRef)?.valueAt(t)?.finiteFloat()?.coerceIn(0f, STEREO_LEVEL_MAX) ?: 1f,
    rightLevel = element(StereoRightLevelRef)?.valueAt(t)?.finiteFloat()?.coerceIn(0f, STEREO_LEVEL_MAX) ?: 1f,
    leftPan = element(StereoLeftPanRef)?.valueAt(t)?.finiteFloat()?.coerceIn(-1f, 1f) ?: -1f,
    rightPan = element(StereoRightPanRef)?.valueAt(t)?.finiteFloat()?.coerceIn(-1f, 1f) ?: 1f,
    invert = element(StereoInvertRef)?.valueAt(t)?.trim()?.let { it == "true" || it == "1" } ?: false,
)

val Layer.gain: Float get() = element(GainRef)?.valueAt(t)?.finiteFloat() ?: 1f

val XmlNode.mutes: Boolean get() = !isKeyframed && (this["value"]?.finiteFloat() ?: 1f) <= 0f

val Layer.keepPitch: Boolean get() = node["keepPitch"] == "true"

val Layer.soundUri: String? get() = if (kind == "audio") node["src"] else mediaFill?.takeIf { it.video }?.uri

internal class AudioClip(layer: Layer, val uri: String, private val track: LayerTrack? = null, durationMs: Double = Double.POSITIVE_INFINITY, val id: Long = layer.id) {
    val startMs = track?.startMs ?: layer.startTime
    val endMs = track?.endMs ?: (layer.endTime + 1)
    private val nestedWindow = track?.linearAudioWindow()
    private val audioStart = nestedWindow?.first ?: startMs.toDouble()
    val audioEnd = nestedWindow?.second ?: endMs.toDouble()

    fun overlapsAudio(from: Double, until: Double): Boolean = until > audioStart && from < audioEnd && audioStart < audioEnd

    val inMs = layer.loopStart?.toDouble() ?: layer.node["inTime"]?.finiteDouble() ?: 0.0
    private val declaredOutMs = layer.node["outTime"]?.finiteDouble()
    @Volatile private var sourceEndMs = durationMs
    val outMs: Double get() = declaredOutMs ?: sourceEndMs

    fun resolveDuration(durationUs: Long) { if (durationUs > 0) sourceEndMs = durationUs / 1000.0 }
    val loop = layer.node["loop"] == "true"
    val keepPitch = layer.keepPitch
    val fx = layer.audioEffects.spec()
    private val effects = layer.audioEffects
    private val fxKeyed = effects.any { it.animated }
    private val timing = VideoTiming(layer)
    private val gainLayer = layer
    private val length = (layer.endTime - layer.startTime).coerceAtLeast(1).toFloat()

    fun gainAt(projectMs: Double): Float =
        gainLayer.copy(t = (((track?.timeAt(projectMs, false, false)?.ms ?: projectMs) - gainLayer.startTime) / length).toFloat()).gain.coerceIn(0f, MAX_GAIN)

    /** Stereo-mixer gains [ll, lr, rl, rr] at a project time, or null when identity (untouched). */
    fun stereoAt(projectMs: Double): FloatArray? {
        val gains = gainLayer.copy(t = (((track?.timeAt(projectMs, false, false)?.ms ?: projectMs) - gainLayer.startTime) / length).toFloat()).stereoMix.gains()
        return if (gains[0] == 1f && gains[1] == 0f && gains[2] == 0f && gains[3] == 1f) null else gains
    }

    private fun stereoPair(aMs: Double, bMs: Double): Pair<FloatArray?, FloatArray?> {
        val a = stereoAt(aMs); val b = stereoAt(bMs)
        return if (a == null && b == null) null to null else (a ?: floatArrayOf(1f, 0f, 0f, 1f)) to (b ?: floatArrayOf(1f, 0f, 0f, 1f))
    }

    fun fxAt(projectMs: Double): FxSpec? =
        if (!fxKeyed) fx else effects.specAt((((track?.timeAt(projectMs, false, false)?.ms ?: projectMs) - gainLayer.startTime) / length).toFloat())

    fun mediaAt(projectMs: Double): Double = timing.mediaMs((track?.timeAt(projectMs, false, false)?.ms ?: projectMs) - gainLayer.startTime)

    fun cue(t0: Double): Pair<Double, Boolean> {
        val at = maxOf(t0, startMs.toDouble())
        val local = (track?.timeAt(at, false, false)?.ms ?: at) - gainLayer.startTime
        return wrap(timing.mediaMs(maxOf(local, 0.0))) to (t0 < startMs || local < 0)
    }

    fun wrap(media: Double): Double {
        if (!loop || outMs.isInfinite()) return media
        val span = (outMs - inMs).coerceAtLeast(1.0)
        return inMs + ((media - inMs) % span + span) % span
    }

    fun span(t0: Double, n: Int, dt: Double, after: Int = 0): Span? {
        if (track != null) return nestedSpan(t0, n, dt, after)
        val from = ceil((startMs - t0) / dt).toInt().coerceIn(after, n)
        var to = ceil((endMs - t0) / dt).toInt().coerceIn(0, n)
        if (to <= from) return null
        val a = t0 + from * dt
        val first = mediaAt(a)
        val pos = wrap(first)
        val step = (mediaAt(t0 + to * dt) - first) / (to - from)
        val mark = when {
            step == 0.0 -> Double.NaN
            pos >= inMs && pos < outMs -> if (step > 0) outMs else inMs
            pos < inMs && step > 0 -> inMs
            pos >= outMs && step < 0 -> outMs
            else -> Double.NaN
        }
        val samples = ceil((mark - pos) / step).coerceAtLeast(1.0)
        if (samples < to - from) to = from + samples.toInt()
        val b = t0 + to * dt
        val (sgA, sgB) = stereoPair(a, b)
        return Span(from, to, pos, step, gainAt(a), gainAt(b), a - startMs, (endMs - startMs).toDouble(),
            inMedia = pos >= inMs && pos < outMs, sg0 = sgA, sg1 = sgB, gains = gainCurve(a, to - from, to - from, dt))
    }

    private fun nestedSpan(t0: Double, n: Int, dt: Double, after: Int): Span? {
        val source = track ?: return null
        var from = maxOf(after, (ceil((audioStart - t0) / dt) - 1).toInt())
        val until = minOf(n.toDouble(), ceil((audioEnd - t0) / dt) + 1).toInt()
        while (from < until && source.timeAt(t0 + from * dt, true, false) == null) from++
        if (from >= until) return null
        val at = t0 + from * dt
        val local = source.timeAt(at, true, false)!!
        val raw = timing.mediaMs(local.ms - gainLayer.startTime)
        val pos = wrap(raw)
        val step = timing.speed(local.ms - gainLayer.startTime) * local.rate * dt
        val inMedia = pos >= inMs && pos < outMs && local.rate > 0
        var to = from + 1
        while (to < n) {
            val next = source.timeAt(t0 + to * dt, true, false) ?: break
            val media = wrap(timing.mediaMs(next.ms - gainLayer.startTime))
            if ((media >= inMs && media < outMs && next.rate > 0) != inMedia ||
                abs(media - (pos + step * (to - from))) > maxOf(0.01, abs(step) * 0.05)) break
            to++
        }
        val (sgA, sgB) = stereoPair(at, t0 + (to - 1) * dt)
        return Span(from, to, pos, step, gainAt(at), gainAt(t0 + (to - 1) * dt),
            local.ms - gainLayer.startTime, length.toDouble(), inMedia, sg0 = sgA, sg1 = sgB, gains = gainCurve(at, to - from, to - from - 1, dt))
    }

    private fun gainCurve(start: Double, count: Int, last: Int, dt: Double): FloatArray? {
        if (count <= GAIN_STEP) return null
        val points = FloatArray((count + GAIN_STEP - 1) / GAIN_STEP + 1) { gainAt(start + minOf(it * GAIN_STEP, last) * dt) }
        return points.takeIf { p -> p.any { it != p[0] } }
    }

    class Span(
        val from: Int, val to: Int, val pos: Double, val step: Double, val g0: Float, val g1: Float,
        val clipMs0: Double, val lengthMs: Double,
        val inMedia: Boolean,
        val sg0: FloatArray? = null, val sg1: FloatArray? = null,
        val gains: FloatArray? = null,
    )

    companion object {
        const val GAIN_STEP = 64

        fun of(scene: Scene, wait: Boolean = true): List<AudioClip> {
            val used = HashSet<Long>()
            fun unique(key: Long): Long = generateSequence(key) { it + 1 }.first(used::add)
            return scene.layerTracks().flatMap { track ->
                val layer = track.layer
                val uri = layer.soundUri
                val media = uri?.let { scene.media(it) ?: track.scene.media(it) }
                val instance = track.parents.fold(layer.id) { key, (parent, _) -> key * 31 + parent.id }
                val key = unique(instance)
                val blipKey = unique(instance or (1L shl 62))
                listOfNotNull(
                    if (uri == null || layer.hidden || layer.remapped || layer.element(GainRef)?.mutes == true || media?.node?.get("audio") == "none") null
                    else AudioClip(layer, uri, track.takeIf { it.parents.isNotEmpty() }, media?.duration?.takeIf { it > 0 }?.div(1000.0) ?: Double.POSITIVE_INFINITY, key),
                    TextBlips.clip(layer, track.takeIf { it.parents.isNotEmpty() }, wait, blipKey),
                )
            }
        }
    }
}
