package app.absentmotion.social

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Server error carrying the worker's {"error":"<code>"} contract. */
class SchnittSocialException(val code: String) : IOException(code)

data class SchnittAsset(val id: String, val kind: String, val name: String, val bytes: Long) {
    val isMedia: Boolean get() = kind == "image" || kind == "video"
}

data class SchnittProfile(
    val id: String,
    val username: String,
    val name: String = "",
    val bio: String = "",
    val avatar: SchnittAsset? = null,
    val verification: String = "",
    val followers: Int = 0,
    val following: Int = 0,
    val posts: Int = 0,
    val followed: Boolean = false,
    val blocked: Boolean = false,
    val staff: Boolean = false,
    val badges: List<String> = emptyList(),
    val customBadge: SchnittAsset? = null,
)

data class SchnittPost(
    val id: String,
    val body: String,
    val createdAt: Long,
    val author: SchnittProfile?,
    val asset: SchnittAsset? = null,
    val media: SchnittAsset? = null,
    val likes: Int = 0,
    val comments: Int = 0,
    val views: Int = 0,
    val liked: Boolean = false,
    val category: String = "",
    val tags: List<String> = emptyList(),
    val status: String = "published",
    val pinned: Boolean = false,
)

data class SchnittComment(
    val id: String,
    val body: String,
    val createdAt: Long,
    val author: SchnittProfile?,
    val replyName: String? = null,
    val likes: Int = 0,
    val liked: Boolean = false,
)

data class SchnittNotice(val id: String, val postId: String, val kind: String, val name: String, val createdAt: Long, val unread: Boolean)

data class SchnittMe(
    val profile: SchnittProfile?,
    val canVerify: Boolean,
    val feedFilters: List<String>,
    val feed: List<SchnittPost>,
    val feedCursor: String?,
)

data class SchnittPendingPreset(
    val id: String,
    val title: String,
    val author: String,
    val type: String,
    val size: Long,
    val created: String,
)

data class SchnittReport(
    val id: String,
    val kind: String,
    val target: String,
    val reason: String,
    val details: String,
    val createdAt: Long,
)

data class SchnittAdminSummary(
    val users: Int = 0,
    val profiles: Int = 0,
    val posts: Int = 0,
    val reports: Int = 0,
    val pendingPresets: Int = 0,
    val pendingPosts: Int = 0,
)

/** One broadcast announcement (Aurea "aviso" shape, Ruschtt wording). */
data class SchnittAnnouncement(
    val id: String,
    val text: String,
    val level: String = "info",
    val link: String? = null,
    val popup: Boolean = false,
    /** Epoch millis when it was published; 0 for announcements stored
     *  before the timestamp existed (the UI then shows nothing). */
    val time: Long = 0,
)

object SchnittJson {
    fun asset(json: JSONObject?): SchnittAsset? {
        if (json == null || json.isNull("id")) return null
        val id = json.optString("id")
        if (id.isBlank()) return null
        return SchnittAsset(id, json.optString("kind"), json.optString("name"), json.optLong("bytes"))
    }

    fun profile(json: JSONObject?): SchnittProfile? {
        if (json == null || json.isNull("id")) return null
        val id = json.optString("id")
        if (id.isBlank()) return null
        return SchnittProfile(
            id = id,
            username = json.optString("username"),
            name = json.optString("name"),
            bio = json.optString("bio"),
            avatar = asset(json.optJSONObject("avatar"))
                ?: json.optString("avatar").takeIf { it.isNotBlank() && it != "null" }?.let { SchnittAsset(it, "avatar", "", 0) },
            verification = json.optString("verification"),
            followers = json.optInt("followers"),
            following = json.optInt("following"),
            posts = json.optInt("posts"),
            followed = json.optBoolean("followed"),
            blocked = json.optBoolean("blocked"),
            staff = json.optBoolean("staff"),
            badges = json.optJSONArray("badges")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty(),
            customBadge = asset(json.optJSONObject("customBadge")),
        )
    }

