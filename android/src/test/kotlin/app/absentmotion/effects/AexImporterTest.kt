package app.absentmotion.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AexImporterTest {

    private fun pipl(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        val head = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
        head.put(ByteArray(6))
        head.putInt(entries.size)
        out.write(head.array())
        for ((key, value) in entries) {
            val entry = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            val reversed = key.toByteArray(Charsets.ISO_8859_1).reversedArray()
            entry.put(reversed)
            entry.position(12)
            entry.putInt(value.size)
            out.write(entry.array())
            out.write(value)
            val pad = (4 - value.size % 4) % 4
            out.write(ByteArray(pad))
        }
        return out.toByteArray()
    }

    private fun pascal(s: String): ByteArray = byteArrayOf(s.length.toByte()) + s.toByteArray(Charsets.ISO_8859_1)

    @Test fun piplPropertiesParseNameMatchNameAndKind() {
        val data = pipl(
            "kind" to "TKFe".toByteArray(Charsets.ISO_8859_1),
            "name" to pascal("Gaussian Blur"),
            "eMNA" to pascal("ADBE Gaussian Blur"),
            "catg" to pascal("Blur"),
        )
        val props = AexImporter.parsePiplProps(data)
        assertEquals("eFKT", props["kind"])
        assertEquals("Gaussian Blur", props["name"])
        assertEquals("ADBE Gaussian Blur", props["eMNA"])
        assertEquals("Blur", props["catg"])
    }

    @Test fun aeMatchNamesResolveToSchnittIds() {
        val ids = listOf("gaussianblur", "glow", "nova.ae-optical-flares", "blur")
        assertEquals("gaussianblur", AexImporter.resolveMatchName("ADBE Gaussian Blur", ids))
        assertEquals("glow", AexImporter.resolveMatchName("ADBE Glow", ids))
        assertEquals("nova.ae-optical-flares", AexImporter.resolveMatchName("VIDEOCOPILOT OpticalFlares", ids))
        assertEquals("blur", AexImporter.resolveMatchName("ADBE Blur", ids))
        assertNull(AexImporter.resolveMatchName("ADBE Fast Blur", ids))
        assertNull(AexImporter.resolveMatchName("ADBE Totally Unknown Thing", ids))
        assertNull(AexImporter.resolveMatchName("", ids))
    }
}
