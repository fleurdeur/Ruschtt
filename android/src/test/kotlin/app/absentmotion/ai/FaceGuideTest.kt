package app.absentmotion.ai

import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceGuideTest {
    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun floats(value: String?): List<Float> =
        checkNotNull(value).trim().trim('[', ']').split(',').map { it.trim().toFloat() }

    private val real = FaceGuide(
        centreX = 0.5f, centreY = 0.42f, eyeSpacing = 0.2f,
        foreheadY = 0.18f, chinY = 0.66f, faceLeft = 0.28f, faceRight = 0.72f,
        kind = FaceKind.Real, confidence = 0.9f,
    )

    @Test fun realGuideDerivesHairAndNeckReferences() {
        assertEquals(0.44f, real.faceWidth, 0.001f)
        assertEquals(0.48f, real.faceHeight, 0.001f)
        assertEquals(0.18f, real.hairRootY, 0.001f)
        assertTrue(real.hairTipY > real.chinY)
        assertTrue(real.hairWidth > real.faceWidth)
        assertTrue(real.neckY in real.chinY..real.shoulderY)
        assertEquals(FaceKind.Real, real.kind)
    }

    @Test fun eyeBlinkInstanceGetsGuideCentreAndSpacing() {
        val effect = XmlNode("effect", mapOf("id" to "absent.eyeblink"), listOf(
            XmlNode("property", mapOf("name" to "center", "type" to "point", "value" to "[0.5,0.42]")),
            XmlNode("property", mapOf("name" to "spacing", "type" to "float", "value" to "0.18")),
            XmlNode("property", mapOf("name" to "width", "type" to "float", "value" to "0.11")),
            XmlNode("property", mapOf("name" to "height", "type" to "float", "value" to "0.055")),
        ))
        val guide = real.copy(centreX = 0.4f, centreY = 0.5f, eyeSpacing = 0.24f)
        val applied = guide.applyToEffect(effect)
        fun prop(name: String) = applied.children.first { it["name"] == name }["value"]
        assertEquals(listOf(0.4f, 0.5f), floats(prop("center")))
        assertEquals(listOf(0.24f), floats(prop("spacing")))
        assertTrue(floats(prop("width"))[0] > 0.1f)
    }

    @Test fun hairFlowInstanceGetsGuideRootTipWidth() {
        val effect = XmlNode("effect", mapOf("id" to "hairflow"), listOf(
            XmlNode("property", mapOf("name" to "root", "type" to "point", "value" to "[0.5,0.16]")),
            XmlNode("property", mapOf("name" to "tip", "type" to "point", "value" to "[0.55,0.86]")),
            XmlNode("property", mapOf("name" to "width", "type" to "float", "value" to "0.32")),
        ))
        val applied = real.applyToEffect(effect)
        fun prop(name: String) = applied.children.first { it["name"] == name }["value"]
        assertEquals(listOf(real.hairRootX, real.hairRootY), floats(prop("root")))
        assertEquals(listOf(real.hairTipX, real.hairTipY), floats(prop("tip")))
    }

    @Test fun unrelatedEffectIsUntouched() {
        val effect = XmlNode("effect", mapOf("id" to "absent.twirl"), listOf(
            XmlNode("property", mapOf("name" to "center", "type" to "point", "value" to "[0.5,0.5]")),
        ))
        assertEquals(effect, real.applyToEffect(effect))
    }

    @Test fun skinModelsSeparatePhotoAndDrawnSkin() {
        assertTrue(isRealSkin(argb(232, 184, 152)))
        assertTrue(isAnimeSkin(argb(255, 228, 214)))
        assertFalse(isRealSkin(argb(210, 40, 40)))
        assertFalse(isAnimeSkin(argb(210, 40, 40)))
        assertFalse(isSkin(argb(40, 40, 200), FaceKind.Real))
        assertTrue(isSkin(argb(255, 228, 214), FaceKind.Anime))
    }

    @Test fun partClassifierUsesGuideGeometry() {
        // Above forehead, centred: hair. Inside the face box: face.
        assertEquals(PartKind.Hair, partAt(0.5f, 0.1f, skin = false, guide = real))
        assertEquals(PartKind.Face, partAt(0.5f, 0.42f, skin = true, guide = real))
        // Dark pixel on the eye line of a real face: glasses accessory.
        assertEquals(PartKind.Accessories, partAt(0.42f, 0.42f, skin = false, guide = real))
        // Same dark pixel on an anime face stays Face (drawn eyes).
        assertEquals(PartKind.Face, partAt(0.42f, 0.42f, skin = false, guide = real.copy(kind = FaceKind.Anime)))
        // Neck band below the chin, centred skin: neck. Side skin lower: hands.
        assertEquals(PartKind.Neck, partAt(0.5f, 0.7f, skin = true, guide = real))
        assertEquals(PartKind.Hands, partAt(0.15f, 0.9f, skin = true, guide = real))
        // Non-skin below the chin in the middle: topwear.
        assertEquals(PartKind.Topwear, partAt(0.5f, 0.9f, skin = false, guide = real))
        // Gloves: non-skin far at the sides, low.
        assertEquals(PartKind.Hands, partAt(0.08f, 0.95f, skin = false, guide = real))
        // Without a guide it still splits skin/clothes/hair coarsely.
        assertEquals(PartKind.Body, partAt(0.5f, 0.8f, skin = true, guide = null))
        assertEquals(PartKind.Topwear, partAt(0.5f, 0.8f, skin = false, guide = null))
    }

    @Test fun eyePairReferenceFindsRealFaceFromPixels() {
        // 160x160 synthetic photo face: skin everywhere, dark hair band on
        // top, two small round dark eyes, small mouth.
        val w = 160; val h = 160
        val pixels = IntArray(w * h) { argb(232, 184, 152) }
        fun px(x: Int, y: Int) = y * w + x
        for (y in 0 until 34) for (x in 0 until w) pixels[px(x, y)] = argb(42, 32, 26)
        fun eye(cx: Int, cy: Int) {
            for (y in cy - 6..cy + 6) for (x in cx - 9..cx + 9) {
                val dx = (x - cx) / 9f; val dy = (y - cy) / 6f
                if (dx * dx + dy * dy <= 1f) pixels[px(x, y)] = argb(28, 20, 18)
            }
        }
        eye(58, 74); eye(102, 74)
        for (x in 74..86) pixels[px(x, 116)] = argb(150, 84, 76)
        val guide = FaceGuides.animeEyesPixels(pixels, w, h)
        assertTrue(guide != null)
        guide!!
        assertEquals(FaceKind.Real, guide.kind)
        assertEquals(0.5f, guide.centreX, 0.08f)
        assertEquals(74f / 160f, guide.centreY, 0.06f)
        assertTrue(guide.eyeSpacing in 0.2f..0.36f)
    }

    @Test fun silhouetteGuideFitsHeadAndNeckDip() {
        // 100x200 mask: round head (rows 20..80, wide), narrow neck (80..95),
        // wide shoulders (95..190).
        val w = 100; val h = 200
        val alpha = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val inside = when {
                y in 20..80 -> kotlin.math.abs(x - 50) < 28 - kotlin.math.abs(y - 50) / 3
                y in 81..95 -> kotlin.math.abs(x - 50) < 9
                y in 96..190 -> kotlin.math.abs(x - 50) < 42
                else -> false
            }
            alpha[y * w + x] = if (inside) 255.toByte() else 0
        }
        val guide = silhouetteGuide(alpha, w, h)
        assertTrue(guide != null)
        guide!!
        assertEquals(0.5f, guide.centreX, 0.06f)
        assertTrue(guide.chinY > 0.3f && guide.chinY < 0.6f)
        assertTrue(guide.faceWidth in 0.3f..0.7f)
    }

    @Test fun classifyPartsMasksBackgroundAndFeatherAlpha() {
        val w = 2; val h = 2
        val pixels = IntArray(4) { argb(232, 184, 152) }
        val alpha = byteArrayOf(255.toByte(), 0, 0, 255.toByte())
        val classified = classifyParts(pixels, w, h, alpha, real)
        assertTrue(classified[0].toInt() >= 0)
        assertEquals(-1, classified[1].toInt())
        assertEquals(-1, classified[2].toInt())
        val feathered = partAlpha(classified, alpha, PartKind.entries[classified[0].toInt() and 0xFF], w)
        assertEquals(4, feathered.size)
        // The blurred neighbour stops being perfectly opaque at the mask edge.
        assertTrue((feathered[1].toInt() and 0xFF) < 255)
    }
}
