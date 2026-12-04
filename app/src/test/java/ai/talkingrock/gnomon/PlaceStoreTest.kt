package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** An in-memory stand-in for the settings file that records every read and write. */
internal class MapSettings(initialPlace: String? = null) : EraSettings {
    val values = HashMap<String, String>().also { m -> initialPlace?.let { m[PlaceStore.KEY] = it } }
    val writes = mutableListOf<Pair<String, String>>()
    val reads = mutableListOf<String>()
    override fun read(key: String): String? { reads += key; return values[key] }
    override fun write(key: String, value: String) { writes += key to value; values[key] = value }
}

class PlaceStoreTest {
    @Test
    fun placeAndEraKeysAreIndependent() {
        val backing = MapSettings()
        val eras = EraStore(backing)
        val places = PlaceStore(backing)
        assertNull(places.load())
        eras.save(EraConsole8)
        assertNull("saving an era leaves the place alone", places.load())
        places.save(Place("Tromso", 69.6492, 18.9553, PlaceSource.PICKED))
        assertSame("saving a place leaves the era alone", EraConsole8, eras.load())
        assertEquals("Tromso", places.load()!!.name)
        eras.save(EraHome4)
        assertEquals("Tromso", places.load()!!.name)
        places.clear()
        assertNull(places.load())
        assertSame(EraHome4, eras.load())
        assertTrue("two different keys", EraStore.KEY != PlaceStore.KEY)
    }

    @Test
    fun storeWritesOnlyThePlaceKeyRoundedToHundredth() {
        val backing = MapSettings()
        val store = PlaceStore(backing)
        store.load()
        assertTrue(backing.writes.isEmpty())
        store.save(Place("Oslo", 59.913869, 10.752245, PlaceSource.PICKED))
        assertEquals(listOf(PlaceStore.KEY to "Oslo|59.91|10.75"), backing.writes)
        store.save(Place("Quito", -0.1807, -78.4678, PlaceSource.PICKED))
        assertEquals("Quito|-0.18|-78.47", backing.writes.last().second)
        assertTrue(backing.writes.all { it.first == PlaceStore.KEY })
        assertTrue(backing.reads.all { it == PlaceStore.KEY })
        val back = store.load()!!
        assertEquals(-0.18, back.lat, 1e-9)
        assertEquals(PlaceSource.PICKED, back.source)
        // A zone-derived place is never written: only a pick is stored.
        val before = backing.writes.size
        store.save(Place("Europe/London", 51.51, -0.13, PlaceSource.ZONE))
        assertEquals(before, backing.writes.size)
    }
}
