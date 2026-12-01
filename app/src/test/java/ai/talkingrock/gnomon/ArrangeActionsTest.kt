package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrangeActionsTest {
    private fun app(n: String) = Slot.App("p.$n/p.$n.M")
    private fun folder(name: String, vararg n: String) = Slot.Folder(name, n.map { "p.$it/p.$it.M" })
    private fun on(slot: Int) = ArrangeTarget.OnPage(slot)

    @Test
    fun firstEntryHasNoMoveEarlier() {
        val l = HomeLayout(listOf(app("a"), app("b"), app("c")))
        val acts = arrangeActions(l, on(0))
        assertFalse(ArrangeAction.MoveEarlier in acts)
        assertTrue(ArrangeAction.MoveLater in acts)
        assertTrue(ArrangeAction.Unpin in acts)
    }

    @Test
    fun lastEntryHasNoMoveLater() {
        val l = HomeLayout(listOf(app("a"), app("b"), app("c")))
        val acts = arrangeActions(l, on(2))
        assertFalse(ArrangeAction.MoveLater in acts)
        assertTrue(ArrangeAction.MoveEarlier in acts)
        // A page of one entry can be neither moved earlier nor later.
        val one = arrangeActions(HomeLayout(listOf(app("a"))), on(0))
        assertEquals(listOf(ArrangeAction.Unpin), one)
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
        assertEquals(listOf("p.x1/p.x1.M", "p.x2/p.x2.M", "p.a/p.a.M"), (applyArrange(l, on(0), ArrangeAction.AddToFolder(2)).slots[1] as Slot.Folder).keys)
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
