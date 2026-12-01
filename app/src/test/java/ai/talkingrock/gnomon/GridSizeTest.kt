package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.LayoutDirection
import java.io.File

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
