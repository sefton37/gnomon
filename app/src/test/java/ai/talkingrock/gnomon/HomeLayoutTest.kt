package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLayoutTest {
    private fun k(n: String) = "pkg.$n/pkg.$n.Main"
    private fun app(n: String) = Slot.App(k(n))
    private fun folder(name: String, vararg n: String) = Slot.Folder(name, n.map { k(it) })
    private fun layoutOf(vararg s: Slot) = HomeLayout(s.toList())
    private fun entry(n: String, cls: String = "pkg.$n.Main") = AppEntry(n, "pkg.$n", cls)
    private val own = AppEntry("Gnomon", "ai.talkingrock.gnomon", "ai.talkingrock.gnomon.MainActivity")

    @Test
    fun pinAppendsAtTheEnd() {
        val l = HomeLayout().pin(k("a")).pin(k("b")).pin(k("c"))
        assertEquals(listOf(app("a"), app("b"), app("c")), l.slots)
    }

    @Test
    fun pinTwiceKeepsOneEntry() {
        val l = HomeLayout().pin(k("a")).pin(k("a"))
        assertEquals(listOf(app("a")), l.slots)
        // An app that already sits in a folder is pinned too, so it is not added a second time.
        val f = layoutOf(folder("Games", "x", "y")).pin(k("x"))
        assertEquals(listOf(folder("Games", "x", "y")), f.slots)
    }

    @Test
    fun pinIsRefusedWhenTheCapIsReached() {
        var l = HomeLayout()
        for (i in 1..LayoutLimits.MAX_SLOTS) l = l.pin(k("a$i"))
        assertEquals(24, l.slots.size)
        assertTrue(l.isFull)
        assertSame(l, l.pin(k("extra")))
        // A folder is one slot, so a page of 23 apps and a folder is full as well.
        val withFolder = HomeLayout((1..23).map { app("b$it") } + folder("", "p", "q"))
        assertSame(withFolder, withFolder.pin(k("extra")))
    }

    @Test
    fun unpinRemovesOneEntryAndKeepsTheOrder() {
        val l = layoutOf(app("a"), app("b"), app("c"), app("d")).unpin(k("b"))
        assertEquals(listOf(app("a"), app("c"), app("d")), l.slots)
        assertEquals(l, l.unpin(k("missing")))
    }

    @Test
    fun moveReordersWithoutLosingAnyEntry() {
        val start = layoutOf(app("a"), app("b"), app("c"), app("d"), folder("F", "x", "y"))
        for (from in start.slots.indices) for (to in start.slots.indices) {
            val moved = start.move(from, to)
            assertEquals("from $from to $to", start.keys.sorted(), moved.keys.sorted())
            assertEquals(start.slots.size, moved.slots.size)
            assertEquals(start.slots[from], moved.slots[to])
        }
        assertEquals(listOf(app("b"), app("c"), app("a"), app("d")), layoutOf(app("a"), app("b"), app("c"), app("d")).move(0, 2).slots)
    }

    @Test
    fun moveToAnOutOfRangeSlotIsClamped() {
        val l = layoutOf(app("a"), app("b"), app("c"))
        assertEquals(listOf(app("b"), app("c"), app("a")), l.move(0, 99).slots)
        assertEquals(listOf(app("c"), app("a"), app("b")), l.move(2, -5).slots)
        assertSame(l, l.move(9, 0))
        assertSame(l, l.move(-1, 0))
    }

    @Test
    fun dropOnAnAppMakesAFolderInTheTargetSlot() {
        val l = layoutOf(app("a"), app("b"), app("c"))
        assertEquals(listOf(app("b"), folder("", "c", "a")), l.dropOn(0, 2).slots)
        assertEquals(listOf(folder("", "a", "c"), app("b")), l.dropOn(2, 0).slots)
        assertSame(l, l.dropOn(1, 1))
        // A folder is never dropped into anything: there is no nesting.
        val withFolder = layoutOf(folder("F", "x", "y"), app("a"))
        assertSame(withFolder, withFolder.dropOn(0, 1))
        // An app dropped on a folder joins it.
        assertEquals(listOf(folder("F", "x", "y", "a")), withFolder.dropOn(1, 0).slots)
    }

    @Test
    fun folderIsRefusedPastTwelveApps() {
        val names = (1..12).map { "m$it" }.toTypedArray()
        val full = layoutOf(folder("Big", *names), app("extra"))
        assertSame(full, full.dropOn(1, 0))
        assertSame(full, full.addToFolder(1, 0))
        val eleven = layoutOf(folder("Big", *names.take(11).toTypedArray()), app("extra"))
        assertEquals(12, (eleven.dropOn(1, 0).slots.single() as Slot.Folder).keys.size)
    }

    @Test
    fun folderDissolvesAtOneApp() {
        val removed = layoutOf(folder("F", "x", "y")).removeFromFolder(0, k("x"))
        assertEquals(listOf(app("y"), app("x")), removed.slots)
        val unpinned = layoutOf(app("a"), folder("F", "x", "y")).unpin(k("x"))
        assertEquals(listOf(app("a"), app("y")), unpinned.slots)
    }

    @Test
    fun emptyFolderDisappears() {
        assertEquals(emptyList<Slot>(), HomeLayout(listOf(Slot.Folder("Ghost", emptyList()))).normalized().slots)
        val l = layoutOf(app("a"), Slot.Folder("Ghost", emptyList())).reconcile(listOf(own, entry("a")), own.packageName)
        assertEquals(listOf(app("a")), l.slots)
    }

    @Test
    fun renameTrimsNormalisesAndCapsLength() {
        val l = layoutOf(folder("", "x", "y"))
        // "e" plus a combining acute accent becomes the single composed character.
        assertEquals("Café", (l.rename(0, "  Café  ").slots[0] as Slot.Folder).name)
        val long = "abcdefghij".repeat(4)
        assertEquals(24, (l.rename(0, long).slots[0] as Slot.Folder).name.length)
        // Characters outside the basic plane count as one character each and are never cut in half.
        val faces = "😀".repeat(30)
        val cut = (l.rename(0, faces).slots[0] as Slot.Folder).name
        assertEquals(24, cut.codePointCount(0, cut.length))
        assertSame(l, l.rename(5, "No such folder"))
    }

    @Test
    fun blankNameMeansTheDefaultName() {
        val l = layoutOf(folder("Games", "x", "y")).rename(0, "   \t ")
        assertEquals("", (l.slots[0] as Slot.Folder).name)
    }

    @Test
    fun reconcileDropsAnUninstalledApp() {
        val l = layoutOf(app("a"), app("gone"), folder("F", "x", "gone2", "y"))
        val installed = listOf(own, entry("a"), entry("x"), entry("y"))
        assertEquals(listOf(app("a"), folder("F", "x", "y")), l.reconcile(installed, own.packageName).slots)
    }

    @Test
    fun reconcileKeepsAnUpdatedAppWhoseClassWasRenamed() {
        val l = layoutOf(app("a"), folder("F", "x", "y"))
        val installed = listOf(own, entry("a", "pkg.a.NewMain"), entry("x"), entry("y"))
        val out = l.reconcile(installed, own.packageName)
        assertEquals(Slot.App("pkg.a/pkg.a.NewMain"), out.slots[0])
        assertEquals(folder("F", "x", "y"), out.slots[1])
    }

    @Test
    fun reconcileIgnoresAListWithoutTheLaunchersOwnEntry() {
        val l = layoutOf(app("a"), folder("F", "x", "y"))
        assertSame(l, l.reconcile(emptyList(), own.packageName))
        assertSame(l, l.reconcile(listOf(entry("a")), own.packageName))
    }

    @Test
    fun reconcileDissolvesAFolderLeftWithOneApp() {
        val l = layoutOf(app("a"), folder("F", "x", "y"))
        val out = l.reconcile(listOf(own, entry("a"), entry("y")), own.packageName)
        assertEquals(listOf(app("a"), app("y")), out.slots)
    }

    @Test
    fun noEntryEverAppearsTwice() {
        val dirty = HomeLayout(listOf(app("a"), app("a"), folder("F", "a", "b", "b", "c"), app("c")))
        val clean = dirty.normalized()
        assertEquals(clean.keys.distinct(), clean.keys)
        assertEquals(listOf(app("a"), folder("F", "b", "c")), clean.slots)
        assertTrue(clean.isValid())
    }

    @Test
    fun unfolderPutsAppAfterFolder() {
        val l = layoutOf(folder("F", "x", "y", "z"), app("w")).removeFromFolder(0, k("y"))
        assertEquals(listOf(folder("F", "x", "z"), app("y"), app("w")), l.slots)
        val unchanged = layoutOf(folder("F", "x", "y"))
        assertSame(unchanged, unchanged.removeFromFolder(0, k("nobody")))
        assertSame(unchanged, unchanged.removeFromFolder(3, k("x")))
    }
}
