package app.absentmotion.effects

import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import app.absentmotion.R
import app.absentmotion.i18n.currentLanguage
import app.absentmotion.platform.Context
import app.absentmotion.ui.editor.matchesSearch
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

val EffectCategories: List<Pair<String, String>> = EffectCatalog.Categories.toList() + (if (app.absentmotion.platform.PlatformFeatures.ai) listOf("ai" to "AI") else emptyList()) + listOf("external" to "External")

/** Parsed definitions of the immutable bundled packs, cached to disk between cold starts. */
internal class CachedCatalog(
    val definitions: ArrayList<EffectDefinition>,
    val newest: HashSet<String>,
    val categoryNames: HashMap<String, String>,
) : java.io.Serializable

internal object EffectCache {
    fun read(file: java.io.File): Any? = runCatching {
        java.io.ObjectInputStream(file.inputStream().buffered()).use { it.readObject() }
    }.getOrNull()

    fun write(file: java.io.File, value: Any) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, file.name + "-" + System.nanoTime() + ".tmp")
            java.io.ObjectOutputStream(tmp.outputStream().buffered()).use { it.writeObject(value) }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    /** Serializing thousands of definitions takes a moment; never block the caller on it. */
    fun writeAsync(file: java.io.File, value: Any) {
        Thread({ write(file, value) }, "effect-cache").apply { isDaemon = true }.start()
    }
}

/**
 * Declutters same-effect duplicates from overlapping packs: definitions that
 * share a normalized name and whose parameters are covered by a better kept
 * definition are dropped, merging their presets/shortcuts into the keeper.
 * Definitions with genuinely different parameters stay separate.
 */
internal fun declutterDefinitions(definitions: List<EffectDefinition>): List<EffectDefinition> {
    if (definitions.size < 2) return definitions
    fun signature(d: EffectDefinition): Set<String> = d.params.mapTo(HashSet()) { it.id + ":" + it.kind }
    val byScore = compareByDescending<EffectDefinition> { it.native }
        .thenByDescending { it.sksl != null }
        .thenByDescending { it.shortcuts.isNotEmpty() }
        .thenByDescending { it.presets.isNotEmpty() }
        .thenByDescending { it.params.size }
        .thenByDescending { it.sksl?.length ?: 0 }
    val groups = LinkedHashMap<String, MutableList<Int>>()
    definitions.forEachIndexed { i, d -> groups.getOrPut(AmEffectImporter.effectName(d.name)) { mutableListOf() }.add(i) }
    val kept = mutableListOf<Int>()
    val dropped = mutableListOf<Int>()
    for ((_, idxs) in groups) {
        if (idxs.size == 1) {
            kept += idxs[0]
            continue
        }
        val keptSigs = mutableListOf<Set<String>>()
        for (i in idxs.sortedWith(Comparator { a, b -> byScore.compare(definitions[b], definitions[a]) })) {
            val sig = signature(definitions[i])
            if (keptSigs.any { it.containsAll(sig) }) dropped += i else {
                kept += i
                keptSigs += sig
            }
        }
    }
    if (dropped.isEmpty()) return definitions
    val result = definitions.toMutableList()
    for (di in dropped) {
        val d = definitions[di]
        val hostIdx = kept.firstOrNull {
            AmEffectImporter.effectName(definitions[it].name) == AmEffectImporter.effectName(d.name) &&
                signature(definitions[it]).containsAll(signature(d))
        } ?: continue
        val host = result[hostIdx]
        val presets = host.presets + d.presets.filter { p -> host.presets.none { it.name == p.name } }
        val shortcuts = host.shortcuts + d.shortcuts.filter { s -> host.shortcuts.none { it.key == s.key } }
        if (presets.size != host.presets.size || shortcuts.size != host.shortcuts.size) {
            result[hostIdx] = host.copy(presets = presets, shortcuts = shortcuts)
        }
    }
    val keptSet = kept.toSet()
    return result.filterIndexed { i, _ -> i in keptSet }
}

