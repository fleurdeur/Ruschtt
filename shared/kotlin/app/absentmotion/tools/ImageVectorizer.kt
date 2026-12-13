package app.absentmotion.tools

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Turns a bitmap into flat-colour SVG groups with smooth, fitted outlines.
 *
 * The tracer is pure Kotlin so it runs on a background thread and can be tested
 * without Android. It removes one-pixel specks, keeps the source colours per
 * region, and fits cubic curves to every boundary instead of emitting the
 * staircase polygons a naive pixel walk produces.
 */
object ImageVectorizer {
    data class Options(
        val colors: Int = 32,
        val tolerance: Float = 1.1f,
        val alphaCutoff: Int = 24,
        val maxShapes: Int = 12_000,
        val maxPoints: Int = 1_000_000,
        val spread: Float = 0.18f,
        val curves: Boolean = true,
    )

    data class Result(val svg: String, val shapes: Int, val palette: Int)

    private data class Pt(val x: Float, val y: Float)
    private data class Cubic(val p0: Pt, val c1: Pt, val c2: Pt, val p3: Pt)
    private data class Segment(val c1: Pt?, val c2: Pt?, val end: Pt)
    private data class Curve(val start: Pt, val segments: List<Segment>)

    fun convert(pixels: IntArray, width: Int, height: Int, options: Options = Options()): Result {
        require(width > 0 && height > 0 && pixels.size >= width * height)
        val count = width * height
        val alpha = IntArray(count) { pixels[it] ushr 24 }
        val colours = palette(pixels, alpha, width, height, options.colors, options.alphaCutoff)
        if (colours.isEmpty()) return Result("", 0, 0)
        val owner = IntArray(count) { -1 }
        var transparent = false
        for (i in 0 until count) {
            if (alpha[i] < options.alphaCutoff) { transparent = true; continue }
            owner[i] = nearest(pixels[i], colours)
        }
        denoise(owner, width, height, pixels, colours)
        val used = refine(colours, owner, pixels)
        val weights = IntArray(colours.size)
        for (at in owner) if (at >= 0) weights[at]++
        val out = StringBuilder(8192)
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(width)
            .append("\" height=\"").append(height).append("\" viewBox=\"0 0 ").append(width).append(' ').append(height).append("\">\n")
        var total = 0
        var points = 0
        val epsilon = 0.9f + options.tolerance * 0.8f
        val fitError = 0.4f + options.tolerance * 0.5f
        val dominant = weights.indices.maxByOrNull { weights[it] } ?: -1
        val opaque = !transparent
        if (opaque && dominant >= 0 && (colours[dominant] ushr 24) >= 250) {
            out.append("<rect x=\"0\" y=\"0\" width=\"").append(width).append("\" height=\"").append(height)
                .append("\" fill=\"#").append(hex((colours[dominant] shr 16) and 0xff)).append(hex((colours[dominant] shr 8) and 0xff)).append(hex(colours[dominant] and 0xff)).append("\"/>\n")
        }
        val order = colours.indices.sortedByDescending { weights[it] }
        outer@ for (i in order) {
            if (total >= options.maxShapes) break
            if (weights[i] == 0) continue
            if (opaque && i == dominant) continue
            val loops = contours(owner, width, height, i, epsilon, options.spread, options.maxShapes - total)
            if (loops.isEmpty()) continue
            val c = colours[i]
            val r = (c shr 16) and 0xff
            val g = (c shr 8) and 0xff
            val b = c and 0xff
            // Large islands stay separate editable icons. Tiny islands of
            // the same colour are merged into one layer, so a photo no longer
            // becomes thousands of one-speck layers.
            val islands = groupLoops(loops)
            val bigEnough = (width.toLong() * height / 250L).toFloat()
            val separate = islands.filter { abs(area(it[0])) >= bigEnough }
            val merged = islands.filter { abs(area(it[0])) < bigEnough }
            val groups = if (merged.isEmpty()) separate else separate + listOf(merged.flatten())
            for (group in groups) {
                if (total >= options.maxShapes || points >= options.maxPoints) break
                val shape = group.singleOrNull()?.let { primitive(it) }
                val d = StringBuilder()
                if (shape == null) {
                    for (loop in group) {
                        if (total >= options.maxShapes || points >= options.maxPoints) break
                        val path = shapeD(loop, if (options.curves) fitError else 0f)
                        if (path != null) {
                            d.append(path)
                            total++
                            points += loop.size
                        }
                    }
                } else {
                    total++
                    points += group[0].size
                }
                if (shape == null && d.isEmpty()) continue
                out.append("<g fill=\"#").append(hex(r)).append(hex(g)).append(hex(b)).append('"')
                val a = c ushr 24
                if (a < 250) out.append(" fill-opacity=\"").append(fmt(a / 255f)).append('"')
                out.append(" fill-rule=\"evenodd\">\n")
                when (shape?.kind) {
                    "rect" -> {
                        out.append("<rect x=\"").append(fmt(shape.x)).append("\" y=\"").append(fmt(shape.y))
                            .append("\" width=\"").append(fmt(shape.w)).append("\" height=\"").append(fmt(shape.h))
                        if (shape.corner > 0f) out.append("\" rx=\"").append(fmt(shape.corner))
                        out.append("\"/>\n")
                    }
                    "ellipse" -> out.append("<ellipse cx=\"").append(fmt(shape.x)).append("\" cy=\"").append(fmt(shape.y))
                        .append("\" rx=\"").append(fmt(shape.w)).append("\" ry=\"").append(fmt(shape.h)).append("\"/>\n")
                    else -> out.append("<path d=\"").append(d).append("\"/>\n")
                }
                out.append("</g>\n")
            }
            if (total >= options.maxShapes) break@outer
        }
        out.append("</svg>\n")
        return Result(out.toString(), total, used)
    }

