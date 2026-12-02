package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutCodecTest {
    private fun sample() = HomeLayout(
        listOf(
            Slot.App("pkg.a/pkg.a.Main"),
            Slot.Folder("Games", listOf("pkg.b/pkg.b.Main", "pkg.c/pkg.c.Main")),
            Slot.App("pkg.d/pkg.d.Main"),
            Slot.Folder("", listOf("pkg.e/pkg.e.Main", "pkg.f/pkg.f.Main", "pkg.g/pkg.g.Main")),
        ),
    )

    @Test
    fun roundTripKeepsOrderFoldersAndNames() {
        val l = sample()
        val back = LayoutCodec.decode(LayoutCodec.encode(l))
        assertEquals(l, back)
        assertEquals("Games", (back.slots[1] as Slot.Folder).name)
        assertEquals("", (back.slots[3] as Slot.Folder).name)
    }

    @Test
    fun namesWithSeparatorsAndNonLatinTextRoundTrip() {
        val names = listOf("tab\there", "line\nbreak", "100% sure", "%41 not A", "مرحبا", "日本語", "😀 face", "a\r\nb")
        for (n in names) {
            val l = HomeLayout(listOf(Slot.Folder(n.trim(), listOf("p.x/p.x.M", "p.y/p.y.M"))))
            val text = LayoutCodec.encode(l)
            assertTrue("a line separator leaked into the text for '$n'", text.lines().size == 2)
            assertEquals(n.trim(), (LayoutCodec.decode(text).slots.single() as Slot.Folder).name)
        }
    }

    @Test
    fun unknownVersionResolvesToEmpty() {
        val text = LayoutCodec.encode(sample())
        assertEquals(HomeLayout(), LayoutCodec.decode(text.replaceFirst("gnomon-layout 2", "gnomon-layout 3")))
        assertEquals(HomeLayout(), LayoutCodec.decode(text.replaceFirst("gnomon-layout 2", "something else")))
    }

    @Test
    fun emptyLayoutRoundTrips() {
        assertEquals(HomeLayout(), LayoutCodec.decode(LayoutCodec.encode(HomeLayout())))
        assertEquals("gnomon-layout 2", LayoutCodec.encode(HomeLayout()))
    }

    @Test
    fun corruptTextDecodesToEmpty() {
        val good = LayoutCodec.encode(sample())
        val bad = listOf(
            null, "", "\n", "gnomon-layout 2\nZ\tx", "gnomon-layout 2\nA", "gnomon-layout 2\nA\t0\ta\tb",
            "gnomon-layout 2\nF\t0\tonly-a-name", "gnomon-layout 2\nA\t0\tbroken%zz", "gnomon-layout 2\nA\t0\tcut%4",
            "gnomon-layout 2\nA\tnot-a-number\tp.a/p.a.M", "gnomon-layout 2\nA\tp.a/p.a.M",
            "gnomon-layout 1\nZ\tx", "gnomon-layout 1\nA", "gnomon-layout 1\nA\ta\tb", "gnomon-layout 1\nF\tonly-a-name",
            good.substring(0, good.length / 2) + "%", "\u0000\u0001\u0002", "x".repeat(100_000),
        )
        for (b in bad) assertEquals("input: " + b?.take(30), HomeLayout(), LayoutCodec.decode(b))
    }
}
