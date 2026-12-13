package app.absentmotion

import app.absentmotion.editor.onsetsFromRms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FairlightActionsTest {
    @Test fun onsetsHighlightSuddenRisesOnly() {
        // Silence, steady bed, then a sharp transient at window 30.
        val rms = FloatArray(60) { 0.01f }
        for (i in 10 until 30) rms[i] = 0.05f
        for (i in 30 until 40) rms[i] = 0.5f
        val onsets = onsetsFromRms(rms, 10)
        assertTrue(onsets.contains(30))
        assertTrue(onsets.size <= 2)
    }

    @Test fun quietAudioHasNoOnsets() {
        assertEquals(emptyList<Int>(), onsetsFromRms(FloatArray(50) { 0.005f }, 10))
        assertEquals(emptyList<Int>(), onsetsFromRms(FloatArray(0), 10))
    }
}
