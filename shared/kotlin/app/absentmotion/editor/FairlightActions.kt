package app.absentmotion.editor

import app.absentmotion.ai.SPEECH_RATE
import app.absentmotion.ai.speechChunks
import app.absentmotion.audio.GainRef
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.Resampler
import app.absentmotion.audio.gain
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.keyframes
import app.absentmotion.model.withKeyframes
import app.absentmotion.platform.Context
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fairlight deck actions that operate on the real mix: transient bookmarks
 * and dialogue ducking are measured from the actual rendered audio
 * (OfflineMix + the speech-rate resampler), and fades/ducks are written as
 * gain keyframes, so playback and export both hear them.
 */

internal fun onsetsFromRms(rms: FloatArray, windowMs: Int, minGapMs: Int = 120): List<Int> {
    if (rms.isEmpty()) return emptyList()
    val out = mutableListOf<Int>()
    var lastWindow = -1_000_000
    for (i in rms.indices) {
        // Running average of the previous 200ms (excluding the newest 30ms).
        val from = maxOf(0, i - (200 / windowMs.coerceAtLeast(1)))
        val to = maxOf(from, i - (30 / windowMs.coerceAtLeast(1)))
        var sum = 0.0
        var n = 0
        for (j in from until to) { sum += rms[j]; n++ }
        val avg = if (n > 0) (sum / n).toFloat() else 0f
        val gapOk = i - lastWindow >= (minGapMs / windowMs.coerceAtLeast(1)).coerceAtLeast(1)
        if (gapOk && rms[i] > 0.02f && rms[i] > avg * 3f + 0.01f) {
            out += i
            lastWindow = i
        }
    }
    return out
}

private suspend fun EditorState.rmsWindows(
    context: Context,
    layerId: Long,
    windowMs: Int,
): Pair<Layer, FloatArray>? = withContext(Dispatchers.IO) {
    val layer = scene.layer(layerId) ?: return@withContext null
    val path = groupPath
    val alone = Scene(scene.node.copy(children = scene.node.children.filter { it.name !in Scene.LAYER_TAGS } +
        layer.node.with("hidden", null).let { it.copy(children = it.children.filterNot { c -> c.name == "gain" }) }))
    val mix = OfflineMix.of(context.applicationContext, alone, Resampler.HIGH) ?: return@withContext null
    val windows = mutableListOf<Float>()
    var acc = 0.0
    var accCount = 0
    val samplesPerWindow = SPEECH_RATE * windowMs / 1000
    try {
        speechChunks(mix, layer.startTime, layer.endTime + 1, {}) { chunk, count ->
            for (i in 0 until count) {
                val v = chunk[i].toDouble()
                acc += v * v
                accCount++
                if (accCount >= samplesPerWindow) {
                    windows += sqrt(acc / accCount).toFloat()
                    acc = 0.0
                    accCount = 0
                }
            }
        }
    } finally {
        (mix as? Closeable)?.close()
    }
    if (groupPath != path) null else layer to windows.toFloatArray()
}

/** Marks every strong transient in the selected track with a bookmark. */
internal suspend fun EditorState.bookmarkTransients(context: Context, layerId: Long): Int {
    val (layer, rms) = rmsWindows(context, layerId, 10) ?: return 0
    val onsets = onsetsFromRms(rms, 10)
    if (onsets.isEmpty()) return 0
    val firstFrame = scene.frameAt(layer.startTime + onsets.first() * 10)
    var added = 0
    edit { s ->
        val times = onsets.map { layer.startTime + it * 10 }
        val before = s.bookmarks.size
        val next = s.withBookmarks(times)
        added = next.bookmarks.size - before
        next
    }
    frame = firstFrame
    return added
}

/**
 * Dialogue ducking: measures the dialogue track's envelope and writes gain
 * keyframes on every music track (down by [depth] while dialogue speaks,
 * smoothed over ~0.5s). Playback and export both evaluate gain keyframes.
 */
internal suspend fun EditorState.duckMusicUnderDialogue(
    context: Context,
    dialogueId: Long,
    musicIds: List<Long>,
    depth: Float,
): Int {
    val (dialogue, rms) = rmsWindows(context, dialogueId, 100) ?: return 0
    if (rms.isEmpty() || musicIds.isEmpty()) return 0
    val peak = rms.maxOrNull() ?: 0f
    val threshold = maxOf(0.015f, peak * 0.18f)
    val segMs = 250
    val segWindows = (segMs / 100).coerceAtLeast(1)
    val dialogueStart = dialogue.startTime
    fun activeAt(projectMs: Int): Boolean {
        val center = ((projectMs - dialogueStart) / 100).coerceIn(0, rms.lastIndex)
        val from = maxOf(0, center - 5)
        val to = minOf(rms.lastIndex, center + 5)
        return (from..to).any { rms[it] > threshold }
    }
    val duck = 1f - depth.coerceIn(0f, 0.95f)
    var touched = 0
    edit { scene ->
        var next = scene
        for (id in musicIds) {
            val track = next.layer(id) ?: continue
            val base = track.gain.coerceIn(0.01f, 1.5f)
            val length = (track.endTime - track.startTime).coerceAtLeast(1)
            val keys = mutableListOf<Keyframe>()
            var t = track.startTime
            var prev = base
            while (t <= track.endTime) {
                val target = if (activeAt(t)) base * duck else base
                // Smooth: move at most halfway toward the target per step.
                val value = prev + (target - prev) * 0.5f
                keys += Keyframe(((t - track.startTime).toFloat() / length).coerceIn(0f, 1f), formatFloats(floatArrayOf(value)), "linear")
                prev = value
                t += segMs
            }
            if (keys.lastOrNull()?.t != 1f) keys += Keyframe(1f, formatFloats(floatArrayOf(prev)), "linear")
            val element = track.element(GainRef) ?: XmlNode("gain", mapOf("value" to formatFloats(floatArrayOf(base))))
            next = next.update(id) { it.withElement(GainRef, element.withKeyframes(keys.distinctBy { k -> (k.t * 100000).toInt() })) }
            touched++
        }
        next
    }
    return touched
}

/** Fade in/out on the selected layer's gain automation (0.25s default). */
internal fun Layer.withGainFades(fadeInMs: Int, fadeOutMs: Int): Layer {
    val base = gain.coerceIn(0.01f, 1.5f)
    val length = (endTime - startTime).coerceAtLeast(1)
    val element = element(GainRef) ?: XmlNode("gain", mapOf("value" to formatFloats(floatArrayOf(base))))
    val kept = element.keyframes.filter { old ->
        (fadeInMs <= 0 || abs(old.t - 0f) > 1e-5f) && (fadeOutMs <= 0 || abs(old.t - 1f) > 1e-5f)
    }
    val keys = kept.toMutableList()
    if (fadeInMs > 0) {
        keys += Keyframe(0f, formatFloats(floatArrayOf(0f)), "linear")
        keys += Keyframe((fadeInMs.toFloat() / length).coerceIn(0f, 1f), formatFloats(floatArrayOf(base)), "linear")
    }
    if (fadeOutMs > 0) {
        keys += Keyframe((1f - fadeOutMs.toFloat() / length).coerceIn(0f, 1f), formatFloats(floatArrayOf(base)), "linear")
        keys += Keyframe(1f, formatFloats(floatArrayOf(0f)), "linear")
    }
    return withElement(GainRef, element.withKeyframes(keys.sortedBy { it.t }.distinctBy { (it.t * 100000).toInt() }))
}
