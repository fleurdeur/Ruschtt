package app.absentmotion.editor

import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.finiteFloat
import app.absentmotion.model.keyframes
import app.absentmotion.model.formatFloats
import app.absentmotion.model.valueAt
import app.absentmotion.model.withKeyframes
import app.absentmotion.tools.custom.JsLimits
import app.absentmotion.tools.custom.JsOutcome
import app.absentmotion.tools.custom.ToolJs
import app.absentmotion.tools.custom.ToolJsHost
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * A small, safe expression language for keyframes.  Applying an expression
 * bakes ordinary keyframes, so the engine, export and every importer keep using
 * the exact same XML they already understand.
 */
internal object Expressions {
    private class Vars(
        val time: Float, val t: Float, val frame: Int, val fps: Int, val width: Int, val height: Int,
        val index: Int, val value: Float, val sources: Map<String, Float> = emptyMap(),
    )

    private sealed interface Node { fun eval(v: Vars): Float }

    private class Const(val value: Float) : Node { override fun eval(v: Vars) = value }
    private class Var(val name: String) : Node {
        override fun eval(v: Vars): Float = v.sources[name] ?: when (name) {
            "time", "seconds" -> v.time
            "t", "progress" -> v.t
            "frame" -> v.frame.toFloat()
            "fps" -> v.fps.toFloat()
            "width" -> v.width.toFloat()
            "height" -> v.height.toFloat()
            "index", "component" -> v.index.toFloat()
            "value" -> v.value
            "pi" -> Math.PI.toFloat()
            else -> 0f
        }
    }
    private class Unary(val op: Char, val a: Node) : Node {
        override fun eval(v: Vars)= when (op) { '-' -> -a.eval(v); '+' -> a.eval(v); else -> if (a.eval(v) == 0f) 1f else 0f }
    }
    private class Binary(val op: String, val a: Node, val b: Node) : Node {
        override fun eval(v: Vars): Float {
            val x = a.eval(v); val y = b.eval(v)
            return when (op) {
                "+" -> x + y; "-" -> x - y; "*" -> x * y; "/" -> if (abs(y) < 1e-12f) 0f else x / y
                "%" -> if (abs(y) < 1e-12f) 0f else x % y; "^" -> x.pow(y)
                "<" -> if (x < y) 1f else 0f; "<=" -> if (x <= y) 1f else 0f
                ">" -> if (x > y) 1f else 0f; ">=" -> if (x >= y) 1f else 0f
                "==" -> if (abs(x - y) < 1e-6f) 1f else 0f; "!=" -> if (abs(x - y) >= 1e-6f) 1f else 0f
                "&&" -> if (x != 0f && y != 0f) 1f else 0f; "||" -> if (x != 0f || y != 0f) 1f else 0f
                else -> 0f
            }
        }
    }
    private class Call(val name: String, val args: List<Node>) : Node {
        override fun eval(v: Vars): Float {
            val a = args.map { it.eval(v) }
            fun at(i: Int) = a.getOrElse(i) { 0f }
            return when (name) {
                "sin" -> sin(at(0)); "cos" -> cos(at(0)); "tan" -> tan(at(0))
                "asin" -> asin(at(0).coerceIn(-1f, 1f)); "acos" -> acos(at(0).coerceIn(-1f, 1f)); "atan" -> atan(at(0))
                "abs" -> abs(at(0)); "floor" -> floor(at(0)); "ceil" -> ceil(at(0)); "round" -> round(at(0)); "sqrt" -> sqrt(max(0f, at(0)))
                "pow" -> at(0).pow(at(1)); "exp" -> Math.exp(at(0).toDouble()).toFloat(); "log" -> ln(max(1e-12f, at(0)))
                "min" -> a.minOrNull() ?: 0f; "max" -> a.maxOrNull() ?: 0f
                "clamp" -> at(0).coerceIn(min(at(1), at(2)), max(at(1), at(2)))
                "lerp", "mix" -> at(0) + (at(1) - at(0)) * at(2)
                "step" -> if (at(1) >= at(0)) 1f else 0f
                "smoothstep" -> {
                    val u = if (abs(at(2) - at(1)) < 1e-9f) 0f else ((at(0) - at(1)) / (at(2) - at(1))).coerceIn(0f, 1f)
                    u * u * (3f - 2f * u)
                }
                "random" -> hash(at(0).toDouble() + at(1).toDouble() * 17.0 + at(2).toDouble() * 131.0)
                "noise" -> noise(at(0), at(1))
                "wiggle" -> {
                    val freq = at(0).takeIf { abs(it) > 1e-6f } ?: 1f
                    val s = v.time * freq * 6.2831855f
                    (sin(s) * 0.65f + sin(s * 2.31f + 1.7f) * 0.35f) * at(1)
                }
                "pingpong" -> {
                    val lo = at(1); val hi = at(2)
                    val range = max(1e-9f, hi - lo)
                    val phase = ((at(0) - lo) / range) % 2f
                    lo + range * (if (phase < 0f) -phase else if (phase <= 1f) phase else 2f - phase)
                }
                "loop" -> {
                    val period = at(1).takeIf { abs(it) > 1e-9f } ?: 1f
                    at(0) - floor(at(0) / period) * period
                }
                "if" -> if (at(0) != 0f) at(1) else at(2)
                else -> 0f
            }
        }
    }

