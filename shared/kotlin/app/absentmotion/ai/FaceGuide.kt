package app.absentmotion.ai

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.absentmotion.library.openableUri
import app.absentmotion.media.openGrabber
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.platform.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Whether a detected face is a real photo face or a drawn/anime face. The
 *  landmark mesh only ever reports Real; drawn faces come from the eye-pair
 *  reference below, which scores tall eyes and a hair mass before believing. */
internal enum class FaceKind { Real, Anime, Unknown }

/**
 * Proportion references the guides are scored and derived from. Sources are
 * collected in docs/FACE_HAIR_REFERENCES.md: MediaPipe Face Landmarker
 * (478-landmark mesh; irises 468/473, forehead 10, chin 152, cheeks 234/454),
 * classic anthropometric thirds (hairline/brow/nose/chin), and anime
 * proportion conventions (lower eye line, tall eyes, larger hair mass).
 */
internal object FaceReferences {
    data class Profile(
        val foreheadTimesSpacing: Float,
        val chinTimesSpacing: Float,
        val hairWidthTimesSpacing: Float,
        val hairTipFaceHeights: Float,
    )

    /** Adult real face: interpupillary ≈ 0.43 × face width, eye line ≈ 50%
     *  of hairline→chin height. */
    val RealEyeSpacingRatio = 0.43f
    val RealEyeLevel = 0.50f

    /** Shoujo-like: very tall eyes, eye line lower, huge hair. */
    val AnimeTall = Profile(1.9f, 2.4f, 4.8f, 1.3f)

    /** Standard anime portrait. */
    val AnimeStandard = Profile(1.7f, 2.9f, 4.4f, 1.15f)

    /** Chibi/round: short chin, biggest hair mass relative to face. */
    val AnimeRound = Profile(1.5f, 2.0f, 5.2f, 0.9f)

    fun anime(tallRatio: Float): Profile = when {
        tallRatio >= 1.6f -> AnimeTall
        tallRatio >= 1.25f -> AnimeStandard
        else -> AnimeRound
    }
}

/**
 * A face found in one frame, with the eye distance as a stable scale reference.
 * Carries hair/neck references derived from the face box so Hair Flow, Eye
 * Blink and the part splitter all aim at the same head instead of guessing
 * fixed proportions of the frame.
 */
internal data class FaceGuide(
    val centreX: Float,
    val centreY: Float,
    val eyeSpacing: Float,
    val foreheadY: Float = (centreY - eyeSpacing * 2.1f).coerceIn(0f, 1f),
    val chinY: Float = (centreY + eyeSpacing * 4.7f).coerceIn(0f, 1f),
    val faceLeft: Float = (centreX - eyeSpacing * 1.4f).coerceIn(0f, 1f),
    val faceRight: Float = (centreX + eyeSpacing * 1.4f).coerceIn(0f, 1f),
    val kind: FaceKind = FaceKind.Unknown,
    val confidence: Float = 0f,
    val hairRootX: Float = centreX,
    val hairRootY: Float = foreheadY,
    val hairTipX: Float = centreX,
    val hairTipY: Float = (chinY + (chinY - foreheadY) * 0.9f).coerceIn(0f, 1f),
    val hairWidth: Float = ((faceRight - faceLeft) * 1.35f).coerceIn(0.02f, 1f),
) {
    val faceWidth: Float get() = (faceRight - faceLeft).coerceAtLeast(0.001f)
    val faceHeight: Float get() = (chinY - foreheadY).coerceAtLeast(0.001f)
    val neckY: Float get() = (chinY + faceHeight * 0.18f).coerceIn(0f, 1f)
    val shoulderY: Float get() = (chinY + faceHeight * 0.75f).coerceIn(0f, 1f)

    /** Hair Flow guide: root on the crown, tip past the chin, width of the hair mass. */
    fun hairRoot() = hairRootX to hairRootY
    fun hairTip() = hairTipX to hairTipY

    fun withHair(rootX: Float, rootY: Float, tipX: Float, tipY: Float, width: Float) = copy(
        hairRootX = rootX.coerceIn(0f, 1f), hairRootY = rootY.coerceIn(0f, 1f),
        hairTipX = tipX.coerceIn(0f, 1f), hairTipY = tipY.coerceIn(0f, 1f),
        hairWidth = width.coerceIn(0.01f, 1f),
    )
}

