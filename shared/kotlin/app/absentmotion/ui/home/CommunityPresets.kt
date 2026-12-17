package app.absentmotion.ui.home

import app.absentmotion.library.bundleScene
import app.absentmotion.model.Scene
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class CommunityPreset(
    val id: String,
    val title: String,
    val author: String,
    val type: String,
    val url: String,
    val status: String = "approved",
    /** AbsentMotion ships presets as .absproj bundles (a zipped project), not plain XML. */
    val bundle: Boolean = false,
)

internal object CommunityPresets {
    // The presets shelf reads AbsentMotion's community catalogue and keeps
    // Ruschtt's own archive as a second source, so nothing that was there
    // before disappears.
    private const val ROOT = "https://raw.githubusercontent.com/Comett1225/AbsentMotion-Community/main/"
    private const val INDEX = ROOT + "index.json"
    private const val ARCHIVE_ROOT = "https://raw.githubusercontent.com/fleurdeur/Ruschtt/main/docs/community/data/"
    private const val ARCHIVE = ARCHIVE_ROOT + "index.json"
    private val absolute = Regex("https?://.+")

    suspend fun load(): List<CommunityPreset> = withContext(Dispatchers.IO) {
        val absent = runCatching { parse(fetch(INDEX) ?: "[]", ROOT) }.getOrDefault(emptyList())
        val archive = runCatching { parse(fetch(ARCHIVE) ?: "[]", ARCHIVE_ROOT) }.getOrDefault(emptyList())
        (absent + archive)
            .filter { it.status == "approved" }
            .distinctBy { it.title.lowercase() + "|" + it.author.lowercase() }
    }

    private fun parse(text: String, base: String): List<CommunityPreset> {
        runCatching { JSONArray(text) }.getOrNull()?.let { return parseOld(it, base) }
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        return parseNew(root)
    }

    private fun parseOld(array: JSONArray, base: String): List<CommunityPreset> = (0 until array.length()).mapNotNull { i ->
        val item = array.optJSONObject(i) ?: return@mapNotNull null
        val url = item.optString("url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        CommunityPreset(
            id = item.optString("id").ifBlank { url },
            title = item.optString("title").ifBlank { "Community preset" },
            author = item.optString("author").ifBlank { "Ruschtt community" },
            type = item.optString("type", "preset").lowercase(),
            url = when {
                absolute.matches(url) -> url
                // Names carry spaces and unicode ("?? effects - ...xml"); a raw
                // space in the URL makes the download fail, so encode segment by
                // segment exactly like CommunitySource.asset does.
                else -> base + url.removePrefix("/").split('/').joinToString("/") {
                    URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                }
            },
            status = item.optString("status", "approved").lowercase(),
            bundle = url.endsWith(".absproj", true),
        )
    }

    /** AbsentMotion's index is {"format": "absentmotion-community", "items": [...]}. */
    private fun parseNew(root: JSONObject): List<CommunityPreset> {
        val items = root.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i) ?: return@mapNotNull null
            val file = item.optString("file").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val kind = item.optString("kind", "preset").lowercase()
            val bundle = kind == "bundle" || file.endsWith(".absproj", true)
            CommunityPreset(
                id = item.optString("sha256").ifBlank { file },
                title = item.optString("title").ifBlank { item.optString("name").ifBlank { "Community preset" } },
                author = item.optString("creator").ifBlank { "AbsentMotion community" },
                type = if (bundle) "xml" else kind,
                url = ROOT + file.trimStart('/').split('/').joinToString("/") {
                    URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                },
                bundle = bundle,
            )
        }
    }

    suspend fun scene(context: android.content.Context, item: CommunityPreset): Scene? = withContext(Dispatchers.IO) {
        runCatching {
            if (item.bundle) {
                bundleScene(download(context, item.url), context.cacheDir)
            } else {
                fetch(item.url)?.let { text -> Scene.parse(text.removePrefix("\uFEFF")) }
            }
        }.getOrNull()
    }

    /** Downloads a bundle into the cache, keeping a completed file for later openings. */
    private fun download(context: android.content.Context, url: String): File {
        val folder = File(context.cacheDir, "shelf").apply { mkdirs() }
        val target = File(folder, Integer.toHexString(url.hashCode()) + "-" + url.substringAfterLast('/').take(48))
        if (target.isFile && target.length() > 0) return target
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "Ruschtt")
            instanceFollowRedirects = true
        }
        val part = File(folder, target.name + ".part")
        try {
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            connection.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        check(total <= (64 shl 20)) { "Community bundle is too large" }
                        out.write(buffer, 0, read)
                    }
                }
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
        } finally {
            connection.disconnect()
            if (part.isFile) part.delete()
        }
        return target
    }

    private fun fetch(url: String): String? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 25_000
            setRequestProperty("User-Agent", "Ruschtt")
            instanceFollowRedirects = true
        }
        return try {
            if (connection.responseCode !in 200..299) null
            else connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (total < (4 shl 20)) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    out.write(buffer, 0, read)
                }
                out.toByteArray().toString(Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }
}