    private fun hash(x: Double): Float {
        var h = x.toLong() * -7046029254386353131L
        h = h xor (h ushr 33)
        h *= -4658895280553007687L
        h = h xor (h ushr 29)
        return ((h ushr 40).toInt() and 0xFFFFFF) / 16777215f
    }

    private fun noise(x: Float, seed: Float): Float {
        val i = floor(x).toInt(); val f = x - i
        val u = f * f * (3f - 2f * f)
        return hash(i.toDouble() + seed * 71.0) * (1f - u) + hash((i + 1).toDouble() + seed * 71.0) * u
    }

    private class Parser(val text: String) {
        var i = 0
        fun skip() { while (i < text.length && text[i].isWhitespace()) i++ }
        fun peek(): Char { skip(); return if (i < text.length) text[i] else '\u0000' }
        fun take(): Char { skip(); return if (i < text.length) text[i++] else '\u0000' }
        fun parse(): Node { val n = expr(); skip(); return n }
        fun expr(): Node {
            var left = term()
            while (true) {
                val op = when { match("||") -> "||"; match("&&") -> "&&"; else -> null } ?: break
                left = Binary(op, left, term())
            }
            return left
        }
        fun term(): Node {
            var left = compare()
            while (true) {
                val op = when { match("+") -> "+"; match("-") -> "-"; else -> null } ?: break
                left = Binary(op, left, compare())
            }
            return left
        }
        fun compare(): Node {
            var left = sum()
            while (true) {
                val op = when {
                    match(">=") -> ">="; match("<=") -> "<="; match("==") -> "=="; match("!=") -> "!="
                    match(">") -> ">"; match("<") -> "<"; else -> null
                } ?: break
                left = Binary(op, left, sum())
            }
            return left
        }
        fun sum(): Node {
            var left = factor()
            while (true) {
                val op = when { match("*") -> "*"; match("/") -> "/"; match("%") -> "%"; else -> null } ?: break
                left = Binary(op, left, factor())
            }
            return left
        }
        fun factor(): Node {
            var left = unary()
            if (match("^")) left = Binary("^", left, factor())
            return left
        }
        fun unary(): Node {
            val c = peek()
            if (c == '-' || c == '+' || c == '!') { take(); return Unary(c, unary()) }
            return primary()
        }
        fun primary(): Node {
            if (match("(")) { val n = expr(); match(")"); return n }
            val c = peek()
            if (c.isDigit() || c == '.') return number()
            if (c.isLetter() || c == '_') {
                val start = i
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                val name = text.substring(start, i).lowercase()
                if (match("(")) {
                    val args = ArrayList<Node>()
                    if (peek() != ')') {
                        args += expr()
                        while (match(",")) args += expr()
                    }
                    match(")")
                    return Call(name, args)
                }
                return Var(name)
            }
            take()
            return Const(0f)
        }
        fun number(): Node {
            val start = i
            while (i < text.length) {
                val c = text[i]
                val exponentSign = (c == '-' || c == '+') && i > start && (text[i - 1] == 'e' || text[i - 1] == 'E')
                if (!(c.isDigit() || c == '.' || c == 'e' || c == 'E' || exponentSign)) break
                i++
            }
            return Const(text.substring(start, i).toFloatOrNull() ?: 0f)
        }
        fun match(s: String): Boolean {
            skip()
            if (!text.regionMatches(i, s, 0, s.length)) return false
            if (s.all { it.isLetter() } && i + s.length < text.length && text[i + s.length].isLetterOrDigit()) return false
            i += s.length
            return true
        }
    }