/** Fills an Eye Blink / Hair Flow effect instance from this guide. Params that
 *  are not guide-shaped (manual blink amount, speed, curl…) keep their
 *  defaults, so auto-placing never fights the user's own tuning. */
internal fun FaceGuide.applyToEffect(effect: XmlNode): XmlNode {
    val values = linkedMapOf<String, String>()
    when (effect["id"]?.removePrefix("absent.")) {
        "eyeblink" -> {
            val anime = kind == FaceKind.Anime
            values["center"] = formatFloats(floatArrayOf(centreX, centreY))
            values["spacing"] = formatFloats(floatArrayOf(eyeSpacing))
            values["width"] = formatFloats(floatArrayOf((eyeSpacing * if (anime) 0.85f else 0.58f).coerceIn(0.01f, 0.8f)))
            values["height"] = formatFloats(floatArrayOf((eyeSpacing * if (anime) 0.8f else 0.3f).coerceIn(0.005f, 0.5f)))
        }
        "hairflow" -> {
            values["root"] = formatFloats(floatArrayOf(hairRootX, hairRootY))
            values["tip"] = formatFloats(floatArrayOf(hairTipX, hairTipY))
            values["width"] = formatFloats(floatArrayOf(hairWidth.coerceIn(0.01f, 1f)))
        }
        else -> return effect
    }
    return effect.copy(children = effect.children.map { child ->
        if (child.name == "property" && child["name"] in values) {
            val value = values[child["name"]]!!
            if (child.children.isEmpty()) child.with("value", value)
            else child.copy(children = child.children.map { if (it.name == "kf") it.with("v", value) else it })
        } else child
    })
}

/** Real-skin test in YCbCr space (photo skin tone ellipse). */
internal fun isRealSkin(argb: Int): Boolean {
    val r = (argb shr 16 and 0xFF).toFloat()
    val g = (argb shr 8 and 0xFF).toFloat()
    val b = (argb and 0xFF).toFloat()
    val y = 0.299f * r + 0.587f * g + 0.114f * b
    if (y < 60f || y > 250f) return false
    val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
    val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b
    return cb in 82f..142f && cr in 128f..188f && r > b + 8f
}

/** Anime skin is drawn pale and flat: bright, low chroma, warm. Real photos
 *  rarely pass this, drawn faces almost always do. */
internal fun isAnimeSkin(argb: Int): Boolean {
    val r = argb shr 16 and 0xFF
    val g = argb shr 8 and 0xFF
    val b = argb and 0xFF
    val lo = minOf(r, g, b)
    val hi = maxOf(r, g, b)
    return lo >= 140 && hi - lo <= 72 && r >= b && g >= b - 6
}

/** Skin under the detected face kind: anime guides accept both models (drawn
 *  skin can still sit in the photo ellipse), real guides stay strict so
 *  clothing never leaks into Face/Neck/Hands. */
internal fun isSkin(argb: Int, kind: FaceKind?): Boolean = when (kind) {
    FaceKind.Real -> isRealSkin(argb)
    FaceKind.Anime -> isAnimeSkin(argb) || isRealSkin(argb)
    else -> isRealSkin(argb) || isAnimeSkin(argb)
}

internal object FaceGuides {
    /**
     * Tries the requested frame first, then neighbours: a blink, a turned
     * head or motion blur in one frame used to lose the guide (and fall back
     * to frame-centre guesses). The most confident reference wins.
     */
    suspend fun detect(context: Context, uri: String, timeMs: Int): FaceGuide? = withContext(Dispatchers.IO) {
        val grabber = runCatching { openGrabber(context, Uri.parse(openableUri(uri))) }.getOrNull() ?: return@withContext null
        try {
            val times = listOf(timeMs, max(0, timeMs - 800), timeMs + 800).distinct()
            var best: FaceGuide? = null
            for (time in times) {
                val frame = grabber.scaledFrame(time.toLong() * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 640, 640) ?: continue
                val evenWidth = frame.width and 1.inv()
                val evenHeight = frame.height and 1.inv()
                val square = if (evenWidth != frame.width || evenHeight != frame.height) {
                    Bitmap.createBitmap(frame, 0, 0, evenWidth, evenHeight).also { frame.recycle() }
                } else frame
                val guide = detectFrame(context, square)
                square.recycle()
                if (guide != null && (best == null || guide.confidence > best.confidence)) best = guide
                if (best != null && best.kind == FaceKind.Real && best.confidence >= 0.85f) break
            }
            best
        } catch (_: Exception) {
            null
        } finally {
            grabber.release()
        }
    }

