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
        val compactCopy = body.replace(Regex("\\s+"), "")
        if (root["stage"] != null && (compactCopy == "voidmain(){fragColor=texture(inputImg,acScreenNorm);}" || compactCopy == "voidmain(){gl_FragColor=texture(inputImg,acScreenNorm);}")) {
            // Exact-copy shader: Nova's native stage does the real work. Where the
            // stage's maths is image-space and documented in the XML, generate the
            // SkSL handler from the stage/looks parameters; otherwise refuse honestly.
            if (passEls.isNotEmpty()) throw Skip("passthrough-passes")
            val out = baseObject(root, JSONArray(params))
            out.put("id", slugOf(root, "nova-effect"))
            out.put("sksl", stageHandler(root, params, textures))
            out
        } else if (passEls.size > 1 || (passEls.size == 1 && passEls.first()["target"] != null)) {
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
        body = AmEffectImporter.promoteColorHalf(body)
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
        // Same scaling for parameter-driven bounds (octaves & friends): a
        // fractal loop that ignores the preview divisor renders full cost
        // no matter how coarse the preview gets.
        body = Regex("for\\s*\\(\\s*int\\s+(\\w+)\\s*=\\s*([^;]+);\\s*\\1\\s*<\\s*(\\w+)\\s*;\\s*([^\n)]+)\\)")
            .replace(body) { m ->
                val varName = m.groupValues[1]
                val bound = m.groupValues[3]
                if (bound == varName || Regex("\\[\\s*${Regex.escape(varName)}\\s*\\]").containsMatchIn(body)) m.value
                else {
                    needsDivisor = true
                    "for (int $varName = ${m.groupValues[2]}; $varName < max(1, int($bound / max(amDivisor, 1.0))); ${m.groupValues[4]})"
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

    // ------------------------------------------------------------ native-stage handlers
    // Nova runs some effects as native stages whose <shader> is only a copy of the
    // input. The handlers below implement the documented image-space maths of those
    // stages (Magic Bullet Looks tools, Alight Motion legacy transform effects,
    // Sapphire warps, CC Radial Fast Blur, Trapcode Shine, uni. Chromatic
    // Aberration) as SkSL, driven by the XML parameters. Stages that need 3D
    // geometry, particle/physics simulation, frame history/optical flow or LUT
    // tables have no faithful single-pass shader handler and are refused.

    private const val SK_LUMA = "float luma709(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }\n"
    private const val SK_SCURVE = "float looksS(float t, float falloff) { float x = clamp(t - falloff + 0.5, 0.0, 1.0); return x * x * (3.0 - 2.0 * x); }\n"
    private const val SK_TRI = "float amTri(float x) { return 1.0 - 4.0 * abs(round(x - 0.25) - (x - 0.25)); }\n"
    private const val SK_NOISE2 = """
float hash21(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }
float vnoise2(float2 p) {
    float2 i = floor(p); float2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash21(i), hash21(i + float2(1.0, 0.0)), f.x), mix(hash21(i + float2(0.0, 1.0)), hash21(i + float2(1.0, 1.0)), f.x), f.y);
}
float hash31(float3 p) { return fract(sin(dot(p, float3(127.1, 311.7, 74.7))) * 43758.5453); }
float vnoise3(float3 p) {
    float3 i = floor(p); float3 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash31(i), hash31(i + float3(1.0, 0.0, 0.0)), f.x), mix(hash31(i + float3(0.0, 1.0, 0.0)), hash31(i + float3(1.0, 1.0, 0.0)), f.x), f.y),
               mix(mix(hash31(i + float3(0.0, 0.0, 1.0)), hash31(i + float3(1.0, 0.0, 1.0)), f.x), mix(hash31(i + float3(0.0, 1.0, 1.0)), hash31(i + float3(1.0, 1.0, 1.0)), f.x), f.y), f.z);
}
float amNoise3(float3 p) { return vnoise3(p) * 2.0 - 1.0; }
"""
    private const val SK_ROT2 = "float2 rot2(float2 p, float a) { float c = cos(a); float s = sin(a); return float2(p.x * c - p.y * s, p.x * s + p.y * c); }\n"

    private fun req(params: List<JSONObject>, vararg ids: String) {
        val have = params.map { it.optString("id") }.toSet()
        for (id in ids) if (id !in have) throw Skip("passthrough:missing-$id")
    }

    private fun handlerShader(body: String, params: List<JSONObject>, textures: List<Pair<String, String>>): String {
        val header = StringBuilder("uniform shader image;")
        if (Regex("\\bbelow\\b").containsMatchIn(body) && textures.any { it.second == "layer" }) header.append("\nuniform shader below;")
        if (Regex("\\bbackdrop\\b").containsMatchIn(body) && textures.any { it.second == "backdrop" }) header.append("\nuniform shader backdrop;")
        header.append("\nuniform float2 size;")
        if (Regex("\\bamDivisor\\b").containsMatchIn(body)) header.append("\nuniform float amDivisor;")
        if (Regex("\\btime\\b").containsMatchIn(body)) header.append("\nuniform float time;")
        if (Regex("\\bduration\\b").containsMatchIn(body)) header.append("\nuniform float duration;")
        if (Regex("\\bscreen\\b").containsMatchIn(body)) header.append("\nuniform float4 screen;")
        if (Regex("\\bvisible\\b").containsMatchIn(body)) header.append("\nuniform float4 visible;")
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
        val known = params.map { it.optString("id") }.toSet() + setOf("image", "size", "time", "duration", "screen", "visible", "amDivisor", "layer", "below", "backdrop") +
            textures.map { it.first }
        declared.firstOrNull { it !in known }?.let { throw Skip("unknown-uniforms:$it") }
        if (Regex("\\binputImg\\b|\\bfragColor\\b").containsMatchIn(result)) throw Skip("leftover-tokens")
        if (result.count { it == '{' } != result.count { it == '}' }) throw Skip("brace-mismatch")
        return result
    }

    private fun stageHandler(root: XmlNode, params: List<JSONObject>, textures: List<Pair<String, String>>): String {
        val stage = root["stage"] ?: throw Skip("passthrough:no-stage")
        val slug = slugOf(root, "")
        val body = when {
            stage == "mblooks" -> looksHandler(root["looks"], params)
            stage == "transform" -> transformHandler(slug, params)
            stage == "warpbubble" -> warpHandler(slug, params)
            stage == "distortrgb" -> distortHandler(slug, params)
            stage == "radialfastblur" -> radialBlurHandler(params)
            stage == "trapcodeshine" -> shineHandler(params)
            stage == "unichromab" -> uniChromaHandler(params)
            stage == "widetime" || stage == "rsmb" || stage == "twixtor" || stage == "time" || stage == "timeslice" ->
                throw Skip("passthrough:temporal:$stage")
            stage == "text" -> throw Skip("passthrough:text")
            stage == "growbounds" -> throw Skip("passthrough:bounds")
            else -> throw Skip("passthrough:native:$stage")
        }
        return handlerShader(body, params, textures)
    }

    /** Magic Bullet Looks tools whose host math the XML documents in closed form. */
    private fun looksHandler(looks: String?, params: List<JSONObject>): String {
        val head = "half4 main(float2 coord) {\n    half4 c4 = image.eval(coord);\n    float3 c = float4(c4).rgb;\n"
        fun done(expr: String) = head + "    float3 o = $expr;\n    return half4(o, c4.a);\n}"
        return when (looks) {
            "expo" -> { req(params, "stops"); done("c * pow(2.0, stops)") }
            "2stp" -> {
                req(params, "greenSensitivity", "exposure")
                head + "    float s2 = greenSensitivity * 0.01;\n    float e2 = pow(2.0, exposure);\n    float mixv = e2 * (s2 * c.y + (1.0 - s2) * c.z);\n    float3 o = float3(e2 * c.x, mixv, mixv);\n    return half4(o, c4.a);\n}"
            }
            "ashl" -> {
                req(params, "strength")
                SK_LUMA + head + "    float k = strength * 0.01;\n    float3 x = min(c, float3(5.0));\n    float3 o = x + (float3(tanh(x.x), tanh(x.y), tanh(x.z)) - x) * k;\n    return half4(o, c4.a);\n}"
            }
            "mono" -> {
                req(params, "red", "green", "blue")
                head + "    float L = c.x * red + c.y * green + c.z * blue;\n    float3 o = (c - L) * 0.001 + L;\n    return half4(o, c4.a);\n}"
            }
            "cmix" -> {
                req(params, "normalizeAmount", "strength", "monochrome", "monoRed", "monoGreen", "monoBlue", "redRed", "redGreen", "redBlue", "greenRed", "greenGreen", "greenBlue", "blueRed", "blueGreen", "blueBlue")
                head + """
    float n = normalizeAmount * 0.01;
    float3 r0 = float3(redRed, redGreen, redBlue); r0 -= (r0.x + r0.y + r0.z - 1.0) / 3.0 * n;
    float3 r1 = float3(greenRed, greenGreen, greenBlue); r1 -= (r1.x + r1.y + r1.z - 1.0) / 3.0 * n;
    float3 r2 = float3(blueRed, blueGreen, blueBlue); r2 -= (r2.x + r2.y + r2.z - 1.0) / 3.0 * n;
    float3 mrow = float3(monoRed, monoGreen, monoBlue); mrow -= (mrow.x + mrow.y + mrow.z - 1.0) / 3.0 * n;
    float3 o = float3(dot(r0, c), dot(r1, c), dot(r2, c));
    if (monochrome > 0.5) { float mv = dot(mrow, c); o = float3(mv, mv, mv); }
    o = max(o, float3(0.0));
    float3 res = c + (o - c) * (strength * 0.01);
    return half4(res, c4.a);
}
""".trimIndent()
            }
            "fltr" -> { req(params, "red", "green", "blue", "exposure"); done("c * (pow(2.0, exposure) * float3(red, green, blue))") }
            "cont" -> {
                req(params, "contrast", "pivot", "exposure")
                head + "    float gama = contrast < 0.0 ? 1.0 / (1.0 - contrast) : contrast + 1.0;\n    float piv = max(pivot, 0.001);\n    float3 o = piv * pow(2.0, exposure) * pow(max(c / piv, float3(1e-6)), float3(gama));\n    return half4(o, c4.a);\n}"
            }
            "flex" -> { req(params, "boost", "exposure", "red", "green", "blue"); done("(c + float3(red, green, blue) * pow(2.0, boost)) * pow(2.0, exposure)") }
            "wmcl" -> { req(params, "warmCool", "tint", "exposure"); done("c * float3(pow(2.0, exposure) * pow(2.0, -tint) * pow(2.0, -warmCool), pow(2.0, exposure) * pow(2.0, tint), pow(2.0, exposure) * pow(2.0, warmCool))") }
            "nbby" -> {
                req(params, "silverRetention", "exposure")
                SK_LUMA + head + "    float L = luma709(c);\n    float3 m = c + L;\n    float3 o = ((c - m) * (1.0 - silverRetention * 0.01) + m) * pow(2.0, exposure);\n    return half4(o, c4.a);\n}"
            }
            "blby" -> {
                req(params, "silverRetention", "exposure")
                SK_LUMA + head + "    float L = luma709(c);\n    float3 m = c * L;\n    float3 o = ((c - m) * (1.0 - silverRetention * 0.01) + m) * pow(2.0, exposure);\n    return half4(o, c4.a);\n}"
            }
            "satu" -> {
                req(params, "saturation", "exposure", "lumaRed", "lumaGreen", "lumaBlue")
                head + "    float s = max(saturation * 0.01, 0.001);\n    float Y = dot(c, float3(lumaRed, lumaGreen, lumaBlue));\n    float3 o = ((c - Y) * s + Y) * pow(2.0, exposure);\n    return half4(o, c4.a);\n}"
            }
            "husa" -> {
                req(params, "hue", "saturation", "lumaRed", "lumaGreen", "lumaBlue")
                head + """
    float a = radians(hue); float ca = cos(a); float sa = sin(a);
    float3 h = float3(
        c.x * (0.299 + 0.701 * ca + 0.168 * sa) + c.y * (0.587 - 0.587 * ca + 0.330 * sa) + c.z * (0.114 - 0.114 * ca - 0.500 * sa),
        c.x * (0.299 - 0.299 * ca - 0.328 * sa) + c.y * (0.587 + 0.413 * ca + 0.035 * sa) + c.z * (0.114 - 0.114 * ca + 0.292 * sa),
        c.x * (0.299 - 0.300 * ca + 1.250 * sa) + c.y * (0.587 - 0.588 * ca - 1.050 * sa) + c.z * (0.114 + 0.886 * ca - 0.203 * sa));
    float s = max(saturation * 0.01, 0.001);
    float Y = dot(h, float3(lumaRed, lumaGreen, lumaBlue));
    float3 o = (h - Y) * s + Y;
    return half4(o, c4.a);
}
""".trimIndent()
            }
            "dsat" -> {
                req(params, "shadowSat", "midtoneSat", "highlightSat", "shadowRange", "midtoneRange", "highlightRange", "exposure", "lumaRed", "lumaGreen", "lumaBlue")
                SK_LUMA + head + """
    float3 Yw = float3(lumaRed, lumaGreen, lumaBlue);
    float L = luma709(c);
    float ms = clamp((shadowRange - L) / max(shadowRange, 0.0001), 0.0, 1.0);
    float mm = clamp(1.0 - abs(L - midtoneRange) / max(midtoneRange, 0.0001), 0.0, 1.0);
    float mh = clamp((L - highlightRange) / max(1.0 - highlightRange, 0.0001), 0.0, 1.0);
    float3 o = c;
    float Y0 = dot(o, Yw); o = mix(o, (o - Y0) * (shadowSat * 0.01) + Y0, ms);
    float Y1 = dot(o, Yw); o = mix(o, (o - Y1) * (midtoneSat * 0.01) + Y1, mm);
    float Y2 = dot(o, Yw); o = mix(o, (o - Y2) * (highlightSat * 0.01) + Y2, mh);
    o = max(o, float3(0.0)) * pow(2.0, exposure);
    return half4(o, c4.a);
}
""".trimIndent()
            }
            "grex" -> {
                req(params, "stops", "x1", "y1", "x2", "y2", "falloff", "strength", "red", "green", "blue")
                SK_SCURVE + head + """
    float2 uv = coord / size;
    float2 p1 = float2(0.5 + x1 * 0.01, 0.5 + y1 * 0.01);
    float2 p2 = float2(0.5 + x2 * 0.01, 0.5 + y2 * 0.01);
    float2 axis = p1 - p2;
    float t = dot(uv - p2, axis) / max(dot(axis, axis), 1e-6);
    float m = looksS(t, falloff);
    float3 col = float3(red, green, blue) * pow(2.0, stops);
    float3 o = c + (c * col - c) * (strength * 0.01) * m;
    return half4(o, c4.a);
}
""".trimIndent()
            }
            "grad" -> {
                req(params, "x1", "y1", "x2", "y2", "falloff", "strength", "exposure", "red", "green", "blue")
                SK_SCURVE + head + """
    float2 uv = coord / size;
    float2 p1 = float2(0.5 + x1 * 0.01, 0.5 + y1 * 0.01);
    float2 p2 = float2(0.5 + x2 * 0.01, 0.5 + y2 * 0.01);
    float2 axis = p1 - p2;
    float t = dot(uv - p2, axis) / max(dot(axis, axis), 1e-6);
    float g0 = looksS(t, falloff);
    float3 gg = g0 * (float3(red, green, blue) - 1.0) + 1.0;
    float3 o = (c + (c * gg - c) * (strength * 0.01)) * pow(2.0, exposure);
    return half4(o, c4.a);
}
""".trimIndent()
            }
            "spex" -> {
                req(params, "stops", "centerX", "centerY", "radius", "spread", "falloff", "red", "green", "blue", "aspect", "invert")
                SK_SCURVE + head + """
    float2 uv = coord / size;
    float2 c0 = float2(0.5 + centerX * 0.01, 0.5 + centerY * 0.01);
    float d = length((uv - c0) * float2(aspect, 1.0)) / max(radius * 0.7071, 0.0001);
    float t = (1.0 - d) / max(spread, 0.0001);
    float m = looksS(t, falloff);
    if (invert > 0.5) m = 1.0 - m;
    float3 col = float3(red, green, blue) * pow(2.0, stops);
    float3 o = c + (c * col - c) * m;
    return half4(o, c4.a);
}
""".trimIndent()
            }
            "vign" -> {
                req(params, "centerX", "centerY", "radius", "spread", "falloff", "strength", "exposure", "red", "green", "blue", "aspect")
                SK_SCURVE + head + """
    float2 uv = coord / size;
    float2 c0 = float2(0.5 + centerX * 0.01, 0.5 + centerY * 0.01);
    float d = length((uv - c0) * float2(1.0 / max(aspect, 0.0001), 1.0)) / max(radius * 0.7071, 0.0001);
    float t = (1.0 - d) / max(spread, 0.0001);
    float m = looksS(t, falloff);
    float3 gg = m * (1.0 - float3(red, green, blue)) + float3(red, green, blue);
    float3 o = (c + (c * gg - c) * (strength * 0.01)) * pow(2.0, exposure);
    return half4(o, c4.a);
}
""".trimIndent()
            }
            "lggn" -> {
                // CDL-style lift/gamma/gain in the tool's gamma space (identity at defaults).
                req(params, "gammaSpace", "strength", "exposure", "liftRed", "liftGreen", "liftBlue", "gammaRed", "gammaGreen", "gammaBlue", "gainRed", "gainGreen", "gainBlue")
                head + """
    float gs = max(gammaSpace, 0.05);
    float3 x = pow(max(c, float3(0.0)), float3(1.0 / gs));
    float3 lift = float3(liftRed, liftGreen, liftBlue);
    float3 gam = float3(gammaRed, gammaGreen, gammaBlue);
    float3 gain = float3(gainRed, gainGreen, gainBlue);
    float3 y = gain * pow(max(x + lift - 1.0, float3(0.0)), 1.0 / max(gam, float3(0.02)));
    float3 ap = pow(max(y, float3(0.0)), float3(gs));
    float3 o = (c + (ap - c) * (strength * 0.01)) * pow(2.0, exposure);
    return half4(o, c4.a);
}
""".trimIndent()
            }
            else -> throw Skip("passthrough:mblooks:${looks ?: "head"}")
        }
    }
    /** Alight Motion legacy transform effects (Nova stage="transform" copies).
     *  Nova moves the layer; as an image filter the same maths warps/alpha-scales
     *  the layer contents, around the visible layer centre. Formulas are the AM
     *  scripts shipped in the pack (env.time is normalised layer time, so
     *  tempo*duracao == layer seconds == `time` here). Hz variants accumulate
     *  cycles; with a constant frequency that is time*freq. */
    private fun transformHandler(slug: String, params: List<JSONObject>): String {
        val sampleHead = "half4 main(float2 coord) {\n    float2 centre = visible.xy + visible.zw * 0.5;\n"
        fun warp(sampleExpr: String) = sampleHead + "    float2 sp = $sampleExpr;\n    return image.eval(sp);\n}"
        return when (slug) {
            "am-blink-legacy" -> {
                req(params, "freq")
                "half4 main(float2 coord) {\n    half4 c = image.eval(coord);\n    float on = fract(time * freq) > 0.5 ? 0.0 : 1.0;\n    return half4(c.rgb, c.a * on);\n}"
            }
            "am-flicker-legacy" -> {
                req(params, "freq", "mag", "seed", "basis")
                SK_NOISE2 + """
half4 main(float2 coord) {
    half4 c = image.eval(coord);
    float3 base;
    if (basis < 0.5) {
        float t = time * freq / 4.0;
        base = float3(t, 0.0, seed);
    } else {
        float2 lp = (visible.xy + visible.zw * 0.5) * freq / 500.0;
        base = float3(lp, seed);
    }
    float da = amNoise3(base);
    float db = amNoise3(float3(base.x * 2.0, base.y * 2.0, base.z + 7468.329));
    if (basis < 0.5) db = amNoise3(float3(0.0, base.x * 2.0, seed));
    float dc = amNoise3(float3(base.x * 4.0 + 234.34, base.y * 4.0 + 547.931, base.z + 3668.789));
    if (basis < 0.5) dc = amNoise3(float3(base.x * 4.0 + 234.34, base.x * 4.0 + 547.931, seed));
    float magSum = 1.0;
    float mg = mag / 2.0;
    magSum *= (1.0 - mg) + (mg * da / 2.0);
    mg /= 2.0;
    magSum *= (1.0 - mg) + (mg * db);
    mg /= 2.0;
    magSum *= (1.0 - mg) + (mg * dc);
    return half4(c.rgb, c.a * magSum);
}
""".trimIndent()
            }
            "am-oscillate-legacy" -> {
                req(params, "angle", "freq", "mag", "type")
                SK_TRI + warp("coord - float2(sin(radians(angle)), cos(radians(angle))) * (mag * (type < 0.5 ? sin(time * freq * 3.14159) : amTri(time * freq * 0.5)))")
            }
            "am-oscillate2-legacy" -> {
                req(params, "angle", "freq", "mag", "type", "phase")
                SK_TRI + warp("coord - float2(sin(radians(angle)), cos(radians(angle))) * (mag * (type < 0.5 ? sin((time * freq + phase * 2.0) * 3.14159) : amTri((time * freq + phase * 2.0) * 0.5 + phase)))")
            }
            "oscillate" -> {
                req(params, "direction", "angle", "frequency", "magnitude", "wave", "phase")
                SK_TRI + sampleHead + """
    float cyc = time * frequency + phase;
    float m = wave < 0.5 ? sin(cyc * 6.28318) : amTri(cyc + phase);
    float2 sp;
    if (direction < 0.5) {
        float a = radians(90.0 - angle);
        sp = coord - float2(sin(a), cos(a)) * (magnitude * m);
    } else if (direction < 1.5) {
        sp = centre + (coord - centre) / (1.0 + m * magnitude * 0.002);
    } else {
        sp = coord - float2(cos(cyc * 6.28318), sin(cyc * 6.28318)) * magnitude;
    }
    return image.eval(sp);
}
""".trimIndent()
            }
            "am-pulse-opacity-legacy" -> {
                req(params, "freq", "strength", "phase", "type")
                SK_TRI + """
half4 main(float2 coord) {
    half4 c = image.eval(coord);
    float m = type < 0.5 ? sin((time * freq + phase) * 3.14159) : amTri((time * freq + phase) * 0.5);
    m = (m + 1.0) * 0.5;
    return half4(c.rgb, c.a * ((1.0 - strength) + m * strength));
}
""".trimIndent()
            }
            "am-pulse-size-legacy" -> {
                req(params, "freq", "minsize", "maxsize", "phase", "type")
                SK_TRI + sampleHead + """
    float m = type < 0.5 ? sin((time * freq + phase) * 3.14159) : amTri((time * freq + phase) * 0.5);
    m = (m + 1.0) * 0.5;
    float s = minsize + (maxsize - minsize) * m;
    float2 sp = centre + (coord - centre) / max(s, 0.0001);
    return image.eval(sp);
}
""".trimIndent()
            }
            "am-swing-legacy" -> {
                req(params, "freq", "a1", "a2", "phase", "type")
                SK_TRI + SK_ROT2 + sampleHead + """
    float m = type < 0.5 ? sin((time * freq + phase) * 3.14159) : amTri((time * freq + phase) * 0.5);
    float ang = radians(((a2 - a1) * ((m + 1.0) * 0.5)) + a1);
    float2 sp = centre + rot2(coord - centre, -ang);
    return image.eval(sp);
}
""".trimIndent()
            }
            "sig-bounce" -> {
                req(params, "amp", "freq", "decay", "delay")
                sampleHead + """
    float tt = max(time - delay, 0.0);
    float cyc = tt * freq;
    float y = amp * abs(sin(cyc * 3.14159)) * exp(-decay * tt * 0.5);
    float2 sp = coord - float2(0.0, -y);
    if (time < delay) sp = coord;
    return image.eval(sp);
}
""".trimIndent()
            }
            "sig-orbit" -> {
                req(params, "amp", "freq", "phase", "delay")
                sampleHead + """
    float tt = max(time - delay, 0.0);
    float cyc = tt * freq + phase;
    float2 sp = coord - float2(cos(cyc * 6.28318), sin(cyc * 6.28318)) * amp;
    if (time < delay) sp = coord;
    return image.eval(sp);
}
""".trimIndent()
            }
            "sig-pendulum" -> {
                req(params, "amp", "freq", "phase", "decay", "delay")
                SK_ROT2 + sampleHead + """
    float tt = max(time - delay, 0.0);
    float cyc = tt * freq + phase;
    float env = decay > 0.0 ? exp(-decay * tt * 0.5) : 1.0;
    float ang = radians(amp * sin(cyc * 6.28318) * env);
    float2 sp = centre + rot2(coord - centre, time < delay ? 0.0 : -ang);
    return image.eval(sp);
}
""".trimIndent()
            }
            "sig-pulse" -> {
                req(params, "minsize", "maxsize", "freq", "phase", "delay")
                sampleHead + """
    float tt = max(time - delay, 0.0);
    float cyc = tt * freq + phase;
    float m = 0.5 + 0.5 * sin(cyc * 6.28318);
    float s = minsize + (maxsize - minsize) * m;
    float2 sp = centre + (coord - centre) / max(s, 0.0001);
    if (time < delay) sp = coord;
    return image.eval(sp);
}
""".trimIndent()
            }
            "sig-spring" -> {
                req(params, "amp", "freq", "decay", "delay")
                sampleHead + """
    float tt = max(time - delay, 0.0);
    float cyc = tt * freq;
    float s = 1.0 + (amp * 0.01) * cos(cyc * 6.28318) * exp(-decay * tt * 0.5);
    float2 sp = centre + (coord - centre) / max(s, 0.0001);
    if (time < delay) sp = coord;
    return image.eval(sp);
}
""".trimIndent()
            }
            "sig-vibrate" -> {
                req(params, "amp", "freq", "seed", "delay")
                SK_NOISE2 + sampleHead + """
    float tt = max(time - delay, 0.0);
    float n0 = vnoise2(float2(tt * freq, seed)) * 2.0 - 1.0;
    float n1 = vnoise2(float2(seed * 1.7, tt * freq + 100.0)) * 2.0 - 1.0;
    float2 sp = coord - float2(n0, n1) * amp;
    if (time < delay) sp = coord;
    return image.eval(sp);
}
""".trimIndent()
            }
            "sig-signal" -> {
                req(params, "target", "axis", "wave", "behavior", "freq", "amp", "phase", "decay", "delay", "seed")
                SK_NOISE2 + SK_ROT2 + sampleHead + """
    float tt = max(time - delay, 0.0);
    float cyc = tt * freq + phase;
    float v;
    if (wave < 0.5) v = sin(cyc * 6.28318);
    else if (wave < 1.5) { float f = fract(cyc); v = f < 0.5 ? f * 4.0 - 1.0 : 3.0 - f * 4.0; }
    else if (wave < 2.5) v = fract(cyc) < 0.5 ? 1.0 : -1.0;
    else if (wave < 3.5) v = fract(cyc) * 2.0 - 1.0;
    else v = vnoise2(float2(cyc * 3.0, seed)) * 2.0 - 1.0;
    if (behavior > 0.5 && behavior < 1.5) v *= exp(-decay * tt * 0.5);
    else if (behavior > 1.5 && behavior < 2.5) v = abs(v);
    else if (behavior > 2.5) v = cos(cyc * 6.28318) * exp(-decay * tt * 0.5);
    float2 sp = coord;
    float alphaMul = 1.0;
    if (target < 0.5) {
        if (axis < 0.5) sp = coord - float2(v * amp, 0.0);
        else if (axis < 1.5) sp = coord - float2(0.0, v * amp);
        else sp = coord - float2(cos(cyc * 6.28318), sin(cyc * 6.28318)) * amp * (wave < 4.5 ? 1.0 : abs(v));
    } else if (target < 1.5) {
        sp = centre + rot2(coord - centre, -radians(v * amp));
    } else if (target < 2.5) {
        float s = max(1.0 + v * amp * 0.01, 0.0001);
        sp = centre + (coord - centre) / s;
    } else {
        alphaMul = clamp(1.0 + v * amp * 0.01, 0.0, 4.0);
    }
    if (time < delay) { sp = coord; alphaMul = 1.0; }
    half4 c = image.eval(sp);
    return half4(c.rgb, c.a * alphaMul);
}
""".trimIndent()
            }
            else -> throw Skip("passthrough:transform:$slug")
        }
    }
    /** Sapphire warp family (stage="warpbubble"): recipes from sapphire_ae.dll,
     *  quoted in each XML's header comment. Coordinates are layer pixels. */
    private fun warpHandler(slug: String, params: List<JSONObject>): String {
        return when (slug) {
            "swarpwaves" -> {
                req(params, "amplitude", "frequency", "angle", "displaceAngle", "phaseStart", "phaseSpeed", "zDist")
                SK_ROT2 + """
half4 main(float2 coord) {
    float fase = phaseStart + phaseSpeed * time;
    float2 dirv = float2(cos(radians(angle)), sin(radians(angle)));
    float2 wdir = float2(cos(radians(angle + displaceAngle)), sin(radians(angle + displaceAngle)));
    float2 coords = wdir * amplitude * sin(frequency * dot(coord, dirv) * zDist - fase) + coord * zDist;
    return image.eval(coords);
}
""".trimIndent()
            }
            "swarppuddle" -> {
                req(params, "amplitude", "frequency", "center", "relHeight", "rotatePuddle", "phaseStart", "phaseSpeed", "innerRadius", "innerSoftness", "outerRadius", "outerSoftness", "zDist")
                SK_ROT2 + """
half4 main(float2 coord) {
    float fase = phaseStart + phaseSpeed * time;
    float2 cen = (center.x == 0.0 && center.y == 0.0) ? (visible.xy + visible.zw * 0.5) : (visible.xy + center * visible.zw);
    float2 dv = coord - cen;
    float2 dirv = normalize(dv + float2(0.0001));
    float dist = length(rot2(dv, radians(rotatePuddle)) * float2(zDist, zDist / max(relHeight, 0.0001)));
    float a1 = (dist - (innerRadius - innerSoftness * 0.5)) * 0.5 / max(innerSoftness, 0.0001);
    float a2 = ((outerRadius + outerSoftness * 0.5) - dist) * 0.5 / max(outerSoftness, 0.0001);
    float fade = 1.0 - (0.5 + 0.5 * cos(6.28318 * clamp(min(a1, a2), 0.0, 0.5)));
    float2 coords = dirv * sin(frequency * dist - fase) * amplitude * fade + coord * zDist;
    return image.eval(coords);
}
""".trimIndent()
            }
            "swarpbubble" -> {
                // Sapphire noise2 is its own gradient noise; a value-noise fbm with
                // the same recipe (shift, octaves, rotation, amplitude) keeps the
                // bubble-warp character without the DLL's exact noise field.
                req(params, "amplitude", "frequency", "frequencyRelX", "octaves", "seed", "rotateWarpDir", "shiftStartX", "shiftStartY", "shiftSpeedX", "shiftSpeedY", "zDist")
                SK_ROT2 + SK_NOISE2 + """
half4 main(float2 coord) {
    float2 uv = coord / size;
    float2 shift = float2(shiftStartX, shiftStartY) + float2(shiftSpeedX, shiftSpeedY) * time;
    float2 np = uv * frequency * zDist * float2(frequencyRelX, 1.0) * 8.0 + shift * 0.01 + seed;
    float oct = clamp(octaves, 1.0, 10.0) / max(amDivisor, 1.0);
    float amp = 0.5;
    float sum = 0.0;
    float2 nv = float2(0.0);
    for (int i = 0; i < 10; i++) {
        if (float(i) >= oct) break;
        nv += amp * float2(vnoise2(np) - 0.5, vnoise2(np + 37.7) - 0.5);
        sum += amp;
        np *= 2.03;
        amp *= 0.5;
    }
    nv /= max(sum, 0.0001);
    float2 disp = rot2(nv * 2.0, radians(rotateWarpDir)) * amplitude * size.x * 0.1;
    float2 coords = disp + coord * zDist;
    return image.eval(coords);
}
""".trimIndent()
            }
            "swarpcornerpin" -> {
                req(params, "corner1", "corner2", "corner3", "corner4", "bulgeX", "bulgeY")
                """
half4 main(float2 coord) {
    float2 tl = visible.xy;
    float2 br = visible.xy + visible.zw;
    float2 c1 = (corner1.x == 0.0 && corner1.y == 0.0) ? tl : (visible.xy + corner1 * visible.zw);
    float2 c2 = (corner2.x == 0.0 && corner2.y == 0.0) ? float2(br.x, tl.y) : (visible.xy + corner2 * visible.zw);
    float2 c3 = (corner3.x == 0.0 && corner3.y == 0.0) ? br : (visible.xy + corner3 * visible.zw);
    float2 c4 = (corner4.x == 0.0 && corner4.y == 0.0) ? float2(tl.x, br.y) : (visible.xy + corner4 * visible.zw);
    // Homography unit square -> quad (TL,TR,BR,BL): solve g,h then invert per pixel.
    float r1x = c1.x - c2.x - c4.x + c3.x;
    float r1y = c1.y - c2.y - c4.y + c3.y;
    float m11 = c2.x - c3.x;
    float m12 = c4.x - c3.x;
    float m21 = c2.y - c3.y;
    float m22 = c4.y - c3.y;
    float det = m11 * m22 - m12 * m21;
    float g = det != 0.0 ? (r1x * m22 - m12 * r1y) / det : 0.0;
    float h = det != 0.0 ? (m11 * r1y - r1x * m21) / det : 0.0;
    float a = c2.x - c1.x + g * c2.x;
    float b = c4.x - c1.x + h * c4.x;
    float d = c2.y - c1.y + g * c2.y;
    float e = c4.y - c1.y + h * c4.y;
    float2 rel = coord - c1;
    float A11 = a - rel.x * g; float A12 = b - rel.x * h;
    float A21 = d - rel.y * g; float A22 = e - rel.y * h;
    float dd = A11 * A22 - A12 * A21;
    float u = dd != 0.0 ? (rel.x * A22 - A12 * rel.y) / dd : 0.0;
    float v = dd != 0.0 ? (A11 * rel.y - rel.x * A21) / dd : 0.0;
    float sx = u * 2.0 - 1.0;
    float sy = v * 2.0 - 1.0;
    sx = (1.0 + bulgeX) * sx / max(1.0 - bulgeX * sx, 0.0001);
    sy = (1.0 + bulgeY) * sy / max(1.0 - bulgeY * sy, 0.0001);
    float2 sp = tl + float2((sx + 1.0) * 0.5, (sy + 1.0) * 0.5) * visible.zw;
    return image.eval(sp);
}
""".trimIndent()
            }
            else -> throw Skip("passthrough:warpbubble:$slug")
        }
    }

    /** Sapphire Distort family: warp along the gradient of the blurred luma
     *  (recipes quoted in the XML headers; the 3-box blur is approximated with
     *  3x3 taps at the Blur Lens scale). */
    private fun distortHandler(slug: String, params: List<JSONObject>): String {
        val fl = """
float mir1(float v, float s) {
    float t = mod(v, 2.0 * s);
    if (t < 0.0) t += 2.0 * s;
    return t < s ? t : 2.0 * s - t;
}
float lumAt(float2 p) {
    float2 q = p;
    if (wrapX > 1.5) q.x = mir1(q.x, max(size.x, 1.0));
    else if (wrapX > 0.5) { q.x = mod(q.x, size.x); if (q.x < 0.0) q.x += size.x; }
    else q.x = clamp(q.x, 0.0, size.x - 1.0);
    if (wrapY > 1.5) q.y = mir1(q.y, max(size.y, 1.0));
    else if (wrapY > 0.5) { q.y = mod(q.y, size.y); if (q.y < 0.0) q.y += size.y; }
    else q.y = clamp(q.y, 0.0, size.y - 1.0);
    float4 cc = float4(image.eval(q));
    return dot(cc.rgb * cc.a, float3(0.3125, 0.5, 0.1875));
}
float lumB(float2 p) {
    float st = max(blurLens * 0.5, 0.5);
    float a = 0.0;
    a += lumAt(p + float2(-st, -st)); a += lumAt(p + float2(0.0, -st)); a += lumAt(p + float2(st, -st));
    a += lumAt(p + float2(-st, 0.0)); a += lumAt(p); a += lumAt(p + float2(st, 0.0));
    a += lumAt(p + float2(-st, st)); a += lumAt(p + float2(0.0, st)); a += lumAt(p + float2(st, st));
    return a / 9.0;
}
float2 gradField(float2 p, float amount) {
    float e = max(blurLens * 0.5, 1.0);
    float2 g = float2(lumB(p + float2(e, 0.0)) - lumB(p - float2(e, 0.0)), lumB(p + float2(0.0, e)) - lumB(p - float2(0.0, e))) / (2.0 * e);
    float gain = 0.4 * size.x * (blurLens + size.x / 80.0) * amount;
    float2 f = rot2(g * float2(amountRelX, amountRelY) * gain, radians(ROTDIR));
    return f;
}
"""
        return when (slug) {
            "sdistortrgb" -> {
                req(params, "amount", "blurLens", "rotateWarpDir", "warpRed", "warpGreen", "warpBlue", "amountRelX", "amountRelY", "wrapX", "wrapY")
                (SK_ROT2 + fl.replace("ROTDIR", "rotateWarpDir")) + """
half4 main(float2 coord) {
    float2 f = gradField(coord, amount);
    float r = float4(image.eval(coord + f * warpRed)).r;
    float g = float4(image.eval(coord + f * warpGreen)).g;
    float b = float4(image.eval(coord + f * warpBlue)).b;
    float a = float4(image.eval(coord)).a;
    return half4(r, g, b, a);
}
""".trimIndent()
            }
            "sdistort" -> {
                req(params, "amount", "fine", "blurLens", "rotateWarpDir", "amountRelX", "amountRelY", "wrapX", "wrapY")
                (SK_ROT2 + fl.replace("ROTDIR", "rotateWarpDir")) + """
half4 main(float2 coord) {
    float amt = fine > 0.5 ? amount * 0.01 : amount;
    float2 f = gradField(coord, amt);
    return image.eval(coord + f);
}
""".trimIndent()
            }
            "sdistortblur" -> {
                req(params, "blurAmount", "warpAmount", "blurLens", "rotateBlurDir", "amountRelX", "amountRelY", "wrapX", "wrapY")
                (SK_ROT2 + fl.replace("ROTDIR", "rotateBlurDir")) + """
half4 main(float2 coord) {
    float2 g = gradField(coord, 1.0);
    float2 p0 = coord + g * (warpAmount - blurAmount * 0.5);
    float2 p1 = coord + g * (warpAmount + blurAmount * 0.5);
    float4 acc = float4(0.0);
    int taps = max(1, int(8.0 / max(amDivisor, 1.0)));
    for (int i = 0; i < taps; i++) {
        acc += float4(image.eval(mix(p0, p1, taps > 1 ? float(i) / float(taps - 1) : 0.0)));
    }
    return half4(acc.rgb / float(taps), acc.a / float(taps));
}
""".trimIndent()
            }
            else -> throw Skip("passthrough:distortrgb:$slug")
        }
    }

    /** CC Radial Fast Blur: Nova runs it recursively on CPU (no exact shader);
     *  this is the standard multi-tap zoom-blur approximation of the same look. */
    private fun radialBlurHandler(params: List<JSONObject>): String {
        req(params, "center", "amount", "zoom")
        return """
half4 main(float2 coord) {
    float2 cen = (center.x == 0.0 && center.y == 0.0) ? (visible.xy + visible.zw * 0.5) : (visible.xy + center * visible.zw);
    float f = pow(clamp(amount / 100.0, 0.0, 1.0), 0.1);
    half4 base = image.eval(coord);
    float4 acc = float4(base);
    float baseL = dot(float4(base).rgb, float3(0.2126, 0.7152, 0.0722));
    int taps = max(1, int(12.0 / max(amDivisor, 1.0)));
    for (int i = 1; i < taps; i++) {
        float2 p = mix(coord, cen, (float(i) / 12.0) * f * 0.5);
        float4 s = float4(image.eval(p));
        if (zoom > 1.5 && zoom < 2.5) {
            float sl = dot(s.rgb, float3(0.2126, 0.7152, 0.0722));
            if (sl < baseL) s = float4(base);
        } else if (zoom > 2.5) {
            float sl = dot(s.rgb, float3(0.2126, 0.7152, 0.0722));
            if (sl > baseL) s = float4(base);
        }
        acc += s;
    }
    return half4(acc.rgb / float(taps), acc.a / float(taps));
}
""".trimIndent()
    }

    /** Trapcode Shine: Nova's exact pass is recursive CPU; this marches rays
     *  toward the source point (the standard god-ray shader form) with the
     *  XML's threshold/boost/colourise/transfer controls approximated. */
    private fun shineHandler(params: List<JSONObject>): String {
        req(params, "threshold", "useMask", "maskRadius", "maskFeather", "sourcePoint", "rayLength", "boostLight", "colorize", "baseOn", "highlights", "midHigh", "midtones", "midLow", "shadows", "sourceOpacity", "shineOpacity", "transferMode")
        return """
half4 shineRamp(float t) {
    float3 c1 = float4(shadows).rgb;
    float3 c2 = float4(midLow).rgb;
    float3 c3 = float4(midtones).rgb;
    float3 c4 = float4(midHigh).rgb;
    float3 c5 = float4(highlights).rgb;
    if (colorize < 1.5) return half4(c5, 1.0);
    if (colorize > 5.5 && colorize < 7.5) return half4(c5, 1.0);
    float3 o = t < 0.25 ? mix(c1, c2, t * 4.0) : t < 0.5 ? mix(c2, c3, (t - 0.25) * 4.0) : t < 0.75 ? mix(c3, c4, (t - 0.5) * 4.0) : mix(c4, c5, (t - 0.75) * 4.0);
    if (colorize > 3.5 && colorize < 4.5) o = t < 0.5 ? mix(c1, c3, t * 2.0) : mix(c3, c5, (t - 0.5) * 2.0);
    return half4(o, 1.0);
}
half4 main(float2 coord) {
    float2 src = (sourcePoint.x == 0.0 && sourcePoint.y == 0.0) ? (visible.xy + visible.zw * 0.5) : (visible.xy + sourcePoint * visible.zw);
    float2 toSrc = src - coord;
    float distAll = length(toSrc);
    float2 dirv = toSrc / max(distAll, 0.0001);
    float thr = clamp(threshold / 255.0, 0.0, 1.0);
    float mask = 1.0;
    if (useMask > 0.5) {
        float md = length(coord - src);
        mask = 1.0 - smoothstep(maskRadius - maskFeather * 0.5, maskRadius + maskFeather * 0.5, md);
    }
    float4 acc = float4(0.0);
    float wsum = 0.0;
    int taps = max(2, int(12.0 / max(amDivisor, 1.0)));
    float stepLen = max(rayLength, 0.1) * 2.0 * (12.0 / float(taps));
    for (int i = 1; i < taps; i++) {
        float2 p = coord + dirv * (float(i) * stepLen);
        float4 s = float4(image.eval(p));
        float lumv;
        if (baseOn > 7.5) lumv = s.b;
        else if (baseOn > 6.5) lumv = s.g;
        else if (baseOn > 5.5) lumv = s.r;
        else if (baseOn > 3.5 && baseOn < 4.5) lumv = s.a;
        else if (baseOn > 1.5 && baseOn < 2.5) lumv = dot(s.rgb, float3(0.2126, 0.7152, 0.0722));
        else lumv = (max(s.r, max(s.g, s.b)) + min(s.r, min(s.g, s.b))) * 0.5;
        float m = smoothstep(thr, thr + 0.05, lumv) * mask;
        float w = pow(0.85, float(i));
        acc += float4(s.rgb * m * w, m * w);
        wsum += w;
    }
    float4 shine = acc / max(wsum, 0.0001);
    shine.rgb *= (1.0 + boostLight * 0.25);
    half4 c = image.eval(coord);
    float3 srcRgb = float4(c).rgb;
    float3 shineRgb;
    float shineA;
    if (colorize > 0.5) {
        float lt = clamp(dot(shine.rgb, float3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);
        half4 ramp = shineRamp(lt);
        shineRgb = float4(ramp).rgb * shine.rgb * 2.0;
        shineA = shine.a;
    } else {
        shineRgb = shine.rgb;
        shineA = shine.a;
    }
    float so = clamp(sourceOpacity * 0.01, 0.0, 1.0);
    float sho = clamp(shineOpacity * 0.01, 0.0, 1.0);
    float3 src2 = srcRgb * so;
    float sa = clamp(shineA * sho, 0.0, 1.0);
    float3 o;
    if (transferMode < 1.5) {
        o = shineRgb * sho;
    } else if (transferMode < 2.5) {
        o = mix(src2, shineRgb, sa);
    } else if (transferMode > 3.5 && transferMode < 4.5) {
        o = src2 + shineRgb * sa;
    } else if (transferMode > 4.5 && transferMode < 5.5) {
        o = src2 * (shineRgb * sa + (1.0 - sa));
    } else if (transferMode > 5.5 && transferMode < 6.5) {
        o = 1.0 - (1.0 - src2) * (1.0 - shineRgb * sa);
    } else {
        o = mix(src2, shineRgb, sa);
    }
    return half4(o, c.a);
}
""".trimIndent()
    }

    /** uni.Chromatic Aberration core: per-channel centre scale + distortion with
     *  mirror wrap (the XML's edge/radial blur and lens-texture stages are not
     *  reproduced). */
    private fun uniChromaHandler(params: List<JSONObject>): String {
        req(params, "masterDistortion", "masterScale", "redDistortion", "redScale", "greenDistortion", "greenScale", "blueDistortion", "blueScale")
        return """
float2 mirrorUv(float2 u) {
    float2 f = fract(u * 0.5) * 2.0;
    return float2(f.x > 1.0 ? 2.0 - f.x : f.x, f.y > 1.0 ? 2.0 - f.y : f.y);
}
float2 chanUv(float2 uv, float scale, float dist) {
    float2 d = uv - 0.5;
    float r2 = dot(d, d);
    float f = (1.0 + dist * r2) / max(scale, 0.0001);
    return mirrorUv(0.5 + d * f);
}
half4 main(float2 coord) {
    float2 uv = coord / size;
    float ms = masterScale;
    float md = -masterDistortion;
    float r = float4(image.eval(chanUv(uv, redScale * ms, redDistortion * md) * size)).r;
    float g = float4(image.eval(chanUv(uv, greenScale * ms, greenDistortion * md) * size)).g;
    float b = float4(image.eval(chanUv(uv, blueScale * ms, blueDistortion * md) * size)).b;
    float a = float4(image.eval(coord)).a;
    return half4(r, g, b, a);
}
""".trimIndent()
    }
}
