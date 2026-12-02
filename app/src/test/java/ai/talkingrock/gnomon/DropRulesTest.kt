package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DropRulesTest {
    private fun app(n: String) = Slot.App("p.$n/p.$n.M")
    private fun folder(vararg n: String) = Slot.Folder("F", n.map { "p.$it/p.$it.M" })
    private fun layoutOf(vararg s: Slot?) = HomeLayout(s.toList())

    @Test
    fun emptyTargetMoves() {
        val l = layoutOf(app("a"), app("b"))
        assertEquals(listOf(null, app("b"), null, null, null, app("a")), resolveDrop(l, 0, 5, dwelled = false).slots)
        // Holding still over an empty cell changes nothing about the rule: it is a move.
        assertEquals(listOf(null, app("b"), null, null, null, app("a")), resolveDrop(l, 0, 5, dwelled = true).slots)
    }

    @Test
    fun occupiedTargetSwaps() {
        val l = layoutOf(app("a"), app("b"), app("c"))
        assertEquals(listOf(app("c"), app("b"), app("a")), resolveDrop(l, 0, 2, dwelled = false).slots)
    }

    @Test
    fun folderOnAppSwapsNeverNests() {
        val l = layoutOf(folder("x", "y"), app("a"))
        for (dwelled in listOf(false, true)) {
            val out = resolveDrop(l, 0, 1, dwelled)
            assertEquals(listOf(app("a"), folder("x", "y")), out.slots)
        }
    }

    @Test
    fun offGridTargetIsNoOp() {
        val l = layoutOf(app("a"), app("b"))
        assertSame(l, resolveDrop(l, 0, null, dwelled = false))
        assertSame(l, resolveDrop(l, 0, GridCells.COUNT, dwelled = true))
        assertSame(l, resolveDrop(l, 0, -1, dwelled = true))
        assertSame(l, resolveDrop(l, 7, 1, dwelled = false))
    }

    @Test
    fun dropOnOwnCellIsNoOp() {
        val l = layoutOf(app("a"), app("b"))
        assertSame(l, resolveDrop(l, 1, 1, dwelled = true))
        assertSame(l, resolveDrop(l, 0, 0, dwelled = false))
    }

    @Test
    fun pointMapsToTheRightCell() {
        // 400 wide, rows 80 tall: cells are 100 by 80.
        fun at(x: Float, y: Float) = cellAt(x, y, 400f, 80f, rtl = false)
        assertEquals(0, at(50f, 40f))
        assertEquals(3, at(350f, 40f))
        assertEquals(4, at(50f, 100f))
        assertEquals(23, at(399f, 479f))
        assertEquals(9, at(150f, 200f))
        assertNull(at(400f, 0f))
        assertNull(at(-1f, 0f))
        assertNull(at(10f, 480f))
        assertNull(at(10f, -1f))
        assertNull(cellAt(10f, 10f, 0f, 80f, rtl = false))
    }

    @Test
    fun pointMirrorsInRightToLeft() {
        fun at(x: Float, y: Float) = cellAt(x, y, 400f, 80f, rtl = true)
        assertEquals(3, at(50f, 40f))
        assertEquals(0, at(350f, 40f))
        assertEquals(7, at(50f, 100f))
        assertEquals(20, at(399f, 479f))
        assertNull(at(400f, 0f))
        assertTrue(cellAt(10f, 10f, 400f, 80f, rtl = false) != cellAt(10f, 10f, 400f, 80f, rtl = true))
    }

    @Test
    fun dwellIsFixedAtFourFiftyMs() {
        assertEquals(450L, DropRules.FOLDER_DWELL_MS)
    }
}
