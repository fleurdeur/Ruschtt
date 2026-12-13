package app.absentmotion.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.StringRes
import app.absentmotion.R
import app.absentmotion.editor.grouped
import app.absentmotion.i18n.AppText
import app.absentmotion.media.decodePicture
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/** Body-part labels a photo can be split into. The original layer is never
 *  touched: parts land above it in their own group, so undo/hide still work
 *  exactly like before this feature existed. */
internal enum class PartKind(@StringRes val title: Int) {
    Topwear(R.string.part_topwear),
    Body(R.string.part_body),
    Neck(R.string.part_neck),
    Hands(R.string.part_hands),
    Face(R.string.part_face),
    Accessories(R.string.part_accessories),
    Hair(R.string.part_hair),
}

/**
 * Splits a picture layer into per-part transparent PNGs: the standard cutout
 * matte supplies the person silhouette, the face guide (real landmarks or the
 * anime reference) subdivides it into hair/face/neck, and kind-aware skin
 * tests separate hands and clothing below the chin.
 */
internal object PartSplit {
    suspend fun run(context: Context, uri: String, original: MediaDeclaration?, limit: Int, progress: AiProgress): List<Pair<PartKind, AiMedia>> {
        var bitmap: Bitmap? = null
        val files = ArrayList<File>()
        try {
            progress(0f, AppText.get(R.string.ai_loading_model))
            val turn = original?.orientation ?: 0
            val stored = decode(context, Uri.parse(uri), limit.coerceAtLeast(1))
            bitmap = stored
            val picture = stored.turned(turn).also { if (it !== stored) { bitmap = it; stored.recycle() } }
            progress(0.25f, AppText.get(R.string.ai_removing_background))
            val w = picture.width
            val h = picture.height
            val pixels = IntArray(w * h)
            picture.getPixels(pixels, 0, w, 0, 0, w, h)
            val alpha = BackgroundRemoval.withFrameMatte(context) { matte -> matte(pixels, w, h) }
            check(alpha.size == w * h) { AppText.get(R.string.ai_mask_unexpected_size) }
            progress(0.5f, AppText.get(R.string.part_splitting))
            val guide = FaceGuides.detectBitmap(context, picture)
            val classified = classifyParts(pixels, w, h, alpha, guide)
            val counts = IntArray(PartKind.entries.size)
            for (code in classified) if (code >= 0) counts[code.toInt()]++
            val minPixels = (w * h / 1000).coerceAtLeast(16)
            val results = ArrayList<Pair<PartKind, AiMedia>>()
            for (kind in PartKind.entries) {
                if (counts[kind.ordinal] < minPixels) continue
                coroutineContext.ensureActive()
                progress(0.5f + 0.45f * results.size / PartKind.entries.size, AppText.get(R.string.part_saving, AppText.get(kind.title)))
                val partAlpha = partAlpha(classified, alpha, kind, w)
                val file = aiFile(context, "png")
                files += file
                val copy = picture.copy(Bitmap.Config.ARGB_8888, true)
                try {
                    copy.setHasAlpha(true)
                    copy.isPremultiplied = false
                    val row = IntArray(w)
                    for (y in 0 until h) {
                        copy.getPixels(row, 0, w, 0, y, w, 1)
                        for (x in 0 until w) {
                            row[x] = (row[x] and 0x00FFFFFF) or ((partAlpha[y * w + x].toInt() and 0xFF) shl 24)
                        }
                        copy.setPixels(row, 0, w, 0, y, w, 1)
                    }
                    file.outputStream().use { check(copy.compress(Bitmap.CompressFormat.PNG, 100, it)) { AppText.get(R.string.ai_cannot_save_image) } }
                } finally {
                    copy.recycle()
                }
                results += kind to aiMedia(context, file, "image/png", mapOf(
                    "width" to "$w", "height" to "$h", "orientation" to "${original?.orientation ?: 0}",
                ))
            }
            check(results.isNotEmpty()) { AppText.get(R.string.part_none_found) }
            progress(0.99f, AppText.get(R.string.ai_saving_transparent))
            return results
        } catch (e: Exception) {
            files.forEach { it.delete() }
            throw e
        } finally {
            bitmap?.recycle()
        }
    }

