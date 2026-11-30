package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LedClockTest {
    @Test
    fun formats24hWithColon() {
        assertEquals("06:41", LedClock.format(6, 41))
        assertEquals("00:05", LedClock.format(0, 5))
        assertEquals("23:59", LedClock.format(23, 59))
    }

    @Test
    fun gnomonLineIsFixedTemplate() {
        val s = ResValues.english()
        assertEquals("Good morning. Nothing needs you as of 6:05.", gnomonLine(s, 6, 5, 0, 0, true, true, Locale.US))
        assertEquals("Good evening. 2 things need you; 14 held back.", gnomonLine(s, 19, 0, 2, 14, true, true, Locale.US))
        assertEquals("Good afternoon. 1 thing needs you.", gnomonLine(s, 13, 30, 1, 0, true, true, Locale.US))
    }
}