    /** Reference-face detection on an already-decoded upright bitmap. */
    fun detectBitmap(context: Context, bitmap: Bitmap): FaceGuide? = runCatching { detectFrame(context, bitmap) }.getOrNull()

    private fun detectFrame(context: Context, bitmap: Bitmap): FaceGuide? =
        FaceLandmarks.detect(context, bitmap) ?: animeEyes(bitmap)

    /**
     * Fallback for anime and cartoon faces the landmark mesh cannot read.
     * Finds the two darkest compact blobs that sit symmetrically in the upper
     * part of the frame and reads them as the eyes, then demands drawn-face
     * evidence before believing them: tall eye blobs and/or a hair mass above
     * the eye line. A photo the mesh missed stays guide-less instead of
     * getting an anime guide pointed at random dark spots.
     */
    private fun animeEyes(rgb: Bitmap): FaceGuide? {
        val w = min(rgb.width, 160)
        val h = min(rgb.height, 160)
        if (w < 40 || h < 40) return null
        val small = Bitmap.createScaledBitmap(rgb, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== rgb) small.recycle()
        return animeEyesPixels(pixels, w, h)
    }

    /** Pixel-array core of the eye-pair reference (real + drawn faces). */
    internal fun animeEyesPixels(pixels: IntArray, w: Int, h: Int): FaceGuide? {
        if (w < 40 || h < 40 || pixels.size < w * h) return null
        val luma = FloatArray(w * h) { i ->
            val c = pixels[i]
            (0.299f * (c shr 16 and 0xFF) + 0.587f * (c shr 8 and 0xFF) + 0.114f * (c and 0xFF))
        }
        // Search the upper-middle area where an eye line lives in a portrait.
        val x0 = (w * 0.18f).toInt(); val x1 = (w * 0.82f).toInt()
        val y0 = (h * 0.06f).toInt(); val y1 = (h * 0.58f).toInt()
        val region = luma.filterIndexed { i, _ -> i / w in y0 until y1 && i % w in x0 until x1 }
        if (region.size < 200) return null
        val sorted = region.sorted()
        val dark = (sorted[sorted.size / 10] + sorted[sorted.size / 4]) / 2f
        if (dark >= sorted[sorted.size * 3 / 4]) return null
        val mask = BooleanArray(w * h) { i -> luma[i] <= dark && i / w in y0 until y1 && i % w in x0 until x1 }
        val blobs = blobs(luma, mask, w, h)
        val candidates = blobs.filter { it.area in 6..(w * h / 60) && it.mean < dark }
        val best = bestPair(candidates, w, h) ?: return null
        val (a, b) = best
        val spacingPx = abs(a.cx - b.cx)
        val spacing = spacingPx / w
        val lineY = ((a.cy + b.cy) / 2f) / h
        val midX = ((a.cx + b.cx) / 2f) / w
        // Face evidence. Drawn faces: tall eye ovals and/or a hair mass above
        // the eye line. Real faces the mesh missed: small round eyes over a
        // solid real-skin band below the eye line (photo skin test fraction).
        val tall = max(a.bh, b.bh) > max(a.bw, b.bw) * 1.25f
        val big = max(a.area, b.area) > w * h / 500
        val hair = hairMass(pixels, luma, w, h, midX * w, ((a.cy + b.cy) / 2f), spacingPx)
        val eyeYPx = (a.cy + b.cy) / 2f
        val skinReal = skinFraction(pixels, w, h, midX * w, eyeYPx, spacingPx, real = true)
        // Kind: tall drawn eyes win Anime; otherwise a solid real-skin band
        // under the eye line means a photo face (hair mass alone proves
        // nothing — real heads have hair too).
        val realEvidence = skinReal > 0.35f && !tall
        val drawnEvidence = tall || big || hair.first >= 0.3f
        if (!drawnEvidence && !realEvidence) return null
        val confidence = (0.35f + (if (tall) 0.25f else 0f) + (if (big) 0.1f else 0f) + hair.first * 0.3f + if (realEvidence) 0.2f else 0f).coerceIn(0.3f, 0.95f)
        if (realEvidence) {
            // Photo proportions from FaceGuide defaults (eye line mid-face).
            val foreheadY = (lineY - spacing * 2.1f).coerceIn(0f, 1f)
            val chinY = (lineY + spacing * 4.7f).coerceIn(0f, 1f)
            val faceH = (chinY - foreheadY).coerceAtLeast(spacing)
            return FaceGuide(
                centreX = midX, centreY = lineY, eyeSpacing = spacing,
                foreheadY = foreheadY, chinY = chinY,
                faceLeft = (midX - spacing * 1.4f).coerceIn(0f, 1f),
                faceRight = (midX + spacing * 1.4f).coerceIn(0f, 1f),
                kind = FaceKind.Real, confidence = confidence,
                hairRootX = midX, hairRootY = foreheadY,
                hairTipX = midX, hairTipY = (chinY + faceH * 0.9f).coerceIn(0f, 1f),
                hairWidth = (spacing * 3.8f).coerceIn(0.05f, 1f),
            )
        }
        // Anime proportions from FaceReferences: pick the profile by eye
        // tallness (shoujo tall eyes / standard / chibi-round), then derive
        // forehead, chin and hair from that profile instead of one fixed guess.
        val tallRatio = max(a.bh, b.bh) / max(max(a.bw, b.bw), 1f)
        val profile = FaceReferences.anime(tallRatio)
        val foreheadY = (lineY - spacing * profile.foreheadTimesSpacing).coerceIn(0f, 1f)
        val chinY = (lineY + spacing * profile.chinTimesSpacing).coerceIn(0f, 1f)
        val faceH = (chinY - foreheadY).coerceAtLeast(spacing)
        return FaceGuide(
            centreX = midX, centreY = lineY, eyeSpacing = spacing,
            foreheadY = foreheadY, chinY = chinY,
            faceLeft = (midX - spacing * 1.55f).coerceIn(0f, 1f),
            faceRight = (midX + spacing * 1.55f).coerceIn(0f, 1f),
            kind = FaceKind.Anime, confidence = confidence,
            hairRootX = midX, hairRootY = (foreheadY - faceH * 0.18f).coerceIn(0f, 1f),
            hairTipX = midX, hairTipY = (chinY + faceH * profile.hairTipFaceHeights).coerceIn(0f, 1f),
            hairWidth = (spacing * if (hair.second > 0f) hair.second else profile.hairWidthTimesSpacing).coerceIn(0.05f, 1f),
        )
    }

