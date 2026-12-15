package app.absentmotion.effects

import android.content.Context
import android.net.Uri
import app.absentmotion.plugins.PluginShader
import app.absentmotion.platform.readAtMost
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Adobe After Effects plug-ins are native host binaries.  Android cannot run
 * their code, but every AEX carries a PiPL resource with the plug-in name,
 * vendor, version and category.  We read that resource without executing the
 * binary and port the plug-in to a compatible built-in shader effect.  The
 * ported effect keeps all of the target shader's parameters, so every property
 * is visible and editable.
 */
object AexImporter {
    private const val STORE = "custom-effects.json"
    private const val FOLDER = "custom-effects"

    data class Info(val name: String, val vendor: String, val version: String, val category: String, val url: String, val note: String, val matchName: String = "")

    data class Bundled(val id: String, val json: JSONObject, val file: File)

    /** Custom AEX effects used by [used], ready to pack with a project bundle. */
    fun bundle(context: Context, used: Set<String>): List<Bundled> {
        if (used.isEmpty()) return emptyList()
        val file = File(context.filesDir, STORE)
        val array = runCatching { JSONArray(file.readText()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            val id = entry.optString("id")
            if (id.isBlank() || "aex.$id" !in used && id !in used) return@mapNotNull null
            val source = File(entry.optString("file"))
            if (!source.isFile) return@mapNotNull null
            Bundled(id, JSONObject(entry.toString()), source)
        }
    }

    /** Merges effects unpacked from a project bundle into the local store. */
    fun merge(context: Context, entries: List<Pair<JSONObject, File>>) {
        if (entries.isEmpty()) return
        val store = File(context.filesDir, STORE)
        val current = runCatching { JSONArray(store.readText()) }.getOrDefault(JSONArray())
        val incoming = entries.map { (json, file) -> JSONObject(json.toString()).put("file", file.path) }
        val ids = incoming.mapTo(HashSet()) { it.optString("id") }
        val next = JSONArray().apply {
            (0 until current.length()).mapNotNull { current.optJSONObject(it) }.filter { it.optString("id") !in ids }.forEach(::put)
            incoming.forEach(::put)
        }
        store.writeText(next.toString())
    }

    suspend fun import(context: Context, uri: Uri): EffectDefinition? = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext null
        val fileName = uri.lastPathSegment.orEmpty().substringAfterLast('/')
        importBytes(context, bytes, fileName)
    }

    /** Import an already-unpacked .aex, used by the plug-in installer. */
    suspend fun importFile(context: Context, file: File): EffectDefinition? = withContext(Dispatchers.IO) {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext null
        importBytes(context, bytes, file.name)
    }

    private fun importBytes(context: Context, bytes: ByteArray, fileName: String): EffectDefinition? {
        val info = read(bytes, fileName)
        val id = digest("$fileName:${bytes.size}").take(10)
        val target = File(context.filesDir, FOLDER).apply { mkdirs() }.resolve("$id.aex")
        runCatching { target.writeBytes(bytes) }
        append(context, JSONObject()
            .put("id", id).put("name", info.name).put("vendor", info.vendor).put("version", info.version)
            .put("category", info.category).put("url", info.url).put("note", info.note).put("matchName", info.matchName).put("file", target.path))
        return custom(id, info, bytes.toString(Charsets.ISO_8859_1).take(16 shl 20))
    }