    internal fun parts(text: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0; var start = 0
        for (i in text.indices) {
            when (text[i]) {
                '(' -> depth++
                ')' -> depth--
                ',' -> if (depth == 0) { out += text.substring(start, i); start = i + 1 }
            }
        }
        out += text.substring(start)
        return out.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("0") }
    }

    fun evaluate(
        text: String, time: Float, t: Float, frame: Int, fps: Int, width: Int, height: Int,
        index: Int, value: Float, sources: Map<String, Float> = emptyMap(),
    ): Float =
        runCatching { Parser(text).parse().eval(Vars(time, t, frame, fps, width, height, index, value, sources)) }.getOrDefault(0f)

    /**
     * Alpha: evaluates an expression as real JavaScript through the QuickJS
     * engine the custom-tool sandbox already ships. One QuickJS call handles
     * every frame of a bake, so a full expression costs a single thread and a
     * single parse instead of one engine start per frame.
     */
    internal fun evaluateJs(text: String, frames: List<FloatArray>, limits: JsLimits = JsBakeLimits): FloatArray {
        if (frames.isEmpty()) return FloatArray(0)
        val input = JSONArray()
        frames.forEach { f -> input.put(JSONArray().also { row -> f.forEach { v -> row.put(v.toDouble()) } }) }
        val args = JSONArray().put(text).put(input).toString()
        val host = ToolJsHost(answer = { _, _ -> ByteArray(0) })
        val outcome = ToolJs.call(JsExpressionSource, "run", args, emptyList(), host, limits)
        if (outcome !is JsOutcome.Done) return FloatArray(frames.size)
        return runCatching {
            val out = JSONArray(outcome.json)
            FloatArray(frames.size) { i -> out.optDouble(i, 0.0).toFloat() }
        }.getOrDefault(FloatArray(frames.size))
    }
}

/** Expression language stored on an expression node: "simple" (default) or "js". */
internal const val JsLanguage = "js"

private val JsBakeLimits = JsLimits(ticksTotal = 20_000_000, msBetweenCalls = 8_000)

/**
 * The QuickJS wrapper: `frames` is a list of [time, t, frame, fps, width,
 * height, index, value, pick] rows and the result is one number per row. A
 * thrown expression yields 0 for that frame, exactly like the simple parser.
 */
private val JsExpressionSource = """
function run(expr, frames) {
    var fn;
    try { fn = new Function('time', 't', 'frame', 'fps', 'width', 'height', 'index', 'value', 'pick', 'pi', 'return (' + expr + ');'); }
    catch (e) { return []; }
    var out = [];
    for (var i = 0; i < frames.length; i++) {
        var f = frames[i], v = 0;
        try { v = fn(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], Math.PI); } catch (e) { v = 0; }
        out.push(isFinite(v) ? v : 0);
    }
    return out;
}
""".trimIndent()

