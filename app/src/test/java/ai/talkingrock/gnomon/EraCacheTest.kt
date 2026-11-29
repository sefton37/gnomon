package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EraCacheTest {
    @Test
    fun sameKeyBuildsOnce() {
        for (era in Eras.all) {
            val cache = EraFrameCache()
            val a = cache.frame(era, 40, 80, 612)
            val b = cache.frame(era, 40, 80, 612)
            val c = cache.frame(era, 40, 80, 619)
            assertSame(a, b)
            assertSame("same ten-minute step", a, c)
            assertEquals(1, cache.builds)
            cache.frame(era, 40, 80, 620)
            assertEquals("next step", 2, cache.builds)
            cache.frame(era, 41, 80, 620)
            assertEquals("another size", 3, cache.builds)
        }
        val cache = EraFrameCache()
        cache.frame(EraHome4, 40, 80, 600)
        cache.frame(EraConsole8, 40, 80, 600)
        assertEquals("another era", 2, cache.builds)
    }

    @Test
    fun aFullDayBuildsAtMost144Frames() {
        for (era in Eras.all) {
            val cache = EraFrameCache()
            for (minute in 0 until 1440) cache.frame(era, 30, 60, minute)
            assertTrue(era.id + " built " + cache.builds, cache.builds <= 144)
            assertEquals(144, cache.builds)
            // Asking again for the same screen all day long builds nothing more.
            val before = cache.builds
            for (minute in 1410 until 1440) cache.frame(era, 30, 60, minute)
            assertEquals(before, cache.builds)
        }
    }
}
