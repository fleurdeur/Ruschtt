package app.absentmotion.library

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.replaceMedia
import app.absentmotion.model.withLegacyExifOrientation
import app.absentmotion.media.exifTag

object MediaRelink {
    fun opens(context: Context, uri: String) =
        runCatching { context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.use { true } }.getOrNull() == true

    fun find(context: Context, media: MediaDeclaration): String? {
        if (media.filename.isEmpty() || media.size <= 0) return null
        val collection = when {
            media.type.startsWith("video") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            media.type.startsWith("image") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            media.type.startsWith("audio") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> return null
        }
        return runCatching {
            context.contentResolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.SIZE} = ?",
                arrayOf(media.filename, media.size.toString()), null,
            )?.use { c -> pick(media, generateSequence { if (c.moveToNext()) c.getLong(0) else null }) }
                ?.let { android.content.ContentUris.withAppendedId(collection, it).toString() }
        }.getOrNull()
    }

    internal fun pick(media: MediaDeclaration, candidates: Sequence<Long>): Long? =
        if (media.filename.isEmpty() || media.size <= 0) null else candidates.take(2).toList().singleOrNull()

    private fun opensFast(context: Context, uri: String): Boolean {
        // Project-local files only need a stat, not a content-resolver open.
        val parsed = runCatching { Uri.parse(uri) }.getOrNull()
        val scheme = parsed?.scheme
        if (scheme == null || scheme == "file") {
            val path = parsed?.path ?: uri
            if (path.isNotEmpty()) return runCatching { java.io.File(path).exists() }.getOrDefault(false)
        }
        return opens(context, uri)
    }

    fun relink(context: Context, scene: Scene): Scene {
        val decls = scene.media
        if (decls.isEmpty()) return scene
        // Resolving each declaration opens a descriptor (and reads EXIF for images);
        // do those checks in parallel, then apply the results in the original order.
        fun resolve(m: MediaDeclaration): Pair<String?, Int> {
            val uri = if (opensFast(context, m.uri)) m.uri else find(context, m)
            val tag = if (uri != null && m.type.startsWith("image/") && m.orientation == 0) {
                exifTag(context.contentResolver, Uri.parse(uri))
            } else 0
            return uri to tag
        }
        val resolved = if (decls.size < 2) decls.map(::resolve) else {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(8, decls.size))
            try {
                decls.map { m -> pool.submit<Pair<String?, Int>> { resolve(m) } }.map { it.get() }
            } finally {
                pool.shutdown()
            }
        }
        return decls.zip(resolved).fold(scene) { s, (m, r) ->
            val (uri, tag) = r
            if (uri == null) s else {
                val linked = if (uri == m.uri && !s.isMissing(uri)) s else s.replaceMedia(m.uri, MediaDeclaration(m.node.with("uri", uri).with("missing", null)))
                if (m.type.startsWith("image/") && m.orientation == 0) linked.withLegacyExifOrientation(uri, tag) else linked
            }
        }
    }
}
