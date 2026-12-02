package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrangeActionsTest {
    private fun app(n: String) = Slot.App("p.$n/p.$n.M")
    private fun folder(name: String, vararg n: String) = Slot.Folder(name, n.map { "p.$it/p.$it.M" })
    private fun on(slot: Int) = ArrangeTarget.OnPage(slot)

    private fun cells(vararg s: Slot?) = HomeLayout(s.toList())
    private fun appAt(cell: Int, n: String = "a") = HomeLayout(List(cell) { null } + app(n))

    @Test
    fun firstCellHasNoMoveEarlier() {
        val l = HomeLayout(listOf(app("a"), app("b"), app("c")))
        val acts = arrangeActions(l, on(0))
        assertFalse(ArrangeAction.MoveEarlier in acts)
        assertTrue(ArrangeAction.MoveLater in acts)
        assertTrue(ArrangeAction.Unpin in acts)
    }

    @Test
    fun lastCellHasNoMoveLater() {
        val acts = arrangeActions(appAt(23), on(23))
        assertFalse(ArrangeAction.MoveLater in acts)
        assertFalse(ArrangeAction.MoveDown in acts)
        assertTrue(ArrangeAction.MoveEarlier in acts)
        assertTrue(ArrangeAction.MoveUp in acts)
        // A lone app in the first cell can still be moved later and down: there is room.
        val one = arrangeActions(HomeLayout(listOf(app("a"))), on(0))
        assertEquals(listOf(ArrangeAction.MoveLater, ArrangeAction.MoveDown, ArrangeAction.Unpin), one)
    }

    @Test
    fun topRowHasNoMoveUp() {
        for (cell in 0 until GridCells.COLUMNS) assertFalse("cell $cell", ArrangeAction.MoveUp in arrangeActions(appAt(cell), on(cell)))
        assertTrue(ArrangeAction.MoveUp in arrangeActions(appAt(GridCells.COLUMNS), on(GridCells.COLUMNS)))
    }

    @Test
    fun bottomRowHasNoMoveDown() {
        val firstOfBottom = GridCells.COUNT - GridCells.COLUMNS
        for (cell in firstOfBottom until GridCells.COUNT) assertFalse("cell $cell", ArrangeAction.MoveDown in arrangeActions(appAt(cell), on(cell)))
        assertTrue(ArrangeAction.MoveDown in arrangeActions(appAt(firstOfBottom - 1), on(firstOfBottom - 1)))
    }

    @Test
    fun moveDownIntoEmptyCellMoves() {
        val l = cells(app("a"), app("b"))
        val out = applyArrange(l, on(1), ArrangeAction.MoveDown)
        assertEquals(app("b"), out.at(5))
        assertEquals(null, out.at(1))
        assertEquals(app("a"), out.at(0))
    }

    @Test
    fun moveUpIntoOccupiedCellSwaps() {
        val l = HomeLayout(listOf(app("a"), app("b"), app("c"), app("d"), app("e")))
        val out = applyArrange(l, on(4), ArrangeAction.MoveUp)
        assertEquals(app("e"), out.at(0))
        assertEquals(app("a"), out.at(4))
        assertEquals(l.keys.sorted(), out.keys.sorted())
    }

    @Test
    fun appOffersEachFolderAndANewFolder() {
        val l = HomeLayout(listOf(app("a"), app("b"), folder("X", "x1", "x2"), folder("Y", "y1", "y2")))
        val acts = arrangeActions(l, on(0))
        assertTrue(ArrangeAction.AddToFolder(2) in acts)
        assertTrue(ArrangeAction.AddToFolder(3) in acts)
        assertTrue(ArrangeAction.NewFolder(1) in acts)
        // The new folder pairs with the neighbour; at the end of the page that is the previous app.
        val lastApp = HomeLayout(listOf(folder("X", "x1", "x2"), app("a"), app("b")))
        assertTrue(ArrangeAction.NewFolder(1) in arrangeActions(lastApp, on(2)))
        // A full folder is not offered, and applying the actions does what they say.
        val full = HomeLayout(listOf(app("a"), folder("Big", *(1..12).map { "m$it" }.toTypedArray())))
        assertFalse(ArrangeAction.AddToFolder(1) in arrangeActions(full, on(0)))
        assertEquals(1, applyArrange(l, on(0), ArrangeAction.NewFolder(1)).slots.count { it is Slot.Folder && it.keys.size == 2 && it.keys.contains("p.a/p.a.M") })
        assertEquals(listOf("p.x1/p.x1.M", "p.x2/p.x2.M", "p.a/p.a.M"), (applyArrange(l, on(0), ArrangeAction.AddToFolder(2)).at(2) as Slot.Folder).keys)
    }

    @Test
    fun folderMemberOffersRemoveFromFolder() {
        val l = HomeLayout(listOf(folder("X", "x1", "x2", "x3")))
        val member = ArrangeTarget.InFolder(0, "p.x2/p.x2.M")
        val acts = arrangeActions(l, member)
        assertTrue(ArrangeAction.RemoveFromFolder in acts)
        assertFalse(ArrangeAction.MoveEarlier in acts)
        val out = applyArrange(l, member, ArrangeAction.RemoveFromFolder)
        assertEquals(listOf(folder("X", "x1", "x3"), app("x2")), out.slots)
        // The folder itself offers a rename and moves, never a folder inside a folder.
        val folderActs = arrangeActions(HomeLayout(listOf(app("a"), folder("X", "x1", "x2"))), on(1))
        assertTrue(ArrangeAction.RenameFolder in folderActs)
        assertTrue(folderActs.none { it is ArrangeAction.AddToFolder || it is ArrangeAction.NewFolder })
    }
}
