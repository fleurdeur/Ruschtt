package app.absentmotion.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadFrameSampleTest {
    private val width = 1920
    private val height = 1080

    private fun frame(column: Int, value: Int = 0x808080): IntArray = IntArray(width * height) { i ->
        val x = i % width
        if (x in column until column + 60) value else 0x808080
    }

    @Test fun aWideBandBetweenStrideSamplesIsStillSeen() {
        // A 60 px wide band: the old fixed stride of width * height / 900 (~2304
        // px, a whole row plus 384) could miss it in every sampled row.
        for (column in listOf(100, 700, 1300, 1860)) {
            assertFalse("a band at $column changed the frame", DeadFrameRemover.sameFrame(frame(column), frame(column, 0x101010), width, height))
        }
    }

    @Test fun identicalFramesStayEqual() {
        assertTrue(DeadFrameRemover.sameFrame(frame(500), frame(500), width, height))
    }

    @Test fun noiseBelowToleranceStaysEqual() {
        val a = frame(500)
        val b = a.copyOf()
        for (i in 0 until b.size step 97) {
            val v = (b[i] and 255)
            b[i] = (b[i] and 0xFFFF00) or ((v + 3) and 255)
        }
        assertTrue(DeadFrameRemover.sameFrame(a, b, width, height))
    }

    @Test fun aBandOfChangeIsADifferentFrame() {
        // The old stride could land between a 60 px band; any band change must count.
        for (column in listOf(0, 480, 960, 1560)) {
            assertFalse("a band at $column moved", DeadFrameRemover.sameFrame(frame(column), frame(column + 300, 0x101010), width, height))
        }
    }

    @Test fun tinyFramesDoNotCrash() {
        assertTrue(DeadFrameRemover.sameFrame(IntArray(4), IntArray(4), 2, 2))
        assertTrue(DeadFrameRemover.sameFrame(IntArray(1), IntArray(1), 1, 1))
        assertFalse(DeadFrameRemover.sameFrame(IntArray(4), IntArray(9), 3, 3))
    }

    @Test fun aDifferenceEqualToTheToleranceCountsAsMotion() {
        // 30 x 30 is exactly one sample per pixel, so every pixel is checked.
        val a = IntArray(30 * 30) { 0x808080 }
        assertTrue(DeadFrameRemover.sameFrame(a, IntArray(a.size) { 0x808080 + 4 }, 30, 30))
        assertFalse(DeadFrameRemover.sameFrame(a, IntArray(a.size) { 0x808080 + 5 }, 30, 30))
        assertFalse(DeadFrameRemover.sameFrame(a, IntArray(a.size) { 0x808080 + 6 }, 30, 30))
    }
}