/** Order-preserving parallel map for parsing bundled pack files on cold starts. */
internal fun <T, R> parallelEffectMap(items: List<T>, transform: (T) -> R): List<R> {
    if (items.size < 16) return items.map(transform)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
    try {
        return items.map { item -> pool.submit<R> { transform(item) } }.map { it.get() }
    } finally {
        pool.shutdown()
    }
}

data class EffectCatalog(
    val definitions: List<EffectDefinition> = emptyList(),
    val message: String? = null,
val disableNewEffects: Boolean = false,
    private val open: ((String) -> InputStream)? = null,
    val newest: Set<String> = emptySet(),
    val categoryNames: Map<String, String> = emptyMap(),
    private val addedPictures: Map<String, java.io.File> = emptyMap(),
    private val shownAddedEffects: Set<String> = emptySet(),
    internal val shownAddedCreators: Set<String> = emptySet(),
    internal val mergedPacks: Set<String> = emptySet(),
) {
    fun find(id: String): EffectDefinition? = definitions.firstOrNull { it.id == id }

    fun isNew(effect: EffectDefinition): Boolean = effect.since in newest || (!disableNewEffects && effect.key in NewSchnittEffects)

    private val tiles: List<EffectDefinition> get() = definitions + definitions.flatMap { it.shortcutTiles() }

    fun listed(category: String? = null): List<EffectDefinition> = tiles.filter {
        when {
            category == null -> true
            category == AddedEffectCategory -> it.isAdded
            it.isAdded -> category == it.category && isShownInCategory(it)
            else -> it.category == category || category in it.alsoIn || (category == "new" && isNew(it))
        }
    }

    internal val NewSchnittEffects = setOf("perfectscreen", "headbop", "innershadow")

internal fun isShownInCategory(effect: EffectDefinition) = effect.category != null && effect.id in shownAddedEffects

    internal fun isPackMerged(effect: EffectDefinition) = effect.addedCreator in mergedPacks || mergedKey(effect.addedCreator, effect.category) in mergedPacks

    internal fun isMerged(effect: EffectDefinition, all: Boolean) =
        effect.isAdded && effect.category in Categories && (all || isPackMerged(effect) || isShownInCategory(effect))

    internal fun packSections(category: String, packs: Map<String, List<EffectDefinition>>, name: (String) -> String, all: Boolean): List<Pair<String, List<EffectDefinition>>> =
        packs.mapNotNull { (key, effects) -> effects.filter { it.category == category && isMerged(it, all) }.takeIf { it.isNotEmpty() }?.let { key to it } }
            .sortedWith(compareBy({ name(it.first).lowercase() }, { it.first }))

    internal fun mergePacks(store: AddedEffectStore, entries: Collection<String>, merge: Boolean): EffectCatalog =
        savePlacement(store, shownAddedEffects, shownAddedCreators, if (merge) mergedPacks + entries else mergedPacks - entries.toSet())

    internal fun placeAddedEffect(store: AddedEffectStore, id: String, show: Boolean): EffectCatalog {
        if (show && find(id)?.let { it.isAdded && it.category in Categories } != true) return this
        return savePlacement(store, if (show) shownAddedEffects + id else shownAddedEffects - id, shownAddedCreators, mergedPacks)
    }

    internal fun placeAddedCreator(store: AddedEffectStore, slug: String, show: Boolean): EffectCatalog {
        if (show && definitions.none { it.isAdded && it.addedCreator == slug }) return this
        return savePlacement(store, shownAddedEffects, if (show) shownAddedCreators + slug else shownAddedCreators - slug, mergedPacks)
    }

    internal fun clearAddedPlacement(store: AddedEffectStore, effect: EffectDefinition): EffectCatalog {
        val left = definitions.any { it.isAdded && it.addedCreator == effect.addedCreator }
        val creators = if (left) shownAddedCreators else shownAddedCreators - effect.addedCreator
        val packs = if (left) mergedPacks else mergedPacks.filterNot { it == effect.addedCreator || it.startsWith(mergedKey(effect.addedCreator, "")) }.toSet()
        return savePlacement(store, shownAddedEffects - effect.id, creators, packs)
    }

    private fun savePlacement(store: AddedEffectStore, effects: Set<String>, creators: Set<String>, packs: Set<String>): EffectCatalog {
        if (effects == shownAddedEffects && creators == shownAddedCreators && packs == mergedPacks) return this
        store.savePlacement(effects, creators, packs)
        return copy(shownAddedEffects = effects, shownAddedCreators = creators, mergedPacks = packs)
    }

    fun search(query: String): List<EffectDefinition> {
        val (named, rest) = tiles.partition { e -> matchesSearch(query, e.name) || e.aliases.any { matchesSearch(query, it) } }
        val byName = named.map { e -> Triple(e, (e.aliases + e.name).minOf { searchRank(query, it) }, e.name.lowercase()) }
            .sortedWith(compareBy({ it.second }, { it.third })).map { it.first }
        return byName + rest.filter { matchesSearch(query, it.name, it.description, *it.aliases.toTypedArray()) }.sortedBy { it.name.lowercase() }
    }

    val categories: List<Pair<String, String>> get() =
        (EffectCategories.take(Categories.size) + (if (definitions.any(::isNew)) listOf("new" to "New") else emptyList()) + EffectCategories.drop(Categories.size))
            .map { (k, v) -> k to (categoryNames[k] ?: v) }

    internal fun withAdded(store: AddedEffectStore): EffectCatalog {
        val pictures = mutableMapOf<String, java.io.File>()
        val added = store.definitions().map { effect ->
            // Deterministic cache keys (key + modified stamp): a fresh UUID per
            // catalog rebuild made every thumbnail cache miss and reload.
            fun path(file: java.io.File, extension: String) = file.takeIf { it.isFile }?.let {
                "added/${effect.key}/${effect.addedModified}.$extension".also { path -> pictures[path] = it }
            }
            effect.copy(addedPicture = path(store.picture(effect.key), "webp"), addedHero = path(store.hero(effect.key), "hero.webp"))
        }
        return copy(definitions = definitions.filterNot { it.isAdded } + added, addedPictures = pictures,
            shownAddedEffects = store.shownEffects, shownAddedCreators = store.shownCreators, mergedPacks = store.mergedPacks)
    }

    // Compressed preset art is read repeatedly while the effect browser and
    // parameter sheets scroll; keep a small bounded copy of the bytes instead
    // of re-reading the pack (or the custom tool file) on every rebind.
    private val bytesCache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        var held = 0L
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean {
            val over = size > 96 || held > (12L shl 20)
            if (over && eldest != null) held -= eldest.value.size
            return over
        }
    }

    fun bytes(path: String?): ByteArray? {
        if (path == null) return null
        synchronized(bytesCache) { bytesCache[path]?.let { return it } }
        val bytes = runCatching { (addedPictures[path]?.inputStream() ?: open?.invoke(path))?.use { it.readBytes() } }.getOrNull() ?: return null
        synchronized(bytesCache) {
            bytesCache.held += bytes.size - (bytesCache.put(path, bytes)?.size ?: 0)
        }
        return bytes
    }

    fun drawable(path: String?): Drawable? = bytes(path)?.let { bytes ->
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val source = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    // Chips are 40-100 dp; decoding the full pack art only to
                    // shrink it on screen wastes both time and bitmap memory.
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > DrawableDecodePx) decoder.setTargetSize(
                        info.size.width * DrawableDecodePx / longest, info.size.height * DrawableDecodePx / longest,
                    )
                }
            } else {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val options = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = sampleFor(maxOf(bounds.outWidth, bounds.outHeight), DrawableDecodePx)
                }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { android.graphics.drawable.BitmapDrawable(null, it) }
            }
        }.getOrNull()
    }

    fun loadInto(load: (String) -> String): EffectCatalog {
        val status = definitions.associate { it.id to load(it.runtimeXml()).substringBefore('\n') }
        return copy(definitions = definitions.map { it.copy(status = status.getValue(it.id)) })
    }

    fun withRuntimeStatusFrom(previous: EffectCatalog): EffectCatalog {
        if (message != null && previous.definitions.isNotEmpty()) return previous
        val status = previous.definitions.associate { it.id to it.status }
        return copy(definitions = definitions.filterNot { it.isAdded }.map { it.copy(status = status[it.id] ?: it.status) } +
            previous.definitions.filter { it.isAdded }, addedPictures = previous.addedPictures,
            shownAddedEffects = previous.shownAddedEffects, shownAddedCreators = previous.shownAddedCreators, mergedPacks = previous.mergedPacks)
    }

    companion object {
        internal fun mergedKey(slug: String, category: String?) = "$slug|$category"

        val Categories = linkedMapOf("color" to "Color & Light", "drawing" to "Drawing & Edge", "blur" to "Blur", "distort" to "Distortion/Warp",
            "procedural" to "Procedural", "3d" to "3D", "move" to "Move/Transform", "repeat" to "Repeat", "key" to "Matte/Mask/Key",
            "opacity" to "Opacity/Visibility", "text" to "Text", "other" to "Other")

        private val baseLock = Any()
        @Volatile private var baseCache: Pair<String, EffectCatalog>? = null

        fun read(context: Context): EffectCatalog {
            val tag = currentLanguage(context).tag
            app.absentmotion.i18n.LanguagePacks.prepare(context, tag)
            val application = context.applicationContext
            // The shipped pack is immutable, so keep one parsed base catalog
            // and only append the dynamic custom/plugin/extension entries.
            // The parsed base is also cached on disk (keyed by app version, since
            // the shipped assets cannot change within a version), so cold starts
            // after the first do not re-parse thousands of bundled definitions.
            val openAssets: (String) -> InputStream = { app.absentmotion.i18n.LanguagePacks.open(application, tag, "effects/$it") }
            val base = synchronized(baseLock) {
                baseCache?.takeIf { it.first == tag }?.second ?: run {
                    val cacheFile = java.io.File(application.cacheDir, "effect-cache/base-${app.absentmotion.BuildConfig.VERSION_CODE}-$tag.bin")
                    val cached = (EffectCache.read(cacheFile) as? CachedCatalog)?.let { c ->
                        EffectCatalog(c.definitions, open = openAssets, newest = c.newest, categoryNames = c.categoryNames)
                    }
                    (cached ?: TrueEffectLibrary.append(application, parse(tag, openAssets)).also { parsed ->
                        if (parsed.message == null) {
                            EffectCache.writeAsync(cacheFile, CachedCatalog(ArrayList(parsed.definitions), HashSet(parsed.newest), HashMap(parsed.categoryNames)))
                        }
                    }).also { baseCache = tag to it }
                }
            }
            return base
                .let { if (it.message != null) it.copy(message = context.getString(R.string.effects_not_loaded)) else app.absentmotion.plugins.FfxPreset.append(context, app.absentmotion.plugins.PluginEffectImporter.append(context, AmEffectImporter.append(context, AexImporter.append(context, it)))) }
                .let { catalog -> app.absentmotion.extensions.ExtensionRuntime.effects().takeIf { it.isNotEmpty() }?.let { catalog.copy(definitions = catalog.definitions + it) } ?: catalog }
                // Bundled packs overlap (True pack carries core effect ids too):
                // keep one definition per id, then merge same-effect duplicates
                // (same name covered by a better definition) into the keeper.
                .let { catalog -> catalog.copy(definitions = declutterDefinitions(catalog.definitions.distinctBy { it.id })) }
                .withAdded(AddedEffectStore(context))
        }

        /** Core pack only (plus the user's added packs): published first so the editor opens at once. */
        internal fun readCore(context: Context): EffectCatalog {
            val tag = currentLanguage(context).tag
            app.absentmotion.i18n.LanguagePacks.prepare(context, tag)
            val application = context.applicationContext
            val openAssets: (String) -> InputStream = { app.absentmotion.i18n.LanguagePacks.open(application, tag, "effects/$it") }
            val cacheFile = java.io.File(application.cacheDir, "effect-cache/core-${app.absentmotion.BuildConfig.VERSION_CODE}-$tag.bin")
            val parsed = (EffectCache.read(cacheFile) as? CachedCatalog)?.let { c ->
                EffectCatalog(c.definitions, open = openAssets, newest = c.newest, categoryNames = c.categoryNames)
            } ?: parse(tag, openAssets).also { result ->
                if (result.message == null) {
                    EffectCache.writeAsync(cacheFile, CachedCatalog(ArrayList(result.definitions), HashSet(result.newest), HashMap(result.categoryNames)))
                }
            }
            return parsed
                .let { if (it.message != null) it.copy(message = context.getString(R.string.effects_not_loaded)) else it }
                .withAdded(AddedEffectStore(context))
        }

        fun parse(language: String = "en", open: (String) -> InputStream): EffectCatalog = runCatching {
            fun text(path: String) = open(path).bufferedReader().use { it.readText() }
            val keys = JSONArray(text("index.json"))
            val definitions = parallelEffectMap(List(keys.length()) { keys.getString(it) }) { key ->
                runCatching { EffectDefinition.parse(JSONObject(text("$key.json")), open) }.getOrNull()
            }.filterNotNull().distinctBy { it.id }
            val releases = runCatching { JSONArray(text("releases.json")).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())
            val catalog = EffectCatalog(definitions, open = open, newest = (definitions.mapNotNull { it.since } + definitions.flatMap { it.shortcuts }.mapNotNull { it.since }).let { since -> newestLine(releases + since, since) })
            if (language == "en") catalog else runCatching { catalog.translated(JSONObject(text("i18n/$language.json"))) }.getOrDefault(catalog)
        }.getOrElse { EffectCatalog(message = "The effects could not be loaded") }
    }
}

