package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stored text of version 1 (an ordered list) still loads, in cells 0 up; version 2 (a cell per entry) is what is written. */
class LayoutMigrationTest {
    private val a = "p.a/p.a.M"
    private val b = "p.b/p.b.M"
    private val c = "p.c/p.c.M"
    private val d = "p.d/p.d.M"

    @Test
    fun versionOneLoadsInCellsZeroUp() {
        val v1 = "gnomon-layout 1\nA\t$a\nF\tGames\t$b\t$c\nA\t$d"
        val out = LayoutCodec.decode(v1)
        assertEquals(listOf(Slot.App(a), Slot.Folder("Games", listOf(b, c)), Slot.App(d)), out.slots)
        assertEquals(Slot.App(a), out.at(0))
        assertEquals(Slot.App(d), out.at(2))
    }

    @Test
    fun versionOneFolderKeepsItsKeys() {
        val v1 = "gnomon-layout 1\nF\t\t$a\t$b\t$c"
        val folder = LayoutCodec.decode(v1).at(0) as Slot.Folder
        assertEquals("", folder.name)
        assertEquals(listOf(a, b, c), folder.keys)
    }

    @Test
    fun duplicateCellIsReseatedNotDropped() {
        val v2 = "gnomon-layout 2\nA\t3\t$a\nA\t3\t$b\nF\t3\tX\t$c\t$d"
        val out = LayoutCodec.decode(v2)
        assertEquals(Slot.App(a), out.at(3))
        // The two that lost the cell take the first empty cells, in file order. Nothing is dropped.
        assertEquals(Slot.App(b), out.at(0))
        assertEquals(Slot.Folder("X", listOf(c, d)), out.at(1))
        assertEquals(listOf(a, b, c, d).sorted(), out.keys.sorted())
    }

    @Test
    fun outOfRangeCellIsReseated() {
        val v2 = "gnomon-layout 2\nA\t24\t$a\nA\t-1\t$b\nA\t99\t$c\nA\t5\t$d"
        val out = LayoutCodec.decode(v2)
        assertEquals(Slot.App(d), out.at(5))
        assertEquals(Slot.App(a), out.at(0))
        assertEquals(Slot.App(b), out.at(1))
        assertEquals(Slot.App(c), out.at(2))
        assertEquals(4, out.keys.size)
    }

    @Test
    fun versionTwoRoundTripKeepsHoles() {
        val l = HomeLayout(listOf(null, Slot.App(a), null, null, Slot.Folder("Work", listOf(b, c)), null, Slot.App(d)))
        val text = LayoutCodec.encode(l)
        val back = LayoutCodec.decode(text)
        assertEquals(l, back)
        assertEquals(null, back.at(0))
        assertEquals(Slot.App(d), back.at(6))
        // The far corner survives too.
        val corner = HomeLayout(List(23) { null } + Slot.App(a))
        assertEquals(corner, LayoutCodec.decode(LayoutCodec.encode(corner)))
        assertEquals(Slot.App(a), LayoutCodec.decode(LayoutCodec.encode(corner)).at(23))
    }

    @Test
    fun writerAlwaysWritesVersionTwo() {
        val migrated = LayoutCodec.decode("gnomon-layout 1\nA\t$a\nA\t$b")
        val text = LayoutCodec.encode(migrated)
        assertTrue(text, text.startsWith("gnomon-layout 2\n"))
        assertEquals("gnomon-layout 2\nA\t0\t$a\nA\t1\t$b", text)
        assertTrue(LayoutCodec.encode(HomeLayout()).startsWith("gnomon-layout 2"))
        assertEquals(migrated, LayoutCodec.decode(text))
    }
}
