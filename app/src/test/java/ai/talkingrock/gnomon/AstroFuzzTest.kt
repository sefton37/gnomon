package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Random

class AstroFuzzTest {
    @Test
    fun fuzzInvariantsHoldAndHitsAreCounted() {
        val rnd = Random(658)
        var samples = 0
        var polar = 0
        var south = 0
        var moonUp = 0
        var mirror = 0
        var failures = 0
        fun check(ok: Boolean, what: () -> String) {
            if (!ok) { failures++; if (failures <= 5) println("FUZZ_FAIL " + what()) }
        }
        val start = LocalDate.of(2026, 1, 1).toEpochDay()
        repeat(6000) {
            // Latitudes are drawn so the poles and the temperate zones are both common; longitudes cover the globe.
            val lat = if (it % 4 == 0) (if (rnd.nextBoolean()) 1 else -1) * (62.0 + rnd.nextDouble() * 28.0) else rnd.nextDouble() * 180.0 - 90.0
            val lon = rnd.nextDouble() * 360.0 - 180.0
            val date = LocalDate.ofEpochDay(start + rnd.nextInt(365))
            val offset = Math.round(lon / 15.0).toInt() * 60
            val midnight = AstroRef.utc(date, 0, 0) - offset * 60_000L
            val t = midnight + rnd.nextInt(1440) * 60_000L
            samples++
            if (lat < 0) south++

            val sun = Astro.sunPosition(t, lat, lon)
            check(sun.elevation in -90.0..90.0 && sun.azimuth >= 0.0 && sun.azimuth < 360.0) { "sun range $lat $lon $t" }

            val d = Astro.sunDay(date.year, date.monthValue, date.dayOfMonth, lat, lon, offset)
            var lo = 99.0
            var hi = -99.0
            for (m in 0 until 1440 step 4) {
                val e = Astro.sunPosition(midnight + m * 60_000L, lat, lon).elevation
                lo = minOf(lo, e); hi = maxOf(hi, e)
            }
            when (d.state) {
                Astro.DayState.POLAR_DAY -> { polar++; check(lo > Astro.HORIZON - 0.3) { "polar day min $lo at $lat $date" } }
                Astro.DayState.POLAR_NIGHT -> { polar++; check(hi < Astro.HORIZON + 0.3) { "polar night max $hi at $lat $date" } }
                Astro.DayState.NORMAL -> {
                    check(hi > Astro.HORIZON - 0.3 && lo < Astro.HORIZON + 0.3) { "normal day range $lo..$hi at $lat $date" }
                    check(d.sunriseMinute < d.noonMinute && d.noonMinute < d.sunsetMinute) { "order at $lat $lon $date" }
                    for (ev in listOf(d.sunriseMinute, d.sunsetMinute)) {
                        val e = Astro.sunPosition(midnight + (ev * 60_000.0).toLong(), lat, lon).elevation
                        check(Math.abs(e - Astro.HORIZON) < 0.1) { "event elevation $e at $lat $lon $date" }
                    }
                }
            }

            val moon = Astro.moonState(t, lat, lon)
            check(moon.illumination in 0.0..1.0 && moon.elevation in -90.0..90.0 && moon.azimuth >= 0.0 && moon.azimuth < 360.0) { "moon range" }
            if (moon.elevation > 0.0) {
                moonUp++
                if (moon.elevation < 85.0 && moon.illumination in 0.05..0.95) {
                    val gap = Math.toDegrees(AstroGeo.angleGap(AstroGeo.sunDirectionFromMoon(t, lat, lon, moon), moon.litDirection))
                    check(gap < 4.0) { "lit side off by $gap at $lat $lon $t" }
                    // The mirror case: the same instant and longitude seen from the opposite hemisphere must agree with geometry too.
                    val other = Astro.moonState(t, -lat, lon)
                    if (other.elevation in 0.0..85.0 && other.illumination in 0.05..0.95) {
                        val gap2 = Math.toDegrees(AstroGeo.angleGap(AstroGeo.sunDirectionFromMoon(t, -lat, lon, other), other.litDirection))
                        check(gap2 < 4.0) { "mirror lit side off by $gap2 at ${-lat} $lon $t" }
                        mirror++
                    }
                }
            }
        }
        val line = "FUZZ_HITS samples=$samples polar=$polar south=$south moonup=$moonUp mirror=$mirror failures=$failures"
        println(line)
        assertEquals(0, failures)
        assertTrue(line, samples >= 1000 && polar > 0 && south > 0 && moonUp > 0 && mirror > 0)
    }
}
