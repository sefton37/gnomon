package ai.talkingrock.gnomon

import org.junit.Assert.assertTrue
import org.junit.Test

class SkyRenderTest {
    private fun differing(a: IntArray, b: IntArray): Double = a.indices.count { a[it] != b[it] }.toDouble() / a.size

    @Test
    fun sixAmNoonMidnightDiffer() {
        val six = skyFrame(60, 120, 6 * 60)
        val noon = skyFrame(60, 120, 12 * 60)
        val midnight = skyFrame(60, 120, 0)
        assertTrue(differing(six, noon) > 0.4)
        assertTrue(differing(noon, midnight) > 0.4)
        assertTrue(differing(six, midnight) > 0.4)
        // The upper sky of each frame is made of several distinct colours, so a flat fill cannot pass.
        for (f in listOf(six, noon, midnight)) assertTrue(f.take(60 * 60).toSet().size >= 3)
    }
}
