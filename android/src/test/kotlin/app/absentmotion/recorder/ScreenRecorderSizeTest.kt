package app.absentmotion.recorder

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenRecorderSizeTest {
    @Test
    fun nativeTierKeepsContentSizeEven() {
        assertEquals(1080 to 2400, recorderSize(1080, 2400, 0))
        assertEquals(1078 to 2398, recorderSize(1079, 2399, 0))
    }

    @Test
    fun portraitTierScalesShortSide() {
        assertEquals(720 to 1600, recorderSize(1080, 2400, 720))
        assertEquals(1080 to 2400, recorderSize(1080, 2400, 1080))
    }

    @Test
    fun landscapeTierScalesShortSide() {
        assertEquals(1600 to 720, recorderSize(2400, 1080, 720))
    }

    @Test
    fun tierLargerThanContentKeepsNative() {
        assertEquals(720 to 1280, recorderSize(720, 1280, 1080))
    }

    @Test
    fun unknownContentFallsBack() {
        assertEquals(720 to 1280, recorderSize(0, 0, 1080))
    }
}
