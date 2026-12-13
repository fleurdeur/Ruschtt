package app.absentmotion.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.Pt
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.finiteFloat
import app.absentmotion.model.formatFloats
import app.absentmotion.model.keyframes
import app.absentmotion.model.withKeyframes
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Motion Sculpt session (Aurea-style): the finger drag on the preview is
 * recorded as `(t, dx, dy)` offsets from the grab point, smoothed and
 * resampled, then baked as ordinary location keyframes. The raw samples
 * and settings are stored in a `<sculpt>` child of the location element
 * so an existing sculpt can be re-edited later.
 */
enum class SculptStage { Choose, Setup, Ready, Recording, Review }

data class SculptSample(val t: Float, val dx: Float, val dy: Float)

class SculptSession(val layerId: Long) {
    var stage by mutableStateOf(SculptStage.Setup)
    var durationSec by mutableFloatStateOf(1.5f)
    var freeDuration by mutableStateOf(true)
    var smoothing by mutableFloatStateOf(0.5f)
    var intensity by mutableFloatStateOf(1f)
    var detail by mutableFloatStateOf(0.5f)
    var speedMode by mutableIntStateOf(0)
    var followPath by mutableStateOf(false)
    var startFrame by mutableIntStateOf(0)
    var partMode by mutableStateOf(false)
    var partFrom by mutableFloatStateOf(0f)
    var partTo by mutableFloatStateOf(1.5f)
    var hadExisting by mutableStateOf(false)
    var baseLocation: FloatArray? = null
    var recordedDuration by mutableFloatStateOf(0f)
    var elapsedSec by mutableFloatStateOf(0f)
    var progress by mutableFloatStateOf(0f)
    var lastKeyCount by mutableIntStateOf(0)
    val samples = mutableStateListOf<SculptSample>()
    var previewPoints by mutableStateOf<List<Pt>>(emptyList())

    fun segmentDuration(): Float = when {
        partMode -> (partTo - partFrom).coerceAtLeast(0.1f)
        freeDuration -> recordedDuration.takeIf { it > 0f } ?: durationSec
        else -> durationSec
    }

    fun maxPoints(): Int = (24 + detail * detail * 376).toInt().coerceIn(24, 400)

    /** Smoothed + resampled offsets as (timeSec, offset) pairs, intensity excluded. */
    fun computePoints(): List<Pair<Float, Pt>> {
        val raw = samples.toList()
        if (raw.size < 2) return emptyList()
        var pts = raw.map { Triple(it.t, it.dx, it.dy) }
        val passes = (smoothing * 3).roundToInt().coerceIn(0, 3)
        repeat(passes) { pts = chaikin(pts) }
        val duration = segmentDuration().coerceAtLeast(0.05f)
        val max = maxPoints()
        return when (speedMode) {
            1 -> byArcLength(pts, max, duration)
            2 -> byTime(pts, max, duration, eased = true)
            else -> decimate(pts, max).map { it.first to Pt(it.second, it.third) }
        }
    }

    fun recomputePreview() {
        val base = baseLocation ?: return
        previewPoints = computePoints().map { (_, off) ->
            Pt(base[0] + off.x * intensity, base[1] + off.y * intensity)
        }
    }

    fun restoreFrom(node: XmlNode) {
        smoothing = node["smoothing"]?.finiteFloat() ?: smoothing
        intensity = node["intensity"]?.finiteFloat() ?: intensity
        detail = node["detail"]?.finiteFloat() ?: detail
        speedMode = node["speed"]?.toIntOrNull() ?: speedMode
        followPath = node["follow"] == "1"
        durationSec = node["duration"]?.finiteFloat() ?: durationSec
        freeDuration = node["free"] != "0"
        partMode = node["part"] == "1"
        partFrom = node["partFrom"]?.finiteFloat() ?: partFrom
        partTo = node["partTo"]?.finiteFloat() ?: partTo
        startFrame = node["startFrame"]?.toIntOrNull() ?: startFrame
        baseLocation = node["base"]?.split(",")?.mapNotNull { it.trim().finiteFloat() }?.let { parsed ->
            floatArrayOf(parsed.getOrElse(0) { 0f }, parsed.getOrElse(1) { 0f }, parsed.getOrElse(2) { 0f })
        } ?: floatArrayOf(0f, 0f, 0f)
        samples.clear()
        node["samples"]?.split(";")?.forEach { chunk ->
            val parts = chunk.split(",").mapNotNull { it.trim().finiteFloat() }
            if (parts.size == 3) samples += SculptSample(parts[0], parts[1], parts[2])
        }
        recordedDuration = samples.lastOrNull()?.t ?: durationSec
        hadExisting = true
        recomputePreview()
    }
}

