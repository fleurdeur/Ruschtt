package app.absentmotion.compat

import android.graphics.BitmapFactory
import app.absentmotion.model.finiteFloat
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.effects.EffectDefinition
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.keyframes
import app.absentmotion.model.withKeyframes
import app.absentmotion.model.valueAt
import app.absentmotion.platform.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.withSign

class EffectMigration(
    private val rules: Map<String, Rule>,
    private val catalog: EffectCatalog,
    private val textureSize: (String) -> Pair<Int, Int>? = { null },
) {
    private val definitionsById = catalog.definitions.associateBy { it.id }
    private val definitionsByKey = catalog.definitions.associateBy { it.key }
    class Conversion(
        val to: String?,
        val power: Float = 1f,
        val scale: Float = 1f,
        val offset: Float = 0f,
        val wrap: Float = 0f,
        val min: Float = -Float.MAX_VALUE,
        val max: Float = Float.MAX_VALUE,
        val values: Map<String, Float> = emptyMap(),
        val neutral: String? = null,
        val component: Int = -1,
        val plus: String? = null,
        val relative: Boolean = false,
        val per: String? = null,
        val take: Int = 0,
        val gate: String? = null,
        val ignore: Boolean = false,
        val turn: Boolean = false,
        val blank: String? = null,
        val signs: List<Float> = emptyList(),
        val pre: List<Float> = emptyList(),
        val absent: String? = null,
        val pad: List<Float> = emptyList(),
        val slot: Int = -1,
        val texts: Map<String, String> = emptyMap(),
        val plusScale: Float = 1f,
        val over: String? = null,
        val overDefault: String? = null,
        val polar: Boolean = false,
        val unlessEnabled: String? = null,
        val ignoreWhenDisabled: String? = null,
        val ignoreWhenEnabled: String? = null,
        val bake: Boolean = false,
        val times: String? = null,
        val otherwise: Float? = null,
    )

    class Turn(val quat: String, val spin: String, val to: List<String>, val inverse: Boolean = false, val sphere: Boolean = false)

    class Rule(
        val to: String,
        val params: Map<String, List<Conversion?>>,
        val set: Map<String, String>,
        val onlyWith: String? = null,
        val turn: Turn? = null,
        val prefer: List<Rule> = emptyList(),
    )

    /** One effect or setting group that needs the user's decision after import. */
    data class Gap(
        val id: String,
        val label: String,
        val properties: List<String>,
        /** True when the whole effect was missing, not only some of its settings. */
        val missing: Boolean = false,
        /** Native effects that look closest, best first. */
        val suggestions: List<String> = emptyList(),
        /** Effect the importer used as a temporary stand-in, if any. */
        val mappedTo: String? = null,
    ) : java.io.Serializable

    data class Result(val scene: Scene, val converted: Map<String, Int>, val dropped: Set<String>, val gaps: List<Gap> = emptyList()) {
        val changed: Boolean get() = converted.isNotEmpty()
    }

    private val BlendAliases = mapOf("difference" to "diff", "add" to "linear-dodge", "luminosity" to "luminance")
    private val textureProperties = rules.mapValues { (_, rule) ->
        (rule.prefer + rule).flatMap { candidate ->
            candidate.params.filterValues { conversions -> conversions.any { it?.per == "texture" } }.keys
        }.toSet()
    }.filterValues { it.isNotEmpty() }

    /** A conservative match: only exporter spelling/punctuation variants, never vague similarity. */
    private fun inferTarget(effect: XmlNode): EffectDefinition? {
        val id = effect["id"] ?: return null
        if (definitionsById.containsKey(id) || definitionsByKey.containsKey(id)) return null
        val localName = id.substringAfterLast('.').replace('-', ' ').replace('_', ' ')
        val sources = listOfNotNull(
            id.substringAfterLast('.'),
            localName,
            effect["name"],
            effect["label"],
        ).map(::matchName).filter { it.isNotEmpty() }.toSet()
        if (sources.isEmpty()) return null
        fun targetNames(target: EffectDefinition): Set<String> = (
            listOf(target.id.substringAfterLast('.'), target.key, target.name, target.page) + target.aliases
            ).map(::matchName).filter { it.isNotEmpty() }.toSet()
        val available = catalog.definitions.filter { it.available }
        return available.firstOrNull { target -> targetNames(target).any { it in sources } }
            ?: catalog.definitions.firstOrNull { target -> targetNames(target).any { it in sources } }
    }

    fun migrate(scene: Scene): Result {
        val converted = linkedMapOf<String, Int>()
        val dropped = sortedSetOf<String>()
        val gaps = linkedMapOf<String, MutableSet<String>>()
        fun noteGap(node: XmlNode, properties: Collection<String>) {
            val id = node["id"] ?: return
            gaps.getOrPut(id) { linkedSetOf() }.addAll(properties)
        }
        var renamed = false
        val media = scene.node.children.filter { it.name == "media" }.mapNotNull { m ->
            val w = m["width"]?.finiteFloat()?.takeIf { it > 0f } ?: return@mapNotNull null
            val h = m["height"]?.finiteFloat()?.takeIf { it > 0f } ?: return@mapNotNull null
            m["uri"]?.let { it to if (m["orientation"] in setOf("90", "270")) floatArrayOf(h, w) else floatArrayOf(w, h) }
        }.toMap(mutableMapOf<String, FloatArray?>())
        fun visit(node: XmlNode, dims: FloatArray, clipped: Boolean = false): XmlNode {
            val baseRule = if (node.name == "effect") rules[node["id"]] else null
            if (node.name == "effect" && baseRule == null) inferTarget(node)?.let { target ->
                renamed = true
                converted.merge("${node["id"]!!.substringAfterLast('.')} → ${target.name}", 1, Int::plus)
                val translated = remap(node, target)
                return translated.copy(children = translated.children.map { child ->
                    if (child.name == "property") child else visit(child, dims, clipped)
                })
            }
            val chosen = baseRule?.let { r ->
                (r.prefer + r).firstNotNullOfOrNull { candidate ->
                    if (candidate.onlyWith != null && node.children.none { c -> c.name == "property" && c["name"] == candidate.onlyWith }) {
                        null
                    } else {
                        // Prefer a target the device can actually run: a
                        // mapped-but-unavailable effect is the greyed-out
                        // effect users see with no explanation.
                        (catalog.definitions.firstOrNull { d -> d.key == candidate.to && d.available }
                            ?: catalog.definitions.firstOrNull { d -> d.key == candidate.to })?.let { own -> candidate to own }
                    }
                }
            }
            val rule = chosen?.first
            val own = chosen?.second
            val older = own != null && node["id"] == own.id
            if (rule != null && own != null && (!older || node.children.any { c -> c.name == "property" && own.params.none { it.id == c["name"] } && (rule.params.isEmpty() || c["name"] in rule.params) })) {
                if (older) renamed = true else converted.merge("${node["id"]!!.substringAfterLast('.')} → ${own.name}", 1, Int::plus)
                val convertedEffect = convert(node, rule, own, older, dims) { dropped += "${own.name}: $it"; noteGap(node, listOf(it)) }
                return if (node["id"] == "com.alightcreative.effects.lumastamper" && clipped) convertedEffect.copy(children = convertedEffect.children.map {
                    if (it["name"] == "compositing") it.with("value", "0") else it
                }) else convertedEffect
            }
            if (rule == null && node.name == "effect" && node["id"] == "absent.cube") oldAlightCube(node)?.let { renamed = true; return it }
            // Effects nothing maps to are still offered for manual replacement,
            // with every property (and its keyframes/easing) left intact.
            if (node.name == "effect" && rule == null && own == null) {
                val id = node["id"]
                val known = id != null && (definitionsById.containsKey(id) || definitionsByKey.containsKey(id)) || id == "absent.cube"
                if (id != null && !known) {
                    val props = node.children.filter { it.name == "property" }.mapNotNull { it["name"] }
                    noteGap(node, props)
                }
            }
            val here = if (node.name in Scene.LAYER_TAGS) BlendAliases[node["blending"]]?.let { renamed = true; node.with("blending", it) } ?: node else node
            val inner = if (here.name in Scene.LAYER_TAGS) layerDims(here, dims, media) else dims
            return if (here.children.isEmpty()) here else here.copy(children = here.children.map { visit(it, inner, here["clippingMask"] == "true") })
        }
        val w = scene.node["width"]?.finiteFloat()?.takeIf { it > 0f } ?: 1080f
        val h = scene.node["height"]?.finiteFloat()?.takeIf { it > 0f } ?: 1080f
        var root = visit(scene.node, floatArrayOf(w, h, 0f, w, h, w, h))
        val foreign = root["am"]?.startsWith("com.alightcreative") == true
        if (foreign) root = root.copy(attrs = root.attrs + ("am" to "app.absentmotion") + ("alightImport" to "true") + ("alightPivots" to "true"), children = root.children.map { heldGroup(alightStrokes(pixelText(premulBlend(squaredBlendOpacity(it))))) }).let(::pivotPlaced)
        val made = gaps.map { (id, properties) ->
            val name = definitionsById[id]?.name ?: id.substringAfterLast('.').replace('-', ' ')
            Gap(id, name, properties.toList(), missing = true,
                suggestions = catalog.definitions.filter { it.available }.map { d ->
                    val words = (name.lowercase() + " " + properties.joinToString(" ").lowercase()).split(Regex("[^a-z0-9]+")).filter { it.length > 2 }.toSet()
                    val text = (d.name + " " + d.description + " " + d.params.joinToString(" ") { it.label }).lowercase()
                    d.id to words.count { text.contains(it) }
                }.filter { it.second > 0 }.sortedByDescending { it.second }.take(3).map { it.first })
        }
        return Result(if (converted.isEmpty() && !renamed && !foreign) scene else Scene(root), converted, dropped, made)
    }

    /** Stable, punctuation-insensitive property matching for exporter name variants. */
    private fun matchName(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }

    /** Swaps one imported effect for a chosen one, keeping every property value, keyframe, and easing. */
    fun remap(effect: XmlNode, definition: EffectDefinition): XmlNode {
        if (effect.name != "effect") return effect
        val from = effect["id"]
        val source = from?.let { definitionsById[it] ?: definitionsByKey[it] }
        val renamed = effect.children.map { child ->
            if (child.name != "property") return@map child
            val name = child["name"] ?: return@map child
            val param = definition.params.firstOrNull { it.id == name }
                ?: source?.params?.firstOrNull { it.id == name }?.let { old ->
                    val label = old.label.lowercase()
                    definition.params.firstOrNull { it.label.lowercase() == label }
                }
                ?: definition.params.firstOrNull { matchName(it.id) == matchName(name) }
                ?: definition.params.firstOrNull { matchName(it.label) == matchName(name) }
                ?: source?.params?.firstOrNull { matchName(it.id) == matchName(name) }?.let { old ->
                    definition.params.firstOrNull { matchName(it.label) == matchName(old.label) }
                }
                ?: source?.params?.firstOrNull { matchName(it.label) == matchName(name) }?.let { old ->
                    definition.params.firstOrNull { matchName(it.id) == matchName(old.id) }
                        ?: definition.params.firstOrNull { matchName(it.label) == matchName(old.label) }
                }
                ?: child["label"]?.let { label -> definition.params.firstOrNull { matchName(it.label) == matchName(label) || matchName(it.id) == matchName(label) } }
            if (param == null || param.id == name) child else child.with("name", param.id)
        }
        return effect.copy(
            attrs = (effect.attrs - "gen") + ("id" to definition.id) + ("importedFrom" to (effect["importedFrom"] ?: from ?: "")),
            children = renamed,
        )
    }

    private fun oldAlightCube(effect: XmlNode): XmlNode? {
        fun prop(name: String) = effect.children.firstOrNull { it.name == "property" && it["name"] == name }
        if ((prop("alight")?.valueAt(0f)?.trim()?.finiteFloat() ?: 0f) < 0.5f) return null
        val edge = prop("edge") ?: return null
        val missing = listOf("alHeight", "alDepth").filter { prop(it) == null }
        return if (missing.isEmpty()) null else effect.copy(children = effect.children + missing.map { edge.with("name", it) })
    }

    private fun layerDims(layer: XmlNode, dims: FloatArray, media: MutableMap<String, FloatArray?>): FloatArray {
        val size = sizeOf(layer)
        val scale = transformOf(layer, "scale")?.split(',')?.mapNotNull { it.trim().finiteFloat() }.orEmpty()
        val sx = abs(scale.getOrElse(0) { 1f }); val sy = abs(scale.getOrElse(1) { scale.getOrElse(0) { 1f } })
        val w = size?.get(0) ?: dims[0]; val h = size?.get(1) ?: dims[1]
        val uri = (layer["fillImage"] ?: layer["fillVideo"]).takeIf { layer["fillType"] == "media" }
        if (uri != null && uri !in media && layer.children.any { child ->
                val names = textureProperties[child["id"]]
                child.name == "effect" && names != null && child.children.any { it.name == "property" && it["name"] in names }
            }) {
            media[uri] = textureSize(uri)?.takeIf { (width, height) -> width > 0 && height > 0 }
                ?.let { (width, height) -> floatArrayOf(width.toFloat(), height.toFloat()) }
        }
        val texture = media[uri]?.let { floatArrayOf(w / it[0], h / it[1]) }
        val texel = when {
            texture == null -> floatArrayOf(1f, 1f)
            layer["mediaFillMode"] == "fill" -> FloatArray(2) { maxOf(texture[0], texture[1]) }
            layer["mediaFillMode"] == "fit" -> FloatArray(2) { minOf(texture[0], texture[1]) }
            else -> texture
        }
        return floatArrayOf(w, h, dims.getOrElse(2) { 0f } + rotationOf(layer), (size?.get(0) ?: dims.getOrElse(3) { w }) * sx, (size?.get(1) ?: dims.getOrElse(4) { h }) * sy,
            dims.getOrElse(5) { w }, dims.getOrElse(6) { h }, texel[0], texel[1])
    }

    private fun transformOf(layer: XmlNode, name: String): String? =
        layer.children.firstOrNull { it.name == "transform" }?.children?.firstOrNull { it.name == name }?.valueAt(0f)

    private fun pivotPlaced(scene: XmlNode): XmlNode {
        fun pivot(layer: XmlNode?) = layer?.child("transform")?.child("pivot")
        fun xy(v: String?) = v?.split(',')?.map { it.trim().finiteFloat() ?: 0f }.orEmpty().let { floatArrayOf(it.getOrElse(0) { 0f }, it.getOrElse(1) { 0f }) }
        val layers = scene.children.filter { it.name in Scene.LAYER_TAGS }.associateBy { it["id"] }
        return scene.copy(children = scene.children.map { node ->
            if (node.name !in Scene.LAYER_TAGS) return@map node
            val layer = node.copy(children = node.children.map { if (it.name == "scene") pivotPlaced(it) else it })
            val terms = listOfNotNull(pivot(layer)?.let { it to 1f }, pivot(node["parent"]?.let { layers[it] })?.let { it to -1f })
            val moving = terms.filter { it.first.isKeyframed }
            val transform = layer.child("transform") ?: XmlNode("transform")
            val location = transform.child("location") ?: XmlNode("location", mapOf("value" to "0,0,0"))
            if (moving.size > 1 || moving.isNotEmpty() && (location.isKeyframed || moving[0].second < 0)) return@map layer
            val still = FloatArray(2).also { d -> for ((n, sign) in terms) if (!n.isKeyframed) xy(n["value"]).forEachIndexed { i, v -> d[i] += sign * v } }
            fun shifted(v: String, by: FloatArray): String {
                val parts = v.split(',').map { it.trim().finiteFloat() ?: 0f }.toFloatArray()
                for (i in 0 until minOf(2, parts.size)) parts[i] += by[i]
                return formatFloats(parts)
            }
            val placed = when {
                moving.isNotEmpty() -> {
                    val (n, sign) = moving[0]
                    val base = location["value"] ?: return@map layer
                    location.withKeyframes(n.keyframes.map { k -> k.copy(v = shifted(base, xy(k.v).let { floatArrayOf(sign * it[0] + still[0], sign * it[1] + still[1]) })) })
                }
                still[0] == 0f && still[1] == 0f -> return@map layer
                location.isKeyframed -> location.withKeyframes(location.keyframes.map { it.copy(v = shifted(it.v, still)) })
                else -> location.with("value", shifted(location["value"] ?: return@map layer, still))
            }
            layer.withChild("transform", transform.withChild("location", placed))
        })
    }

    private fun heldGroup(node: XmlNode): XmlNode {
        if (node.name != "embedScene") return node
        val inner = node.children.firstOrNull { it.name == "scene" } ?: return node
        val played = (node["inTime"]?.toIntOrNull() ?: 0).coerceAtLeast(0) + (node["endTime"]?.toIntOrNull() ?: 0) - (node["startTime"]?.toIntOrNull() ?: 0)
        val hold = (inner["retime"] ?: "off") == "off" && (node["speed"]?.finiteFloat() ?: 1f) == 1f &&
            node.children.none { it.name == "speedMap" || it.name == "frame" } && played > (inner["totalTime"]?.toIntOrNull() ?: Int.MAX_VALUE)
        val scene = inner.copy(children = inner.children.map(::heldGroup)).let { if (hold) it.with("retime", "freeze") else it }
        return node.copy(children = node.children.map { if (it === inner) scene else it })
    }

    private fun pixelText(node: XmlNode): XmlNode = when {
        node.name == "text" -> node.with("textMetrics", "pixel")
        node.children.isEmpty() -> node
        else -> node.copy(children = node.children.map(::pixelText))
    }

    private fun alightStrokes(node: XmlNode): XmlNode = when {
        node.name == "drawing" -> node.with("strokeLook", "alight")
        node.children.isEmpty() -> node
        else -> node.copy(children = node.children.map(::alightStrokes))
    }

    private fun premulBlend(node: XmlNode): XmlNode {
        if (node.name !in Scene.LAYER_TAGS) return node
        val layer = if (node.name != "embedScene") node else node.copy(children = node.children.map { s -> if (s.name == "scene") s.copy(children = s.children.map(::premulBlend)) else s })
        return if (layer["blending"] in setOf("hard-light", "soft-light") && layer.children.none { it.name == "effect" }) layer.with("blendSource", "premul") else layer
    }

    private fun squaredBlendOpacity(node: XmlNode): XmlNode {
        if (node.name !in Scene.LAYER_TAGS) return node
        val layer = if (node.name != "embedScene") node else node.copy(children = node.children.map { s -> if (s.name == "scene") s.copy(children = s.children.map(::squaredBlendOpacity)) else s })
        if (layer["blending"] !in setOf("multiply", "subtract") && (layer["blending"] !in setOf("screen", "lighten", "darken") || layer.children.any { it.name == "effect" })) return layer
        if (layer.children.any { it.name == "effect" && it["id"] in setOf(LIFT, "absent.backdrop") }) return layer
        val square = { v: String -> v.trim().finiteFloat()?.let { formatFloats(floatArrayOf(it * it)) } ?: v }
        return layer.copy(children = layer.children.map { t ->
            if (t.name != "transform") t else t.copy(children = t.children.map { o ->
                if (o.name != "opacity") o else o.copy(attrs = o.attrs.mapValues { (k, v) -> if (k == "value") square(v) else v },
                    children = o.children.map { kf -> kf["v"]?.let { kf.with("v", square(it)) } ?: kf })
            })
        })
    }

    private fun rotationOf(layer: XmlNode): Float = layer.children.firstOrNull { it.name == "transform" }?.children
        ?.firstOrNull { it.name == "rotation" }?.valueAt(0f)?.split(',')?.firstOrNull()?.trim()?.finiteFloat() ?: 0f

    private fun sizeOf(layer: XmlNode): FloatArray? = layer.children.firstOrNull { it.name == "property" && it["name"] == "size" }?.valueAt(0f)
        ?.split(',')?.mapNotNull { it.trim().finiteFloat() }?.takeIf { it.size >= 2 && it[0] > 0f && it[1] > 0f }?.let { floatArrayOf(2 * it[0], 2 * it[1]) }

    private fun convert(effect: XmlNode, rule: Rule, own: EffectDefinition, keep: Boolean, dims: FloatArray, drop: (String) -> Unit): XmlNode {
        val made = linkedMapOf<String, XmlNode>()
        val others = ArrayList<XmlNode>()
        val gates = rule.params.values.flatten().mapNotNull { it?.gate }.toSet()
        val turn = rule.turn?.takeIf { t -> t.to.all { id -> own.params.any { it.id == id } } }
        fun enabled(key: String) = effect.children.any { it.name == "property" && it["name"] == key &&
            values(it).any { value -> value == "true" || (value.finiteFloat() ?: 0f) > 0f } }
        fun sibling(name: String?) = name?.let { n -> effect.children.firstOrNull { it.name == "property" && it["name"] == n } }
        fun convertAt(text: String, c: Conversion, component: Int, t: Float, keyed: Boolean = false) = convertValue(text, c, component,
            (sibling(c.plus)?.valueAt(t)?.finiteFloat() ?: 0f) * c.plusScale, dims, (c.over?.let { length(sibling(it)?.valueAt(t) ?: c.overDefault) } ?: 1f) /
                (c.times?.let { (sibling(it)?.valueAt(t) ?: c.overDefault)?.trim()?.finiteFloat() } ?: 1f), !keyed)
        fun linked(source: XmlNode, name: String, type: String, c: Conversion, component: Int): XmlNode {
            val moving = listOfNotNull(sibling(c.plus), sibling(c.over), sibling(c.times)).filter { it.isKeyframed }
            if (moving.isEmpty() && c.bake && source.isKeyframed) {
                val keys = source.keyframes
                return property(source, name, type) { it }.withKeyframes(keys.flatMapIndexed { i, b ->
                    val a = keys.getOrNull(i - 1)
                    val between = if (a == null || !b.e.isNullOrEmpty()) emptyList() else (1 until 16).map { k ->
                        val t = a.t + (b.t - a.t) * k / 16f
                        Keyframe(t, convertAt(source.valueAt(t) ?: b.v, c, component, 0f, true))
                    }
                    between + b.copy(v = convertAt(b.v, c, component, 0f, true))
                })
            }
            if (moving.isEmpty()) return property(source, name, type) { convertAt(it, c, component, 0f, source.isKeyframed) }
            val keys = (listOf(source) + moving).flatMap { it.keyframes }
            return property(source, name, type) { it }.withKeyframes(keys.map { it.t }.distinct().sorted().map { t ->
                keys.first { it.t == t }.copy(v = convertAt(source.valueAt(t) ?: "", c, component, t, true))
            })
        }
        for (child in effect.children) {
            val name = child["name"]
            if (child.name != "property" || name == null) { others += child; continue }
            if (name in gates || (turn != null && (name == turn.quat || name == turn.spin))) continue
            val conversions = rule.params[name]
            if (conversions == null) {
                // No explicit conversion, but the target has a parameter with
                // the same name (or the same label): carry the property over
                // whole, so its value, keyframes and easing survive instead of
                // being silently dropped.
                val same = own.params.firstOrNull { it.id == name }
                    ?: child["label"]?.let { label -> own.params.firstOrNull { it.label.equals(label, true) } }
                if (same != null) made.putIfAbsent(same.id, property(child, same.id, same.type) { if (same.type == "color") colorText(it) else it })
                else if (keep && own.params.any { it.id == name }) made.putIfAbsent(name, child)
                else drop(name)
                continue
            }
            val split = conversions.size > 1
            conversions.forEachIndexed { i, c ->
                val param = c?.to?.let { to -> own.params.firstOrNull { it.id == to } }
                if (c?.ignore == true || c?.ignoreWhenDisabled?.let { !enabled(it) } == true || c?.ignoreWhenEnabled?.let(::enabled) == true) return@forEachIndexed
                if (c?.unlessEnabled?.let(::enabled) == true) { drop(name); return@forEachIndexed }
                if (c != null && c.texts.isNotEmpty() && values(child).any { textFor(it, c) == null }) { drop(name); return@forEachIndexed }
                if (param != null) {
                    val off = c.gate?.let { gate -> sibling(gate)?.valueAt(0f)?.trim() != "true" } ?: false
                    val convertedNode = if (off) XmlNode("property", mapOf("name" to param.id, "type" to param.type, "value" to "#00000000"))
                        else if (c.slot >= 0) slotted(made[param.id], child, param.id, param.type, rule.set[param.id] ?: param.default, c.slot) { convertAt(it, c, -1, 0f, child.isKeyframed) }
                        else linked(child, param.id, param.type, c, if (c.component >= 0) c.component else if (split && c.take == 0) i else -1)
                    made[param.id] = if (param.type == "color" && c.slot < 0) convertedNode.colored() else convertedNode
                } else if (c?.neutral == null || values(child).any { !same(if (split) it.split(',').getOrElse(i) { "" } else it, c.neutral) }) {
                    drop(if (split) "$name (${i + 1})" else name)
                }
            }
        }
        if (turn != null) {
            val quat = effect.children.firstOrNull { it.name == "property" && it["name"] == turn.quat }
            val spin = effect.children.firstOrNull { it.name == "property" && it["name"] == turn.spin }
            if (quat != null || spin != null) {
                val base = turn.to.map { id -> rule.set[id]?.toDoubleOrNull() ?: 0.0 }.toDoubleArray()
                Orientation(quat, spin, base, turn.inverse, turn.sphere).properties(turn.to).forEach { made[it["name"]!!] = it }
            }
        }
        for ((name, conversions) in rule.params) {
            if (effect.children.any { it.name == "property" && it["name"] == name }) continue
            for (c in conversions) {
                val param = c?.absent?.let { c.to?.let { to -> own.params.firstOrNull { it.id == to } } } ?: continue
                if (param.id !in made) made[param.id] = linked(XmlNode("property", mapOf("value" to c.absent)), param.id, param.type, c, c.component).let { if (param.type == "color") it.colored() else it }
            }
        }
        val fixed = rule.set.filterKeys { it !in made }.mapNotNull { (id, value) ->
            own.params.firstOrNull { it.id == id }?.let { XmlNode("property", mapOf("name" to id, "type" to it.type, "value" to value)) }
        }
        val ordered = own.params.mapNotNull { p ->
            made[p.id] ?: fixed.firstOrNull { it["name"] == p.id }
                ?: if (!keep && p.missingDefault != p.default) XmlNode("property", mapOf("name" to p.id, "type" to p.type, "value" to p.default)) else null
        }
        val attrs = effect.attrs + ("id" to own.id)
        return effect.copy(attrs = attrs.toMutableMap().apply {
            if (own.isAdded) {
                put("name", own.name)
                put("version", own.addedVersion.toString())
                own.addedPack?.let { put("pack", it) }
            }
        }, children = ordered + others)
    }

    private fun property(source: XmlNode, name: String, type: String, change: (String) -> String): XmlNode {
        val attrs = linkedMapOf("name" to name, "type" to type)
        source.attrs.forEach { (k, v) -> if (k != "name" && k != "type") attrs[k] = if (k == "value") change(v) else v }
        return source.copy(attrs = attrs, children = source.children.map { kf ->
            if (kf.name == "kf" && kf["v"] != null) kf.with("v", change(kf["v"]!!)) else kf
        })
    }

    private fun slotted(prior: XmlNode?, source: XmlNode, name: String, type: String, fallback: String, slot: Int, change: (String) -> String): XmlNode {
        fun put(base: String?, text: String) = if (type == "color") recolor(base ?: fallback, slot, change(text))
            else (base ?: fallback).split(',').mapIndexed { k, v -> if (k == slot) change(text) else v.trim() }.joinToString(",")
        if (prior == null || !prior.isKeyframed) return property(source, name, type) { put(prior?.get("value"), it) }
        if (!source.isKeyframed) return source["value"]?.let { text -> prior.withKeyframes(prior.keyframes.map { it.copy(v = put(it.v, text)) }) } ?: prior
        val mine = prior.keyframes
        val theirs = source.keyframes
        return prior.withKeyframes((mine.map { it.t } + theirs.map { it.t }).distinct().sorted().map { t ->
            (mine.firstOrNull { it.t == t } ?: theirs.first { it.t == t }).copy(t = t, v = put(prior.valueAt(t), source.valueAt(t) ?: ""))
        })
    }

    /**
     * Normalizes a converted color to #aarrggbb. Other editors export colors
     * as #rrggbb or as rgb triplets in 0-255 (or 0-1) space; Ruschtt's color
     * params parse only #aarrggbb, so anything else fell back to black.
     */
    private fun colorText(text: String): String {
        var t = text.trim()
        if (t.startsWith("rgb", true)) t = t.substringAfter('(', "").substringBeforeLast(')', "").trim()
        if (t.startsWith("#")) {
            val hex = t.substring(1)
            return when (hex.length) {
                3 -> "#ff" + hex.map { "$it$it" }.joinToString("")
                6 -> "#ff" + hex
                else -> t
            }
        }
        val parts = t.split(',').map { it.trim().finiteFloat() }
        if (parts.size >= 3 && parts.take(3).all { it != null }) {
            val rgb = parts.take(3).map { it!! }
            fun channel(v: Float, scaled: Boolean) = ((if (scaled) v * 255f else v).roundToInt()).coerceIn(0, 255)
            val scaled = rgb.max() <= 1f
            val a = parts.getOrNull(3)?.let { channel(it, it <= 1f) } ?: 255
            return "#%02x%02x%02x%02x".format(a, channel(rgb[0], scaled), channel(rgb[1], scaled), channel(rgb[2], scaled))
        }
        return text
    }

    /** Rewrites a color property's value and every keyframe value as #aarrggbb, keeping easing. */
    private fun XmlNode.colored(): XmlNode = copy(
        attrs = attrs["value"]?.let { attrs + ("value" to colorText(it)) } ?: attrs,
        children = children.map { if (it.name == "kf" && it["v"] != null) it.with("v", colorText(it["v"]!!)) else it },
    )

    private fun recolor(base: String, slot: Int, value: String): String {
        val hex = base.trim().removePrefix("#").let { if (it.length == 6) "ff$it" else it }
        val parts = hex.takeIf { it.length == 8 }?.chunked(2)?.map { it.toIntOrNull(16) ?: return base }?.toMutableList() ?: return base
        val v = value.trim().finiteFloat() ?: return base
        if (slot !in 0..3) return base
        parts[slot] = Math.round(v.coerceIn(0f, 1f) * 255f)
        return parts.joinToString("", "#") { it.toString(16).padStart(2, '0') }
    }

    private fun values(node: XmlNode): List<String> = listOfNotNull(node["value"]) + node.children.mapNotNull { it["v"] }

    private fun same(a: String, b: String): Boolean {
        val x = a.split(',').map { it.trim().finiteFloat() }
        val y = b.split(',').map { it.trim().finiteFloat() }
        return if (x.all { it != null } && y.all { it != null }) x == y else a.trim() == b.trim()
    }

    private fun textFor(value: String, c: Conversion): String? = c.texts[value.trim().finiteFloat()?.toInt()?.toString()]

    private fun length(text: String?): Float =
        text?.split(',')?.mapNotNull { it.trim().finiteFloat() }?.let { hypot(it.getOrElse(0) { 0f }, it.getOrElse(1) { 0f }) }?.takeIf { it > 0f } ?: 1f

    private fun convertValue(text: String, c: Conversion, component: Int, shift: Float, dims: FloatArray, divisor: Float = 1f, clamp: Boolean = true): String {
        if (c.texts.isNotEmpty()) return textFor(text, c) ?: text
        val t = text.trim().let { s -> if (c.blank != null && s.split(',').all { it.trim().finiteFloat() == 0f }) c.blank else s }
        if (t == "true" || t == "false") return c.values[t]?.let { formatFloats(floatArrayOf(it)) } ?: t
        if (t.startsWith("#")) return t
        val parts = t.split(',')
        val picked = if (component >= 0) listOf(parts.getOrElse(component) { "0" }) else if (c.take > 0) parts.take(c.take) else parts
        val numbers = picked.map { p ->
            val n = p.trim().finiteFloat() ?: return t
            c.values[n.toInt().toString()]?.takeIf { n % 1f == 0f } ?: c.otherwise ?: n
        }.let { n -> if (n.size == 1 && component < 0 && c.pad.isNotEmpty()) c.pad.map { if (it.isNaN()) n[0] else it } else n }
        if (c.polar && numbers.size >= 2) return formatFloats(floatArrayOf(Math.toDegrees(atan2(-numbers[1], numbers[0]).toDouble()).toFloat() * c.scale + c.offset))
        val whole = when (c.per) { "width" -> dims[0]; "height" -> dims[1]; "short" -> minOf(dims[0], dims[1]); "spanWidth" -> dims.getOrElse(3) { dims[0] }; "spanHeight" -> dims.getOrElse(4) { dims[1] }
            "screenShort" -> minOf(dims.getOrElse(5) { dims[0] }, dims.getOrElse(6) { dims[1] }); else -> 1f }
        return formatFloats(FloatArray(numbers.size) { i ->
            val axis = (if (component >= 0) component else i) % 2
            val size = if (c.per == "span") dims.getOrElse(3 + axis) { dims[axis] } else whole
            val texel = when (c.per) { "texture" -> dims.getOrElse(7 + axis) { 1f }; "screenMilli" -> minOf(dims.getOrElse(5) { dims[0] }, dims.getOrElse(6) { dims[1] }) / 1000f; else -> 1f }
            val shown = if (c.relative) numbers[i] * texel / dims[axis] + 0.5f else numbers[i]
            val base = shown * c.signs.getOrElse(i) { 1f } + c.pre.getOrElse(i) { 0f }
            val raised = if (c.power == 1f) base else abs(base).pow(c.power).withSign(base)
            val moved = raised * c.scale * size / divisor + c.offset + shift + if (c.turn) dims.getOrElse(2) { 0f } else 0f
            (if (c.wrap > 0f) moved.mod(c.wrap) else moved).let { if (clamp) it.coerceIn(c.min, c.max) else it }
        })
    }

    companion object {
        const val ASSET = "effects/foreign.json"
        private const val LIFT = "com.alightcreative.effects.lift"

        fun read(context: Context, catalog: EffectCatalog = EffectCatalog.read(context)): EffectMigration =
            parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }, catalog) { uri ->
                runCatching {
                    val header = context.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use { input ->
                        val buf = ByteArray(256 * 1024)
                        var total = 0
                        while (total < buf.size) {
                            val n = input.read(buf, total, buf.size - total)
                            if (n <= 0) break
                            total += n
                        }
                        if (total == buf.size) buf else buf.copyOf(total)
                    } ?: return@runCatching null
                    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(header, 0, header.size, info)
                    info.outWidth to info.outHeight
                }.getOrNull()
            }

        fun parse(json: String, catalog: EffectCatalog, textureSize: (String) -> Pair<Int, Int>? = { null }): EffectMigration {
            val root = JSONObject(json)
            val rules = root.keys().asSequence().associateWith { id -> parseRule(root.getJSONObject(id)) }
            return EffectMigration(rules, catalog, textureSize)
        }

        private fun parseRule(rule: JSONObject): Rule {
            val params = rule.optJSONObject("params") ?: JSONObject()
            val set = rule.optJSONObject("set") ?: JSONObject()
            val prefer = rule.optJSONArray("prefer")?.let { a -> List(a.length()) { i -> parseRule(a.getJSONObject(i)) } }
                ?: rule.optJSONObject("prefer")?.let { listOf(parseRule(it)) } ?: emptyList()
            return Rule(
                rule.getString("to"),
                params.keys().asSequence().associateWith { name ->
                    when (val p = params.get(name)) {
                        is JSONArray -> List(p.length()) { i -> p.optJSONObject(i)?.let(::conversion) }
                        else -> listOf(conversion(p as JSONObject))
                    }
                },
                set.keys().asSequence().associateWith { set.get(it).let { v -> if (v is Number) formatFloats(floatArrayOf(v.toFloat())) else v.toString() } },
                rule.optString("onlyWith").takeIf { it.isNotEmpty() },
                rule.optJSONObject("orientation")?.let { o -> Turn(o.getString("quat"), o.optString("euler"), o.getJSONArray("to").let { a -> List(a.length()) { a.getString(it) } }, o.optBoolean("inverse"), o.optBoolean("sphere")) },
                prefer,
            )
        }

        private fun conversion(json: JSONObject) = Conversion(
            json.optString("to").takeIf { it.isNotEmpty() },
            json.optDouble("power", 1.0).toFloat(),
            json.optDouble("scale", 1.0).toFloat(),
            json.optDouble("offset", 0.0).toFloat(),
            json.optDouble("wrap", 0.0).toFloat(),
            json.optDouble("min", -Float.MAX_VALUE.toDouble()).toFloat(),
            json.optDouble("max", Float.MAX_VALUE.toDouble()).toFloat(),
            json.optJSONObject("values")?.let { v -> v.keys().asSequence().associateWith { v.getDouble(it).toFloat() } }.orEmpty(),
            json.opt("neutral")?.toString(),
            json.optInt("component", -1),
            json.optString("plus").takeIf { it.isNotEmpty() },
            json.optBoolean("relative"),
            json.optString("per").takeIf { it.isNotEmpty() },
            json.optInt("take", 0),
            json.optString("gate").takeIf { it.isNotEmpty() },
            json.optBoolean("ignore"),
            json.optBoolean("turn"),
            json.optString("blank").takeIf { it.isNotEmpty() },
            json.optJSONArray("signs")?.let { a -> List(a.length()) { a.getDouble(it).toFloat() } }.orEmpty(),
            json.optJSONArray("pre")?.let { a -> List(a.length()) { a.getDouble(it).toFloat() } }.orEmpty(),
            json.opt("absent")?.toString(),
            json.optJSONArray("pad")?.let { a -> List(a.length()) { a.optDouble(it).toFloat() } }.orEmpty(),
            json.optInt("slot", -1),
            json.optJSONObject("texts")?.let { v -> v.keys().asSequence().associateWith { v.getString(it) } }.orEmpty(),
            json.optDouble("plusScale", 1.0).toFloat(),
            json.optString("over").takeIf { it.isNotEmpty() },
            json.optString("overDefault").takeIf { it.isNotEmpty() },
            json.optBoolean("polar"),
            json.optString("unlessEnabled").takeIf { it.isNotEmpty() },
            json.optString("ignoreWhenDisabled").takeIf { it.isNotEmpty() },
            json.optString("ignoreWhenEnabled").takeIf { it.isNotEmpty() },
            json.optBoolean("bake"),
            json.optString("times").takeIf { it.isNotEmpty() },
            json.optDouble("otherwise").toFloat().takeIf { it.isFinite() },
        )
    }
}

fun Scene.oldAlightImport(): Boolean {
    if (!fromAlight || node["reimportTip"] != null) return false
    fun lacks(effect: XmlNode, name: String) = effect.children.none { it.name == "property" && it["name"] == name }
    fun stale(n: XmlNode): Boolean = n.name == "effect" && (n["id"] == "absent.backdrop" && lacks(n, "spill") || n["id"] == "absent.exposure" && lacks(n, "soft") || n["id"] == "absent.stripes" && lacks(n, "style") ||
        n["id"] == "absent.tiles" && n.children.any { it.name == "property" && it["name"] == "sizing" && it["value"]?.trim()?.finiteFloat() == 1f }) ||
        n.children.any(::stale)
    fun pivoted(n: XmlNode): Boolean = n.name == "pivot" && (n.isKeyframed || n["value"]?.split(',')?.any { (it.trim().finiteFloat() ?: 0f) != 0f } == true) || n.children.any(::pivoted)
    return stale(node) || node["alightPivots"] == null && pivoted(node)
}

fun Scene.withReimportTipShown(): Scene = Scene(node.with("reimportTip", "shown"))
