package app.absentmotion.effects

import app.absentmotion.model.XmlNode
import org.json.JSONArray
import org.json.JSONObject

/**
 * Nova Editor effect importer. Nova ships its effects as XML files whose
 * `<shader>` bodies are GLSL ES written against the Nova engine prelude
 * (ac* uniforms, texelFetch/texture sampling, fragColor output, named
 * ping-pong pass buffers). This importer keeps the Nova files untouched in
 * the downloaded pack and translates each one at import time into a normal
 * Ruschtt effect definition (single SkSL shader, or staged passes for
 * Nova multi-pass effects), so everything downstream — catalog, editor,
 * preview, export — stays exactly Ruschtt's own machinery. Effects that
 * need Nova-native stages, MRT dual outputs or exotic engine features are
 * reported, never silently mangled.
 */
internal object NovaImporter {

    private class Skip(reason: String) : Exception(reason)

    private val categoryMap = mapOf(
        "distort" to "distort", "distortion" to "distort", "warp" to "distort",
        "color" to "color", "cc" to "color", "lighting" to "color", "looks" to "color", "stylize" to "color",
        "blur" to "blur", "drawing" to "drawing", "procedural" to "procedural", "generate" to "procedural",
        "noise" to "procedural", "3d" to "3d", "matte" to "key", "key" to "key", "opacity" to "opacity",
        "repeat" to "repeat", "transform" to "move", "motion" to "move", "text" to "text",
        "expressao" to "text", "transition" to "other", "nodevideo" to "other", "capcut" to "other",
        "custom" to "other", "none" to "other", "utility" to "other", "video" to "other", "time" to "other",
    )

    private const val MAX_PARAMS = 256

    /** Converts one Nova effect XML to a Ruschtt definition, or fails with the reason. */
    fun convert(bytes: ByteArray): Result<JSONObject> = runCatching {
        val root = XmlNode.parse(bytes.toString(Charsets.UTF_8))
        if (root.name != "effect") throw Skip("root:${root.name}")
        if (root["stage"] != null && root.children.none { it.name == "shader" }) throw Skip("stage:${root["stage"]}")
        val paramsEl = root.child("params")
        val (params, textures) = parseParams(paramsEl)
        val shaderEls = root.children.filter { it.name == "shader" }
        val passEls = root.child("passes")?.children?.filter { it.name == "pass" }.orEmpty()
        if (shaderEls.size > 1) throw Skip("multipass-shaders")
        if (shaderEls.isEmpty()) throw Skip("noshader")
        val body = shaderEls.first().text
        if (body.isBlank()) throw Skip("noshader")
        if (passEls.size > 1 || (passEls.size == 1 && passEls.first()["target"] != null)) {
            buildMultipass(root, params, textures, body, passEls)
        } else {
            buildSingle(root, params, textures, body)
        }
    }

    private fun slugOf(root: XmlNode, fallback: String): String {
        val raw = root["id"]?.removePrefix("nova.effect.")?.removePrefix("com.alightcreative.effects.") ?: fallback
        return raw.lowercase().replace(Regex("[^a-z0-9\\-]+"), "-").trim('-').ifBlank { fallback }
    }

    private fun baseObject(root: XmlNode, params: JSONArray): JSONObject {
        val name = root["name-en"] ?: root["name"] ?: "Nova effect"
        val desc = root["desc-en"] ?: root["desc"] ?: ""
        val out = JSONObject()
        out.put("name", name)
        out.put("category", categoryMap[root["category"]?.lowercase()] ?: "other")
        if (desc.isNotBlank()) out.put("description", desc)
        out.put("author", "Nova Editor")
        out.put("licence", "Nova Editor effect, GLSL translated to SkSL at import")
        out.put("version", 2)
        out.put("params", params)
        return out
    }

    private fun buildSingle(root: XmlNode, params: List<JSONObject>, textures: List<Pair<String, String>>, body: String): JSONObject {
        val out = baseObject(root, JSONArray(params))
        out.put("id", slugOf(root, "nova-effect"))
        out.put("sksl", translate(body, params, textures, passIndex = null))
        return out
    }