fun EffectCatalog.translated(json: JSONObject): EffectCatalog {
    val effects = json.optJSONObject("effects") ?: JSONObject()
    val names = json.optJSONObject("categories")
    return copy(
        categoryNames = names?.keys()?.asSequence()?.associateWith { names.getString(it) }.orEmpty(),
        definitions = definitions.map { d -> effects.optJSONObject(d.key)?.let(d::translated) ?: d },
    )
}

private fun EffectDefinition.translated(json: JSONObject): EffectDefinition {
    val params = json.optJSONObject("params") ?: JSONObject()
    val presetNames = json.optJSONObject("presets") ?: JSONObject()
    return copy(
        name = json.optString("name").ifBlank { name },
        description = json.optString("description").ifBlank { description },
        aliases = (json.optJSONArray("aliases")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty() + aliases + name).filter { it.isNotBlank() }.distinct(),
        params = this.params.map { p ->
            val t = params.optJSONObject(p.id) ?: return@map p
            val options = t.optJSONArray("options")?.let { a -> List(a.length()) { a.optString(it) } }
            p.copy(
                label = t.optString("label").ifBlank { p.label },
                options = if (options != null && options.size == p.options.size && options.none { it.isBlank() }) options else p.options,
            )
        },
        presets = presets.map { it.copy(name = presetNames.optString(it.slug).ifBlank { it.name }) },
        shortcuts = shortcuts.map { s ->
            json.optJSONObject("shortcuts")?.optJSONObject(s.key)?.let { t ->
                s.copy(name = t.optString("name").ifBlank { s.name }, description = t.optString("description").ifBlank { s.description })
            } ?: s
        },
    )
}

internal fun searchRank(query: String, name: String): Int {
    val q = query.trim().lowercase()
    val n = name.trim().lowercase()
    return when {
        q.isEmpty() -> 3
        n == q -> 0
        n.startsWith(q) -> 1
        n.split(' ', '-', '/', '(').any { it.startsWith(q) } -> 2
        else -> 3
    }
}

internal fun newestLine(versions: List<String>, within: List<String> = versions): Set<String> {
    fun line(version: String) = version.split('.').let { (it.getOrNull(0)?.toIntOrNull() ?: -1) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
    val top = within.map(::line).maxWithOrNull(compareBy({ it.first }, { it.second })) ?: return emptySet()
    return versions.filterTo(HashSet()) { line(it) == top }
}

/** Effect chips and folder tiles are at most ~100 dp; decode pack art near that. */
private const val DrawableDecodePx = 192

private fun sampleFor(longest: Int, target: Int): Int {
    var sample = 1
    while (longest / sample > target * 2) sample *= 2
    return sample
}
