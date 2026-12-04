package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The two bundled tables, read from the asset folder (the unit test working directory is the app module). */
internal object PlaceData {
    private fun asset(name: String): String {
        val f = listOf("src/main/assets/$name", "app/src/main/assets/$name").map(::File).firstOrNull { it.exists() }
            ?: error("asset $name not found from ${File(".").absolutePath}")
        return f.readText()
    }

    val zonesText: String by lazy { asset("places_zones.tsv") }
    val citiesText: String by lazy { asset("places_cities.tsv") }
    val zones: ZoneTable by lazy { ZoneTable.parse(zonesText) }
    val cities: CityTable by lazy { CityTable.parse(citiesText) }
}

class PlaceTest {
    /**
     * Ids the table deliberately does not hold: fixed-offset, system-v and generic ids that name no place. Each one is
     * asserted ABSENT below, so this list cannot quietly grow into a way to skip an id that should resolve.
     */
    private val unresolvedOnPurpose = setOf(
        "UTC", "UCT", "GMT", "GMT0", "Greenwich", "Universal", "Zulu", "Etc/UTC", "Etc/UCT", "Etc/GMT", "Etc/GMT0",
        "Etc/Greenwich", "Etc/Universal", "Etc/Zulu", "Etc/GMT+0", "Etc/GMT-0",
    )

    private fun isFixedOrGeneric(id: String) =
        id.startsWith("Etc/") || id.startsWith("SystemV/") || id in unresolvedOnPurpose || Regex("^(EST|MST|HST|EST5EDT|CST6CDT|MST7MDT|PST8PDT|WET|CET|MET|EET)$").matches(id)

    @Test
    fun everyZoneIdResolvesOrIsListedAsUnresolved() {
        val ids = java.time.ZoneId.getAvailableZoneIds()
        assertTrue("the JVM lists ${ids.size} ids", ids.size > 400)
        val unresolved = ids.filter { PlaceData.zones.find(it) == null }.sorted()
        val surprising = unresolved.filter { !isFixedOrGeneric(it) }
        assertTrue("zone ids with no table row and no reason: $surprising", surprising.isEmpty())
        // Negative control for the list: every listed id must really be absent from the table.
        for (id in unresolvedOnPurpose) assertNull("$id is listed as unresolved but resolves", PlaceData.zones.find(id))
        // Positive controls: well-known places resolve.
        for (id in listOf("Europe/London", "America/Chicago", "Asia/Kolkata", "Australia/Sydney", "Asia/Kashgar", "America/Montreal")) {
            assertNotNull(id, PlaceData.zones.find(id))
        }
    }

    @Test
    fun zoneTableRowsAreInRange() {
        val rows = PlaceData.zones.rows
        assertTrue("rows ${rows.size}", rows.size >= 440)
        assertEquals("ids are unique", rows.size, rows.map { it.id }.toSet().size)
        for (r in rows) {
            assertTrue(r.id, r.lat in -90.0..90.0 && r.lon in -180.0..180.0)
            assertTrue(r.id, r.id.isNotBlank() && r.id.all { it.code in 33..126 })
        }
        val london = PlaceData.zones.find("Europe/London")!!
        assertEquals(51.51, london.lat, 0.5)
        assertEquals(-0.13, london.lon, 0.5)
        val sydney = PlaceData.zones.find("Australia/Sydney")!!
        assertTrue("southern zone point", sydney.lat < -30.0 && sydney.lon > 150.0)
    }

    @Test
    fun unresolvedZoneGivesNoPlace() {
        for (id in listOf(null, "", "UTC", "GMT", "Etc/GMT+5", "GMT+05:00", "Nowhere/Land", " Europe/London", "europe/london")) {
            assertNull("zone=$id", Places.resolve(id, null, PlaceData.zones))
        }
        val p = Places.resolve("Europe/London", null, PlaceData.zones)!!
        assertEquals(PlaceSource.ZONE, p.source)
    }

    @Test
    fun pickedPlaceBeatsZone() {
        val kashgar = Place("Kashgar", 39.47, 75.99, PlaceSource.PICKED)
        val picked = Places.resolve("Asia/Shanghai", kashgar, PlaceData.zones)!!
        assertEquals("Kashgar", picked.name)
        assertEquals(PlaceSource.PICKED, picked.source)
        assertEquals(39.47, picked.lat, 1e-9)
        val byZone = Places.resolve("Asia/Shanghai", null, PlaceData.zones)!!
        assertEquals(PlaceSource.ZONE, byZone.source)
        assertTrue("the two points differ by thousands of km", Math.abs(byZone.lon - picked.lon) > 20.0)
        // A pick holds even where no zone resolves.
        assertEquals("Kashgar", Places.resolve("UTC", kashgar, PlaceData.zones)!!.name)
    }

    @Test
    fun corruptStoredPlaceFallsBackToZone() {
        val bad = listOf(
            "", " ", "x", "a|b|c", "Oslo|91|10", "Oslo|-91|10", "Oslo|59|181", "Oslo|59|-181", "Oslo|NaN|10", "Oslo|59|Infinity",
            "|59|10", "Oslo|59", "Oslo|59|10|extra", "Oslo|59.9138|10.7522", "x".repeat(10_000), "Os|lo|59|10",
        )
        for (raw in bad) {
            val picked = PlaceStore(MapSettings(raw)).load()
            assertNull("stored=${raw.take(20)}", picked)
            val p = Places.resolve("Europe/London", picked, PlaceData.zones)!!
            assertEquals(PlaceSource.ZONE, p.source)
        }
        val throwing = object : EraSettings {
            override fun read(key: String): String? = throw ClassCastException("not a string")
            override fun write(key: String, value: String) {}
        }
        assertNull(PlaceStore(throwing).load())
        assertNotNull("a good value still loads", PlaceStore(MapSettings("Oslo|59.91|10.75")).load())
    }

    @Test
    fun cityListIsAsciiAndInRange() {
        val rows = PlaceData.cities.rows
        assertTrue("rows ${rows.size}", rows.size >= 7000)
        for (r in rows) {
            assertTrue(r.name, r.name.isNotBlank() && r.name.all { it.code in 32..126 } && !r.name.startsWith("#"))
            assertTrue(r.name, r.lat in -90.0..90.0 && r.lon in -180.0..180.0)
        }
        assertTrue(PlaceData.cities.search("tromso", 5).isNotEmpty())
        assertTrue(PlaceData.cities.search("zzzzqq", 5).isEmpty())
        assertTrue("search is bounded", PlaceData.cities.search("a", 30).size <= 30)
    }
}
