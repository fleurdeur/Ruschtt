package app.absentmotion.compat

import app.absentmotion.effects.EffectDefinition
import app.absentmotion.effects.EffectParam
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.formatColor
import app.absentmotion.model.valueAt
import java.util.Locale

/**
 * Translates a source effect instance onto a native effect definition while
 * keeping every value and keyframe that has a meaningful counterpart.
 *
 * The importer deliberately leaves the original properties on effects it
 * could not identify. This pass runs only after the user picks a replacement,
 * so it can use the real source controls instead of defaults from a guess.
 */
object EffectApply {
    fun remap(effect: XmlNode, target: EffectDefinition): XmlNode {
        val properties = effect.children.filter { it.name == "property" && it["name"] != null }
        val used = HashSet<XmlNode>()
        val made = target.params.mapNotNull { param ->
            val prop = match(param, properties, used)
            if (prop != null) {
                used += prop
                translate(param, prop)
            } else null
        }
        val extras = effect.children.filter { it.name != "property" }
        // Keep source rows the target has no control for. Dropping them would
        // destroy values and keyframes the user still sees in the inspector and
        // could remap again; unknown rows are ignored by the target shader.
        val leftovers = properties.filter { it !in used }
        val attrs = (effect.attrs - "importedFrom") + ("id" to target.id)
        return carryEasing(effect, effect.copy(attrs = attrs, children = made + leftovers + extras))
    }

    /**
     * Copies easing curves by keyframe time when a converter had to rename,
     * split or merge a property. Values and easing belong to the same key, so
     * a translated control must never fall back to linear just because its
     * source control had a different name.
     */
    fun carryEasing(source: XmlNode, output: XmlNode): XmlNode {
        fun curvesOf(property: XmlNode): List<Pair<Float, String>> = property.children
            .filter { it.name == "kf" && !it["e"].isNullOrBlank() }
            .mapNotNull { key -> key["t"]?.toFloatOrNull()?.let { it to key["e"]!! } }
        val sourceRows = source.children.filter { it.name == "property" }
        val byName = sourceRows.mapNotNull { row -> row["name"]?.let { it to curvesOf(row) } }.toMap()
        val all = sourceRows.flatMap(::curvesOf)
        if (all.isEmpty()) return output
        fun at(curves: List<Pair<Float, String>>, time: Float): String? =
            curves.firstOrNull { kotlin.math.abs(it.first - time) < 0.0001f }?.second
        fun lookup(name: String?, time: Float): String? {
            // Prefer the curve that belonged to the same control. A converter
            // may split one row into several; only those new rows need the
            // time-based fallback, and they must not inherit an unrelated
            // control's elastic bounce just because it shares a key time.
            val own = name?.let(byName::get).orEmpty()
            return at(own, time) ?: at(all, time)
        }
        return output.copy(children = output.children.map { child ->
            if (child.name != "property" || child.children.none { it.name == "kf" }) child
            else child.copy(children = child.children.map { key ->
                if (key.name != "kf" || !key["e"].isNullOrBlank()) key
                else key["t"]?.toFloatOrNull()?.let { time -> lookup(child["name"], time)?.let { curve -> key.with("e", curve) } } ?: key
            })
        })
    }

    private fun match(param: EffectParam, properties: List<XmlNode>, used: MutableSet<XmlNode>): XmlNode? {
        val key = normalized(param.id)
        val label = normalized(param.label)
        val direct = properties.firstOrNull { it !in used && normalized(it["name"]!!) == key }
            ?: properties.firstOrNull { it !in used && normalized(it["name"]!!) == label }
            ?: properties.firstOrNull { it !in used && aliases(param.id).any { a -> normalized(it["name"]!!) == a } }
        if (direct != null) return direct
        if (param.kind == "point") return pointPair(properties, used, param.id)
        return properties.firstOrNull { it !in used && param.kind == "float" && it.children.any { k -> k.name == "kf" } }
    }

    /** Two scalar rows such as cx/cy become one vec2 row with merged keys. */
    private fun pointPair(properties: List<XmlNode>, used: MutableSet<XmlNode>, target: String): XmlNode? {
        fun find(names: Set<String>) = properties.firstOrNull { it !in used && normalized(it["name"]!!) in names }
        val x = find(setOf("cx", "x", "centerx", "positionx", "locx", "locationx"))
        val y = find(setOf("cy", "y", "centery", "positiony", "locy", "locationy"))
        if (x == null && y == null) return null
        val ax = x ?: y!!
        val ay = y ?: x!!
        val times = (ax.children.filter { it.name == "kf" }.mapNotNull { it["t"] } +
            ay.children.filter { it.name == "kf" }.mapNotNull { it["t"] })
            .distinctBy { String.format(Locale.US, "%.6f", it.toFloatOrNull() ?: 0f) }
            .sortedBy { it.toFloatOrNull() ?: 0f }
        val xf = { at: Float -> number(ax.valueAt(at)) }
        val yf = { at: Float -> number(ay.valueAt(at)) }
        if (times.isEmpty()) {
            val node = XmlNode("property", mapOf("name" to target, "type" to "vec2", "value" to formatFloats(floatArrayOf(xf(0f), yf(0f)))))
            used += ax; used += ay
            return node
        }
        val keys = times.map { t ->
            val at = t.toFloatOrNull() ?: 0f
            // Times can be written as 0, 0.0 or 0.000000 by different
            // exporters. Match numerically so easing is not lost on a
            // cosmetic difference in formatting.
            val source = (ax.children + ay.children).firstOrNull {
                it.name == "kf" && kotlin.math.abs((it["t"]?.toFloatOrNull() ?: 0f) - at) < 0.0001f
            }
            val attrs = linkedMapOf("t" to t, "v" to formatFloats(floatArrayOf(xf(at), yf(at))))
            source?.get("e")?.takeIf { it.isNotBlank() }?.let { attrs["e"] = it }
            source?.get("gen")?.takeIf { it.isNotBlank() }?.let { attrs["gen"] = it }
            XmlNode("kf", attrs)
        }
        used += ax; used += ay
        val attrs = (ax.attrs - "name" - "type" - "value") + mapOf("name" to target, "type" to "vec2")
        return XmlNode("property", attrs, keys)
    }