private fun chaikin(pts: List<Triple<Float, Float, Float>>): List<Triple<Float, Float, Float>> {
    if (pts.size < 3) return pts
    val out = ArrayList<Triple<Float, Float, Float>>(pts.size * 2)
    out += pts.first()
    for (i in 0 until pts.lastIndex) {
        val a = pts[i]; val b = pts[i + 1]
        out += Triple(a.first + (b.first - a.first) * 0.25f, a.second * 0.75f + b.second * 0.25f, a.third * 0.75f + b.third * 0.25f)
        out += Triple(a.first + (b.first - a.first) * 0.75f, a.second * 0.25f + b.second * 0.75f, a.third * 0.25f + b.third * 0.75f)
    }
    out += pts.last()
    return out
}

private fun decimate(pts: List<Triple<Float, Float, Float>>, max: Int): List<Triple<Float, Float, Float>> {
    if (pts.size <= max) return pts
    val out = ArrayList<Triple<Float, Float, Float>>(max)
    for (i in 0 until max) {
        val index = (i.toFloat() / (max - 1) * (pts.lastIndex)).roundToInt()
        out += pts[index.coerceIn(0, pts.lastIndex)]
    }
    return out
}

private fun sampleAtTime(pts: List<Triple<Float, Float, Float>>, t: Float): Pt {
    if (t <= pts.first().first) return Pt(pts.first().second, pts.first().third)
    if (t >= pts.last().first) return Pt(pts.last().second, pts.last().third)
    val next = pts.indexOfFirst { it.first > t }.coerceAtLeast(1)
    val a = pts[next - 1]; val b = pts[next]
    val span = (b.first - a.first).takeIf { it > 0f } ?: return Pt(a.second, a.third)
    val u = ((t - a.first) / span).coerceIn(0f, 1f)
    return Pt(a.second + (b.second - a.second) * u, a.third + (b.third - a.third) * u)
}

private fun byTime(pts: List<Triple<Float, Float, Float>>, max: Int, duration: Float, eased: Boolean): List<Pair<Float, Pt>> {
    return (0 until max).map { i ->
        val u = i / (max - 1f).coerceAtLeast(1f)
        val warped = if (eased) u * u * (3f - 2f * u) else u
        val t = warped * duration
        t to sampleAtTime(pts, t)
    }
}

private fun byArcLength(pts: List<Triple<Float, Float, Float>>, max: Int, duration: Float): List<Pair<Float, Pt>> {
    val cumulative = FloatArray(pts.size)
    for (i in 1 until pts.size) {
        cumulative[i] = cumulative[i - 1] + hypot(pts[i].second - pts[i - 1].second, pts[i].third - pts[i - 1].third)
    }
    val total = cumulative.last().takeIf { it > 0f } ?: return byTime(pts, max, duration, eased = false)
    fun at(distance: Float): Pt {
        val index = cumulative.indexOfFirst { it >= distance }.let { if (it < 0) pts.lastIndex else it }.coerceAtLeast(1)
        val a = pts[index - 1]; val b = pts[index]
        val span = (cumulative[index] - cumulative[index - 1]).takeIf { it > 0f } ?: return Pt(a.second, a.third)
        val u = ((distance - cumulative[index - 1]) / span).coerceIn(0f, 1f)
        return Pt(a.second + (b.second - a.second) * u, a.third + (b.third - a.third) * u)
    }
    return (0 until max).map { i ->
        val u = i / (max - 1f).coerceAtLeast(1f)
        (u * duration) to at(u * total)
    }
}

fun Layer.sculptNode(): XmlNode? =
    element(PropRef.Location)?.children?.firstOrNull { it.name == "sculpt" }