    private fun decode(context: Context, uri: Uri, limit: Int): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { AppText.get(R.string.ai_cannot_read_image) }
        val decoded = checkNotNull(decodePicture(resolver, uri, matteLimit(bounds.outWidth, bounds.outHeight, limit), keepOutOfMemory = true)) { AppText.get(R.string.ai_cannot_decode_image) }
        if (decoded.isMutable && decoded.config == Bitmap.Config.ARGB_8888) return decoded
        return try { checkNotNull(decoded.copy(Bitmap.Config.ARGB_8888, true)) { AppText.get(R.string.ai_cannot_decode_image) } } finally { decoded.recycle() }
    }
}

/**
 * Fits a head guide from the person silhouette alone: widest upper row =
 * head width, the first width minimum below it = the neck dip. Used when
 * the face mesh / anime reference found nothing, so classification still
 * follows the actual head shape instead of fixed frame bands.
 */
internal fun silhouetteGuide(alpha: ByteArray, width: Int, height: Int): FaceGuide? {
    if (width <= 0 || height <= 0 || alpha.size < width * height) return null
    val rows = IntArray(height) { y ->
        var count = 0
        for (x in 0 until width) if ((alpha[y * width + x].toInt() and 0xFF) >= 24) count++
        count
    }
    val top = rows.indexOfFirst { it > 0 }
    if (top < 0) return null
    var bottom = top
    for (y in height - 1 downTo top) if (rows[y] > 0) { bottom = y; break }
    val span = bottom - top + 1
    if (span < height / 8) return null
    // Widest row in the upper 45% is the head; the dip after it is the neck.
    val headSearchEnd = top + (span * 0.45f).toInt().coerceAtLeast(1)
    var widestRow = top
    for (y in top until minOf(headSearchEnd, height)) if (rows[y] > rows[widestRow]) widestRow = y
    var neckRow = bottom
    var dip = Int.MAX_VALUE
    for (y in widestRow until minOf(top + (span * 0.7f).toInt(), height - 1)) {
        if (rows[y] in 1 until dip) { dip = rows[y]; neckRow = y }
    }
    if (neckRow <= widestRow) neckRow = minOf(bottom, widestRow + span / 4)
    fun rowCentre(y: Int): Float {
        var lo = width; var hi = -1; var sum = 0L; var n = 0
        for (x in 0 until width) {
            if ((alpha[y * width + x].toInt() and 0xFF) < 24) continue
            if (x < lo) lo = x
            if (x > hi) hi = x
            sum += x; n++
        }
        return if (n == 0) 0.5f else (sum.toFloat() / n) / width
    }
    val centreX = rowCentre(widestRow)
    val headH = (neckRow - top).coerceAtLeast(1)
    val foreheadY = (top + headH * 0.12f) / height
    val chinY = neckRow.toFloat() / height
    val faceWidthPx = rows[widestRow].toFloat()
    val faceLeft = ((centreX * width - faceWidthPx / 2) / width).coerceIn(0f, 1f)
    val faceRight = ((centreX * width + faceWidthPx / 2) / width).coerceIn(0f, 1f)
    val eyeY = (top + headH * 0.52f) / height
    return FaceGuide(
        centreX = centreX, centreY = eyeY, eyeSpacing = (faceRight - faceLeft) * FaceReferences.RealEyeSpacingRatio,
        foreheadY = foreheadY, chinY = chinY, faceLeft = faceLeft, faceRight = faceRight,
        kind = FaceKind.Unknown, confidence = 0.35f,
        hairRootX = centreX, hairRootY = top.toFloat() / height,
        hairTipX = centreX, hairTipY = chinY,
        hairWidth = (faceRight - faceLeft) * 1.2f,
    )
}

/** Neck centre from the matte itself: foreground centroid just below the chin. */
internal fun neckCentreX(alpha: ByteArray, width: Int, height: Int, guide: FaceGuide): Float {
    val y0 = (guide.chinY * height).toInt().coerceIn(0, height - 1)
    val y1 = (guide.chinY * height + guide.faceHeight * height * 0.35f).toInt().coerceIn(y0 + 1, height)
    var sum = 0L; var n = 0L
    for (y in y0 until y1) for (x in 0 until width) {
        if ((alpha[y * width + x].toInt() and 0xFF) >= 24) { sum += x; n++ }
    }
    return if (n == 0L) guide.centreX else (sum.toFloat() / n) / width
}

