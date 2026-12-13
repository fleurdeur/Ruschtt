package app.absentmotion.ai

import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class CollabSyncTest {
    private fun scene(children: String, fps: String = "30") =
        """<?xml version='1.0' encoding='UTF-8' ?><scene width="1080" height="1920" fps="$fps" totalTime="4000">$children</scene>"""

    private fun layer(id: Int, label: String, angle: String = "0") =
        """<shape id="$id" label="$label" startTime="0" endTime="3999"><transform><rotation value="$angle"/></transform></shape>"""

    @Test fun patchRoundTripsChangeAddRemoveAndReorder() {
        val old = scene(layer(1, "A") + layer(2, "B", "10") + layer(3, "C"))
        val new = scene(layer(2, "B", "42") + layer(4, "D") + layer(1, "A"), fps = "60")
        val patch = CollabSync.diff(old, new)
        assertEquals("60", patch.rootAttrs["fps"])
        assertTrue(patch.removes.any { it.contains("3") })
        val applied = CollabSync.apply(old, patch)
        assertEquals(XmlNode.parse(new).toXml(), XmlNode.parse(applied).toXml())
    }

    @Test fun unchangedSceneProducesNoUpserts() {
        val xml = scene(layer(1, "A") + layer(2, "B"))
        val patch = CollabSync.diff(xml, xml)
        assertTrue(patch.upserts.isEmpty())
        assertTrue(patch.removes.isEmpty())
    }

    @Test fun mediaNodesKeyByContentHash() {
        val withMedia = scene(
            """<media uri="content://phone/1" collabSha="abc123" type="image/png"/>""" + layer(1, "A"),
        )
        val patch = CollabSync.diff(scene(layer(1, "A")), withMedia)
        assertTrue(patch.upserts.any { it.contains("collabSha") })
        val applied = CollabSync.apply(
            scene("""<media uri="content://other/9" collabSha="abc123" type="image/png"/>""" + layer(1, "A")),
            patch,
        )
        val media = CollabSync.mediaNodes(applied)
        assertEquals(1, media.size)
        assertEquals("abc123", media[0]["collabSha"])
    }

    @Test fun layerOpsApplyAndInfoReads() {
        val base = scene(layer(1, "A") + layer(2, "B"))
        val added = CollabSync.addLayer(base, layer(3, "C"), aboveId = 1)
        assertEquals(listOf(1L, 3L, 2L), CollabSync.layerList(added).map { it.first })
        val edited = CollabSync.setLayer(added, layer(3, "C2", "25"))
        assertTrue(edited.contains("C2"))
        val deleted = CollabSync.deleteLayer(edited, 3)
        assertEquals(listOf(1L, 2L), CollabSync.layerList(deleted).map { it.first })
        val info = CollabSync.sceneInfo(base)
        assertEquals("1080", info["width"])
        assertEquals("30", info["fps"])
    }

    @Test fun wireAcceptKeyMatchesRfc6455Vector() {
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            CollabWire.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="),
        )
    }

    @Test fun maskedClientFrameRoundTrips() {
        val payload = "hello collab".toByteArray()
        val frame = CollabWire.encodeMaskedFrame(CollabWire.OP_TEXT, payload)
        val (opcode, read) = CollabWire.readFrame(ByteArrayInputStream(frame))!!
        assertEquals(CollabWire.OP_TEXT, opcode)
        assertEquals("hello collab", String(read))
    }

    @Test fun serverFrameLengthsEncode() {
        val small = CollabWire.encodeFrame(CollabWire.OP_TEXT, ByteArray(10))
        assertEquals(10, small[1].toInt())
        val medium = CollabWire.encodeFrame(CollabWire.OP_TEXT, ByteArray(300))
        assertEquals(126, medium[1].toInt() and 0xFF)
        assertEquals(300, ((medium[2].toInt() and 0xFF) shl 8) or (medium[3].toInt() and 0xFF))
        val large = CollabWire.encodeFrame(CollabWire.OP_TEXT, ByteArray(70_000))
        assertEquals(127, large[1].toInt() and 0xFF)
        val echoed = CollabWire.readFrame(ByteArrayInputStream(large))!!
        assertEquals(70_000, echoed.second.size)
    }
}