/** Bakes the session as location (+ optional rotation) keyframes with gen="sculpt". */
fun Scene.bakeMotionSculpt(session: SculptSession): Scene {
    val layer = layer(session.layerId) ?: return this
    val base = session.baseLocation ?: return this
    val points = session.computePoints()
    if (points.isEmpty()) return this
    val spanMs = (layer.endTime - layer.startTime).coerceAtLeast(1)
    val startMs = frameStart(session.startFrame)
    fun frac(tSec: Float) = (((startMs - layer.startTime) + tSec * 1000f) / spanMs).coerceIn(0f, 1f)

    val locElement = layer.element(PropRef.Location) ?: return this
    val fromF = frac(session.partFrom); val toF = frac(session.partTo)
    fun keptKeys(element: XmlNode): List<Keyframe> = element.keyframes.filter {
        it.gen != "sculpt" || (session.partMode && (it.t < fromF || it.t > toF))
    }

    val locKeys = points.map { (tSec, off) ->
        Keyframe(
            frac(tSec),
            formatFloats(floatArrayOf(base[0] + off.x * session.intensity, base[1] + off.y * session.intensity, base.getOrElse(2) { 0f })),
            gen = "sculpt",
        )
    }.distinctBy { it.t }
    session.lastKeyCount = locKeys.size

    val stored = session.samples.take(600).joinToString(";") { sample ->
        formatFloats(floatArrayOf(sample.t, sample.dx, sample.dy))
    }
    fun fmt(v: Float) = String.format(Locale.US, "%.4f", v)
    val sculptNode = XmlNode(
        "sculpt",
        linkedMapOf(
            "smoothing" to fmt(session.smoothing),
            "intensity" to fmt(session.intensity),
            "detail" to fmt(session.detail),
            "speed" to session.speedMode.toString(),
            "follow" to if (session.followPath) "1" else "0",
            "duration" to fmt(session.segmentDuration()),
            "free" to if (session.freeDuration) "1" else "0",
            "part" to if (session.partMode) "1" else "0",
            "partFrom" to fmt(session.partFrom),
            "partTo" to fmt(session.partTo),
            "startFrame" to session.startFrame.toString(),
            "base" to formatFloats(base.copyOf(3)),
            "samples" to stored,
        ),
    )
    // Sculpt keys win timestamp ties: samples clamped to the layer end would
    // otherwise sit next to an existing key at t=1 with a zero span between
    // them, which froze interpolation at the end of the layer.
    val mergedLoc = (locKeys + keptKeys(locElement)).sortedBy { it.t }.distinctBy { it.t }
    val nextLoc = locElement.withKeyframes(mergedLoc)
        .copy(children = locElement.children.filterNot { it.name == "sculpt" || it.name == "kf" } + sculptNode +
            mergedLoc.map { k ->
                val attrs = linkedMapOf("t" to String.format(Locale.US, "%.6f", k.t), "v" to k.v)
                if (k.e != null) attrs["e"] = k.e
                if (k.gen != null) attrs["gen"] = k.gen
                XmlNode("kf", attrs)
            })
    var result = update(layer.id) { it.withElement(PropRef.Location, nextLoc) }

    if (session.followPath) {
        val rotElement = layer.element(PropRef.Rotation) ?: XmlNode("rotation", mapOf("value" to "0"))
        val rotKeys = points.mapIndexed { i, (tSec, _) ->
            val a = points[i]
            val b = points.getOrElse(i + 1) { points.getOrElse(i - 1) { a } }
            val degrees = Math.toDegrees(atan2((b.second.y - a.second.y).toDouble(), (b.second.x - a.second.x).toDouble())).toFloat()
            Keyframe(frac(tSec), formatFloats(floatArrayOf(-degrees)), gen = "sculpt")
        }.distinctBy { it.t }
        val nextRot = rotElement.withKeyframes((rotKeys + keptKeys(rotElement)).sortedBy { it.t }.distinctBy { it.t })
        result = result.update(layer.id) { it.withElement(PropRef.Rotation, nextRot) }
    }
    return result
}

/** Removes sculpt keyframes and the stored sculpt node, keeping a static value. */
fun Scene.deleteMotionSculpt(layerId: Long): Scene {
    val layer = layer(layerId) ?: return this
    fun cleaned(ref: PropRef): Layer? {
        val element = layer.element(ref) ?: return null
        if (element.keyframes.none { it.gen == "sculpt" } && element.children.none { it.name == "sculpt" }) return null
        val kept = element.keyframes.filter { it.gen != "sculpt" }
        val without = element.copy(children = element.children.filterNot { it.name == "sculpt" })
        val next = if (kept.isEmpty()) {
            val first = element.keyframes.firstOrNull { it.gen == "sculpt" }?.v ?: element["value"] ?: "0"
            without.copy(attrs = without.attrs + ("value" to first), children = without.children.filterNot { it.name == "kf" })
        } else without.withKeyframes(kept)
        return layer.withElement(ref, next)
    }
    var result = update(layerId) { cleaned(PropRef.Location) ?: it }
    val rot = layer.element(PropRef.Rotation)
    if (rot != null && rot.keyframes.any { it.gen == "sculpt" }) {
        result = result.update(layerId) { cleaned(PropRef.Rotation) ?: it }
    }
    return result
}