    private fun buildMultipass(root: XmlNode, params: List<JSONObject>, textures: List<Pair<String, String>>, body: String, passEls: List<XmlNode>): JSONObject {
        val out = baseObject(root, JSONArray(params))
        out.put("id", slugOf(root, "nova-effect"))
        val passes = JSONArray()
        var mainIndex = passEls.size
        passEls.forEachIndexed { index, pass ->
            val target = pass["target"]
            val sksl = translate(body, params, textures, passIndex = index)
            if (target == null) {
                mainIndex = index
                out.put("sksl", sksl)
            } else if (',' in target) {
                val (first, second) = target.split(',', limit = 2).map { it.trim() }
                val firstEntry = JSONObject().put("target", first).put("sksl", translate(body, params, textures, index, mrtOutput = 0))
                pass["skipIfZero"]?.let { firstEntry.put("when", it) }
                pass["downsample"]?.toIntOrNull()?.let { firstEntry.put("downsample", it) }
                passes.put(firstEntry)
                val secondEntry = JSONObject().put("target", second).put("sksl", translate(body, params, textures, index, mrtOutput = 1))
                pass["skipIfZero"]?.let { secondEntry.put("when", it) }
                pass["downsample"]?.toIntOrNull()?.let { secondEntry.put("downsample", it) }
                passes.put(secondEntry)
            } else {
                val entry = JSONObject().put("target", target).put("sksl", sksl)
                pass["skipIfZero"]?.let { entry.put("when", it) }
                pass["downsample"]?.toIntOrNull()?.let { entry.put("downsample", it) }
                passes.put(entry)
            }
        }
        if (mainIndex == passEls.size) {
            // No untargeted final pass: the main shader runs after the passes.
            out.put("sksl", translate(body, params, textures, passIndex = passEls.size))
        }
        if (passes.length() > 0) out.put("passes", passes)
        return out
    }

    private fun parseParams(paramsEl: XmlNode?): Pair<List<JSONObject>, List<Pair<String, String>>> {
        val params = ArrayList<JSONObject>()
        val textures = ArrayList<Pair<String, String>>()
        if (paramsEl == null) return params to textures
        for (el in paramsEl.children) {
            val pid = el["id"] ?: continue
            if (params.size + textures.size >= MAX_PARAMS) throw Skip("too-many-params")
            val label = el["label"] ?: pid
            when (el.name) {
                "texture" -> textures += pid to (el["src"] ?: "content")
                "slider" -> params += JSONObject().put("id", pid).put("label", label).put("type", "float")
                    .putOpt("default", el["default"]?.toFloatOrNull())
                    .putOpt("min", el["min"]?.toFloatOrNull())
                    .putOpt("max", el["max"]?.toFloatOrNull())
                    .putOpt("step", el["step"]?.toFloatOrNull())
                "spinner" -> params += JSONObject().put("id", pid).put("label", label).put("type", "float")
                    .putOpt("default", el["default"]?.toFloatOrNull())
                    .put("min", el["min"]?.toFloatOrNull() ?: 0f)
                    .put("max", el["max"]?.toFloatOrNull() ?: 100f)
                    .put("step", 1)
                "color" -> {
                    val p = JSONObject().put("id", pid).put("label", label).put("type", "color")
                    el["default"]?.let { d ->
                        val m = Regex("^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$").matchEntire(d) ?: throw Skip("color-format:$d")
                        var hex = m.groupValues[1]
                        if (hex.length == 6) hex = "FF$hex"
                        p.put("default", "#" + hex.substring(2).lowercase() + hex.substring(0, 2).lowercase())
                    }
                    params += p
                }
                "point" -> {
                    val p = JSONObject().put("id", pid).put("label", label).put("type", "point")
                    el["default"]?.let { d ->
                        val vals = d.split(',', ';').mapNotNull { it.trim().toFloatOrNull() }
                        if (vals.size >= 2) p.put("default", JSONArray(vals.take(2)))
                    }
                    params += p
                }
                "switch" -> params += JSONObject().put("id", pid).put("label", label).put("type", "switch")
                    .put("default", el["default"] == "true")
                "selector" -> {
                    val opts = el["options"]?.split('|')?.filter { it.isNotEmpty() }
                        ?: el.children.filter { it.name == "choice" }.map { it["label"] ?: "" }
                    if (opts.isEmpty() || opts.first().isEmpty()) throw Skip("selector-no-options")
                    val values = el["values"]?.split('|')?.mapNotNull { it.toFloatOrNull() }
                    if (values != null && values.indices.any { values[it] != it.toFloat() }) {
                        // Nova selectors can map indices to real values (e.g. warp styles 1..15):
                        // carry the mapped value as a float so shader comparisons stay exact.
                        val p = JSONObject().put("id", pid).put("label", label).put("type", "float")
                            .put("min", values.min()).put("max", values.max()).put("step", 1)
                        el["default"]?.toFloatOrNull()?.let { di -> p.put("default", values.getOrElse(di.toInt()) { values.first() }) }
                        params += p
                    } else {
                        val p = JSONObject().put("id", pid).put("label", label).put("type", "choice")
                            .put("options", JSONArray(opts))
                        el["default"]?.toFloatOrNull()?.let { p.put("default", it.toInt()) }
                        params += p
                    }
                }
                else -> throw Skip("param-type:${el.name}")
            }
        }
        // Drop null-valued optionals JSONObject.putOpt kept? JSONObject.putOpt(name, null) removes key — good.
        return params to textures
    }

