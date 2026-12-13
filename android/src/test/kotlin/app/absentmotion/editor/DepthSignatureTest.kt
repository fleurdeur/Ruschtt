package app.absentmotion.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DepthSignatureTest {
    private fun image(width: Int, height: Int, value: Int) = IntArray(width * height) { value }

    @Test fun identicalFramesMatch() {
        val a = depthSignature(image(64, 32, 0xFF336699.toInt()), 64, 32)
        val b = depthSignature(image(64, 32, 0xFF336699.toInt()), 64, 32)
        assertEquals(32 * 32, a.size)
        assertTrue(depthSignatureNear(a, b))
    }

    @Test fun slightEncoderNoiseStillMatches() {
        val base = image(64, 32, 0xFF808080.toInt())
        val noisy = IntArray(base.size) { i -> if (i % 2 == 0) 0xFF818181.toInt() else 0xFF7F7F7F.toInt() }
        assertTrue(depthSignatureNear(depthSignature(base, 64, 32), depthSignature(noisy, 64, 32)))
    }

    @Test fun aDifferentPictureDoesNotMatch() {
        val dark = depthSignature(image(64, 32, 0xFF101010.toInt()), 64, 32)
        val light = depthSignature(image(64, 32, 0xFFE0E0E0.toInt()), 64, 32)
        assertFalse(depthSignatureNear(dark, light))
    }

    @Test fun differentSizesAreNeverNear() {
        assertFalse(depthSignatureNear(ByteArray(4), ByteArray(9)))
    }
}
