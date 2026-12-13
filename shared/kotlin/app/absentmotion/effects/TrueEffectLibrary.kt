package app.absentmotion.effects

import app.absentmotion.platform.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Additional Alight-compatible shader effects that are not part of the core
 * bundled pack. They live in a separate asset folder so the core pack keeps
 * its strict schema, help pages and translations.
 */
internal object TrueEffectLibrary {
    fun append(context: Context, catalog: EffectCatalog): EffectCatalog = runCatching {
        val assets = context.assets
        val keys = JSONArray(assets.open("true-effects/index.json").bufferedReader().use { it.readText() })
        val extra = parallelEffectMap(List(keys.length()) { keys.getString(it) }) { key ->
            runCatching {
                val json = JSONObject(assets.open("true-effects/$key.json").bufferedReader().use { it.readText() })
                // The True pack still uses the retired category names; map them onto
                // the current ones so its effects pass the strict catalog schema.
                when (json.optString("category")) {
                    "stylize" -> json.put("category", "drawing")
                    "noise" -> json.put("category", "procedural")
                    "beat" -> json.put("category", "move")
                }
                EffectDefinition.parse(json).copy(alsoIn = listOf("external"))
            }.getOrNull()
        }.filterNotNull()
        // The True pack re-uses core effect ids (tile, magnifybackground, ...):
        // the core/native definition wins, so append only new ids.
        val known = catalog.definitions.mapTo(HashSet()) { it.id }
        val fresh = extra.filter { known.add(it.id) }
        if (fresh.isEmpty()) catalog else catalog.copy(definitions = catalog.definitions + fresh)
    }.getOrDefault(catalog)
}
