package ai.talkingrock.gnomon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyTest {
    @Test
    fun midnightIsNight() {
        assertEquals(SkyPhase.NIGHT, skyPhase(0))
        assertEquals(SkyPhase.NIGHT, skyPhase(23 * 60 + 30))
    }

    @Test
    fun noonIsDay() {
        assertEquals(SkyPhase.DAY, skyPhase(12 * 60))
    }

    @Test
    fun dawnDiffersFromNoon() {
        assertEquals(SkyPhase.DAWN, skyPhase(6 * 60))
        assertNotEquals(skyPhase(6 * 60), skyPhase(12 * 60))
        assertNotEquals(SkyPalette.stops(SkyPhase.DAWN).toList(), SkyPalette.stops(SkyPhase.DAY).toList())
    }

    @Test
    fun ditherIsDeterministic() {
        assertArrayEquals(skyFrame(64, 128, 400), skyFrame(64, 128, 400))
    }

    @Test
    fun everyPixelInPalette() {
        for (m in 0 until 1440 step 45) {
            val frame = skyFrame(48, 96, m)
            assertEquals(48 * 96, frame.size)
            assertTrue("minute $m", frame.all { it in SkyPalette.colors })
        }
    }
}
