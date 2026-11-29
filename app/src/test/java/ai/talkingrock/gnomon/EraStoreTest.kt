package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EraStoreTest {
    /** An in-memory stand-in for the device settings file that records every write. */
    private class FakeSettings(var value: String? = null) : EraSettings {
        val writes = mutableListOf<Pair<String, String>>()
        val reads = mutableListOf<String>()
        override fun read(key: String): String? { reads += key; return value }
        override fun write(key: String, value: String) { writes += key to value; this.value = value }
    }

    @Test
    fun choicePersistsAcrossStoreInstances() {
        val backing = FakeSettings()
        assertSame(Eras.default, EraStore(backing).load())
        for (era in Eras.all) {
            EraStore(backing).save(era)
            assertSame(era, EraStore(backing).load())
        }
    }

    @Test
    fun corruptOrUnknownStoredValueFallsBackToDefault() {
        for (bad in listOf(null, "", "nonsense", "FIELD16", "console8\n", "{\"era\":1}", "x".repeat(10_000))) {
            assertSame("stored=" + bad?.take(10), Eras.default, EraStore(FakeSettings(bad)).load())
        }
        val throwing = object : EraSettings {
            override fun read(key: String): String? = throw ClassCastException("not a string")
            override fun write(key: String, value: String) {}
        }
        assertSame(Eras.default, EraStore(throwing).load())
    }

    @Test
    fun storeWritesOnlyTheEraKey() {
        val backing = FakeSettings()
        val store = EraStore(backing)
        store.load()
        assertTrue(backing.writes.isEmpty())
        for (era in Eras.all) store.save(era)
        assertEquals(Eras.all.size, backing.writes.size)
        assertTrue(backing.writes.all { it.first == EraStore.KEY })
        assertEquals(Eras.all.map { it.id }, backing.writes.map { it.second })
        assertTrue(backing.reads.all { it == EraStore.KEY })
        // The stored value is the stable id and nothing else: no label, no time, no counter.
        assertTrue(backing.writes.all { (_, v) -> Eras.all.any { it.id == v } })
    }
}
