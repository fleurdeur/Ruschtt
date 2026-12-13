package app.absentmotion.model

import org.junit.Assert.assertEquals
import org.junit.Test

class EasingParseTest {
    @Test fun cyclicKeepsItsOlderFiveSettings() {
        val easing = Easing.parse("cyclic 1 0 0.5 0 0.25")
        assertEquals("cyclic", easing.type)
        assertEquals(5, easing.p.size)
        assertEquals(0.25f, easing.p[4])
    }

    @Test fun cyclicReadsPauseAndAlternate() {
        val easing = Easing.parse("cyclic 1 0 0.5 0 0.25 0.4 1")
        assertEquals(7, easing.p.size)
        assertEquals(0.4f, easing.p[5])
        assertEquals(1f, easing.p[6])
    }
}
