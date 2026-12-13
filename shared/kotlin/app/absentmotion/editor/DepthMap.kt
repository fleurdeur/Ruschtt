package app.absentmotion.editor

import android.content.Context
import android.graphics.Bitmap
import app.absentmotion.R
import app.absentmotion.ai.DepthAnything
import app.absentmotion.ai.MatteEncoder
import app.absentmotion.ai.aiFile
import app.absentmotion.ai.aiMedia
import app.absentmotion.ai.matteBytes
import app.absentmotion.ai.matteSize
import app.absentmotion.ai.matteStamps
import app.absentmotion.i18n.AppText
import app.absentmotion.media.FrameReader
import app.absentmotion.model.*
import app.absentmotion.ai.matteSeconds
import app.absentmotion.ai.processFromMs
import app.absentmotion.ai.argb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Runs real Depth Anything V2 inference over every selected video frame and
 * encodes the result as a grayscale depth video (near subject dark, far
 * background white).  The depth video is added as a normal editable layer.
 */
suspend fun EditorState.addDepthMap(context: Context, layer: Layer, progress: (Float) -> Unit = {}): Int {
    check(DepthAnything.installed(context)) { AppText.get(R.string.depth_need_model) }
    val fill = layer.mediaFill?.takeIf { it.video } ?: return 0
    val media = scene.media(fill.uri) ?: return 0
    val seconds = layer.matteSeconds(media)
    check(seconds <= 300.0) { AppText.get(R.string.ai_clip_too_long, "5") }
    // Depth Anything always infers at 518 px. A larger matte only spends time
    // scaling and encoding data the model never produced.
    val (width, height) = matteSize(media.width, media.height, 518)
    val file = aiFile(context, "mp4")
    val needed = matteBytes(seconds, width, height) * 2 + 50_000_000L
    check(file.parentFile!!.usableSpace >= needed) { AppText.get(R.string.ai_not_enough_storage, (needed / 1_000_000).toString()) }
    val fps = (media.fps ?: 30f).roundToInt().coerceIn(1, 240)
    var success = false
    try {
        val encoded = withContext(Dispatchers.IO) {
            var actual = width to height
            FrameReader(context, fill.uri).use { reader ->
                val stamps = depthStamps(reader.timestamps, layer.processFromMs, fill.outTime, seconds)
                check(stamps.isNotEmpty()) { AppText.get(R.string.ai_no_video_frames) }
                MatteEncoder.open(file, width, height, fps).use { encoder ->
                    actual = encoder.width to encoder.height
                    var done = 0
                    val workers = DepthAnything.workerCount(context)
                    // Depth changes far more slowly than picture detail. A small
                    // signature cache lets held shots, static UI and frames that
                    // only differ by encoder noise reuse the previous depth map
                    // instead of running the model again; the signature is a
                    // 32x32 luma average, so the compare is nearly free.
                    val cache = ArrayList<Pair<ByteArray, ByteArray>>()
                    for (batch in stamps.chunked(workers)) {
                        val frames = ArrayList<DepthFrame>(batch.size)
                        try {
                            reader.read(batch) { pts, yuv ->
                                val argb = yuv.argb(encoder.width, encoder.height, reader.colorStandard, reader.fullRange)
                                frames += DepthFrame(
                                    pts, Bitmap.createBitmap(argb, encoder.width, encoder.height, Bitmap.Config.ARGB_8888),
                                    depthSignature(argb, encoder.width, encoder.height),
                                )
                            }
                            // Match every frame to a cached depth or to an
                            // earlier frame of this batch, then infer one
                            // representative per distinct picture in parallel.
                            val reused = HashMap<Int, ByteArray>()
                            val representatives = LinkedHashMap<Int, MutableList<Int>>()
                            frames.forEachIndexed { i, frame ->
                                val cached = cache.lastOrNull { depthSignatureNear(it.first, frame.signature) }?.second
                                if (cached != null) {
                                    reused[i] = cached
                                } else {
                                    val rep = representatives.keys.firstOrNull { depthSignatureNear(frames[it].signature, frame.signature) }
                                    if (rep != null) representatives.getValue(rep) += i
                                    else representatives[i] = mutableListOf(i)
                                }
                            }
                            val fresh = coroutineScope {
                                representatives.keys.map { i -> async(Dispatchers.Default) {
                                    i to DepthAnything.depthGray(context, frames[i].bitmap, encoder.width, encoder.height)
                                } }.awaitAll()
                            }
                            for ((i, depth) in fresh) {
                                cache += frames[i].signature to depth
                                for (member in representatives.getValue(i)) reused[member] = depth
                            }
                            if (cache.size > 8) cache.subList(0, cache.size - 8).clear()
                            for ((i, frame) in frames.withIndex()) {
                                encoder.write(frame.pts, reused.getValue(i))
                                done++
                                progress(0.02f + 0.97f * done / stamps.size)
                            }
                        } finally {
                            for (frame in frames) frame.bitmap.recycle()
                        }
                    }
                    progress(0.99f)
                    encoder.finish()
                }
            }
            actual
        }
        val output = aiMedia(context, file, "video/mp4", mapOf(
            "width" to "${encoded.first}", "height" to "${encoded.second}", "orientation" to "0",
            "duration" to "${media.duration}", "fps" to "$fps",
        ))
        val placed = scene.videoLayer(output.declaration, frame) ?: return 0
        val depth = placed.copy(node = placed.node.with("label", "Depth · " + layer.label)
            .with("startTime", "${layer.startTime}").with("endTime", "${layer.endTime}"))
        edit { it.add(depth, listOf(output.declaration)) }
        selectedId = depth.id
        panel = EditorPanel.Tools
        success = true
        return 1
    } finally {
        if (!success) file.delete()
    }
}

private class DepthFrame(val pts: Long, val bitmap: Bitmap, val signature: ByteArray)

/**
 * 32x32 luma signature of a frame. Two frames whose signatures differ by at
 * most a couple of levels on average are the same picture as far as depth is
 * concerned (depth is low-frequency), so one inference serves both.
 */
internal fun depthSignature(pixels: IntArray, width: Int, height: Int): ByteArray {
    val out = ByteArray(32 * 32)
    for (y in 0 until 32) {
        val sy = (y * height / 32).coerceIn(0, height - 1)
        for (x in 0 until 32) {
            val sx = (x * width / 32).coerceIn(0, width - 1)
            val p = pixels[sy * width + sx]
            out[y * 32 + x] = ((((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8).toByte()
        }
    }
    return out
}

/** True when the mean absolute difference of the two signatures is within [tolerance]. */
internal fun depthSignatureNear(a: ByteArray, b: ByteArray, tolerance: Int = 2): Boolean {
    if (a.size != b.size) return false
    var sum = 0L
    for (i in a.indices) sum += kotlin.math.abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
    return sum <= tolerance.toLong() * a.size
}

private fun depthStamps(stamps: LongArray, inMs: Int, outMs: Int, seconds: Double): List<Long> {
    val all = matteStamps(stamps, inMs, outMs)
    if (all.size < 2) return all
    val targetFps = when {
        seconds <= 20.0 -> 24
        seconds <= 60.0 -> 18
        seconds <= 180.0 -> 15
        else -> 12
    }
    val gap = 1_000_000L / targetFps
    val out = ArrayList<Long>(min(all.size, (seconds * targetFps).roundToInt() + 1))
    var previous = Long.MIN_VALUE / 2
    for (stamp in all) {
        if (stamp - previous >= gap) { out += stamp; previous = stamp }
    }
    if (out.lastOrNull() != all.last()) out += all.last()
    return out
}