/**
 * Stored (raw) values for a transform property, used ONLY when the target
 * element does not exist yet (or is empty). These are the engine defaults
 * for a missing element; they are never written to any other property. Note
 * the Layer here is at t=0, so for a missing element this is exactly the
 * default, while a present element's own raw value takes precedence in
 * [bakeExpression].
 */
private fun Layer.storedValues(ref: PropRef): FloatArray? = when (ref) {
    PropRef.Location -> location
    PropRef.Pivot -> pivot
    PropRef.Scale -> scale
    PropRef.Tilt -> tilt
    PropRef.Rotation -> floatArrayOf(-rotation)
    PropRef.Skew -> floatArrayOf(Math.toRadians(skew[0].toDouble()).toFloat(), Math.toRadians(skew[1].toDouble()).toFloat())
    PropRef.Opacity -> floatArrayOf(opacity)
    else -> null
}

/**
 * Pick-whip link: another layer's property becomes a named variable
 * (`pick` by default) inside an expression, scaled by multiplier+offset.
 * Values are read at bake time from the source layer's own animation, so
 * exports and every importer keep working on plain baked keyframes.
 */
data class PickBinding(
    val layerId: Long,
    val ref: PropRef,
    val multiplier: Float = 1f,
    val offset: Float = 0f,
    val varName: String = "pick",
)

/** UI-units value of a pick source property component at a scene time (ms). */
internal fun Scene.pickSourceValue(pick: PickBinding, component: Int, globalMs: Int): Float {
    val source = layer(pick.layerId) ?: return 0f
    val element = source.element(pick.ref) ?: return 0f
    val span = (source.endTime - source.startTime).coerceAtLeast(1)
    val t = ((globalMs - source.startTime).toFloat() / span).coerceIn(0f, 1f)
    val raw = element.valueAt(t)?.split(',')?.mapNotNull { it.trim().finiteFloat() } ?: return 0f
    val stored = raw.getOrElse(component) { raw.lastOrNull() ?: 0f }
    val ui = when (pick.ref) {
        PropRef.Rotation -> -stored
        PropRef.Skew -> Math.toDegrees(stored.toDouble()).toFloat()
        else -> stored
    }
    return ui * pick.multiplier + pick.offset
}

/** Pick binding stored on a layer property's expression node, if any. */
internal fun Scene.pickBindingFor(layerId: Long, ref: PropRef): PickBinding? {
    val node = layer(layerId)?.element(ref)?.children?.firstOrNull { it.name == "expression" } ?: return null
    val sourceId = node["pickLayer"]?.toLongOrNull() ?: return null
    val sourceRef = listOf(
        PropRef.Location, PropRef.Scale, PropRef.Rotation, PropRef.Opacity,
        PropRef.Skew, PropRef.Tilt, PropRef.Pivot,
    ).firstOrNull { it.name == node["pickRef"] } ?: return null
    return PickBinding(
        sourceId, sourceRef,
        node["pickMul"]?.toFloatOrNull() ?: 1f,
        node["pickOff"]?.toFloatOrNull() ?: 0f,
    )
}

/**
 * Replaces ONE property with baked expression keyframes and stores the source
 * text. Only the target element is written (via `withElement(ref, ...)`): no
 * other property — position, scale, rotation or otherwise — gains or loses
 * keyframes, and layer timing is untouched. [current] is the property's
 * UI-unit value captured when the dialog was opened; it becomes the
 * expression's `value` input so value-relative expressions stay continuous
 * at apply time instead of jumping to the first key or a padded default.
 */