    private fun translate(param: EffectParam, prop: XmlNode): XmlNode {
        val keys = prop.children.filter { it.name == "kf" }
        val values = keys.ifEmpty { listOf(XmlNode("", mapOf("v" to (prop["value"] ?: prop.text)))) }
        fun value(raw: String): String = when (param.kind) {
            "color" -> color(raw) ?: param.default
            "switch" -> (raw.trim().lowercase(Locale.US) in setOf("true", "1", "yes")).toString()
            "point" -> point(raw, param.default)
            "choice" -> param.choiceValues.minByOrNull { kotlin.math.abs(it - number(raw)) }?.let { formatFloats(floatArrayOf(it)) } ?: param.default
            "text" -> raw
            else -> number(raw).coerceIn(param.min, param.max).let { formatFloats(floatArrayOf(it)) }
        }
        if (keys.isEmpty()) {
            val attrs = (prop.attrs - "name" - "type" - "value") + mapOf("name" to param.id, "type" to param.type,
                "value" to value(prop["value"] ?: prop.text))
            return XmlNode("property", attrs)
        }
        val children = keys.map { k ->
            // Keep every source key attribute (easing, generated flag and any
            // exporter metadata); only the time and value are translated.
            val attrs = linkedMapOf<String, String>()
            attrs.putAll(k.attrs)
            attrs["t"] = k["t"] ?: "0"
            attrs["v"] = value(k["v"].orEmpty())
            XmlNode("kf", attrs)
        }
        val attrs = (prop.attrs - "name" - "type" - "value") + mapOf("name" to param.id, "type" to param.type)
        return XmlNode("property", attrs, children)
    }

    private fun number(raw: String?): Float =
        raw?.split(',')?.firstOrNull()?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f

    private fun point(raw: String?, fallback: String): String {
        val parts = raw?.split(',')?.mapNotNull { it.trim().toFloatOrNull() } ?: return fallback
        val f = fallback.split(',').mapNotNull { it.trim().toFloatOrNull() }
        return formatFloats(floatArrayOf(parts.getOrElse(0) { f.getOrElse(0) { 0f } }, parts.getOrElse(1) { f.getOrElse(1) { 0f } }))
    }

    fun color(raw: String?): String? {
        val t = raw?.trim()?.lowercase(Locale.US) ?: return null
        if (Regex("#[0-9a-f]{8}").matches(t)) return t
        if (Regex("#[0-9a-f]{6}").matches(t)) return "#ff" + t.drop(1)
        if (Regex("#[0-9a-f]{3}").matches(t)) return "#ff" + t.drop(1).map { "$it$it" }.joinToString("")
        if (t.startsWith("0x")) {
            val n = t.drop(2).toLongOrNull(16) ?: return null
            return formatColor(if (t.length == 10) n.toInt() else (0xff000000L or n).toInt())
        }
        return null
    }

    private fun aliases(id: String): Set<String> {
        val n = normalized(id)
        return when (n) {
            "source" -> setOf("oldcolor", "from", "fromcolor", "color")
            "target" -> setOf("newcolor", "to", "tocolor", "replace")
            "center" -> setOf("cxcy", "position", "location", "origin", "centerpoint")
            "progress" -> setOf("amount", "completion", "value")
            "amount" -> setOf("strength", "progress", "value")
            "strength" -> setOf("amount", "intensity", "value")
            "radius" -> setOf("size", "distance")
            "feather" -> setOf("softness", "smoothness")
            "speed" -> setOf("rate")
            // Alight 5.4 renamed Wave Warp's cross-wave controls. Keep both
            // spellings so XML and linked projects made with either version
            // drive the same shader inputs.
            "warpangle" -> setOf("warp", "direction")
            "magnitude2" -> setOf("crossmagnitude", "yamp")
            "spacing2" -> setOf("crossspacing", "yspace")
            else -> emptySet()
        }
    }

    private fun normalized(value: String): String = value.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

}