    /** Weighted k-means in RGB(A), seeded by farthest-point sampling. */
    private fun palette(pixels: IntArray, alpha: IntArray, width: Int, height: Int, wanted: Int, cutoff: Int): IntArray {
        val count = pixels.size
        val step = max(1, count / 30_000)
        val samples = ArrayList<Int>(min(count, 30_000) + 1)
        var i = 0
        while (i < count) {
            if (alpha[i] >= cutoff && uniform(pixels, alpha, i, width, height, cutoff)) samples.add(pixels[i])
            i += step
        }
        if (samples.size < 256) {
            samples.clear()
            i = 0
            while (i < count) {
                if (alpha[i] >= cutoff) samples.add(pixels[i])
                i += step
            }
        }
        if (samples.isEmpty()) return IntArray(0)
        val keys = samples.toSet().toIntArray()
        val k = min(wanted.coerceAtLeast(1), keys.size)
        val centres = IntArray(k)
        centres[0] = keys[keys.size / 2]
        val nearest = LongArray(keys.size) { Long.MAX_VALUE }
        for (c in 1 until k) {
            val last = centres[c - 1]
            var far = -1L
            var at = 0
            for (j in keys.indices) {
                val d = distance(keys[j], last)
                if (d < nearest[j]) nearest[j] = d
                if (nearest[j] > far) { far = nearest[j]; at = j }
            }
            centres[c] = keys[at]
        }
        var counts = IntArray(k)
        repeat(7) {
            val sums = LongArray(k * 4)
            counts = IntArray(k)
            for (colour in samples) {
                val at = nearest(colour, centres)
                counts[at]++
                sums[at * 4] += (colour ushr 24).toLong()
                sums[at * 4 + 1] += ((colour shr 16) and 0xff).toLong()
                sums[at * 4 + 2] += ((colour shr 8) and 0xff).toLong()
                sums[at * 4 + 3] += (colour and 0xff).toLong()
            }
            for (c in 0 until k) {
                val n = counts[c]
                if (n == 0) continue
                centres[c] = pack((sums[c * 4] / n).toInt(), (sums[c * 4 + 1] / n).toInt(), (sums[c * 4 + 2] / n).toInt(), (sums[c * 4 + 3] / n).toInt())
            }
        }
        val out = IntArray(counts.count { it > 0 })
        var j = 0
        for (c in 0 until k) if (counts[c] > 0) out[j++] = centres[c]
        return out
    }

    /** Replaces each palette entry with the average source colour of its region. */
    private fun refine(palette: IntArray, owner: IntArray, pixels: IntArray): Int {
        val sums = LongArray(palette.size * 4)
        val counts = IntArray(palette.size)
        for (i in owner.indices) {
            val at = owner[i]
            if (at < 0) continue
            val c = pixels[i]
            counts[at]++
            sums[at * 4] += (c ushr 24).toLong()
            sums[at * 4 + 1] += ((c shr 16) and 0xff).toLong()
            sums[at * 4 + 2] += ((c shr 8) and 0xff).toLong()
            sums[at * 4 + 3] += (c and 0xff).toLong()
        }
        for (i in palette.indices) {
            val n = counts[i]
            if (n == 0) continue
            palette[i] = pack((sums[i * 4] / n).toInt(), (sums[i * 4 + 1] / n).toInt(), (sums[i * 4 + 2] / n).toInt(), (sums[i * 4 + 3] / n).toInt())
        }
        return counts.count { it > 0 }
    }

    /** Drops tiny components; they are anti-aliasing noise, not art. */
    private fun denoise(owner: IntArray, width: Int, height: Int, pixels: IntArray, palette: IntArray) {
        val n = width * height
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        val minArea = max(4, n / 150_000)
        for (start in 0 until n) {
            if (seen[start] || owner[start] < 0) continue
            val label = owner[start]
            var size = 0
            stack[size++] = start
            seen[start] = true
            var head = 0
            while (head < size) {
                val p = stack[head++]
                val x = p % width
                val y = p / width
                if (x > 0 && !seen[p - 1] && owner[p - 1] == label) { seen[p - 1] = true; stack[size++] = p - 1 }
                if (x + 1 < width && !seen[p + 1] && owner[p + 1] == label) { seen[p + 1] = true; stack[size++] = p + 1 }
                if (y > 0 && !seen[p - width] && owner[p - width] == label) { seen[p - width] = true; stack[size++] = p - width }
                if (y + 1 < height && !seen[p + width] && owner[p + width] == label) { seen[p + width] = true; stack[size++] = p + width }
            }
            if (size >= minArea) continue
            var target = -1
            for (k in 0 until size) {
                val p = stack[k]
                val x = p % width
                val y = p / width
                if (x > 0 && owner[p - 1] >= 0 && owner[p - 1] != label) { target = owner[p - 1]; break }
                if (x + 1 < width && owner[p + 1] >= 0 && owner[p + 1] != label) { target = owner[p + 1]; break }
                if (y > 0 && owner[p - width] >= 0 && owner[p - width] != label) { target = owner[p - width]; break }
                if (y + 1 < height && owner[p + width] >= 0 && owner[p + width] != label) { target = owner[p + width]; break }
            }
            if (target < 0) target = nearest(pixels[start], palette)
            for (k in 0 until size) owner[stack[k]] = target
        }
    }

