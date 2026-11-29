package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Test

class LedClockTest {
    @Test
    fun formats24hWithColon() {
        assertEquals("06:41", LedClock.format(6, 41))
        assertEquals("00:05", LedClock.format(0, 5))
        assertEquals("23:59", LedClock.format(23, 59))
    }

    @Test
    fun gnomonLineIsFixedTemplate() {
        assertEquals("Good morning. Nothing needs you as of 6:05.", gnomonLine(6, 5, 0, 0, true))
        assertEquals("Good evening. Two things need you; fourteen held back.", gnomonLine(19, 0, 2, 14, true))
        assertEquals("Good afternoon. One thing needs you.", gnomonLine(13, 30, 1, 0, true))
    }
}