    fun post(json: JSONObject): SchnittPost = SchnittPost(
        id = json.optString("id"),
        body = json.optString("body"),
        createdAt = json.optLong("createdAt"),
        author = profile(json.optJSONObject("author")),
        asset = asset(json.optJSONObject("asset")),
        media = asset(json.optJSONObject("media")),
        likes = json.optInt("likes"),
        comments = json.optInt("comments"),
        views = json.optInt("views"),
        liked = json.optBoolean("liked"),
        category = json.optString("category"),
        tags = json.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty(),
        status = json.optString("status").takeIf { it == "pending" } ?: "published",
        pinned = json.optBoolean("pinned"),
    )

    fun comment(json: JSONObject): SchnittComment = SchnittComment(
        id = json.optString("id"),
        body = json.optString("body"),
        createdAt = json.optLong("createdAt"),
        author = profile(json.optJSONObject("author")),
        replyName = json.optString("replyName").takeIf { it.isNotBlank() && it != "null" },
        likes = json.optInt("likes"),
        liked = json.optBoolean("liked"),
    )

    fun notice(json: JSONObject): SchnittNotice = SchnittNotice(
        id = json.optString("id"),
        postId = json.optString("post"),
        kind = json.optString("kind"),
        name = json.optString("name"),
        createdAt = json.optLong("createdAt"),
        unread = json.optBoolean("unread"),
    )

    fun posts(root: JSONObject): Pair<List<SchnittPost>, String?> {
        val items = root.optJSONArray("items") ?: JSONArray()
        val list = (0 until items.length()).mapNotNull { items.optJSONObject(it)?.let(::post) }
        val cursor = root.optString("cursor").takeIf { it.isNotBlank() && it != "null" }
        return list to cursor
    }

    fun announcements(root: JSONObject): List<SchnittAnnouncement> {
        val array = root.optJSONArray("avisos") ?: root.optJSONArray("announcements") ?: JSONArray()
        val single = root.optJSONObject("aviso") ?: root.optJSONObject("announcement")
        val all = mutableListOf<JSONObject>()
        for (i in 0 until array.length()) array.optJSONObject(i)?.let(all::add)
        single?.let(all::add)
        return all.take(3).mapNotNull { item ->
            val id = item.optString("id").ifBlank { return@mapNotNull null }
            val translations = item.optJSONObject("traducoes") ?: item.optJSONObject("translations")
            val locale = Locale.getDefault().toLanguageTag()
            val text = translations?.optString(locale)?.takeIf { it.isNotBlank() }
                ?: translations?.optString(Locale.getDefault().language)?.takeIf { it.isNotBlank() }
                ?: item.optString("texto").ifBlank { item.optString("text") }
            if (text.isBlank()) return@mapNotNull null
            SchnittAnnouncement(
                id = id,
                text = text,
                level = item.optString("nivel").ifBlank { item.optString("level", "info") },
                link = item.optString("link").takeIf { it.startsWith("https://") || it.startsWith("http://") },
                popup = item.optBoolean("popup"),
                time = item.optLong("time", 0L).takeIf { it > 0 }
                    ?: item.optLong("createdAt", 0L).takeIf { it > 0 }
                    ?: (item.optLong("timestamp", 0L) * 1000L).takeIf { it > 0 }
                    ?: 0L,
            )
        }
    }
}

/**
 * Hand-rolled REST client for the Ruschtt community worker — same shape as
 * the app's other HttpURLConnection clients: 15s connect / 60s read, JSON
 * capped at 1 MiB, raw octet-stream uploads, manual media redirects only
 * to the worker host itself or a public R2 bucket.
 */
