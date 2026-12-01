package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutStoreTest {
    private class FakeSettings : EraSettings {
        val values = linkedMapOf<String, String>()
        val writes = mutableListOf<String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { writes += key; values[key] = value }
    }

    private val layout = HomeLayout(listOf(Slot.App("p.a/p.a.M"), Slot.Folder("Work", listOf("p.b/p.b.M", "p.c/p.c.M"))))

    @Test
    fun saveThenLoadReturnsTheLayout() {
        val settings = FakeSettings()
        LayoutStore(settings).save(layout)
        assertEquals(layout, LayoutStore(settings).load())
    }

    @Test
    fun usesOneKeyAndLeavesTheEraKeyAlone() {
        val settings = FakeSettings()
        EraStore(settings).save(Eras.all.first { it.id != Eras.default.id })
        val eraBefore = settings.values.getValue(EraStore.KEY)
        LayoutStore(settings).save(layout)
        LayoutStore(settings).save(layout.pin("p.d/p.d.M"))
        assertEquals(eraBefore, settings.values[EraStore.KEY])
        assertEquals(setOf(EraStore.KEY, LayoutStore.KEY), settings.values.keys)
        assertEquals("home_layout", LayoutStore.KEY)
        assertEquals(listOf(EraStore.KEY, LayoutStore.KEY, LayoutStore.KEY), settings.writes)
        // Saving the era afterwards leaves the layout alone as well.
        val stored = settings.values.getValue(LayoutStore.KEY)
        EraStore(settings).save(Eras.default)
        assertEquals(stored, settings.values[LayoutStore.KEY])
    }

    @Test
    fun aThrowingStoreLoadsAsEmpty() {
        val throwing = object : EraSettings {
            override fun read(key: String): String? = throw ClassCastException("not a string")
            override fun write(key: String, value: String) {}
        }
        assertEquals(HomeLayout(), LayoutStore(throwing).load())
    }

    @Test
    fun missingValueLoadsAsEmpty() {
        val settings = FakeSettings()
        assertEquals(HomeLayout(), LayoutStore(settings).load())
        settings.values[LayoutStore.KEY] = "garbage"
        assertEquals(HomeLayout(), LayoutStore(settings).load())
        assertTrue(settings.writes.isEmpty())
        assertSame(Eras.default, EraStore(settings).load())
    }
}
