package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLayoutTest {
    private fun k(n: String) = "pkg.$n/pkg.$n.Main"
    private fun app(n: String) = Slot.App(k(n))
    private fun folder(name: String, vararg n: String) = Slot.Folder(name, n.map { k(it) })
    private fun layoutOf(vararg s: Slot?) = HomeLayout(s.toList())
    private fun entry(n: String, cls: String = "pkg.$n.Main") = AppEntry(n, "pkg.$n", cls)
    private val own = AppEntry("Gnomon", "ai.talkingrock.gnomon", "ai.talkingrock.gnomon.MainActivity")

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
        // The last app of a dissolved folder stays in the folder's own cell.
        assertEquals(app("y"), unpinned.at(1))
    }

    @Test
    fun emptyFolderDisappears() {
        assertEquals(emptyList<Slot>(), HomeLayout(listOf(Slot.Folder("Ghost", emptyList()))).normalized().slots)
        val l = layoutOf(app("a"), Slot.Folder("Ghost", emptyList())).reconcile(listOf(own, entry("a")), own.packageName)
        assertEquals(listOf(app("a")), l.slots)
        assertEquals(listOf(app("a")), layoutOf(app("a"), Slot.Folder("Ghost", emptyList())).normalized().slots)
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
        // The uninstalled app leaves a hole; nothing after it moves.
        assertEquals(listOf(app("a"), null, folder("F", "x", "y")), l.reconcile(installed, own.packageName).slots)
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
        // The remaining app sits in the folder's cell.
        assertEquals(listOf(app("a"), app("y")), out.slots)
    }

    @Test
    fun noEntryEverAppearsTwice() {
        val dirty = HomeLayout(listOf(app("a"), app("a"), folder("F", "a", "b", "b", "c"), app("c")))
        val clean = dirty.normalized()
        assertEquals(clean.keys.distinct(), clean.keys)
        // The duplicate of a leaves a hole at cell 1 and the duplicate of c a hole at cell 3 (trimmed at the end).
        assertEquals(listOf(app("a"), null, folder("F", "b", "c")), clean.slots)
        assertTrue(clean.isValid())
    }

    @Test
    fun unfolderPutsAppAfterFolder() {
        val l = layoutOf(folder("F", "x", "y", "z"), app("w")).removeFromFolder(0, k("y"))
        // The app takes the next empty cell after the folder: cell 1 is taken by w, so cell 2.
        assertEquals(listOf(folder("F", "x", "z"), app("w"), app("y")), l.slots)
        val roomy = layoutOf(folder("F", "x", "y", "z"), null, app("w")).removeFromFolder(0, k("y"))
        assertEquals(listOf(folder("F", "x", "z"), app("y"), app("w")), roomy.slots)
        val unchanged = layoutOf(folder("F", "x", "y"))
        assertSame(unchanged, unchanged.removeFromFolder(0, k("nobody")))
        assertSame(unchanged, unchanged.removeFromFolder(3, k("x")))
    }

    @Test
    fun pinTakesTheFirstEmptyCell() {
        assertEquals(listOf(app("a"), app("b"), app("c")), HomeLayout().pin(k("a")).pin(k("b")).pin(k("c")).slots)
        // A hole is filled before the end of the page is used.
        assertEquals(listOf(app("a"), app("b"), app("c")), layoutOf(app("a"), null, app("c")).pin(k("b")).slots)
        assertEquals(listOf(app("a"), app("b")), layoutOf(null, app("b")).pin(k("a")).slots)
    }

    @Test
    fun pinRefusedWhenNoCellIsEmpty() {
        val full = HomeLayout((1..24).map { app("f$it") })
        assertSame(full, full.pin(k("extra")))
        // One hole in a page of 24 cells takes the pin, in that cell.
        val holey = HomeLayout((1..24).map { if (it == 6) null else app("f$it") })
        val pinned = holey.pin(k("extra"))
        assertEquals(app("extra"), pinned.at(5))
        assertTrue(pinned.isFull)
    }

    @Test
    fun unpinLeavesAHoleAndMovesNothingElse() {
        val l = layoutOf(app("a"), app("b"), app("c"), app("d")).unpin(k("b"))
        assertEquals(listOf(app("a"), null, app("c"), app("d")), l.slots)
        // A hole at the end is not stored.
        assertEquals(listOf(app("a"), null, app("c")), l.unpin(k("d")).slots)
        assertEquals(HomeLayout(), layoutOf(app("a")).unpin(k("a")))
        assertEquals(l, l.unpin(k("missing")))
    }

    @Test
    fun moveToEmptyCellKeepsEveryEntry() {
        val start = layoutOf(app("a"), app("b"), null, null, folder("F", "x", "y"))
        for (from in 0 until GridCells.COUNT) for (to in 0 until GridCells.COUNT) {
            val moved = start.move(from, to)
            assertEquals("from $from to $to", start.keys.sorted(), moved.keys.sorted())
            if (start.at(from) != null && from != to) {
                assertEquals(start.at(from), moved.at(to))
                if (start.at(to) == null) assertEquals(null, moved.at(from))
            }
        }
        assertEquals(listOf(null, app("b"), app("c"), null, null, app("a")), layoutOf(app("a"), app("b"), app("c")).move(0, 5).slots)
    }

    @Test
    fun moveToOccupiedCellSwaps() {
        assertEquals(listOf(app("c"), app("b"), app("a")), layoutOf(app("a"), app("b"), app("c")).move(0, 2).slots)
        assertEquals(listOf(app("b"), app("a")), layoutOf(app("a"), app("b")).move(1, 0).slots)
    }

    @Test
    fun moveOutsideTheGridChangesNothing() {
        val l = layoutOf(app("a"), app("b"), null, app("d"))
        assertSame(l, l.move(0, GridCells.COUNT))
        assertSame(l, l.move(0, 99))
        assertSame(l, l.move(0, -1))
        assertSame(l, l.move(2, 0))
        assertSame(l, l.move(30, 0))
        assertSame(l, l.move(-1, 0))
        assertSame(l, l.move(1, 1))
    }

    @Test
    fun swapWithAFolderKeepsBothIntact() {
        val l = layoutOf(app("a"), folder("F", "x", "y"))
        assertEquals(listOf(folder("F", "x", "y"), app("a")), l.move(0, 1).slots)
        assertEquals(listOf(folder("F", "x", "y"), app("a")), l.move(1, 0).slots)
    }

    @Test
    fun dwellDropOnAppMakesFolderInItsCell() {
        val l = layoutOf(app("a"), null, app("c"))
        // The folder sits in the target's cell and the cell the app left is empty.
        assertEquals(listOf(null, null, folder("", "c", "a")), l.dropOn(0, 2).slots)
        val three = layoutOf(app("a"), app("b"), app("c"))
        assertEquals(listOf(folder("", "a", "c"), app("b")), three.dropOn(2, 0).slots)
        assertEquals(listOf(null, app("b"), folder("", "c", "a")), three.dropOn(0, 2).slots)
        // Dropping an app on an empty cell or on itself changes nothing here; moving is another rule.
        assertSame(l, l.dropOn(0, 1))
        assertSame(l, l.dropOn(0, 0))
        // An app dropped on a folder joins it, and its cell is left empty.
        val withFolder = layoutOf(folder("F", "x", "y"), null, app("b"), app("a"))
        assertEquals(listOf(folder("F", "x", "y", "a"), null, app("b")), withFolder.dropOn(3, 0).slots)
    }

    @Test
    fun dropWithoutDwellNeverMakesAFolder() {
        val l = layoutOf(app("a"), app("b"), app("c"))
        val out = resolveDrop(l, 0, 1, dwelled = false)
        assertEquals(listOf(app("b"), app("a"), app("c")), out.slots)
        assertTrue(out.slots.none { it is Slot.Folder })
        // The same drop after the pause makes the folder.
        assertTrue(resolveDrop(l, 0, 1, dwelled = true).slots.any { it is Slot.Folder })
    }

    @Test
    fun folderNeverNestsInAFolder() {
        val l = layoutOf(folder("F", "x", "y"), folder("G", "p", "q"))
        assertSame(l, l.dropOn(0, 1))
        assertSame(l, l.addToFolder(0, 1))
        assertEquals(listOf(folder("G", "p", "q"), folder("F", "x", "y")), resolveDrop(l, 0, 1, dwelled = true).slots)
        // A folder dropped on an app swaps with it, however long it was held.
        val mixed = layoutOf(folder("F", "x", "y"), app("a"))
        assertEquals(listOf(app("a"), folder("F", "x", "y")), resolveDrop(mixed, 0, 1, dwelled = true).slots)
    }

    @Test
    fun dwellDropOnFullFolderChangesNothing() {
        val names = (1..12).map { "m$it" }.toTypedArray()
        val full = layoutOf(folder("Big", *names), app("extra"))
        assertSame(full, resolveDrop(full, 1, 0, dwelled = true))
        assertSame(full, full.dropOn(1, 0))
        assertSame(full, full.addAppToFolder(0, k("extra")))
    }

    @Test
    fun dissolvedFolderLeavesAppInItsCell() {
        val l = layoutOf(null, app("a"), folder("F", "x", "y"), app("b"))
        assertEquals(listOf(null, app("a"), app("y"), app("b")), l.unpin(k("x")).slots)
        assertEquals(app("y"), l.unpin(k("x")).at(2))
        val r = l.reconcile(listOf(own, entry("a"), entry("y"), entry("b")), own.packageName)
        assertEquals(listOf(null, app("a"), app("y"), app("b")), r.slots)
    }

    @Test
    fun removedAppTakesNextCellAfterFolder() {
        val l = layoutOf(null, app("a"), app("b"), folder("F", "x", "y", "z"))
        assertEquals(listOf(null, app("a"), app("b"), folder("F", "x", "z"), app("y")), l.removeFromFolder(3, k("y")).slots)
        // The search wraps round the page: only cell 0 is empty here.
        val wrap = HomeLayout(listOf(null, app("a"), app("b"), folder("F", "x", "y", "z")) + (1..20).map { app("f$it") })
        assertEquals(24, wrap.slots.size)
        val out = wrap.removeFromFolder(3, k("y"))
        assertEquals(app("y"), out.at(0))
        assertEquals(folder("F", "x", "z"), out.at(3))
    }

    @Test
    fun removeFromFolderRefusedWhenGridFull() {
        val full = HomeLayout((1..23).map { app("f$it") } + folder("F", "x", "y"))
        assertTrue(full.isFull)
        assertSame(full, full.removeFromFolder(23, k("x")))
    }

    @Test
    fun reconcileLeavesHolesNeverCompacts() {
        val l = layoutOf(app("a"), app("gone"), app("b"), app("gone2"), app("c"))
        val out = l.reconcile(listOf(own, entry("a"), entry("b"), entry("c")), own.packageName)
        assertEquals(listOf(app("a"), null, app("b"), null, app("c")), out.slots)
        val tail = layoutOf(app("a"), app("gone"), app("b"), app("gone2")).reconcile(listOf(own, entry("a"), entry("b")), own.packageName)
        assertEquals(listOf(app("a"), null, app("b")), tail.slots)
    }

    @Test
    fun addUnpinnedAppToFolderPinsIt() {
        val l = layoutOf(folder("F", "x", "y"), app("a"))
        val out = l.addAppToFolder(0, k("n"))
        assertEquals(listOf(folder("F", "x", "y", "n"), app("a")), out.slots)
        // It needs no free cell: a full page takes it too.
        val full = HomeLayout(listOf(folder("F", "x", "y")) + (1..23).map { app("f$it") })
        assertTrue(full.isFull)
        assertEquals(3, (full.addAppToFolder(0, k("n")).at(0) as Slot.Folder).keys.size)
        assertSame(l, l.addAppToFolder(0, k("x")))
        assertSame(l, l.addAppToFolder(1, k("n")))
    }

    @Test
    fun addPinnedAppToFolderMovesIt() {
        val l = layoutOf(folder("F", "x", "y"), app("a"), app("b"))
        assertEquals(listOf(folder("F", "x", "y", "a"), null, app("b")), l.addAppToFolder(0, k("a")).slots)
        // An app taken out of another folder leaves it; a folder left with one app dissolves in place.
        val two = layoutOf(folder("F", "x", "y"), folder("G", "p", "q"))
        assertEquals(listOf(folder("F", "x", "y", "p"), app("q")), two.addAppToFolder(0, k("p")).slots)
    }
}
