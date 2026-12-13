package app.absentmotion.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/**
 * ITU-R BS.1770 loudness measurement (the same design the open-source
 * FilmCraft meter uses): K-weighting derived from the standard's analog
 * prototypes (shelf pre-filter + RLB high-pass) through the bilinear
 * transform, 400 ms gating blocks at 75% overlap, two-stage gate
 * (-70 LUFS absolute, -10 LU relative), plus short-term (3 s) loudness
 * and EBU Tech 3342 loudness range. Implemented independently here from
 * the published BS.1770 constants; the meter never throws — failures
 * return null so callers can show a plain unavailable note.
 */
object Loudness {
    data class Result(val integrated: Double, val shortTerm: Double, val loudnessRange: Double)

    private data class Coeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

    /** BS.1770 shelf pre-filter from its analog prototype. */
    private fun kPrefilter(sampleRate: Double): Coeffs {
        val f0 = 1681.974450955533
        val gainDb = 3.999843853973347
        val q = 0.7071752369554196
        val k = tan(PI * f0 / sampleRate)
        val vh = 10.0.pow(gainDb / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val a0 = 1.0 + k / q + k * k
        return Coeffs(
            b0 = (vh + vb * k / q + k * k) / a0,
            b1 = 2.0 * (k * k - vh) / a0,
            b2 = (vh - vb * k / q + k * k) / a0,
            a1 = 2.0 * (k * k - 1.0) / a0,
            a2 = (1.0 - k / q + k * k) / a0,
        )
    }

    /** BS.1770 RLB high-pass from its analog prototype. */
    private fun kRlb(sampleRate: Double): Coeffs {
        val f0 = 38.13547087602444
        val q = 0.5003270373238773
        val k = tan(PI * f0 / sampleRate)
        val a0 = 1.0 + k / q + k * k
        return Coeffs(
            b0 = 1.0, b1 = -2.0, b2 = 1.0,
            a1 = 2.0 * (k * k - 1.0) / a0,
            a2 = (1.0 - k / q + k * k) / a0,
        )
    }

    private class Biquad(private val c: Coeffs) {
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
        fun run(x: Double): Double {
            val y = c.b0 * x + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    /** Sliding-window sum of squares over the last [capacity] samples. */
    private class WindowSum(private val capacity: Int) {
        private val ring = FloatArray(capacity)
        private var pos = 0
        private var filled = 0
        var sum = 0.0
            private set

        fun add(sq: Float) {
            if (filled < capacity) {
                ring[pos] = sq
                sum += sq.toDouble()
                filled++
            } else {
                sum += (sq - ring[pos]).toDouble()
                ring[pos] = sq
            }
            pos++
            if (pos == capacity) pos = 0
        }

        fun meanSquare(): Double = if (filled == 0) 0.0 else sum / filled
        fun full(): Boolean = filled >= capacity
    }

    private class Meter(sampleRate: Int, channels: Int) {
        private val pre = Array(channels) { Biquad(kPrefilter(sampleRate.toDouble())) }
        private val rlb = Array(channels) { Biquad(kRlb(sampleRate.toDouble())) }
        private val blockLen = (sampleRate * 0.400).toInt().coerceAtLeast(1)
        private val shortLen = (sampleRate * 3.0).toInt().coerceAtLeast(1)
        private val hop = (sampleRate * 0.100).toInt().coerceAtLeast(1)
        private val blockWindows = Array(channels) { WindowSum(blockLen) }
        private val shortWindows = Array(channels) { WindowSum(shortLen) }
        /** Per-block summed channel-weighted mean squares (the gating energies). */
        val blockEnergies = ArrayList<Double>()
        /** Short-term (3 s) loudness values in LUFS, one per hop once full. */
        val shortTermValues = ArrayList<Double>()
        private var sinceHop = 0

        fun processChannel(channel: Int, samples: FloatArray, offset: Int, count: Int) {
            for (i in offset until offset + count) {
                val y = rlb[channel].run(pre[channel].run(samples[i].toDouble()))
                val sq = (y * y).toFloat()
                blockWindows[channel].add(sq)
                shortWindows[channel].add(sq)
                sinceHop++
                if (sinceHop >= hop) {
                    sinceHop = 0
                    if (blockWindows.all { it.full() }) {
                        var energy = 0.0
                        for (c in blockWindows.indices) energy += blockWindows[c].meanSquare()
                        blockEnergies.add(energy)
                    }
                    if (shortWindows.all { it.full() }) {
                        var energy = 0.0
                        for (c in shortWindows.indices) energy += shortWindows[c].meanSquare()
                        shortTermValues.add(loudnessOf(energy))
                    }
                }
            }
        }

        fun result(): Result? {
            if (blockEnergies.isEmpty()) return null
            fun loudOf(energy: Double): Double = -0.691 + 10.0 * (ln(energy) / ln(10.0))
            // Absolute gate (-70 LUFS), then preliminary integrated.
            val absGated = blockEnergies.filter { loudOf(it) > -70.0 }
            if (absGated.isEmpty()) return null
            val prelim = loudOf(absGated.average())
            // Relative gate (-10 LU below preliminary).
            val rel = absGated.filter { loudOf(it) > prelim - 10.0 }
            val integrated = if (rel.isEmpty()) prelim else loudOf(rel.average())
            // Loudness range: short-term percentiles with -70 abs / -20 rel gates.
            val stGated = shortTermValues.filter { it > -70.0 }
            val lra = if (stGated.size >= 2) {
                val stEnergyMean = stGated.map { 10.0.pow((it + 0.691) / 10.0) }.average()
                val relGate = loudOf(stEnergyMean) - 20.0
                val kept = stGated.filter { it > relGate }.sorted()
                if (kept.size >= 2) {
                    fun pct(p: Double): Double {
                        val idx = (p * (kept.size - 1)).toInt().coerceIn(0, kept.size - 1)
                        return kept[idx]
                    }
                    pct(0.95) - pct(0.10)
                } else {
                    0.0
                }
            } else {
                0.0
            }
            return Result(integrated, shortTermValues.lastOrNull() ?: integrated, lra)
        }

        private fun loudnessOf(energy: Double): Double =
            if (energy > 0.0) -0.691 + 10.0 * (ln(energy) / ln(10.0)) else -70.0
    }

    /** Decodes [uri]'s audio track and measures BS.1770 loudness. Null on any failure. */
    suspend fun analyse(context: Context, uri: Uri): Result? = withContext(Dispatchers.IO) {
        runCatching { analyseBlocking(context, uri) }.getOrNull()
    }

    private fun analyseBlocking(context: Context, uri: Uri): Result? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            val fmt = format ?: return null
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            extractor.selectTrack(trackIndex)
            val meter = Meter(sampleRate, channels)
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(fmt, null, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val input = codec.getInputBuffer(inIndex)!!
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    outIndex >= 0 -> {
                        val out = codec.getOutputBuffer(outIndex)!!
                        if (info.size > 0) {
                            val isFloat = runCatching {
                                codec.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }.getOrDefault(android.media.AudioFormat.ENCODING_PCM_16BIT) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                            val sourceChannels = runCatching {
                                codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }.getOrDefault(channels)
                            decodeIntoMeter(out, info.offset, info.size, isFloat, sourceChannels, meter, channels)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone) outputDone = true
                    }
                }
            }
            meter.result()
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /** Deinterleaves one decoded buffer straight into the meter (streaming,
     *  so long files never accumulate in memory). */
    private fun decodeIntoMeter(
        buffer: java.nio.ByteBuffer,
        offset: Int,
        size: Int,
        isFloat: Boolean,
        sourceChannels: Int,
        meter: Meter,
        keepChannels: Int,
    ) {
        val dup = buffer.duplicate()
        dup.position(offset)
        dup.limit(offset + size)
        val frames = size / (if (isFloat) 4 else 2) / sourceChannels.coerceAtLeast(1)
        if (frames <= 0) return
        val perChannel = Array(keepChannels) { FloatArray(frames) }
        if (isFloat) {
            val view = dup.asFloatBuffer()
            val floats = FloatArray(view.remaining())
            view.get(floats)
            for (i in floats.indices) {
                val ch = i % sourceChannels
                if (ch < keepChannels) {
                    val idx = i / sourceChannels
                    if (idx < frames) perChannel[ch][idx] = floats[i]
                }
            }
        } else {
            val view = dup.asShortBuffer()
            val shorts = ShortArray(view.remaining())
            view.get(shorts)
            for (i in shorts.indices) {
                val ch = i % sourceChannels
                if (ch < keepChannels) {
                    val idx = i / sourceChannels
                    if (idx < frames) perChannel[ch][idx] = shorts[i] / 32768f
                }
            }
        }
        for (ch in 0 until keepChannels) {
            meter.processChannel(ch, perChannel[ch], 0, frames)
        }
    }

    /** One-line BS.1770 readout for the Audio deck, or an honest failure note. */
    suspend fun analyseText(context: Context, uri: Uri): String {
        val r = analyse(context, uri) ?: return "Loudness unavailable for this file"
        return "Integrated %.1f LUFS · Short-term %.1f · LRA %.1f LU".format(r.integrated, r.shortTerm, r.loudnessRange)
    }
}