/** Per-pixel part code (-1 = background/outside the person matte). Elliptical
 *  head/face regions (from the guide, or the silhouette fit) do the head
 *  split; below the chin, skin at the sides is hands/arms, skin in the
 *  middle is body/neck, everything else is clothing — including gloves. */
internal fun classifyParts(pixels: IntArray, width: Int, height: Int, alpha: ByteArray, guide: FaceGuide?): ByteArray {
    val out = ByteArray(width * height) { -1 }
    if (width <= 0 || height <= 0 || pixels.size < width * height || alpha.size < width * height) return out
    val effective = guide ?: silhouetteGuide(alpha, width, height)
    if (effective == null) {
        for (y in 0 until height) {
            val fy = (y + 0.5f) / height
            for (x in 0 until width) {
                val i = y * width + x
                if ((alpha[i].toInt() and 0xFF) < 24) continue
                val skin = isSkin(pixels[i], null)
                out[i] = partAt((x + 0.5f) / width, fy, skin, null).ordinal.toByte()
            }
        }
        return out
    }
    val neckCx = neckCentreX(alpha, width, height, effective)
    for (y in 0 until height) {
        val fy = (y + 0.5f) / height
        for (x in 0 until width) {
            val i = y * width + x
            if ((alpha[i].toInt() and 0xFF) < 24) continue
            val fx = (x + 0.5f) / width
            val skin = isSkin(pixels[i], effective.kind)
            out[i] = partAt(fx, fy, skin, effective, neckCx).ordinal.toByte()
        }
    }
    return smoothParts(out, width, height)
}

/** One majority pass so part borders follow the silhouette, not pixel noise. */
internal fun smoothParts(codes: ByteArray, width: Int, height: Int): ByteArray {
    if (width <= 0 || height <= 0 || codes.size < width * height) return codes
    val out = codes.copyOf()
    val counts = IntArray(PartKind.entries.size + 1)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val i = y * width + x
            if (codes[i].toInt() < 0) continue
            java.util.Arrays.fill(counts, 0)
            var fg = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, width - 1)
                val yy = (y + dy).coerceIn(0, height - 1)
                val c = codes[yy * width + xx].toInt()
                if (c >= 0) { counts[c]++; fg++ }
            }
            if (fg < 5) continue
            var best = codes[i].toInt()
            for (c in counts.indices) if (counts[c] > counts[best]) best = c
            out[i] = best.toByte()
        }
    }
    return out
}

internal fun partAt(fx: Float, fy: Float, skin: Boolean, guide: FaceGuide?, neckCx: Float? = null): PartKind {
    if (guide == null) {
        return when {
            skin -> PartKind.Body
            fy < 0.3f -> PartKind.Hair
            else -> PartKind.Topwear
        }
    }
    val cx = guide.centreX
    val dx = abs(fx - cx)
    val hairHalf = guide.hairWidth * 0.62f
    val faceHalf = guide.faceWidth / 2f
    // Elliptical regions (not boxes): face ellipse over forehead..chin,
    // head ellipse scaled 1.45x wide and shifted up for the hair mass.
    val faceCy = (guide.foreheadY + guide.chinY) / 2f
    val faceRy = guide.faceHeight / 2f
    val inEllipse = { ecx: Float, ecy: Float, rx: Float, ry: Float ->
        val ex = (fx - ecx) / rx.coerceAtLeast(0.001f)
        val ey = (fy - ecy) / ry.coerceAtLeast(0.001f)
        ex * ex + ey * ey <= 1f
    }
    val insideFace = inEllipse(cx, faceCy, faceHalf.coerceAtLeast(0.01f), faceRy.coerceAtLeast(0.01f))
    val insideHead = inEllipse(cx, faceCy - guide.faceHeight * 0.12f, (faceHalf * 1.45f).coerceAtLeast(0.01f), (faceRy * 1.35f).coerceAtLeast(0.01f))
    // Above the forehead: hair mass (hats included — they move with the hair).
    if (fy < guide.foreheadY) {
        return if (insideHead || dx <= hairHalf || fy < guide.foreheadY - guide.faceHeight * 0.35f) PartKind.Hair else PartKind.Accessories
    }
    if (insideFace) {
        // Glasses/earrings on real faces only: anime eyes and mouth are dark
        // features that belong to the Face part, never Accessories.
        if (guide.kind == FaceKind.Real && !skin) {
            val onEyeLine = abs(fy - guide.centreY) < guide.faceHeight * 0.14f
            val atSide = dx > faceHalf * 0.72f && fy > guide.centreY + guide.faceHeight * 0.25f
            if (onEyeLine || atSide) return PartKind.Accessories
        }
        return PartKind.Face
    }
    // Sides of the head between forehead and chin: hair inside the head
    // ellipse but outside the face; skin there is ears/cheeks boundary -> Face
    // when close to the face ellipse, else Body.
    if (fy < guide.chinY) {
        return when {
            !skin && insideHead -> PartKind.Hair
            skin && dx <= faceHalf * 1.25f -> PartKind.Face
            else -> PartKind.Body
        }
    }
    // Below the chin, neck centred on the matte's own neck centroid.
    val neckCentre = neckCx ?: cx
    val neckDx = abs(fx - neckCentre)
    val neckHalf = guide.faceWidth * 0.30f
    if (skin) {
        return when {
            neckDx <= neckHalf && fy < guide.chinY + guide.faceHeight * 1.05f -> PartKind.Neck
            dx > guide.faceWidth * 0.55f -> PartKind.Hands
            else -> PartKind.Body
        }
    }
    // Gloves/handwear: non-skin far below the shoulders at the sides.
    if (dx > guide.faceWidth * 0.8f && fy > guide.chinY + guide.faceHeight * 0.5f) return PartKind.Hands
    return PartKind.Topwear
}