    private fun JSONObject.putOpt(name: String, value: Any?): JSONObject {
        if (value != null) put(name, value)
        return this
    }

    // ------------------------------------------------------------------ shader translation

    private fun translate(rawBody: String, params: List<JSONObject>, textures: List<Pair<String, String>>, passIndex: Int?, mrtOutput: Int? = null): String {
        var body = rawBody
        if (body.contains("fragColor1")) {
            body = when (mrtOutput) {
                1 -> Regex("\\bfragColor(?![0-9])(?:\\.\\w+)?\\s*[-+*/]?=[^;]*;").replace(body, "").let { Regex("\\bfragColor1\\b").replace(it, "fragColor") }
                else -> Regex("\\bfragColor1(?:\\.\\w+)?\\s*[-+*/]?=[^;]*;").replace(body, "")
            }
        }
        if (Regex("\\bswitch\\s*\\(").containsMatchIn(body)) throw Skip("switch-stmt")
        if (Regex("\\buvec[234]?\\b|\\buint\\b").containsMatchIn(body)) {
            body = Regex("\\buvec([234])\\b").replace(body, "int$1")
            body = Regex("\\buint\\b").replace(body, "int")
            body = Regex("(\\d)u\\b").replace(body, "$1")
            body = Regex("(0[xX][0-9A-Fa-f]+)u\\b").replace(body, "$1")
        }
        if (listOf("uintBitsToFloat", "floatBitsToUint", "intBitsToFloat", "floatBitsToInt").any { it in body }) throw Skip("bitcast")
        // textureSize on non-content inputs has no Ruschtt equivalent size.
        for (m in Regex("textureSize\\((\\w+)").findAll(body)) {
            if (m.groupValues[1] != "inputImg") throw Skip("texturesize:${m.groupValues[1]}")
        }
        body = Regex("textureSize\\(\\s*inputImg\\s*,\\s*0\\s*\\)").replace(body, "float2(size)")
        body = Regex("\\binputImg\\.size\\b").replace(body, "size")

        val texmap = HashMap<String, String>()
        texmap["inputImg"] = "image"
        for ((pid, src) in textures) {
            texmap[pid] = when (src) {
                "content" -> "image"
                "layer" -> "below"
                "backdrop" -> "backdrop"
                "buffer" -> pid
                "history", "state" -> "image"
                else -> throw Skip("texture-src:$src")
            }
        }
        body = rewriteCalls(body, texmap, passIndex)
        val hasMapLayer = textures.any { it.second == "layer" }
        val repl = listOf(
            "\\bacScreenNorm\\b" to "(coord / size)",
            "\\bacResolution\\b" to "size",
            "\\bacScreenSize\\b" to "screen.zw",
            "\\bacTamanhoDaTela\\b" to "screen.zw",
            "\\bacLayerSize\\b" to "layer",
            "\\bacTamanhoDaCamada\\b" to "layer",
            "\\bacLayerNorm\\b" to "((coord - screen.xy) / max(screen.zw, float2(1e-4)))",
            "\\bacLayerSizeNorm\\b" to "(layer / size)",
            "\\bacCamada\\b" to "(layer / size)",
            "\\bacLayerCenterNorm\\b" to "float2(0.5)",
            "\\bacLayerCenter\\b" to "(layer * 0.5)",
            "\\bacPreviewSize\\b" to "size",
            "\\bacProporcaoDoNode\\b" to "(layer.x / max(layer.y, 1.0))",
            "\\bacTela\\b" to "screen",
            "\\bacRascunho\\b" to "0",
            "\\bacMapaDeOutraCamada\\b" to if (hasMapLayer) "1" else "0",
            "\\bacTime\\b" to "time",
            "\\bacPass\\b" to (passIndex?.toString() ?: "0"),
            "\\bacEscalaDePixel\\b" to "1.0",
            "\\bacEntradaDePe\\b" to "0",
            "\\bacIterationCount\\b" to "1",
            "\\bacAspect\\b" to "(size.x / max(size.y, 1.0))",
            "\\bacTexelSize\\b" to "(1.0 / size)",
            "\\bacEntradaAlemDaTela\\b" to "0",
            "\\bacLayerToScreen\\b" to "_acLTS",
        )
        for ((pat, rep) in repl) body = Regex(pat).replace(body, rep)
        // Nova engine-internal uniforms some bodies declare themselves (mesh warp).
        for ((ename, expr) in listOf("mtCentro" to "(layer * 0.5)", "mtTam" to "layer", "mtSaida" to "layer", "mtAtivo" to "1", "mtEspelhar" to "0", "mtFase" to "0.0", "mtFaseH" to "0")) {
            body = Regex("uniform\\s+\\w+\\s+$ename\\s*;\\s*\\n?").replace(body, "")
            body = Regex("\\b$ename\\b").replace(body, expr)
        }
        // acPontoNoBuffer(p): layer-normalized point -> buffer-normalized point.
        while (body.contains("acPontoNoBuffer(")) {
            val s = body.indexOf("acPontoNoBuffer(")
            val argStart = s + "acPontoNoBuffer(".length
            var depth = 0
            var k = argStart
            while (k < body.length) {
                val c = body[k]
                if (c == '(') depth++
                else if (c == ')') {
                    if (depth == 0) break
                    depth--
                }
                k++
            }
            val arg = body.substring(argStart, k)
            body = body.substring(0, s) + "((screen.xy + (" + arg + ") * layer) / screen.zw)" + body.substring(k + 1)
        }
        Regex("\\bac[A-Z]\\w*").find(body)?.let { throw Skip("ac-uniforms:${it.value}") }
        // switch params are float uniforms in Ruschtt: fix bare conditions.
        for (p in params) {
            if (p.optString("type") == "switch") {
                val rawId = p.optString("id")
                val pid = Regex.escape(rawId)
                body = Regex("\\bif\\s*\\(\\s*$pid\\s*\\)").replace(body, "if ($rawId > 0.5)")
                body = Regex("\\b$pid\\s*\\?").replace(body, "($rawId > 0.5) ?")
            }
        }
        if (Regex("\\buniform\\s+bool\\b").containsMatchIn(body)) throw Skip("uniform-bool")
        body = Regex("\\bvec([234])\\b").replace(body, "float$1")
        body = Regex("\\bivec([234])\\b").replace(body, "int$1")
        if (Regex("\\bbvec[234]?\\b").containsMatchIn(body)) throw Skip("bvec")
        val compact = body.replace(Regex("\\s+"), "")
        if (compact == "voidmain(){fragColor=texture(inputImg,acScreenNorm);}" || compact == "voidmain(){gl_FragColor=texture(inputImg,acScreenNorm);}") throw Skip("passthrough")
        if ("fragColor" !in body && "gl_FragColor" !in body) throw Skip("no-fragcolor")
        body = Regex("\\bvoid\\s+main\\s*\\(\\s*\\)\\s*\\{").replace(body, "half4 main(float2 coord) {")
        if ("half4 main(float2 coord)" !in body) throw Skip("main-signature")
        body = Regex("\\bgl_FragColor\\s*=\\s*").replace(body, "return ")
        if (Regex("\\bfragColor\\.\\w+\\s*[-+*/]?=").containsMatchIn(body) || Regex("\\bfragColor\\s*[-+*/]=").containsMatchIn(body)) {
            body = Regex("\\bfragColor\\b").replace(body, "_out")
            body = body.replace("half4 main(float2 coord) {", "half4 main(float2 coord) {\n    half4 _out = half4(0.0);", false)
            val trimmed = body.trimEnd()
            if (!trimmed.endsWith("}")) throw Skip("main-close")
            body = trimmed.dropLast(1).trimEnd() + "\n    return _out;\n}"
        } else {
            body = Regex("\\bfragColor\\s*=\\s*").replace(body, "return ")
        }
        body = Regex("\\breturn\\s*;").replace(body, "return half4(0.0);")
        if ("_acLTS" in body) {
            val decl = "mat4 _acLTS = mat4(float4(layer.x / screen.z, 0.0, 0.0, 0.0), " +
                "float4(0.0, layer.y / screen.w, 0.0, 0.0), float4(0.0, 0.0, 1.0, 0.0), " +
                "float4(screen.x / screen.z, screen.y / screen.w, 0.0, 1.0));"
            body = body.replace("half4 main(float2 coord) {", "half4 main(float2 coord) {\n    $decl", false)
        }
        // Samples: shrink literal loop bounds (index-safe bodies only).
        var needsDivisor = false
        body = Regex("for\\s*\\(\\s*int\\s+(\\w+)\\s*=\\s*([^;]+);\\s*\\1\\s*<\\s*(\\d+)\\s*;\\s*([^\n)]+)\\)")
            .replace(body) { m ->
                val varName = m.groupValues[1]
                if (Regex("\\[\\s*${Regex.escape(varName)}\\s*\\]").containsMatchIn(body)) m.value
                else {
                    needsDivisor = true
                    "for (int $varName = ${m.groupValues[2]}; $varName < int(${m.groupValues[3]} / max(amDivisor, 1.0)); ${m.groupValues[4]})"
                }
            }
        val header = StringBuilder("uniform shader image;")
        val usedBelow = textures.any { it.second == "layer" } && Regex("\\bbelow\\b").containsMatchIn(body)
        val usedBackdrop = textures.any { it.second == "backdrop" } && Regex("\\bbackdrop\\b").containsMatchIn(body)
        if (usedBelow) header.append("\nuniform shader below;")
        if (usedBackdrop) header.append("\nuniform shader backdrop;")
        for ((pid, src) in textures) {
            if (src == "buffer") header.append("\nuniform shader $pid;")
        }
        header.append("\nuniform float2 size;")
        if (needsDivisor) header.append("\nuniform float amDivisor;")
        if (Regex("\\btime\\b").containsMatchIn(body)) header.append("\nuniform float time;")
        if ("screen." in body || Regex("\\bscreen\\b").containsMatchIn(body)) header.append("\nuniform float4 screen;")
        if (Regex("\\blayer\\b").containsMatchIn(body)) header.append("\nuniform float2 layer;")
        for (p in params) {
            val ut = when (p.optString("type")) {
                "color" -> "float4"
                "point" -> "float2"
                else -> "float"
            }
            header.append("\nuniform $ut ${p.optString("id")};")
        }
        val result = header.toString() + "\n" + body.trim()
        val declared = Regex("uniform\\s+\\w+\\s+(\\w+)\\s*;").findAll(result).map { it.groupValues[1] }.toSet() +
            Regex("uniform\\s+shader\\s+(\\w+)").findAll(result).map { it.groupValues[1] }
        val known = params.map { it.optString("id") }.toSet() + setOf("image", "size", "time", "screen", "amDivisor", "layer", "below", "backdrop") +
            textures.map { it.first }
        declared.firstOrNull { it !in known }?.let { throw Skip("unknown-uniforms:$it") }
        if (Regex("\\binputImg\\b|\\btexture2DCv\\b|\\btexelFetch\\b|\\bfragColor\\b").containsMatchIn(result)) throw Skip("leftover-tokens")
        if (result.count { it == '{' } != result.count { it == '}' }) throw Skip("brace-mismatch")
        return result
    }

