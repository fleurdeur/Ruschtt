package app.absentmotion.ui.editor

import app.absentmotion.audio.MAX_GAIN
import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeMappingTest {
    @Test fun unitySitsInTheMiddle() {
        assertEquals(1f, gainAt(0.5f), 1e-6f)
        assertEquals(0.5f, fractionOf(1f), 1e-6f)
    }

    @Test fun theEndsAreZeroAndTheMaximum() {
        assertEquals(0f, gainAt(0f), 1e-6f)
        assertEquals(MAX_GAIN, gainAt(1f), 1e-6f)
    }

    @Test fun theMappingRoundTrips() {
        for (f in listOf(0f, 0.1f, 0.25f, 0.5f, 0.6f, 0.75f, 0.9f, 1f)) {
            assertEquals(f, fractionOf(gainAt(f)), 1e-5f)
        }
    }

    @Test fun theLeftHalfIsQuieterAndTheRightHalfIsLouder() {
        assertEquals(0.25f, gainAt(0.125f), 1e-6f)
        assertEquals(3f, gainAt(0.75f), 1e-6f)
    }
}
