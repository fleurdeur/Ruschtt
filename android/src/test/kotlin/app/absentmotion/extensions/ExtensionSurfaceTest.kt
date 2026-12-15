package app.absentmotion.extensions

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The extension surface must describe the whole app, not a handful of
 * privileged features: any project setting, effect, layer property or
 * timeline control should be expressible by a bundle manifest.
 */
class ExtensionSurfaceTest {
    private fun manifest(caps: List<String>, props: List<JSONObject> = emptyList(), category: String = "automation"): JSONObject {
        val json = JSONObject()
        json.put("schema", 1)
        json.put("id", "com.example.surface")
        json.put("name", "Surface")
        json.put("version", "1.0.0")
        json.put("author", "me")
        json.put("description", "d")
        json.put("category", category)
        json.put("capabilities", org.json.JSONArray(caps))
        json.put("properties", org.json.JSONArray(props.map { it as Object }))
        return json
    }

    private fun toggle(id: String): JSONObject =
        JSONObject().put("id", id).put("type", "toggle").put("default", true)

    private val broadCapabilities = listOf(
        "project.settings", "project.read", "project.write",
        "effects.parameters", "effects.stack", "effects.presets", "effects.browse",
        "timeline.read", "timeline.write", "timeline.markers", "timeline.tracks",
        "layers.read", "layers.write", "properties.read", "properties.write", "properties.animate",
        "settings.read", "settings.write", "palette.custom", "shortcuts.custom", "workspace.layout",
    )

    @Test fun acceptsBroadCapabilitySets() {
        val parsed = ExtensionManifest.parse(manifest(broadCapabilities))
        assertEquals(broadCapabilities.toSet(), parsed.capabilities.toSet())
    }

    @Test fun everyDocumentedCapabilityIsKnown() {
        for (cap in ExtensionManifest.KnownCapabilities) {
            val parsed = ExtensionManifest.parse(manifest(listOf(cap), category = "layout"))
            assertTrue(cap, parsed.capabilities.contains(cap))
        }
    }

    @Test fun rejectsUnknownCapability() {
        val error = runCatching { ExtensionManifest.parse(manifest(listOf("project.teleport"))) }.exceptionOrNull()
        assertNotNull("unknown capabilities must still be refused", error)
    }

    @Test fun allowsALargePropertyPanel() {
        val props = (1..48).map { toggle("setting.property" + it) }
        val parsed = ExtensionManifest.parse(manifest(listOf("settings.write"), props))
        assertEquals(48, parsed.properties.size)
    }

    @Test fun allowsASelectorWithManyChoices() {
        val options = org.json.JSONArray((1..40).map { "Option " + it })
        val values = org.json.JSONArray((1..40).map { "v" + it })
        val choice = JSONObject().put("id", "mode").put("type", "choice").put("options", options).put("values", values)
        val parsed = ExtensionManifest.parse(manifest(listOf("settings.write"), listOf(choice)))
        assertEquals(40, parsed.property("mode")!!.options.size)
    }
}