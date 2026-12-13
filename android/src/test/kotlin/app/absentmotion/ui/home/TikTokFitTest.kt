package app.absentmotion.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class TikTokFitTest {
    @Test
    fun portraitCapsAt1080x1920() {
        assertEquals(1080 to 1920, tiktokFitSize(1440, 2560))
        assertEquals(1080 to 1920, tiktokFitSize(2160, 3840))
    }

    @Test
    fun alreadyFittingStaysUnchanged() {
        assertEquals(720 to 1280, tiktokFitSize(720, 1280))
        assertEquals(1080 to 1920, tiktokFitSize(1080, 1920))
    }

    @Test
    fun landscapeCapsAt1920x1080() {
        assertEquals(1920 to 1080, tiktokFitSize(3840, 2160))
    }

    @Test
    fun squareFitsAndStaysEven() {
        assertEquals(1080 to 1080, tiktokFitSize(2000, 2000))
        // Odd dimensions inside the box stay untouched in size but even.
        assertEquals(1078 to 1918, tiktokFitSize(1079, 1919))
    }
}