class SchnittCommunityApi(private val token: String = "") {

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun request(method: String, url: String, jsonBody: JSONObject? = null, bearer: String = token): JSONObject {
        var lastError: IOException? = null
        repeat(2) { attempt ->
            try {
                return requestOnce(method, url, jsonBody, bearer)
            } catch (e: SchnittSocialException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) Thread.sleep(400)
            }
        }
        throw lastError ?: SchnittSocialException("community_unavailable")
    }

    private fun requestOnce(method: String, url: String, jsonBody: JSONObject? = null, bearer: String = token): JSONObject {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Ruschtt")
            // Anonymous view de-duplication id (ignored when signed in).
            SchnittSession.viewerId.takeIf { it.isNotBlank() }?.let { setRequestProperty("X-Viewer-Id", it) }
            if (bearer.isNotBlank()) setRequestProperty("Authorization", "Bearer $bearer")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (jsonBody != null) connection.outputStream.use { it.write(jsonBody.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.readBytesCapped(SchnittServices.JSON_MAX_BYTES)?.toString(Charsets.UTF_8) ?: ""
            if (status !in 200..299) {
                val code = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw SchnittSocialException(code?.takeIf { it.isNotBlank() } ?: "community_unavailable")
            }
            if (text.isBlank()) return JSONObject()
            return runCatching { JSONObject(text) }.getOrElse { throw SchnittSocialException("invalid_response") }
        } catch (e: IOException) {
            throw e
        } catch (e: SchnittSocialException) {
            // Typed server errors (unauthorized, rate_limited, ...) must reach
            // the UI intact — masking them as "unavailable" hid real causes.
            throw e
        } catch (e: Exception) {
            throw SchnittSocialException("community_unavailable")
        } finally {
            connection.disconnect()
        }
    }

    /** Raw upload: POST with the file as the body (no multipart), like Aurea. */
    private fun upload(url: String, file: File, contentType: String): SchnittAsset {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 120_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", contentType)
            setRequestProperty("User-Agent", "Ruschtt")
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            setFixedLengthStreamingMode(file.length())
        }
        try {
            file.inputStream().use { input -> connection.outputStream.use { input.copyTo(it) } }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.readBytesCapped(SchnittServices.JSON_MAX_BYTES)?.toString(Charsets.UTF_8) ?: ""
            if (status !in 200..299) {
                val code = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw SchnittSocialException(code?.takeIf { it.isNotBlank() } ?: "community_unavailable")
            }
            val asset = SchnittJson.asset(JSONObject(text))
            return asset ?: throw SchnittSocialException("invalid_response")
        } finally {
            connection.disconnect()
        }
    }

    fun me(includeFeed: Boolean = false): SchnittMe {
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/me${if (includeFeed) "?includeFeed=1" else ""}")
        val filters = root.optJSONArray("feedFilters")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val feedRoot = root.optJSONObject("feed")
        val (feed, cursor) = feedRoot?.let(SchnittJson::posts) ?: (emptyList<SchnittPost>() to null)
        return SchnittMe(
            profile = SchnittJson.profile(root.optJSONObject("profile")),
            canVerify = root.optBoolean("canVerify"),
            feedFilters = filters,
            feed = feed,
            feedCursor = cursor,
        )
    }

    fun saveProfile(username: String, name: String, bio: String, avatarAssetId: String?): SchnittProfile {
        val body = JSONObject()
            .put("username", username).put("name", name).put("bio", bio)
        // Omit the field entirely when no new avatar was picked — sending
        // null here used to clear the existing avatar on every save.
        if (avatarAssetId != null) body.put("avatar", avatarAssetId)
        val root = request("PUT", "${SchnittServices.COMMUNITY_API}/me", body)
        return SchnittJson.profile(root.optJSONObject("profile")) ?: throw SchnittSocialException("invalid_response")
    }

    fun feed(tab: String, sort: String, category: String, userId: String?, cursor: String?, tag: String? = null): Pair<List<SchnittPost>, String?> {
        val query = mutableListOf<String>()
        if (tab == "following") query += "following=1"
        if (sort != "newest") query += "sort=${encode(sort)}"
        if (category.isNotBlank()) query += "category=${encode(category)}"
        if (!tag.isNullOrBlank()) query += "tag=${encode(tag.trim().removePrefix("#").lowercase())}"
        if (!userId.isNullOrBlank()) query += "user=${encode(userId)}"
        if (!cursor.isNullOrBlank()) query += "cursor=${encode(cursor)}"
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/posts${query.joinToString("&", "?").takeIf { it != "?" } ?: ""}")
        return SchnittJson.posts(root)
    }

    fun post(id: String): SchnittPost = SchnittJson.post(request("GET", "${SchnittServices.COMMUNITY_API}/posts/$id"))

    fun createPost(body: String, mediaId: String?, assetId: String?, category: String, tags: List<String> = emptyList()): SchnittPost {
        val json = JSONObject().put("body", body)
        if (!mediaId.isNullOrBlank()) json.put("media", mediaId)
        if (!assetId.isNullOrBlank()) json.put("asset", assetId)
        if (category.isNotBlank()) json.put("category", category)
        val cleanTags = tags.map { it.trim().removePrefix("#").lowercase() }.filter { it.isNotBlank() }.distinct().take(8)
        if (cleanTags.isNotEmpty()) json.put("tags", JSONArray(cleanTags))
        return SchnittJson.post(request("POST", "${SchnittServices.COMMUNITY_API}/posts", json))
    }

    fun deletePost(id: String) { request("DELETE", "${SchnittServices.COMMUNITY_API}/posts/$id") }

    fun likePost(id: String, liked: Boolean) {
        request(if (liked) "DELETE" else "PUT", "${SchnittServices.COMMUNITY_API}/posts/$id/like")
    }

    fun comments(postId: String, cursor: String? = null): Pair<List<SchnittComment>, String?> {
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/posts/$postId/comments${cursor?.let { "?cursor=${encode(it)}" } ?: ""}")
        val items = root.optJSONArray("items") ?: JSONArray()
        val list = (0 until items.length()).mapNotNull { items.optJSONObject(it)?.let(SchnittJson::comment) }
        return list to root.optString("cursor").takeIf { it.isNotBlank() && it != "null" }
    }

    fun addComment(postId: String, body: String, replyTo: String?): String {
        val json = JSONObject().put("body", body)
        if (!replyTo.isNullOrBlank()) json.put("replyTo", replyTo)
        return request("POST", "${SchnittServices.COMMUNITY_API}/posts/$postId/comments", json).optString("id")
    }

    fun deleteComment(id: String) { request("DELETE", "${SchnittServices.COMMUNITY_API}/comments/$id") }

    fun likeComment(id: String, liked: Boolean) {
        request(if (liked) "DELETE" else "PUT", "${SchnittServices.COMMUNITY_API}/comments/$id/like")
    }

    fun profile(id: String): SchnittProfile =
        SchnittJson.profile(request("GET", "${SchnittServices.COMMUNITY_API}/profiles/$id"))
            ?: throw SchnittSocialException("not_found")

    fun searchProfiles(query: String): List<SchnittProfile> {
        val root = runCatching {
            request("GET", "${SchnittServices.COMMUNITY_API}/profiles?q=${encode(query.trim().removePrefix("@"))}")
        }.getOrElse { e ->
            // A missing route/profile must read as "no results", never a server error.
            if ((e as? SchnittSocialException)?.code == "not_found") JSONObject() else throw e
        }
        val items = root.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { SchnittJson.profile(items.optJSONObject(it)) }
    }

    fun profileList(profileId: String, kind: String, cursor: String? = null): Pair<List<SchnittProfile>, String?> {
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/profiles/$profileId/$kind${cursor?.let { "?cursor=${encode(it)}" } ?: ""}")
        val items = root.optJSONArray("items") ?: JSONArray()
        val list = (0 until items.length()).mapNotNull { SchnittJson.profile(items.optJSONObject(it)) }
        return list to root.optString("cursor").takeIf { it.isNotBlank() && it != "null" }
    }

    fun follow(profileId: String, followed: Boolean): SchnittProfile {
        val root = request(if (followed) "DELETE" else "PUT", "${SchnittServices.COMMUNITY_API}/profiles/$profileId/follow")
        return SchnittJson.profile(root.optJSONObject("profile")) ?: throw SchnittSocialException("invalid_response")
    }

    fun block(profileId: String, blocked: Boolean) {
        request(if (blocked) "DELETE" else "PUT", "${SchnittServices.COMMUNITY_API}/profiles/$profileId/block")
    }

    fun setVerification(profileId: String, badge: String) {
        request("PUT", "${SchnittServices.COMMUNITY_API}/profiles/$profileId/verification", JSONObject().put("verification", badge))
    }

    fun report(kind: String, id: String, reason: String, details: String = "") {
        val json = JSONObject().put("kind", kind).put("id", id).put("reason", reason)
        if (details.isNotBlank()) json.put("details", details.take(500))
        request("POST", "${SchnittServices.COMMUNITY_API}/reports", json)
    }

    fun notifications(cursor: String? = null): Triple<List<SchnittNotice>, String?, Int> {
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/notifications${cursor?.let { "?cursor=${encode(it)}" } ?: ""}")
        val items = root.optJSONArray("items") ?: JSONArray()
        val list = (0 until items.length()).mapNotNull { items.optJSONObject(it)?.let(SchnittJson::notice) }
        val next = root.optString("cursor").takeIf { it.isNotBlank() && it != "null" }
        return Triple(list, next, root.optInt("unread"))
    }

    fun unreadSummary(): Int =
        request("GET", "${SchnittServices.COMMUNITY_API}/notifications?summary=1").optInt("unread")

    fun markNotificationsRead(through: Long) {
        request("PUT", "${SchnittServices.COMMUNITY_API}/notifications/read", JSONObject().put("through", through))
    }

    // ------------------------------------------------------------- staff admin

    fun publishAviso(avisos: List<JSONObject>) {
        request("POST", "${SchnittServices.COMMUNITY_API}/admin/aviso", JSONObject().put("avisos", JSONArray(avisos)))
    }

    fun pendingPresets(): List<SchnittPendingPreset> {
        val root = request("GET", "${SchnittServices.WORKER}/api/admin/pending")
        val items = root.optJSONArray("entries") ?: JSONArray()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.map { item ->
            SchnittPendingPreset(
                id = item.optString("id"),
                title = item.optString("title"),
                author = item.optString("author"),
                type = item.optString("type"),
                size = item.optLong("size"),
                created = item.optString("created"),
            )
        }
    }

    fun approvePreset(id: String) {
        request("POST", "${SchnittServices.WORKER}/api/admin/approve", JSONObject().put("id", id))
    }

    fun rejectPreset(id: String) {
        request("POST", "${SchnittServices.WORKER}/api/admin/reject", JSONObject().put("id", id))
    }

    fun pendingPosts(): List<SchnittPost> {
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/admin/posts?status=pending")
        return SchnittJson.posts(root).first
    }

    fun approvePost(id: String) {
        request("PUT", "${SchnittServices.COMMUNITY_API}/admin/posts/$id/approve", JSONObject())
    }

    fun editPost(id: String, body: String, tags: List<String>) {
        request("PUT", "${SchnittServices.COMMUNITY_API}/posts/$id", JSONObject().put("body", body).put("tags", JSONArray(tags)))
    }

    fun setPostPinned(id: String, pinned: Boolean) {
        request("PUT", "${SchnittServices.COMMUNITY_API}/admin/posts/$id/pin", JSONObject().put("pinned", pinned))
    }

    fun adminSearchProfiles(query: String): List<SchnittProfile> {
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/admin/profiles?q=${encode(query)}")
        val items = root.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { SchnittJson.profile(it) }
    }

    fun setProfileBadges(profileId: String, badges: List<String>, customBadge: String?): SchnittProfile? {
        val body = JSONObject()
            .put("profileId", profileId)
            .put("badges", JSONArray(badges))
            .put("customBadge", customBadge ?: JSONObject.NULL)
        val root = request("PUT", "${SchnittServices.COMMUNITY_API}/admin/badges", body)
        return SchnittJson.profile(root.optJSONObject("profile"))
    }

    fun adminOverview(): Pair<List<SchnittReport>, SchnittAdminSummary> {
        val root = request("GET", "${SchnittServices.COMMUNITY_API}/admin/reports")
        val items = root.optJSONArray("items") ?: JSONArray()
        val reports = (0 until items.length()).mapNotNull { items.optJSONObject(it) }.map { item ->
            SchnittReport(
                id = item.optString("id"),
                kind = item.optString("kind"),
                target = item.optString("target"),
                reason = item.optString("reason"),
                details = item.optString("details"),
                createdAt = item.optLong("createdAt"),
            )
        }
        val summary = root.optJSONObject("summary")
        return reports to SchnittAdminSummary(
            users = summary?.optInt("users") ?: 0,
            profiles = summary?.optInt("profiles") ?: 0,
            posts = summary?.optInt("posts") ?: 0,
            reports = summary?.optInt("reports") ?: reports.size,
            pendingPresets = summary?.optInt("pendingPresets") ?: 0,
            pendingPosts = summary?.optInt("pendingPosts") ?: 0,
        )
    }

    fun uploadMedia(file: File, kind: String): SchnittAsset {
        val mime = when (kind) {
            "image" -> if (file.name.lowercase().endsWith(".png")) "image/png" else "image/jpeg"
            else -> "video/mp4"
        }
        return upload("${SchnittServices.COMMUNITY_API}/media?kind=$kind&name=${encode(file.name)}", file, mime)
    }

    fun uploadAsset(file: File, kind: String): SchnittAsset =
        upload("${SchnittServices.COMMUNITY_API}/assets?kind=${encode(kind)}&name=${encode(file.name)}", file, "application/octet-stream")

    fun deleteMedia(id: String) { request("DELETE", "${SchnittServices.COMMUNITY_API}/media/$id") }

    fun mediaUrl(id: String): String = "${SchnittServices.COMMUNITY_API}/media/$id"
    fun assetUrl(id: String): String = "${SchnittServices.COMMUNITY_API}/assets/$id"

    /** Downloads a file asset to [dest] with a hard size cap per kind. */
    fun downloadAsset(assetId: String, dest: File, maxBytes: Long): Long {
        val connection = (URL(assetUrl(assetId)).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 120_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "Ruschtt")
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            if (connection.responseCode !in 200..299) throw SchnittSocialException("not_found")
            var total = 0L
            connection.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) throw SchnittSocialException("file_too_large")
                        out.write(buffer, 0, read)
                    }
                }
            }
            return total
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Follows the worker's media redirect only to allowlisted hosts:
     * the worker itself, or a public R2 bucket (*.r2.dev).
     */
    fun openMedia(id: String): ByteArray {
        var url = mediaUrl(id)
        var hops = 0
        while (hops++ < 3) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 120_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Ruschtt")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location") ?: throw SchnittSocialException("not_found")
                    val target = URI(url).resolve(location)
                    val host = target.host?.lowercase(Locale.ROOT) ?: ""
                    val port = target.port
                    if (!target.scheme.equals("https", true) || target.userInfo != null || (port != -1 && port != 443) ||
                        !(host == SchnittServices.HOST || host.endsWith(".r2.dev"))
                    ) throw SchnittSocialException("invalid_response")
                    url = target.toString()
                    continue
                }
                if (status !in 200..299) throw SchnittSocialException("not_found")
                val length = connection.contentLengthLong
                if (length > SchnittServices.VIDEO_MAX_BYTES) throw SchnittSocialException("file_too_large")
                return connection.inputStream.use { it.readBytesCapped(SchnittServices.VIDEO_MAX_BYTES) }
            } finally {
                connection.disconnect()
            }
        }
        throw SchnittSocialException("invalid_response")
    }

    /** Streams a media file (following the allowlisted redirect) to [dest]. */
    fun downloadMediaToFile(id: String, dest: File, maxBytes: Long = SchnittServices.VIDEO_MAX_BYTES): Long {
        var url = mediaUrl(id)
        var hops = 0
        while (hops++ < 3) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 180_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Ruschtt")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location") ?: throw SchnittSocialException("not_found")
                    val target = URI(url).resolve(location)
                    val host = target.host?.lowercase(Locale.ROOT) ?: ""
                    if (!target.scheme.equals("https", true) || target.userInfo != null || (target.port != -1 && target.port != 443) ||
                        !(host == SchnittServices.HOST || host.endsWith(".r2.dev"))
                    ) throw SchnittSocialException("invalid_response")
                    url = target.toString()
                    continue
                }
                if (status !in 200..299) throw SchnittSocialException("not_found")
                var total = 0L
                connection.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > maxBytes) throw SchnittSocialException("file_too_large")
                            out.write(buffer, 0, read)
                        }
                    }
                }
                return total
            } finally {
                connection.disconnect()
            }
        }
        throw SchnittSocialException("invalid_response")
    }

    companion object {
        fun announcements(): List<SchnittAnnouncement> {
            val connection = (URL(SchnittServices.AVISO_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Ruschtt")
            }
            try {
                if (connection.responseCode !in 200..299) return emptyList()
                val text = connection.inputStream.use { it.readBytesCapped(64 * 1024) }.toString(Charsets.UTF_8)
                return SchnittJson.announcements(JSONObject(text))
            } catch (e: Exception) {
                return emptyList()
            } finally {
                connection.disconnect()
            }
        }
    }
}