    /** Reads the PiPL resource from a PE32/PE32+ file.  Falls back to strings. */
    fun read(bytes: ByteArray, fileName: String): Info {
        val isPe = bytes.size >= 2 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()
        val piplData = if (isPe) piplData(bytes) else ByteArray(0)
        val props = if (piplData.isNotEmpty()) parsePiplProps(piplData) else emptyMap()
        val piplText = if (piplData.isNotEmpty()) piplData.toString(Charsets.ISO_8859_1) else ""
        val text = if (piplText.isNotBlank()) piplText + " " + bytes.toString(Charsets.ISO_8859_1) else bytes.toString(Charsets.ISO_8859_1)
        val raw = Regex("[ -~]{3,}").findAll(text).map { it.value }.toList()
        val stem = fileName.substringBeforeLast('.').ifBlank { "Imported AEX" }
        val noise = listOf("plugin", "uniform", "vec", "float", "http", "copyright", "adobe", "support", "program", "suite", "version", "shader", "effect")
        val cleanName = { value: String -> value.length in 3..48 && value.any(Char::isLetter) &&
            value.all { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' || it == '.' } && noise.none { it in value.lowercase() } }
        val nameAt = raw.indexOfFirst { it.contains("eman") }
        val name = props["name"]?.takeIf { it.isNotBlank() }
            ?: raw.getOrNull(nameAt + 1)?.substringBefore("MIB8")?.substringBefore("8BIM")?.trim()?.takeIf(cleanName)
            ?: raw.firstOrNull { it.equals(stem, true) }
            ?: raw.firstOrNull { cleanName(it) && it.first().isUpperCase() }
            ?: stem
        val matchName = props["eMNA"] ?: "" 
        val vendor = raw.firstOrNull { it.equals("Dragoy", true) || it.contains("dragoy", true) }
            ?: raw.firstOrNull { it.contains("studios", true) || it.contains("software", true) || it.contains("creative", true) }.orEmpty()
        val url = raw.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }.orEmpty()
        val version = Regex("""\b\d+\.\d+(?:\.\d+)?\b""").find(fileName + " " + raw.joinToString(" "))?.value.orEmpty()
        val categoryText = name + " " + (props["catg"] ?: "")
        val category = when {
            categoryText.contains("trace", true) || categoryText.contains("contour", true) || categoryText.contains("line", true) -> "trace"
            categoryText.contains("glow", true) || categoryText.contains("light", true) -> "glow"
            categoryText.contains("blur", true) -> "blur"
            categoryText.contains("color", true) || categoryText.contains("hue", true) -> "color"
            categoryText.contains("warp", true) || categoryText.contains("distort", true) -> "distort"
            else -> "effect"
        }
        return Info(name.trim(), vendor.trim(), version, category, url.trim(), if (text.isBlank()) "Name and strings only; no PiPL resource" else "PiPL resource read from AEX", matchName.trim())
    }

    fun custom(id: String, info: Info, text: String): EffectDefinition {
        if (AexShaderPort.isTracery(info.name, text)) {
            return AexShaderPort.tracery("aex.$id", "aex-$id", info.name, text).copy(
                category = "custom",
                description = "Tracery AEX port: keys the chosen colour, detects markers, and draws live boxes, labels, centre markers, connections and arrows. " +
                    "The original host-side bounding-box table is rebuilt inside the Android shader.",
                since = null,
                shortcuts = emptyList(),
            )
        }
        if (AexExtraPort.isDeepGlow(info.name, text)) {
            return AexExtraPort.deepGlow("aex.$id", "aex-$id", info.name, text).copy(category = "custom", since = null, shortcuts = emptyList())
        }
        if (AexExtraPort.isAutoSway(info.name, text)) {
            return AexExtraPort.autoSway("aex.$id", "aex-$id", info.name, text).copy(category = "custom", since = null, shortcuts = emptyList())
        }
        if (AexCrtPort.isCrt(info.name, text)) {
            return AexCrtPort.crt("aex.$id", "aex-$id", info.name, text).copy(category = "custom", since = null, shortcuts = emptyList())
        }
        if (AexExtraPort.isFlex(info.name, text)) {
            return AexExtraPort.flex("aex.$id", "aex-$id", info.name, text).copy(category = "custom", since = null, shortcuts = emptyList())
        }
        return PluginShader.fromContent(
            id = "aex.$id",
            key = "aex-$id",
            name = info.name,
            text = text,
            summary = "Imported AEX ${info.version} · ${info.vendor.ifBlank { "unknown vendor" }} · ${info.note}",
        ).copy(
            category = "custom",
            description = "Android effect generated from AEX ${info.version} by ${info.vendor.ifBlank { "unknown vendor" }}. " +
                "The native plug-in binary is converted into its own SKSL shader and editable properties instead of using a built-in effect.",
            since = null,
            shortcuts = emptyList(),
        )
    }

    fun append(context: Context, entry: JSONObject) {
        val file = File(context.filesDir, STORE)
        val array = runCatching { JSONArray(file.readText()) }.getOrDefault(JSONArray())
        val kept = (0 until array.length()).mapNotNull { array.optJSONObject(it) }.filter { it.optString("id") != entry.optString("id") }
        val next = JSONArray().apply { kept.forEach(::put); put(entry) }
        file.writeText(next.toString())
    }

    fun append(context: Context, catalog: EffectCatalog): EffectCatalog {
        val file = File(context.filesDir, STORE)
        if (!file.isFile) return catalog
        val imported = runCatching { JSONArray(file.readText()) }.getOrNull() ?: return catalog
        val extra = (0 until imported.length()).mapNotNull { index ->
            val entry = imported.optJSONObject(index) ?: return@mapNotNull null
            val id = entry.optString("id", "aex")
            val info = Info(entry.optString("name", "Imported AEX"), entry.optString("vendor"), entry.optString("version"),
                entry.optString("category"), entry.optString("url"), entry.optString("note"), entry.optString("matchName"))
            val text = entry.optString("file").takeIf { it.isNotBlank() }?.let { path ->
                runCatching { File(path).inputStream().use { it.readAtMost(16 shl 20) }.toString(Charsets.ISO_8859_1) }.getOrNull()
            }.orEmpty()
            val mapped = info.matchName.takeIf { it.isNotBlank() }
                ?.let { resolveMatchName(it, catalog.definitions.map { d -> d.id }) }
                ?.let { mid -> catalog.definitions.firstOrNull { it.id == mid } }
            if (mapped != null) mapped.copy(
                category = "custom",
                description = mapped.description + " Matched from AEX \"" + info.name + "\" (matchName " + info.matchName + ").",
            ) else custom(id, info, text)
        }.distinctBy { it.id }
        if (extra.isEmpty()) return catalog
        return catalog.copy(definitions = catalog.definitions + extra.filter { def -> catalog.definitions.none { it.id == def.id } }, categoryNames = catalog.categoryNames + ("custom" to "Imported"))
    }

    private fun mapToBuiltin(context: Context, info: Info): EffectDefinition {
        val catalog = EffectCatalog.read(context)
        val found = catalog.definitions.firstOrNull { it.id in KEYS[info.category].orEmpty() }
            ?: catalog.definitions.firstOrNull { it.id == "contourlines" }
            ?: catalog.definitions.firstOrNull { it.id == "glow" }
            ?: catalog.definitions.first()
        return found
    }

    private fun pipl(bytes: ByteArray): String = piplData(bytes).toString(Charsets.ISO_8859_1)

    private fun piplData(bytes: ByteArray): ByteArray = runCatching {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val pe = b.getInt(0x3c)
        if (b.getInt(pe) != 0x00004550) return@runCatching ByteArray(0)
        val coff = pe + 4
        val sections = b.getShort(coff + 2).toInt() and 0xffff
        val optionalSize = b.getShort(coff + 16).toInt() and 0xffff
        val optional = coff + 20
        val magic = b.getShort(optional).toInt() and 0xffff
        val directories = optional + if (magic == 0x20b) 112 else 96
        val resourceRva = b.getInt(directories + 16)
        val sectionTable = optional + optionalSize
        fun offset(rva: Int): Int? {
            for (i in 0 until sections) {
                val at = sectionTable + i * 40
                val virtualSize = b.getInt(at + 8)
                val virtualAddress = b.getInt(at + 12)
                val rawSize = b.getInt(at + 16)
                val raw = b.getInt(at + 20)
                val size = maxOf(virtualSize, rawSize)
                if (rva >= virtualAddress && rva < virtualAddress + size) return raw + (rva - virtualAddress)
            }
            return null
        }
        val base = offset(resourceRva) ?: return@runCatching ByteArray(0)
        val count = b.getShort(base + 12).toInt() and 0xffff
        fun name(field: Int, at: Int): String? {
            if ((field and 0x80000000.toInt()) == 0) return null
            val stringAt = base + (field and 0x7fffffff)
            val length = b.getShort(stringAt).toInt() and 0xffff
            val chars = CharArray(length)
            for (i in 0 until length) chars[i] = (b.getShort(stringAt + 2 + i * 2).toInt() and 0xffff).toChar()
            return String(chars)
        }
        for (i in 0 until count) {
            val at = base + 16 + i * 8
            val typeName = name(b.getInt(at), at) ?: continue
            if (!typeName.equals("PIPL", true)) continue
            val typeOffset = b.getInt(at + 4) and 0x7fffffff
            val typeDir = base + typeOffset
            val nameCount = b.getShort(typeDir + 12).toInt() and 0xffff
            if (nameCount <= 0) continue
            val nameEntry = typeDir + 16
            val nameDir = base + (b.getInt(nameEntry + 4) and 0x7fffffff)
            val langCount = b.getShort(nameDir + 12).toInt() and 0xffff
            if (langCount <= 0) continue
            val langEntry = nameDir + 16
            val dataEntry = base + (b.getInt(langEntry + 4) and 0x7fffffff)
            val rva = b.getInt(dataEntry)
            val size = b.getInt(dataEntry + 4)
            val dataOffset = offset(rva) ?: return@runCatching ByteArray(0)
            return@runCatching bytes.copyOfRange(dataOffset, dataOffset + size.coerceIn(0, bytes.size - dataOffset))
        }
        ByteArray(0)
    }.getOrDefault(ByteArray(0))

    /**
     * Parses a PiPL resource's property table: big-endian count at +6, then
     * 16-byte headers (byte-reversed 4-char key, value length at +12, data
     * padded to a multiple of 4). Values for name/catg/eMNA are Pascal
     * strings; kind is a reversed 4-char code. Keys are returned in their
     * readable (un-reversed) form.
     */
    internal fun parsePiplProps(data: ByteArray): Map<String, String> {
        if (data.size < 10) return emptyMap()
        fun i32(at: Int): Int = ((data[at].toInt() and 0xff) shl 24) or ((data[at + 1].toInt() and 0xff) shl 16) or
            ((data[at + 2].toInt() and 0xff) shl 8) or (data[at + 3].toInt() and 0xff)
        val count = i32(6).coerceIn(0, 256)
        val out = LinkedHashMap<String, String>()
        var at = 10
        repeat(count) {
            if (at + 16 > data.size) return out
            val key = String(charArrayOf(data[at + 3].toInt().toChar(), data[at + 2].toInt().toChar(), data[at + 1].toInt().toChar(), data[at].toInt().toChar()))
            val len = i32(at + 12)
            val valueAt = at + 16
            if (len < 0 || valueAt + len > data.size) return out
            val value = when (key) {
                "kind" -> String(charArrayOf(
                    data[valueAt + 3].toInt().toChar(), data[valueAt + 2].toInt().toChar(),
                    data[valueAt + 1].toInt().toChar(), data[valueAt].toInt().toChar()))
                else -> {
                    val n = data[valueAt].toInt() and 0xff
                    val take = minOf(n, len - 1).coerceAtLeast(0)
                    String(data, valueAt + 1, take, Charsets.ISO_8859_1)
                }
            }
            out[key] = value
            at = valueAt + ((len + 3) and -4)
        }
        return out
    }

    private val matchNamePrefixes = listOf("adbe", "videocopilot", "redgiant", "borisfx", "genarts", "newblue", "pixelanarchy", "aescripts")

    /**
     * Resolves an AE matchName (e.g. "ADBE Gaussian Blur", "VIDEOCOPILOT OpticalFlares")
     * to a Ruschtt definition id present in [ids], by normalized comparison
     * against full ids, pack-prefixed ids and bare slugs.
     */
    internal fun resolveMatchName(matchName: String, ids: Iterable<String>): String? {
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        var bare = norm(matchName)
        for (prefix in matchNamePrefixes) if (bare.startsWith(prefix)) { bare = bare.removePrefix(prefix); break }
        if (bare.isEmpty()) return null
        return ids.firstOrNull { id ->
            val full = norm(id)
            val slug = norm(id.substringAfterLast('.'))
            val unAe = slug.removePrefix("ae")
            full == bare || slug == bare || unAe == bare || full == "nova$bare" || slug == "ae$bare"
        }
    }

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private val KEYS = mapOf(
        "trace" to listOf("contourlines", "contourgradient", "edgeglow", "glow"),
        "glow" to listOf("glow", "lightglow", "deepglow", "edgeglow"),
        "blur" to listOf("blur", "innerblur", "lensblur"),
        "color" to listOf("huesaturation", "colorize", "gradientmap", "duotone"),
        "distort" to listOf("turbulentdisplace", "ripple", "wavewarp", "twirl"),
        "effect" to listOf("glow", "contourlines", "huesaturation", "blur"),
    )
}
