package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GridSizeTest {
    @Test
    fun columnsFollowWidthBetweenThreeAndSix() {
        assertEquals(3, GridSize.columns(280f))
        assertEquals(4, GridSize.columns(360f))
        assertEquals(4, GridSize.columns(412f))
        assertEquals(5, GridSize.columns(480f))
        assertEquals(6, GridSize.columns(600f))
        assertEquals(6, GridSize.columns(1600f))
        assertEquals(3, GridSize.columns(100f))
        var last = 0
        for (w in 200..1400) {
            val c = GridSize.columns(w.toFloat())
            assertTrue("width $w gave $c", c in 3..6)
            assertTrue("columns fell as the window grew at $w", c >= last)
            last = c
        }
    }

    @Test
    fun capacityIsTheFixedCapNotTheWindow() {
        assertEquals(24, GridSize.capacity())
        assertEquals(LayoutLimits.MAX_SLOTS, GridSize.capacity())
        // No width or height argument exists to change it, and the layout refuses a 25th entry whatever the window.
        var l = HomeLayout()
        for (i in 1..40) l = l.pin("p$i/p$i.M")
        assertEquals(24, l.slots.size)
    }

    @Test
    fun everyCellIsAtLeast48dp() {
        assertTrue(GridSize.CELL_MIN_WIDTH_DP >= 48f)
        assertTrue(GridSize.CELL_MIN_HEIGHT_DP >= 48f)
        for (w in 280..1600) {
            val cell = GridSize.cellWidthDp(w.toFloat())
            assertTrue("a cell is %.1f dp wide at window width %d".format(java.util.Locale.ROOT, cell, w), cell >= 48f)
            assertTrue("a cell is under the 72 dp design width at %d".format(java.util.Locale.ROOT, w), cell >= GridSize.CELL_MIN_WIDTH_DP)
        }
    }
}