    /** Fraction of skin-coloured pixels in the band just below the eye line. */
    private fun skinFraction(pixels: IntArray, w: Int, h: Int, cx: Float, eyeY: Float, spacingPx: Float, real: Boolean): Float {
        val top = (eyeY + spacingPx * 0.3f).toInt().coerceIn(0, h - 1)
        val bottom = (eyeY + spacingPx * 1.2f).toInt().coerceIn(top + 1, h)
        val x0 = (cx - spacingPx).toInt().coerceAtLeast(0)
        val x1 = (cx + spacingPx).toInt().coerceAtMost(w - 1)
        var skin = 0; var total = 0
        for (y in top until bottom) for (x in x0..x1) {
            total++
            val c = pixels[y * w + x]
            if (if (real) isRealSkin(c) else isAnimeSkin(c)) skin++
        }
        return if (total == 0) 0f else skin.toFloat() / total
    }

    /** Fraction of the band above the eyes that is hair (darker or more
     *  saturated than the skin band below the eyes), plus the hair band width
     *  as a multiple of eye spacing for the Hair Flow reference. */
    private fun hairMass(pixels: IntArray, luma: FloatArray, w: Int, h: Int, cx: Float, eyeY: Float, spacingPx: Float): Pair<Float, Float> {
        val skinTop = (eyeY + spacingPx * 0.35f).toInt().coerceIn(0, h - 1)
        val skinBottom = (eyeY + spacingPx * 1.1f).toInt().coerceIn(skinTop + 1, h)
        var skinSum = 0f; var skinCount = 0
        for (y in skinTop until skinBottom) for (x in max(0, (cx - spacingPx).toInt())..min(w - 1, (cx + spacingPx).toInt())) {
            skinSum += luma[y * w + x]; skinCount++
        }
        if (skinCount == 0) return 0f to 0f
        val skinLuma = skinSum / skinCount
        val top = (eyeY - spacingPx * 1.7f).toInt().coerceAtLeast(0)
        val bottom = (eyeY - spacingPx * 0.55f).toInt().coerceAtLeast(top + 1)
        var hair = 0; var total = 0; var left = w; var right = -1
        for (y in top until bottom) {
            for (x in max(0, (cx - spacingPx * 2.4f).toInt())..min(w - 1, (cx + spacingPx * 2.4f).toInt())) {
                total++
                val c = pixels[y * w + x]
                val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
                val saturation = (maxOf(r, g, b) - minOf(r, g, b))
                if (luma[y * w + x] < skinLuma * 0.85f || saturation > 70) {
                    hair++
                    if (x < left) left = x
                    if (x > right) right = x
                }
            }
        }
        if (total == 0) return 0f to 0f
        val widthTimes = if (right > left) (right - left).toFloat() / spacingPx.coerceAtLeast(1f) else 0f
        return (hair.toFloat() / total) to widthTimes
    }

