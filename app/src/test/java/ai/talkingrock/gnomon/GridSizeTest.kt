package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.LayoutDirection
import java.io.File

class GridSizeTest {
    @Test
    fun gridIsFourColumnsBySixRows() {
        assertEquals(4, GridCells.COLUMNS)
        assertEquals(6, GridCells.ROWS)
        assertEquals(24, GridCells.COUNT)
        assertEquals(LayoutLimits.MAX_SLOTS, GridCells.COUNT)
        // The shape does not follow the window: a stored cell number means the same cell on every screen.
        for (w in listOf(200f, 280f, 360f, 412f, 600f, 1600f)) assertEquals(4, GridSize.columns(w))
        assertEquals(0, GridCells.column(0))
        assertEquals(3, GridCells.column(7))
        assertEquals(1, GridCells.row(7))
        assertEquals(5, GridCells.row(23))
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
        for (w in 280..1600) { // four columns across the narrowest window still leave 48 dp or more
            val cell = GridSize.cellWidthDp(w.toFloat())
            assertTrue("a cell is %.1f dp wide at window width %d".format(java.util.Locale.ROOT, cell, w), cell >= 48f)
        }
    }

    @Test
    fun pinnedPageSitsAfterHomeSoItIsOnTheEndSide() {
        // Home is page 0 and the pinned page is page 1: the next page in reading order, on the right in a
        // left-to-right language. The pager mirrors both by itself under a right-to-left layout.
        assertEquals(0, HOME_PAGE)
        assertEquals(1, PINNED_PAGE)
    }

    @Test
    fun theRevealSwipeIsLeftInLeftToRightAndMirroredInRightToLeft() {
        assertEquals(FingerSide.LEFT, revealSwipe(LayoutDirection.Ltr))
        assertEquals(FingerSide.RIGHT, returnSwipe(LayoutDirection.Ltr))
        assertEquals(FingerSide.RIGHT, revealSwipe(LayoutDirection.Rtl))
        assertEquals(FingerSide.LEFT, returnSwipe(LayoutDirection.Rtl))
    }

    private fun main(name: String): String =
        listOf("src/main/java/ai/talkingrock/gnomon", "app/src/main/java/ai/talkingrock/gnomon")
            .map { File(it, name) }.first { it.isFile }.readText()

    @Test
    fun pinnedPageDrawsTheHomeBackdropNotAFlatGround() {
        val pinned = main("PinnedPage.kt")
        val home = main("HomeScreen.kt")
        // One backdrop, drawn by one function, called by both pages; the sky itself is drawn only inside it.
        assertTrue("home must draw the shared backdrop", home.contains("HomeBackdrop("))
        assertTrue("the pinned page must draw the shared backdrop", pinned.contains("HomeBackdrop("))
        assertFalse("the pinned page must not paint its own flat ground", pinned.contains("Box(Modifier.fillMaxSize().background(Color(Theme.BG))"))
        assertFalse("the pinned page must not call the sky directly", pinned.contains("SkyCanvas("))
        assertEquals("the sky is called from one place", 1, Regex("""\bSkyCanvas\(""").findAll(home).count())
    }
}
