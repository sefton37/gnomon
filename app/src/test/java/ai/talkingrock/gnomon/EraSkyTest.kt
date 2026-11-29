package ai.talkingrock.gnomon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EraSkyTest {
    private fun differing(a: IntArray, b: IntArray): Double = a.indices.count { a[it] != b[it] }.toDouble() / a.size

    @Test
    fun everyEraRendersEveryTimeBand() {
        for (era in Eras.all) {
            val six = era.sky(60, 120, 6 * 60)
            val noon = era.sky(60, 120, 12 * 60)
            val dusk = era.sky(60, 120, 19 * 60)
            val midnight = era.sky(60, 120, 0)
            assertEquals(60 * 120, six.size)
            for ((name, a, b) in listOf(Triple("six/noon", six, noon), Triple("noon/midnight", noon, midnight), Triple("six/midnight", six, midnight), Triple("dusk/noon", dusk, noon))) {
                // A one-bit sky has less to vary than a sixteen-colour one, so its bar is lower.
                val bar = if (era.palette.size <= 2) 0.05 else 0.15
                assertTrue(era.id + " " + name + " " + differing(a, b), differing(a, b) > bar)
            }
            // The sky is drawn, not flat: every band holds at least two colours, and three where the era has them.
            val least = if (era.palette.size <= 2) 2 else 3
            for (f in listOf(six, noon, dusk, midnight)) assertTrue(era.id, f.toSet().size >= least)
            // The sun and moon travel: a morning frame and an afternoon frame are not the same picture.
            assertNotEquals(era.id, era.sky(60, 120, 9 * 60).toList(), era.sky(60, 120, 15 * 60).toList())
        }
    }

    @Test
    fun erasDifferFromEachOther() {
        for (m in listOf(0, 6 * 60, 12 * 60, 19 * 60)) {
            val frames = Eras.all.map { it.sky(60, 120, m) }
            for (i in frames.indices) for (j in i + 1 until frames.size) {
                assertTrue("minute $m ${Eras.all[i].id} vs ${Eras.all[j].id}: ${differing(frames[i], frames[j])}", differing(frames[i], frames[j]) > 0.4)
            }
        }
        assertEquals(Eras.all.size, Eras.all.map { it.palette.toSet() }.toSet().size)
    }

    @Test
    fun frameIsDeterministic() {
        for (era in Eras.all) {
            for (m in listOf(0, 345, 720, 1100, 1439)) {
                assertArrayEquals(era.id, era.sky(64, 128, m), era.sky(64, 128, m))
            }
            // Small and odd sizes do not crash and keep their size.
            for ((w, h) in listOf(8 to 8, 2 to 2, 13 to 7, 100 to 31)) assertEquals(w * h, era.sky(w, h, 400).size)
        }
    }
}
