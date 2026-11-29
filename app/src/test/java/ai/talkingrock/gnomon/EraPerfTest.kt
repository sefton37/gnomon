package ai.talkingrock.gnomon

import org.junit.Assert.assertTrue
import org.junit.Test

class EraPerfTest {
    @Test
    fun frameBuildWithinBudgetAndPixelCap() {
        // A 20:9 phone, the Pixel 8 Pro shape. Ceilings are inferred, not measured on a phone; the numbers go to stdout.
        val widthPx = 1008
        val heightPx = 2260
        for (era in Eras.all) {
            val grid = skyGrid(era, widthPx, heightPx)
            val pixels = grid.cols * grid.rows
            assertTrue("${era.id} pixels $pixels", pixels <= 40_000)
            assertTrue("${era.id} cell ${grid.cell}", grid.cell >= 1 && grid.cols * grid.cell >= widthPx && grid.rows * grid.cell >= heightPx)
            val times = LongArray(15)
            for (i in times.indices) {
                val t0 = System.nanoTime()
                val frame = era.sky(grid.cols, grid.rows, 6 * 60 + i * 20)
                times[i] = System.nanoTime() - t0
                assertTrue(frame.size == pixels)
            }
            val first = times[0] / 1_000_000.0
            val median = times.sorted()[times.size / 2] / 1_000_000.0
            println("ERA_FRAME_BUILD era=${era.id} px=$pixels first_ms=%.2f median_ms=%.2f".format(first, median))
            assertTrue("${era.id} first build $first ms", first <= 250.0)
            assertTrue("${era.id} median build $median ms", median <= 20.0)
        }
    }
}
