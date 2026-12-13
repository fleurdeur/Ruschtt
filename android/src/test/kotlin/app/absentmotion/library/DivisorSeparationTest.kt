package app.absentmotion.library

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DivisorSeparationTest {
    @Test fun samplesAndPreviewQualityStayIndependent() {
        val s = AppSettings(ApplicationProvider.getApplicationContext())
        s.previewQuality = PreviewQuality.Full
        s.samplesDivisor = 8
        s.autoPreviewBoost = 1
        // Output (Preview Quality) divisor ignores Samples entirely.
        assertEquals(1, s.effectivePreviewDivisor())
        // Samples (effect maths) divisor ignores Preview Quality entirely.
        assertEquals(8, s.effectiveSamplesDivisor())
        s.previewQuality = PreviewQuality.Quarter
        assertEquals(4, s.effectivePreviewDivisor())
        assertEquals(8, s.effectiveSamplesDivisor())
        // Dynamic boost applies to Samples only, never to output resolution.
        s.autoPreviewBoost = 4
        assertEquals(32, s.effectiveSamplesDivisor())
        assertEquals(4, s.effectivePreviewDivisor())
        s.samplesDivisor = 1
        assertEquals(4, s.effectiveSamplesDivisor())
        assertEquals(4, s.effectivePreviewDivisor())
    }
}