    /** Balanced-paren rewrite of texelFetch/texture/texture2DCv calls. */
    private fun rewriteCalls(src: String, texmap: Map<String, String>, passIndex: Int?): String {
        val out = StringBuilder()
        var i = 0
        val pat = Regex("(texelFetch|texture2DCv|texture)\\(")
        while (true) {
            val m = pat.find(src, i) ?: break
            val kind = m.groupValues[1]
            var depth = 0
            var comma = -1
            var k = m.range.last + 1
            while (k < src.length) {
                val c = src[k]
                if (c == '(') depth++
                else if (c == ')') {
                    if (depth == 0) break
                    depth--
                } else if (c == ',' && depth == 0 && comma < 0) comma = k
                k++
            }
            if (comma < 0) throw Skip("$kind-parse")
            var tex = src.substring(m.range.last + 1, comma).trim()
            if (tex.endsWith(".texture")) tex = tex.removeSuffix(".texture")
            var coord = src.substring(comma + 1, k).trim()
            val target = texmap[tex] ?: throw Skip("$kind:$tex")
            out.append(src, i, m.range.first)
            if (kind == "texelFetch") {
                coord = coord.replace(Regex(",\\s*0\\s*$"), "")
                out.append("$target.eval(float2($coord) + 0.5)")
            } else {
                out.append("$target.eval(($coord) * size)")
            }
            i = k + 1
        }
        out.append(src, i, src.length)
        return out.toString()
    }
}