/** Account endpoints (auth routes) — signup/login/Google exchange/session. */
object SchnittAuthApi {
    private fun call(path: String, body: JSONObject, bearer: String = ""): JSONObject {
        // Account calls must survive a flaky mobile connection: retry
        // network failures (timeouts, drops) with backoff before giving up.
        var lastError: IOException? = null
        repeat(3) { attempt ->
            try {
                return callOnce(path, body, bearer)
            } catch (e: SchnittSocialException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < 2) Thread.sleep(if (attempt == 0) 600 else 1400)
            }
        }
        throw lastError ?: SchnittSocialException("community_unavailable")
    }

    private fun callOnce(path: String, body: JSONObject, bearer: String = ""): JSONObject {
        val connection = (URL("${SchnittServices.AUTH_API}/$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 25_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Ruschtt")
            if (bearer.isNotBlank()) setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.readBytesCapped(64 * 1024)?.toString(Charsets.UTF_8) ?: ""
            if (status !in 200..299) {
                val code = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw SchnittSocialException(code?.takeIf { it.isNotBlank() } ?: "community_unavailable")
            }
            return runCatching { JSONObject(text) }.getOrElse { throw SchnittSocialException("invalid_response") }
        } finally {
            connection.disconnect()
        }
    }

    private fun sessionCall(path: String, bearer: String): JSONObject {
        // A single dropped packet shouldn't log the user out: one retry.
        var lastError: IOException? = null
        repeat(2) { attempt ->
            try {
                return sessionCallOnce(path, bearer)
            } catch (e: SchnittSocialException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) Thread.sleep(600)
            }
        }
        throw lastError ?: SchnittSocialException("community_unavailable")
    }

    private fun sessionCallOnce(path: String, bearer: String): JSONObject {
        // GET form for /session
        val connection = (URL("${SchnittServices.AUTH_API}/$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 25_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Ruschtt")
            if (bearer.isNotBlank()) setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw SchnittSocialException("unauthorized")
            val text = connection.inputStream.use { it.readBytesCapped(64 * 1024) }.toString(Charsets.UTF_8)
            return runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        } finally {
            connection.disconnect()
        }
    }

    fun signup(email: String, password: String): Pair<String, String> {
        val root = call("signup", JSONObject().put("email", email.trim()).put("password", password))
        return root.optString("token") to root.optString("email", email.trim())
    }

    fun login(email: String, password: String): Pair<String, String> {
        val root = call("login", JSONObject().put("email", email.trim()).put("password", password))
        return root.optString("token") to root.optString("email", email.trim())
    }

    /** Exchanges a Google ID token (Credential Manager) for a worker session. */
    fun firebase(idToken: String): Pair<String, String> {
        val root = call("firebase", JSONObject().put("idToken", idToken))
        return root.optString("token") to root.optString("email")
    }

    fun sessionValid(token: String): Boolean = runCatching { sessionCall("session", token).optBoolean("ok") }.getOrDefault(false)

    fun logout(token: String) { runCatching { call("logout", JSONObject(), token) } }

    fun deleteAccount(token: String) { call("delete", JSONObject().put("confirm", true), token) }

    fun requestPasswordReset(email: String): Boolean =
        call("password/reset", JSONObject().put("email", email.trim())).optBoolean("sent")

    fun confirmPasswordReset(email: String, code: String, password: String) {
        call("password/confirm", JSONObject().put("email", email.trim()).put("code", code).put("password", password))
    }
}

internal fun java.io.InputStream.readBytesCapped(max: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > max) throw SchnittSocialException("invalid_response")
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
