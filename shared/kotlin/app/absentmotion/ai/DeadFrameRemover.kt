package app.absentmotion.ai

import android.content.Context
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import kotlin.math.abs

internal data class DfrResult(val media: AiMedia, val removed: Int, val total: Int)

/**
 * Re-encodes a clip while skipping frames that repeat the previous kept frame.
 * Timestamps are kept from the source, so motion remains in sync and a frozen
 * span stays frozen instead of being sped up. Skipping the duplicate samples
 * removes the dead payload and the visible stutter caused by re-encoding it.
 */
internal object DeadFrameRemover {
    private const val TOLERANCE = 5
    private const val SIDE = 30

    suspend fun run(context: Context, layer: Layer, media: MediaDeclaration, progress: AiProgress): DfrResult {
        var previous: IntArray? = null
        var removed = 0
        var total = 0
        val output = rewriteVideo(context, VideoJob(layer, media), progress) { pts, argb, width, height, emit ->
            total++
            val cells = sampleCells(width, height)
            val samples = IntArray(cells.size) { i -> argb[cells[i].coerceAtMost(argb.lastIndex)] }
            val last = previous
            if (last != null && sameSamples(last, samples)) {
                removed++
            } else {
                previous = samples
                emit(pts, argb)
            }
            // rewriteVideo owns the progress fraction and sends the exact one
            // right after this call; only the status text is ours to replace.
            progress(0f, AppText.get(R.string.ai_dfr_frames, removed.toString(), total.toString()))
        }
        return DfrResult(output, removed, total)
    }

    internal fun sameFrame(a: IntArray, b: IntArray, width: Int, height: Int, tolerance: Int = TOLERANCE): Boolean {
        if (a.size != b.size) return false
        for (at in sampleCells(width, height)) {
            if (at >= a.size) continue
            if (!same(a[at], b[at], tolerance)) return false
        }
        return true
    }

    private fun sameSamples(a: IntArray, b: IntArray, tolerance: Int = TOLERANCE): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (!same(a[i], b[i], tolerance)) return false
        return true
    }

    /** Strict comparison, as in the reference tool: a difference equal to the tolerance is motion. */
    private fun same(x: Int, y: Int, tolerance: Int): Boolean =
        abs((x shr 16 and 255) - (y shr 16 and 255)) < tolerance &&
            abs((x shr 8 and 255) - (y shr 8 and 255)) < tolerance &&
            abs((x and 255) - (y and 255)) < tolerance

    private var gridWidth = -1
    private var gridHeight = -1
    private var grid = IntArray(0)

    /**
     * A [SIDE] x [SIDE] grid of jittered sample points, built once per frame
     * size and reused for every frame.
     *
     * The old stride walked the buffer at a fixed step from pixel 0. Whenever
     * the step shared a factor with the row width it landed on the same few
     * columns of every row, so a wide moving subject could sit between the
     * samples and two different frames still compared equal. One point per
     * cell, nudged by a seeded hash, spreads the samples over the whole frame
     * and still gives the same answer for the same clip every run.
     */
    @Synchronized
    private fun sampleCells(width: Int, height: Int): IntArray {
        if (width == gridWidth && height == gridHeight) return grid
        val cellWidth = (width / SIDE).coerceAtLeast(1)
        val cellHeight = (height / SIDE).coerceAtLeast(1)
        val cells = IntArray(SIDE * SIDE)
        var seed = 0x3039L
        for (index in cells.indices) {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            val jitter = (seed ushr 33).toInt()
            val x = ((index % SIDE) * cellWidth + (jitter % cellWidth)).coerceAtMost(width - 1)
            val y = ((index / SIDE) * cellHeight + (jitter / cellWidth % cellHeight)).coerceAtMost(height - 1)
            cells[index] = y * width + x
        }
        grid = cells
        gridWidth = width
        gridHeight = height
        return cells
    }
}