/** Matte for one part: person alpha inside the part, one 3x3 feather pass so
 *  part edges do not show a hard binary seam against the layer below. */
internal fun partAlpha(classified: ByteArray, alpha: ByteArray, kind: PartKind, width: Int): ByteArray {
    val bits = ByteArray(alpha.size) { i -> if (classified[i].toInt() == kind.ordinal) alpha[i] else 0 }
    if (width <= 0) return bits
    val height = if (width > 0) bits.size / width else 0
    val out = ByteArray(bits.size)
    for (y in 0 until height) {
        for (x in 0 until width) {
            var sum = 0
            for (dy in -1..1) {
                val yy = (y + dy).coerceIn(0, height - 1)
                for (dx in -1..1) {
                    val xx = (x + dx).coerceIn(0, width - 1)
                    sum += bits[yy * width + xx].toInt() and 0xFF
                }
            }
            out[y * width + x] = (sum / 9).toByte()
        }
    }
    return out
}

internal fun partAlpha(classified: ByteArray, alpha: ByteArray, kind: PartKind): ByteArray =
    partAlpha(classified, alpha, kind, 0)

/** Adds part layers above [original] (which stays untouched underneath) and
 *  groups them with it, so the split can be hidden/moved like any group. */
internal fun Scene.withPartsSplit(original: Layer, parts: List<Pair<PartKind, AiMedia>>, groupId: Long): Scene {
    check(layer(original.id) != null && parts.isNotEmpty())
    val kept = original.node.children.filter { it.name != "effect" }
    val removed = setOf("fillVideo", "matteFrame", "matteEdge", "parent", "clippingMask", "pathLayer")
    var scene = this
    var below = original.id
    val ids = linkedSetOf(original.id)
    for ((kind, media) in parts) {
        val attrs = LinkedHashMap<String, String>()
        for ((key, value) in original.node.attrs) {
            if (key !in removed) attrs[key] = value
        }
        val label = "${original.label.ifEmpty { AppText.get(R.string.model_layer_image) }} · ${AppText.get(kind.title)}"
        attrs["id"] = "${Layer.newId()}"
        attrs["label"] = label
        attrs["fillImage"] = media.declaration.uri
        val node = XmlNode(original.node.name, attrs, kept)
        scene = scene.withMedia(media.declaration).addAbove(Layer(node), below)
        below = Layer(node).id
        ids += below
    }
    return scene.grouped(ids, null, groupId, AppText.get(R.string.part_group_name, original.label.ifEmpty { AppText.get(R.string.model_layer_image) }))
}

internal fun partFiles(parts: List<Pair<PartKind, AiMedia>>) = parts.forEach { it.second.file.delete() }