internal fun Scene.bakeExpression(layerId: Long, ref: PropRef, text: String, label: String = "", pick: PickBinding? = null, current: FloatArray? = null, language: String = "simple", at: Float = 0f): Scene {
    val layer = layer(layerId) ?: return this
    val js = language == JsLanguage
    val parts = Expressions.parts(text)
    val elementExists = layer.element(ref) != null
    // Stored-unit defaults, used only when the target element is missing or
    // empty; never applied to any other property.
    val fallback = layer.storedValues(ref)
    val element = layer.element(ref) ?: fallback?.let { XmlNode(ref.name, mapOf("value" to formatFloats(it))) } ?: return this
    // Expressions work in the units shown in the panels: rotation is stored
    // negated and skew is stored in radians, so convert at the boundary.
    fun toUi(v: Float) = when (ref) {
        PropRef.Rotation -> -v
        PropRef.Skew -> Math.toDegrees(v.toDouble()).toFloat()
        else -> v
    }
    fun toStored(v: Float) = when (ref) {
        PropRef.Rotation -> -v
        PropRef.Skew -> Math.toRadians(v.toDouble()).toFloat()
        else -> v
    }
    // The target element's own stored value at its EXACT component count:
    // parse the raw string without the FloatArray getters' default padding
    // (which would invent e.g. a third location component for a vec2 value).
    // At the playhead, not at the first keyframe: a keyframed element has no
    // `value` attribute, and reading t=0 here made an expression open at the
    // end of the clip jump back to where the layer started.
    val existing = (element["value"] ?: element.valueAt(at.coerceIn(0f, 1f)) ?: fallback?.joinToString(",") ?: "0")
        .split(',').mapNotNull { it.trim().finiteFloat() }.map { toUi(it) }.ifEmpty { listOf(0f) }
    // `value` input per component: the captured current value when supplied,
    // otherwise the element's own value above.
    fun valueFor(i: Int): Float = current?.getOrNull(i) ?: existing.getOrElse(i) { 0f }
    // JavaScript expressions are one program per component (like After
    // Effects): they are never split on commas, and `index` tells the program
    // which component it is computing. The simple parser keeps its
    // comma-per-component language.
    val source = if (js) List(existing.size.coerceAtLeast(1)) { text } else parts
    // An existing element keeps exactly its component count: a third
    // expression part on a vec2 location must not overwrite its z (that was
    // the "teleport" after applying an expression). A missing element gets
    // exactly the components the expression wrote - never padded defaults.
    val count = if (elementExists) existing.size else source.size
    val bakeCount = count.coerceAtLeast(1)
    val start = layer.startTime
    val end = layer.endTime
    val span = (end - start).coerceAtLeast(1)
    // Bake one keyframe per timeline frame (not per millisecond), capped so very
    // long layers stay light: at most ~12k keys, always including both ends.
    val frameMs = maxOf(1, (1000f / fps.coerceIn(1, 240)).roundToInt())
    val step = maxOf(frameMs, span / 12000)
    val offsets = ArrayList<Int>()
    var offset = 0
    while (offset < span) {
        offsets += offset
        offset += step
    }
    if (offsets.lastOrNull() != span) offsets += span
    // Continuity at the apply instant: whatever the expression returns at the
    // playhead, the property must still show its pre-apply value there, so
    // baked values shift by (current - expression(apply inputs)). Without
    // this an absolute expression teleports the layer the moment it applies.
    val applyOff = (at.coerceIn(0f, 1f) * span).roundToInt()
    val applyT = applyOff.toFloat() / span
    val applyFrame = ((start + applyOff) * fps.coerceIn(1, 240) / 1000f).roundToInt()
    fun applyInputs(i: Int): FloatArray = floatArrayOf(
        applyOff / 1000f, applyT, applyFrame.toFloat(), fps.toFloat(), width.toFloat(), height.toFloat(), i.toFloat(), valueFor(i),
        if (pick != null) pickSourceValue(pick, i, start + applyOff) else 0f,
    )
    val deltas = FloatArray(bakeCount) { i ->
        if (i >= source.size) 0f
        else if (js) valueFor(i) - Expressions.evaluateJs(source[i], listOf(applyInputs(i))).getOrElse(0) { 0f }
        else {
            val sources = if (pick != null) mapOf(pick.varName to pickSourceValue(pick, i, start + applyOff)) else emptyMap()
            valueFor(i) - Expressions.evaluate(source[i], applyOff / 1000f, applyT, applyFrame, fps, width, height, i, valueFor(i), sources)
        }
    }
    // One QuickJS call per component evaluates every baked frame at once, so
    // a JavaScript expression costs one engine start instead of one per frame.
    val jsValues: List<FloatArray>? = if (js) (0 until bakeCount).map { i ->
        val frames = offsets.map { off ->
            val t = off.toFloat() / span
            val frameNumber = ((start + off) * fps.coerceIn(1, 240) / 1000f).roundToInt()
            floatArrayOf(
                off / 1000f, t, frameNumber.toFloat(), fps.toFloat(), width.toFloat(), height.toFloat(), i.toFloat(), valueFor(i),
                if (pick != null) pickSourceValue(pick, i, start + off) else 0f,
            )
        }
        Expressions.evaluateJs(source[i], frames)
    } else null
    val keys = offsets.mapIndexed { k, off ->
        val t = off.toFloat() / span
        val frameNumber = ((start + off) * fps.coerceIn(1, 240) / 1000f).roundToInt()
        val values = FloatArray(bakeCount) { i ->
            // Components beyond the expression's own parts HOLD their current
            // value; re-evaluating the last part there would overwrite (and
            // jump) untouched components of the same property.
            if (i >= source.size) toStored(valueFor(i))
            else if (jsValues != null) toStored(jsValues.getOrElse(i) { FloatArray(offsets.size) }.getOrElse(k) { 0f } + deltas[i])
            else {
                val sources = if (pick != null) mapOf(pick.varName to pickSourceValue(pick, i, start + off)) else emptyMap()
                toStored(Expressions.evaluate(source[i], off / 1000f, t, frameNumber, fps, width, height, i, valueFor(i), sources) + deltas[i])
            }
        }
        Keyframe(t, formatFloats(values), gen = "expression")
    }
    val expression = XmlNode("expression", linkedMapOf("value" to text).also { attrs ->
        if (label.isNotBlank()) attrs["label"] = label
        if (js) attrs["lang"] = JsLanguage
        if (pick != null) {
            attrs["pickLayer"] = pick.layerId.toString()
            attrs["pickRef"] = pick.ref.name
            attrs["pickMul"] = pick.multiplier.toString()
            attrs["pickOff"] = pick.offset.toString()
        }
    })
    val next = element.copy(children = element.children.filterNot { it.name == "expression" } + expression).withKeyframes(keys)
    return update(layerId) { it.withElement(ref, next) }
}

/** Removes an expression and its generated keyframes, keeping the current value static. */
internal fun Scene.clearExpression(layerId: Long, ref: PropRef): Scene {
    val layer = layer(layerId) ?: return this
    val element = layer.element(ref) ?: return this
    if (element.children.none { it.name == "expression" }) return this
    val keys = element.keyframes.filter { it.gen != "expression" }
    val still = element.copy(children = element.children.filterNot { it.name == "expression" })
    val cleaned = if (keys.isEmpty()) {
        val first = element.keyframes.firstOrNull { it.gen == "expression" }?.v ?: element["value"] ?: "0"
        still.copy(attrs = still.attrs + ("value" to first), children = still.children.filterNot { it.name == "kf" })
    } else still.withKeyframes(keys)
    return update(layerId) { it.withElement(ref, cleaned) }
}

internal fun Layer.expressionText(ref: PropRef): String? =
    element(ref)?.children?.firstOrNull { it.name == "expression" }?.get("value")

/** Language of a stored expression: "js" for QuickJS, "simple" otherwise. */
internal fun Layer.expressionLanguage(ref: PropRef): String =
    element(ref)?.children?.firstOrNull { it.name == "expression" }?.get("lang") ?: "simple"