    /**
     * Marching-squares boundaries. Every crossing point has degree two, so the
     * graph is stored in two flat arrays instead of a boxed HashMap.
     */
    private fun contours(owner: IntArray, width: Int, height: Int, label: Int, epsilon: Float, spread: Float, limit: Int): List<List<Pt>> {
        var minX = width; var minY = height; var maxX = -1; var maxY = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (owner[y * width + x] == label) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < minX) return emptyList()
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        val pw = bw + 2
        val mask = BooleanArray(pw * (bh + 2))
        for (y in 0 until bh) for (x in 0 until bw) {
            if (owner[(minY + y) * width + minX + x] == label) mask[(y + 1) * pw + x + 1] = true
        }
        val gw = 2 * bw + 3
        val graph = EdgeGraph()
        fun id(x: Int, y: Int) = (y + 2) * gw + (x + 2)
        fun point(edge: Int, cx: Int, cy: Int): Int = when (edge) {
            0 -> id(2 * cx - 1, 2 * cy - 2)
            1 -> id(2 * cx, 2 * cy - 1)
            2 -> id(2 * cx - 1, 2 * cy)
            else -> id(2 * cx - 2, 2 * cy - 1)
        }
        for (cy in 0..bh) for (cx in 0..bw) {
            val tl = mask[cy * pw + cx]
            val tr = mask[cy * pw + cx + 1]
            val br = mask[(cy + 1) * pw + cx + 1]
            val bl = mask[(cy + 1) * pw + cx]
            val edges = IntArray(4)
            var n = 0
            if (tl != tr) edges[n++] = 0
            if (tr != br) edges[n++] = 1
            if (br != bl) edges[n++] = 2
            if (bl != tl) edges[n++] = 3
            if (n == 2) graph.add(point(edges[0], cx, cy), point(edges[1], cx, cy))
            if (n == 4) {
                val inside = (if (tl) 1 else 0) + (if (tr) 1 else 0) + (if (br) 1 else 0) + (if (bl) 1 else 0)
                val saddle = tl && br
                val middle = inside >= 3
                val pairs = if (saddle == middle) intArrayOf(0, 1, 2, 3) else intArrayOf(3, 0, 1, 2)
                graph.add(point(pairs[0], cx, cy), point(pairs[1], cx, cy))
                graph.add(point(pairs[2], cx, cy), point(pairs[3], cx, cy))
            }
        }
        val loops = ArrayList<List<Pt>>()
        var cursor = 0
        val touched = graph.touched
        while (loops.size < limit && cursor < touched.size) {
            var start = -1
            while (cursor < touched.size) {
                val p = touched[cursor]
                if (graph.live(p)) { start = p; break }
                cursor++
            }
            if (start < 0) break
            val raw = Ints()
            raw.add(start)
            var current = start
            var previous = -1
            while (true) {
                val next = graph.next(current, previous)
                if (next < 0) break
                graph.remove(current, next)
                graph.remove(next, current)
                if (next == start) break
                raw.add(next)
                previous = current
                current = next
            }
            if (raw.size < 4) continue
            val points = ArrayList<Pt>(raw.size)
            for (k in 0 until raw.size) {
                val value = raw[k]
                points.add(Pt((value % gw - 2) / 2f + minX, (value / gw - 2) / 2f + minY))
            }
            val simple = simplifyClosed(points, epsilon)
            if (simple.size < 3) continue
            val expanded = if (spread > 0f) expand(simple, spread) else simple
            if (abs(area(expanded)) > 1.5f) loops.add(expanded)
        }
        loops.sortWith(compareByDescending { abs(area(it)) })
        return loops
    }

    /**
     * Sparse edge graph for the marching-squares border. A dense array over
     * the 2x lattice wasted hundreds of megabytes on a 2048 px photo.
     */
    private class EdgeGraph {
        private companion object { const val EMPTY = Int.MIN_VALUE }
        private var cap = 1 shl 14
        private var mask = cap - 1
        private var keys = IntArray(cap) { EMPTY }
        private var first = IntArray(cap) { -1 }
        private var second = IntArray(cap) { -1 }
        private var size = 0
        val touched = Ints()

        private fun slot(key: Int): Int {
            var i = (key * 0x9E3779B1.toInt()) and mask
            while (keys[i] != EMPTY && keys[i] != key) i = (i + 1) and mask
            return i
        }

        private fun grow() {
            val oldKeys = keys; val oldFirst = first; val oldSecond = second
            cap = cap shl 1; mask = cap - 1
            keys = IntArray(cap) { EMPTY }; first = IntArray(cap) { -1 }; second = IntArray(cap) { -1 }
            for (i in oldKeys.indices) {
                val key = oldKeys[i]
                if (key == EMPTY) continue
                val at = slot(key)
                keys[at] = key; first[at] = oldFirst[i]; second[at] = oldSecond[i]
            }
        }

        private fun ensure(extra: Int) {
            if ((size + extra) * 10 >= cap * 6) grow()
        }

        private fun insert(key: Int) {
            val at = slot(key)
            if (keys[at] == EMPTY) {
                keys[at] = key; first[at] = -1; second[at] = -1
                touched.add(key); size++
            }
        }

        fun add(a: Int, b: Int) {
            ensure(2)
            insert(a); insert(b)
            val ia = slot(a); val ib = slot(b)
            if (first[ia] < 0) first[ia] = b else second[ia] = b
            if (first[ib] < 0) first[ib] = a else second[ib] = a
        }

        fun live(key: Int): Boolean {
            val at = slot(key)
            return keys[at] != EMPTY && (first[at] >= 0 || second[at] >= 0)
        }

        fun next(current: Int, previous: Int): Int {
            val at = slot(current)
            if (keys[at] == EMPTY) return -1
            val a = first[at]; val b = second[at]
            return if (a >= 0 && a != previous) a else b
        }

        fun remove(current: Int, next: Int) {
            val at = slot(current)
            if (keys[at] == EMPTY) return
            if (first[at] == next) first[at] = -1 else if (second[at] == next) second[at] = -1
        }
    }

    private fun simplifyClosed(points: List<Pt>, epsilon: Float): List<Pt> {
        if (points.size < 4) return points
        var far = 1
        var best = -1f
        val first = points[0]
        for (i in 1 until points.size) {
            val dx = points[i].x - first.x
            val dy = points[i].y - first.y
            val d = dx * dx + dy * dy
            if (d > best) { best = d; far = i }
        }
        if (far < 2) return points
        val a = simplify(points.subList(0, far + 1), epsilon)
        val tail = ArrayList<Pt>(points.size - far + 1)
        for (i in far until points.size) tail.add(points[i])
        tail.add(first)
        val b = simplify(tail, epsilon)
        val out = ArrayList<Pt>(a.size + b.size)
        for (i in 0 until a.size - 1) out.add(a[i])
        for (i in 0 until b.size - 1) out.add(b[i])
        return distinct(out)
    }

    private fun simplify(points: List<Pt>, epsilon: Float): List<Pt> {
        if (points.size <= 2) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val stack = ArrayDeque<Int>()
        stack.addLast(0)
        stack.addLast(points.lastIndex)
        val limit = epsilon * epsilon
        while (stack.isNotEmpty()) {
            val end = stack.removeLast()
            val start = stack.removeLast()
            var far = -1
            var distance = limit
            for (i in start + 1 until end) {
                val d = lineDistance(points[i], points[start], points[end])
                if (d > distance) { distance = d; far = i }
            }
            if (far >= 0) {
                keep[far] = true
                stack.addLast(start); stack.addLast(far)
                stack.addLast(far); stack.addLast(end)
            }
        }
        val out = ArrayList<Pt>(points.size)
        for (i in points.indices) if (keep[i]) out.add(points[i])
        return out
    }

    private fun distinct(points: List<Pt>): List<Pt> {
        val out = ArrayList<Pt>(points.size)
        for (p in points) {
            val last = out.lastOrNull()
            if (last == null || abs(last.x - p.x) > 0.01f || abs(last.y - p.y) > 0.01f) out.add(p)
        }
        if (out.size > 1) {
            val a = out.first()
            val b = out.last()
            if (abs(a.x - b.x) <= 0.01f && abs(a.y - b.y) <= 0.01f) out.removeAt(out.lastIndex)
        }
        return out
    }

    private fun expand(points: List<Pt>, amount: Float): List<Pt> {
        val n = points.size
        if (n < 3) return points
        val sign = if (area(points) >= 0f) 1f else -1f
        val out = ArrayList<Pt>(n)
        for (i in 0 until n) {
            val p = points[i]
            val a = normalize(Pt(p.x - points[(i - 1 + n) % n].x, p.y - points[(i - 1 + n) % n].y))
            val b = normalize(Pt(points[(i + 1) % n].x - p.x, points[(i + 1) % n].y - p.y))
            var nx = (a.y + b.y) * sign
            var ny = (-a.x - b.x) * sign
            val length = sqrt(nx * nx + ny * ny)
            if (length < 1e-4f) { nx = a.y * sign; ny = -a.x * sign } else { nx /= length; ny /= length }
            val dot = (nx * a.y * sign - ny * a.x * sign).coerceAtLeast(0.35f)
            out.add(Pt(p.x + nx * amount / dot, p.y + ny * amount / dot))
        }
        return out
    }

    private data class Primitive(val kind: String, val x: Float, val y: Float, val w: Float, val h: Float, val corner: Float = 0f)

    /**
     * A filled island that is already a rectangle or an ellipse is emitted as
     * a real SVG shape. This keeps icon layers parametric and dramatically
     * shortens the XML compared with fitting a cubic path around a box.
     */
    private fun primitive(loop: List<Pt>): Primitive? {
        if (loop.size < 4) return null
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in loop) {
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        val w = maxX - minX
        val h = maxY - minY
        if (w < 3f || h < 3f) return null
        val fill = abs(area(loop)) / (w * h)
        // A filled island covering almost its whole bounding box is a
        // rectangle. The exact edge test is unreliable after outline spread,
        // so the fill ratio is the deciding signal.
        if (fill > 0.87f) {
            val corner = if (loop.size > 4 && fill < 0.97f) {
                sqrt((1f - fill) * w * h / (4f - 3.1415927f)).coerceIn(0f, min(w, h) / 2f)
            } else 0f
            return Primitive("rect", minX, minY, w, h, corner)
        }
        if (fill in 0.70f..0.87f) {
            val cx = (minX + maxX) / 2f
            val cy = (minY + maxY) / 2f
            val rx = w / 2f
            val ry = h / 2f
            val onEllipse = loop.count { p ->
                val nx = (p.x - cx) / rx
                val ny = (p.y - cy) / ry
                abs(sqrt(nx * nx + ny * ny) - 1f) <= 0.09f
            }
            if (onEllipse >= loop.size * 0.95f) return Primitive("ellipse", cx, cy, rx, ry)
        }
        return null
    }

    private fun groupLoops(loops: List<List<Pt>>): List<List<List<Pt>>> {
        if (loops.size <= 1) return if (loops.isEmpty()) emptyList() else listOf(loops)
        val n = loops.size
        val areas = FloatArray(n) { abs(area(loops[it])) }
        val boxes = Array(n) { i ->
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (p in loops[i]) {
                minX = min(minX, p.x); maxX = max(maxX, p.x)
                minY = min(minY, p.y); maxY = max(maxY, p.y)
            }
            floatArrayOf(minX, minY, maxX, maxY)
        }
        val parent = IntArray(n) { -1 }
        val depth = IntArray(n)
        val order = loops.indices.sortedByDescending { areas[it] }
        // Checking every larger loop for every point is quadratic and used to
        // dominate tracing time on photos with hundreds of small islands.
        // Index candidate parents by a coarse grid instead.
        val cell = 64f
        val cells = HashMap<Long, ArrayList<Int>>()
        val global = ArrayList<Int>()
        var totalMinX = Float.MAX_VALUE; var totalMinY = Float.MAX_VALUE
        var totalMaxX = -Float.MAX_VALUE; var totalMaxY = -Float.MAX_VALUE
        for (b in boxes) {
            totalMinX = min(totalMinX, b[0]); totalMinY = min(totalMinY, b[1])
            totalMaxX = max(totalMaxX, b[2]); totalMaxY = max(totalMaxY, b[3])
        }
        val totalArea = (totalMaxX - totalMinX) * (totalMaxY - totalMinY)
        fun key(x: Int, y: Int): Long = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)
        for (j in loops.indices) {
            val b = boxes[j]
            if ((b[2] - b[0]) * (b[3] - b[1]) > totalArea * 0.2f) {
                global += j
                continue
            }
            val x0 = kotlin.math.floor(b[0] / cell).toInt()
            val x1 = kotlin.math.floor(b[2] / cell).toInt()
            val y0 = kotlin.math.floor(b[1] / cell).toInt()
            val y1 = kotlin.math.floor(b[3] / cell).toInt()
            for (x in x0..x1) for (y in y0..y1) cells.getOrPut(key(x, y)) { ArrayList() } += j
        }
        val seen = IntArray(n) { -1 }
        for (i in order) {
            val p = loops[i][0]
            var best = -1
            var bestArea = Float.MAX_VALUE
            val near = cells[key(kotlin.math.floor(p.x / cell).toInt(), kotlin.math.floor(p.y / cell).toInt())]
            fun consider(j: Int) {
                if (seen[j] == i) return
                seen[j] = i
                if (i == j || areas[j] <= areas[i]) return
                val b = boxes[j]
                if (p.x < b[0] || p.x > b[2] || p.y < b[1] || p.y > b[3]) return
                if (inside(p, loops[j]) && areas[j] < bestArea) { best = j; bestArea = areas[j] }
            }
            for (j in global) consider(j)
            if (near != null) for (j in near) consider(j)
            parent[i] = best
            depth[i] = if (best >= 0) depth[best] + 1 else 0
        }
        val groups = ArrayList<List<List<Pt>>>(n)
        for (i in 0 until n) {
            if (depth[i] % 2 != 0) continue
            val group = ArrayList<List<Pt>>()
            group += loops[i]
            for (j in 0 until n) if (parent[j] == i && depth[j] % 2 == 1) group += loops[j]
            groups += group
        }
        return groups
    }

    private fun inside(p: Pt, polygon: List<Pt>): Boolean {
        var hit = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) hit = !hit
            j = i
        }
        return hit
    }

    private fun area(points: List<Pt>): Float {
        var sum = 0f
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x * b.y - b.x * a.y
        }
        return sum * 0.5f
    }

    private fun shapeD(points: List<Pt>, error: Float): String? {
        if (points.size < 3) return null
        rectangleD(points)?.let { return it }
        ellipseD(points)?.let { return it }
        val curve = if (error > 0f) {
            val fitted = fitClosed(points, error)
            if (safeCurve(fitted, points, error)) fitted else polygon(points)
        } else polygon(points)
        if (curve.segments.isEmpty()) return null
        val out = StringBuilder(64 + points.size * 12)
        out.append('M').append(fmt(curve.start.x)).append(' ').append(fmt(curve.start.y))
        for (segment in curve.segments) {
            if (segment.c1 == null || segment.c2 == null) {
                out.append('L').append(fmt(segment.end.x)).append(' ').append(fmt(segment.end.y))
            } else {
                out.append('C').append(fmt(segment.c1.x)).append(' ').append(fmt(segment.c1.y))
                out.append(' ').append(fmt(segment.c2.x)).append(' ').append(fmt(segment.c2.y))
                out.append(' ').append(fmt(segment.end.x)).append(' ').append(fmt(segment.end.y))
            }
        }
        out.append('Z')
        return out.toString()
    }

    private fun rectangleD(points: List<Pt>): String? {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in points) {
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        if (maxX - minX < 1.5f || maxY - minY < 1.5f) return null
        if (points.size > 8) return null
        val tolerance = 1.2f
        for (p in points) {
            val corner = (abs(p.x - minX) <= tolerance || abs(p.x - maxX) <= tolerance) &&
                (abs(p.y - minY) <= tolerance || abs(p.y - maxY) <= tolerance)
            if (!corner) return null
        }
        return "M${fmt(minX)} ${fmt(minY)}L${fmt(maxX)} ${fmt(minY)}L${fmt(maxX)} ${fmt(maxY)}L${fmt(minX)} ${fmt(maxY)}Z"
    }

    private fun ellipseD(points: List<Pt>): String? {
        if (points.size < 8) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in points) {
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        val rx = (maxX - minX) * 0.5f
        val ry = (maxY - minY) * 0.5f
        if (rx < 2f || ry < 2f) return null
        val cx = minX + rx
        val cy = minY + ry
        var total = 0f
        var large = 0f
        for (p in points) {
            val nx = (p.x - cx) / rx
            val ny = (p.y - cy) / ry
            val d = abs(sqrt(nx * nx + ny * ny) - 1f)
            total += d
            if (d > large) large = d
        }
        if (total / points.size > 0.07f || large > 0.2f) return null
        val k = 0.5522848f
        return buildString(200) {
            append('M').append(fmt(cx + rx)).append(' ').append(fmt(cy))
            append('C').append(fmt(cx + rx)).append(' ').append(fmt(cy + ry * k)).append(' ').append(fmt(cx + rx * k)).append(' ').append(fmt(cy + ry)).append(' ').append(fmt(cx)).append(' ').append(fmt(cy + ry))
            append('C').append(fmt(cx - rx * k)).append(' ').append(fmt(cy + ry)).append(' ').append(fmt(cx - rx)).append(' ').append(fmt(cy + ry * k)).append(' ').append(fmt(cx - rx)).append(' ').append(fmt(cy))
            append('C').append(fmt(cx - rx)).append(' ').append(fmt(cy - ry * k)).append(' ').append(fmt(cx - rx * k)).append(' ').append(fmt(cy - ry)).append(' ').append(fmt(cx)).append(' ').append(fmt(cy - ry))
            append('C').append(fmt(cx + rx * k)).append(' ').append(fmt(cy - ry)).append(' ').append(fmt(cx + rx)).append(' ').append(fmt(cy - ry * k)).append(' ').append(fmt(cx + rx)).append(' ').append(fmt(cy))
            append('Z')
        }
    }

    private fun fitClosed(points: List<Pt>, error: Float): Curve {
        val n = points.size
        if (n < 4) return polygon(points)
        val corner = BooleanArray(n)
        var corners = 0
        for (i in 0 until n) {
            val a = points[(i - 1 + n) % n]
            val b = points[i]
            val c = points[(i + 1) % n]
            val u = normalize(Pt(b.x - a.x, b.y - a.y))
            val v = normalize(Pt(c.x - b.x, c.y - b.y))
            if (u.x * v.x + u.y * v.y < 0.3f) { corner[i] = true; corners++ }
        }
        val splits = ArrayList<Int>()
        if (corners == 0) {
            splits.add(0); splits.add(n / 4); splits.add(n / 2); splits.add(3 * n / 4)
        } else {
            for (i in 0 until n) if (corner[i]) splits.add(i)
            if (splits.size == 1) splits.add((splits[0] + n / 2) % n)
        }
        splits.sort()
        val clean = ArrayList<Int>(splits.size)
        for (s in splits) if (clean.isEmpty() || clean.last() != s) clean.add(s)
        if (clean.size < 2) return polygon(points)
        val segments = ArrayList<Segment>()
        for (k in clean.indices) {
            val a = clean[k]
            val b = clean[(k + 1) % clean.size]
            val span = ArrayList<Pt>()
            var i = a
            while (true) {
                span.add(points[i])
                if (i == b) break
                i = (i + 1) % n
            }
            if (span.size < 2) continue
            val smooth = !corner[a]
            val t1 = if (!smooth) normalize(Pt(span[1].x - span[0].x, span[1].y - span[0].y))
                else normalize(Pt(points[(a + 1) % n].x - points[(a - 1 + n) % n].x, points[(a + 1) % n].y - points[(a - 1 + n) % n].y))
            val t2 = if (!corner[b]) normalize(Pt(points[(b - 1 + n) % n].x - points[(b + 1) % n].x, points[(b - 1 + n) % n].y - points[(b + 1) % n].y))
                else normalize(Pt(span[span.lastIndex - 1].x - span.last().x, span[span.lastIndex - 1].y - span.last().y))
            segments += fitCubic(span, t1, t2, error, 0)
        }
        if (segments.isEmpty()) return polygon(points)
        return Curve(points[clean[0]], segments)
    }

    private fun safeCurve(curve: Curve, points: List<Pt>, error: Float): Boolean {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in points) {
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        val margin = max(2f, error * 2f)
        var previous = curve.start
        for (segment in curve.segments) {
            if (segment.c1 != null && segment.c2 != null) {
                val chord = length(Pt(segment.end.x - previous.x, segment.end.y - previous.y))
                val handles = length(Pt(segment.c1.x - previous.x, segment.c1.y - previous.y)) +
                    length(Pt(segment.c2.x - segment.end.x, segment.c2.y - segment.end.y))
                if (chord < 0.01f || handles > chord * 2.6f + 2f) return false
                for (p in listOf(segment.c1, segment.c2)) {
                    if (p.x < minX - margin || p.x > maxX + margin || p.y < minY - margin || p.y > maxY + margin) return false
                }
                val bezier = Cubic(previous, segment.c1, segment.c2, segment.end)
                val middle = bezierPoint(bezier, 0.5f)
                if (middle.x < minX - margin || middle.x > maxX + margin || middle.y < minY - margin || middle.y > maxY + margin) return false
            }
            previous = segment.end
        }
        return true
    }

    private fun polygon(points: List<Pt>): Curve {
        val segments = ArrayList<Segment>(points.size)
        for (i in 1 until points.size) segments.add(Segment(null, null, points[i]))
        return Curve(points[0], segments)
    }

    private fun fitCubic(points: List<Pt>, t1: Pt, t2: Pt, error: Float, depth: Int): List<Segment> {
        if (points.size <= 2) {
            val a = points[0]
            val b = points.last()
            val distance = length(Pt(b.x - a.x, b.y - a.y))
            if (distance < 0.01f) return emptyList()
            if (length(t1) < 1e-4f || length(t2) < 1e-4f) return listOf(Segment(null, null, b))
            val d = distance / 3f
            return listOf(Segment(Pt(a.x + t1.x * d, a.y + t1.y * d), Pt(b.x + t2.x * d, b.y + t2.y * d), b))
        }
        var u = parameterize(points)
        var bezier = generate(points, u, t1, t2)
        var (maxError, split) = maxError(points, bezier, u)
        var passes = 0
        while (maxError >= error && passes < 4) {
            u = reparameterize(points, u, bezier)
            bezier = generate(points, u, t1, t2)
            val result = maxError(points, bezier, u)
            maxError = result.first
            split = result.second
            passes++
        }
        if (maxError < error || depth >= 24 || split <= 0 || split >= points.size - 1) {
            return listOf(Segment(bezier.c1, bezier.c2, bezier.p3))
        }
        val middle = normalize(Pt(points[split + 1].x - points[split - 1].x, points[split + 1].y - points[split - 1].y))
        val back = Pt(-middle.x, -middle.y)
        return fitCubic(points.subList(0, split + 1), t1, back, error, depth + 1) +
            fitCubic(points.subList(split, points.size), middle, t2, error, depth + 1)
    }

    private fun parameterize(points: List<Pt>): FloatArray {
        val u = FloatArray(points.size)
        for (i in 1 until points.size) {
            u[i] = u[i - 1] + length(Pt(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y))
        }
        val total = u.last()
        if (total <= 1e-5f) return FloatArray(points.size) { it.toFloat() / max(1, points.size - 1) }
        for (i in u.indices) u[i] /= total
        return u
    }

    private fun generate(points: List<Pt>, u: FloatArray, t1: Pt, t2: Pt): Cubic {
        val first = points.first()
        val last = points.last()
        var c00 = 0f; var c01 = 0f; var c11 = 0f; var x0 = 0f; var x1 = 0f
        for (i in points.indices) {
            val t = u[i]
            val s = 1f - t
            val b0 = s * s * s
            val b1 = 3f * t * s * s
            val b2 = 3f * t * t * s
            val b3 = t * t * t
            val a0 = Pt(t1.x * b1, t1.y * b1)
            val a1 = Pt(t2.x * b2, t2.y * b2)
            c00 += a0.x * a0.x + a0.y * a0.y
            c01 += a0.x * a1.x + a0.y * a1.y
            c11 += a1.x * a1.x + a1.y * a1.y
            val base = Pt(first.x * (b0 + b1) + last.x * (b2 + b3), first.y * (b0 + b1) + last.y * (b2 + b3))
            val d = Pt(points[i].x - base.x, points[i].y - base.y)
            x0 += a0.x * d.x + a0.y * d.y
            x1 += a1.x * d.x + a1.y * d.y
        }
        val det = c00 * c11 - c01 * c01
        var alpha1: Float
        var alpha2: Float
        if (abs(det) < 1e-6f) {
            val d = length(Pt(last.x - first.x, last.y - first.y)) / 3f
            alpha1 = d; alpha2 = d
        } else {
            alpha1 = (x0 * c11 - x1 * c01) / det
            alpha2 = (c00 * x1 - c01 * x0) / det
        }
        val distance = length(Pt(last.x - first.x, last.y - first.y))
        if (!alpha1.isFinite() || alpha1 < 0f) alpha1 = distance / 3f
        if (!alpha2.isFinite() || alpha2 < 0f) alpha2 = distance / 3f
        alpha1 = alpha1.coerceAtMost(distance * 0.9f)
        alpha2 = alpha2.coerceAtMost(distance * 0.9f)
        return Cubic(first, Pt(first.x + t1.x * alpha1, first.y + t1.y * alpha1), Pt(last.x + t2.x * alpha2, last.y + t2.y * alpha2), last)
    }

    private fun maxError(points: List<Pt>, bezier: Cubic, u: FloatArray): Pair<Float, Int> {
        var split = points.size / 2
        var worst = 0f
        for (i in 1 until points.size - 1) {
            val p = bezierPoint(bezier, u[i])
            val dx = p.x - points[i].x
            val dy = p.y - points[i].y
            val d = dx * dx + dy * dy
            if (d >= worst) { worst = d; split = i }
        }
        return sqrt(worst) to split
    }

    private fun reparameterize(points: List<Pt>, u: FloatArray, bezier: Cubic): FloatArray {
        val out = FloatArray(u.size)
        for (i in u.indices) out[i] = newton(bezier, points[i], u[i])
        return out
    }

    private fun newton(bezier: Cubic, point: Pt, guess: Float): Float {
        val p = bezierPoint(bezier, guess)
        val d1 = bezierDerivative(bezier, guess)
        val d2 = bezierSecond(bezier, guess)
        val dx = p.x - point.x
        val dy = p.y - point.y
        val numerator = dx * d1.x + dy * d1.y
        val denominator = d1.x * d1.x + d1.y * d1.y + dx * d2.x + dy * d2.y
        if (abs(denominator) < 1e-6f) return guess
        return (guess - numerator / denominator).coerceIn(0f, 1f)
    }

    private fun bezierPoint(b: Cubic, t: Float): Pt {
        val s = 1f - t
        val b0 = s * s * s
        val b1 = 3f * t * s * s
        val b2 = 3f * t * t * s
        val b3 = t * t * t
        return Pt(b0 * b.p0.x + b1 * b.c1.x + b2 * b.c2.x + b3 * b.p3.x, b0 * b.p0.y + b1 * b.c1.y + b2 * b.c2.y + b3 * b.p3.y)
    }

    private fun bezierDerivative(b: Cubic, t: Float): Pt {
        val s = 1f - t
        return Pt(3f * (s * s * (b.c1.x - b.p0.x) + 2f * s * t * (b.c2.x - b.c1.x) + t * t * (b.p3.x - b.c2.x)),
            3f * (s * s * (b.c1.y - b.p0.y) + 2f * s * t * (b.c2.y - b.c1.y) + t * t * (b.p3.y - b.c2.y)))
    }

    private fun bezierSecond(b: Cubic, t: Float): Pt {
        val s = 1f - t
        return Pt(6f * (s * (b.p0.x - 2f * b.c1.x + b.c2.x) + t * (b.c1.x - 2f * b.c2.x + b.p3.x)),
            6f * (s * (b.p0.y - 2f * b.c1.y + b.c2.y) + t * (b.c1.y - 2f * b.c2.y + b.p3.y)))
    }

    private fun uniform(pixels: IntArray, alpha: IntArray, at: Int, width: Int, height: Int, cutoff: Int): Boolean {
        val colour = pixels[at]
        val x = at % width
        val y = at / width
        val limit = 1600L
        if (x > 0 && alpha[at - 1] >= cutoff && distance(colour, pixels[at - 1]) > limit) return false
        if (x + 1 < width && alpha[at + 1] >= cutoff && distance(colour, pixels[at + 1]) > limit) return false
        if (y > 0 && alpha[at - width] >= cutoff && distance(colour, pixels[at - width]) > limit) return false
        if (y + 1 < height && alpha[at + width] >= cutoff && distance(colour, pixels[at + width]) > limit) return false
        return true
    }

    private fun nearest(colour: Int, palette: IntArray): Int {
        val a = colour ushr 24
        val r = (colour shr 16) and 0xff
        val g = (colour shr 8) and 0xff
        val b = colour and 0xff
        var best = 0
        var distance = Long.MAX_VALUE
        for (i in palette.indices) {
            val c = palette[i]
            val da = (a - (c ushr 24)).toLong()
            val dr = (r - ((c shr 16) and 0xff)).toLong()
            val dg = (g - ((c shr 8) and 0xff)).toLong()
            val db = (b - (c and 0xff)).toLong()
            val d = da * da * 6 + dr * dr * 2 + dg * dg * 4 + db * db * 3
            if (d < distance) { distance = d; best = i }
        }
        return best
    }

    private fun distance(a: Int, b: Int): Long {
        val da = ((a ushr 24) - (b ushr 24)).toLong()
        val dr = (((a shr 16) and 0xff) - ((b shr 16) and 0xff)).toLong()
        val dg = (((a shr 8) and 0xff) - ((b shr 8) and 0xff)).toLong()
        val db = ((a and 0xff) - (b and 0xff)).toLong()
        return da * da * 6 + dr * dr * 2 + dg * dg * 4 + db * db * 3
    }

    private fun pack(a: Int, r: Int, g: Int, b: Int): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun lineDistance(p: Pt, a: Pt, b: Pt): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        if (dx == 0f && dy == 0f) {
            val x = p.x - a.x; val y = p.y - a.y
            return x * x + y * y
        }
        val t = ((p.x - a.x) * dx + (p.y - a.y) * dy) / (dx * dx + dy * dy)
        val x = p.x - (a.x + t * dx)
        val y = p.y - (a.y + t * dy)
        return x * x + y * y
    }

    private fun normalize(p: Pt): Pt {
        val length = length(p)
        return if (length < 1e-6f) Pt(0f, 0f) else Pt(p.x / length, p.y / length)
    }

    private fun length(p: Pt): Float = sqrt(p.x * p.x + p.y * p.y)

    private fun fmt(value: Float): String {
        val scaled = (value * 100f).roundToInt()
        if (scaled == 0) return "0"
        val negative = scaled < 0
        val absolute = abs(scaled)
        val whole = absolute / 100
        val fraction = absolute % 100
        val body = when {
            fraction == 0 -> whole.toString()
            fraction % 10 == 0 -> "$whole.${fraction / 10}"
            else -> "$whole.${fraction.toString().padStart(2, '0')}"
        }
        return if (negative) "-$body" else body
    }

    private fun hex(value: Int): String = Integer.toHexString(value).padStart(2, '0')

    private class Ints(capacity: Int = 512) {
        var data = IntArray(capacity)
        var size = 0
        fun add(value: Int) {
            if (size == data.size) data = data.copyOf(max(8, data.size * 2))
            data[size++] = value
        }
        operator fun get(index: Int): Int = data[index]
    }
}