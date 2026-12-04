package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** The published-reference table (JPL DE421 through Skyfield): see tools/gen_astro_reference.py. */
internal object AstroRef {
    class SunRow(
        val place: String, val lat: Double, val lon: Double, val date: LocalDate, val offsetMin: Int,
        val sunrise: Int?, val sunset: Int?, val state: String,
    )

    class MoonRow(val place: String, val lat: Double, val lon: Double, val utcMillis: Long, val illumination: Double, val waxing: Boolean)

    class PhaseRow(val utcMillis: Long, val event: String)

    private fun lines(): List<List<String>> {
        val stream = AstroRef::class.java.classLoader!!.getResourceAsStream("astro_reference.tsv")
            ?: error("astro_reference.tsv is not on the test classpath")
        return stream.bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
    }

    private fun minutes(hm: String): Int? = if (hm == "-") null else hm.substring(0, 2).toInt() * 60 + hm.substring(3, 5).toInt()

    private fun instant(text: String): Long = java.time.Instant.parse(text).toEpochMilli()

    val sun: List<SunRow> = lines().filter { it[0] == "sun" }.map {
        SunRow(it[1], it[2].toDouble(), it[3].toDouble(), LocalDate.parse(it[4]), it[5].toInt(), minutes(it[6]), minutes(it[7]), it[8])
    }
    val moon: List<MoonRow> = lines().filter { it[0] == "moon" }.map {
        MoonRow(it[1], it[2].toDouble(), it[3].toDouble(), instant(it[4]), it[5].toDouble(), it[6] == "1")
    }
    val phases: List<PhaseRow> = lines().filter { it[0] == "phase" }.map { PhaseRow(instant(it[1]), it[2]) }

    fun utc(date: LocalDate, hour: Int, minute: Int): Long = date.atTime(hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli()
}

class AstroSunTest {
    private fun stateName(s: Astro.DayState) = when (s) {
        Astro.DayState.NORMAL -> "normal"
        Astro.DayState.POLAR_DAY -> "polar_day"
        Astro.DayState.POLAR_NIGHT -> "polar_night"
    }

    private fun day(r: AstroRef.SunRow) = Astro.sunDay(r.date.year, r.date.monthValue, r.date.dayOfMonth, r.lat, r.lon, r.offsetMin)

    @Test
    fun sunriseSunsetMatchReferenceTable() {
        var worst = 0.0
        var compared = 0
        for (r in AstroRef.sun) {
            val d = day(r)
            if (Math.abs(r.lat) > 70.0 || r.state != "normal") continue
            assertEquals(r.place + " " + r.date, "normal", stateName(d.state))
            val dr = Math.abs(d.sunriseMinute - r.sunrise!!)
            val ds = Math.abs(d.sunsetMinute - r.sunset!!)
            // The table holds whole minutes, so half a minute of rounding is not the algorithm's error.
            assertTrue("${r.place} ${r.date} sunrise off by $dr min", dr <= 2.0)
            assertTrue("${r.place} ${r.date} sunset off by $ds min", ds <= 2.0)
            worst = maxOf(worst, dr, ds)
            compared++
        }
        assertTrue("compared $compared rows", compared >= 14)
        println("SUN_MAX_ERROR_MIN=" + "%.2f".format(worst) + " rows=" + compared)
    }

    @Test
    fun polarStateMatchesReference() {
        var polar = 0
        for (r in AstroRef.sun) {
            assertEquals(r.place + " " + r.date, r.state, stateName(day(r).state))
            if (r.state != "normal") polar++
        }
        assertTrue("polar rows $polar", polar >= 4)
    }

    /** An independent way to the same answer: scan the elevation every minute for horizon crossings, then bisect. */
    @Test
    fun eventsAgreeWithElevationBisection() {
        val cases = listOf(
            Triple(51.51, -0.13, LocalDate.of(2026, 3, 20)), Triple(-33.87, 151.21, LocalDate.of(2026, 12, 21)),
            Triple(35.68, 139.69, LocalDate.of(2026, 9, 22)), Triple(64.15, -21.94, LocalDate.of(2026, 5, 15)),
            Triple(-54.8, -68.3, LocalDate.of(2026, 6, 21)), Triple(0.0, 100.0, LocalDate.of(2026, 7, 4)),
        )
        for ((lat, lon, date) in cases) {
            val offset = Math.round(lon / 15.0).toInt() * 60
            val d = Astro.sunDay(date.year, date.monthValue, date.dayOfMonth, lat, lon, offset)
            assertEquals(Astro.DayState.NORMAL, d.state)
            val midnight = AstroRef.utc(date, 0, 0) - offset * 60_000L
            fun elev(min: Double) = Astro.sunPosition(midnight + (min * 60_000.0).toLong(), lat, lon).elevation - Astro.HORIZON
            var rise = Double.NaN
            var set = Double.NaN
            for (m in 0 until 1439) {
                val a = elev(m.toDouble())
                val b = elev(m + 1.0)
                if (a < 0 && b >= 0 || a >= 0 && b < 0) {
                    var lo = m.toDouble()
                    var hi = m + 1.0
                    repeat(30) { val mid = (lo + hi) / 2; if ((elev(mid) >= 0) == (b >= 0)) hi = mid else lo = mid }
                    if (b >= 0) rise = hi else set = hi
                }
            }
            assertEquals("sunrise at $lat,$lon $date", rise, d.sunriseMinute, 1.0)
            assertEquals("sunset at $lat,$lon $date", set, d.sunsetMinute, 1.0)
            assertTrue(d.sunriseMinute < d.noonMinute && d.noonMinute < d.sunsetMinute)
        }
    }

    @Test
    fun southernNoonSunStandsInTheNorthSky() {
        // Sydney, -33.87: the sun is never south of the zenith at noon (its declination stays within 23.5 degrees).
        for (date in listOf(LocalDate.of(2026, 6, 21), LocalDate.of(2026, 12, 21), LocalDate.of(2026, 3, 20))) {
            val offset = 600
            val d = Astro.sunDay(date.year, date.monthValue, date.dayOfMonth, -33.87, 151.21, offset)
            val noon = AstroRef.utc(date, 0, 0) - offset * 60_000L + (d.noonMinute * 60_000.0).toLong()
            val p = Astro.sunPosition(noon, -33.87, 151.21)
            val off = Math.min(p.azimuth, 360.0 - p.azimuth)
            assertTrue("$date azimuth ${p.azimuth}", off < 2.0)
            assertTrue("$date elevation ${p.elevation}", p.elevation > 25.0)
        }
        // And the mirror in London: the noon sun is due south.
        val d = Astro.sunDay(2026, 6, 21, 51.51, -0.13, 60)
        val noon = AstroRef.utc(LocalDate.of(2026, 6, 21), 0, 0) - 3_600_000L + (d.noonMinute * 60_000.0).toLong()
        assertEquals(180.0, Astro.sunPosition(noon, 51.51, -0.13).azimuth, 2.0)
        assertNotEquals(0.0, Astro.sunPosition(noon, 51.51, -0.13).elevation, 1.0)
    }
}
