package app.absentmotion.export

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportSampleTest {
    @Test fun fullKeepsTheSize() = assertEquals(1080, sampledShortSide(1080, 1))

    @Test fun halfAndQuarterScale() {
        assertEquals(540, sampledShortSide(1080, 2))
        assertEquals(270, sampledShortSide(1080, 4))
    }

    @Test fun neverBelowTheFloor() {
        assertEquals(144, sampledShortSide(360, 4))
        assertEquals(144, sampledShortSide(720, 16))
    }

    @Test fun aNonsenseDivisorIsIgnored() = assertEquals(1080, sampledShortSide(1080, 0))
}
