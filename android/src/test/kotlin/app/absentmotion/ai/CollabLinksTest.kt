package app.absentmotion.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollabLinksTest {
    @Test fun issuedTokensAreUniqueAndWellFormed() {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789".toSet()
        val tokens = List(200) { CollabLinks.newUniqueToken(null) }
        assertEquals(tokens.size, tokens.toSet().size)
        assertTrue(tokens.all { it.length == 40 && it.all(alphabet::contains) })
    }

    @Test fun withRoomReplacesExistingCodeAndKeepsOtherParams() {
        assertEquals(
            "wss://relay.example/collab?x=1&room=NEWCODE#frag",
            CollabLinks.withRoom("wss://relay.example/collab?room=OLDCODE&x=1#frag", "NEWCODE"),
        )
    }

    @Test fun withRoomAddsCodeWhenMissing() {
        assertEquals(
            "wss://relay.example/collab?room=NEWCODE",
            CollabLinks.withRoom("wss://relay.example/collab", "NEWCODE"),
        )
        assertEquals("NEWCODE", CollabLinks.roomOf("wss://relay.example/collab?room=NEWCODE&x=1"))
    }
}