    private class Blob(val cx: Float, val cy: Float, val area: Int, val mean: Float, val bw: Float, val bh: Float)

    /** Flood-fills the dark mask into blobs with centroid, bbox and mean luma. */
    private fun blobs(luma: FloatArray, mask: BooleanArray, w: Int, h: Int): List<Blob> {
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<Blob>()
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var top = 0
            stack[top++] = start
            seen[start] = true
            var sumX = 0; var sumY = 0; var area = 0; var sum = 0f
            var minX = w; var maxX = -1; var minY = h; var maxY = -1
            while (top > 0) {
                val at = stack[--top]
                val x = at % w; val y = at / w
                sumX += x; sumY += y; area++; sum += luma[at]
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x > 0 && mask[at - 1] && !seen[at - 1]) { seen[at - 1] = true; stack[top++] = at - 1 }
                if (x < w - 1 && mask[at + 1] && !seen[at + 1]) { seen[at + 1] = true; stack[top++] = at + 1 }
                if (y > 0 && mask[at - w] && !seen[at - w]) { seen[at - w] = true; stack[top++] = at - w }
                if (y < h - 1 && mask[at + w] && !seen[at + w]) { seen[at + w] = true; stack[top++] = at + w }
            }
            out += Blob(
                sumX / area.toFloat(), sumY / area.toFloat(), area, sum / area,
                (maxX - minX + 1).toFloat(), (maxY - minY + 1).toFloat(),
            )
        }
        return out
    }

    /** Picks the eye-looking pair: dark, similar height, symmetric about the centre. */
    private fun bestPair(candidates: List<Blob>, w: Int, h: Int): Pair<Blob, Blob>? {
        var best: Pair<Blob, Blob>? = null
        var bestScore = 0f
        for (i in candidates.indices) {
            val a = candidates[i]
            for (j in i + 1 until candidates.size) {
                val b = candidates[j]
                if (min(a.cx, b.cx) >= max(a.cx, b.cx)) continue
                val dx = abs(a.cx - b.cx)
                val dy = abs(a.cy - b.cy)
                if (dx < w * 0.08f || dx > w * 0.5f) continue
                if (dy > h * 0.18f) continue
                val mid = (a.cx + b.cx) / 2f
                if (abs(mid - w / 2f) > w * 0.22f) continue
                val size = max(a.area, b.area).toFloat() / min(a.area, b.area).toFloat()
                if (size > 3f) continue
                // Tall drawn eyes score above round dark spots of the same place.
                val tallBonus = if (max(a.bh, b.bh) > max(a.bw, b.bw) * 1.25f) 0.4f else 0f
                val score = (1f - dy / (h * 0.18f)) + (1f - abs(mid - w / 2f) / (w * 0.22f)) + 1f - min(a.mean, b.mean) / 255f + tallBonus
                if (score > bestScore) { bestScore = score; best = a to b }
            }
        }
        return best
    }
}

internal fun faceGuideOrNull(context: Context, bitmap: Bitmap): FaceGuide? = FaceGuides.detectBitmap(context, bitmap)
