package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Direction of the sun from the moon in the (right = increasing azimuth, up = zenith) frame, from plain geometry. */
internal object AstroGeo {
    private fun vec(azDeg: Double, elDeg: Double): DoubleArray {
        val az = Math.toRadians(azDeg)
        val el = Math.toRadians(elDeg)
        return doubleArrayOf(Math.cos(el) * Math.sin(az), Math.cos(el) * Math.cos(az), Math.sin(el))
    }

    /** Radians, from screen-up clockwise toward screen-right: the same convention as [Astro.MoonState.litDirection]. */
    fun sunDirectionFromMoon(utcMillis: Long, lat: Double, lon: Double, moon: Astro.MoonState): Double {
        val sun = Astro.sunPosition(utcMillis, lat, lon)
        val s = vec(sun.azimuth, sun.elevation)
        val az = Math.toRadians(moon.azimuth)
        val el = Math.toRadians(moon.elevation)
        val right = doubleArrayOf(Math.cos(az), -Math.sin(az), 0.0)
        val up = doubleArrayOf(-Math.sin(el) * Math.sin(az), -Math.sin(el) * Math.cos(az), Math.cos(el))
        val dx = s[0] * right[0] + s[1] * right[1] + s[2] * right[2]
        val dy = s[0] * up[0] + s[1] * up[1] + s[2] * up[2]
        return Math.atan2(dx, dy)
    }

    /** Smallest absolute difference between two angles in radians. */
    fun angleGap(a: Double, b: Double): Double {
        var d = (a - b) % (2 * Math.PI)
        if (d > Math.PI) d -= 2 * Math.PI
        if (d < -Math.PI) d += 2 * Math.PI
        return Math.abs(d)
    }
}

class AstroMoonTest {
    @Test
    fun illuminationMatchesReference() {
        var worst = 0.0
        for (r in AstroRef.moon) {
            val m = Astro.moonState(r.utcMillis, r.lat, r.lon)
            val err = Math.abs(m.illumination - r.illumination)
            worst = maxOf(worst, err)
            assertTrue("${r.place} illumination ${m.illumination} vs ${r.illumination}", err <= 0.01)
        }
        assertTrue(AstroRef.moon.size >= 12)
        println("MOON_MAX_ILLUMINATION_ERROR=" + "%.4f".format(worst) + " rows=" + AstroRef.moon.size)
    }

    @Test
    fun waxingFlagMatchesReference() {
        for (r in AstroRef.moon) {
            val m = Astro.moonState(r.utcMillis, r.lat, r.lon)
            assertEquals("${r.place} at ${r.utcMillis}", r.waxing, m.waxing)
        }
        assertTrue(AstroRef.moon.count { it.waxing } >= 3 && AstroRef.moon.count { !it.waxing } >= 3)
    }

    @Test
    fun phaseTimesMatchReference() {
        val names = listOf("new", "first_quarter", "full", "last_quarter")
        var worst = 0.0
        for (r in AstroRef.phases) {
            val found = Astro.nextPhase(r.utcMillis - 3 * 86_400_000L, names.indexOf(r.event))
            val errMin = Math.abs(found - r.utcMillis) / 60_000.0
            worst = maxOf(worst, errMin)
            assertTrue("${r.event} at ${r.utcMillis}: off by $errMin min", errMin <= 10.0)
        }
        assertTrue(AstroRef.phases.size >= 8)
        println("MOON_MAX_PHASE_ERROR_MIN=" + "%.2f".format(worst) + " rows=" + AstroRef.phases.size)
    }

    @Test
    fun litLimbPointsAtTheSunInBothHemispheres() {
        var checked = 0
        var south = 0
        val places = listOf(51.51 to -0.13, -33.87 to 151.21, 40.71 to -74.01, -54.8 to -68.3, 0.0 to 100.0)
        for ((lat, lon) in places) {
            for (h in 0 until 24 * 20) {
                val t = AstroRef.utc(java.time.LocalDate.of(2026, 5, 1), 0, 0) + h * 3_600_000L * 1
                val m = Astro.moonState(t, lat, lon)
                if (m.elevation < 5.0 || m.elevation > 85.0 || m.illumination < 0.05 || m.illumination > 0.95) continue
                val expected = AstroGeo.sunDirectionFromMoon(t, lat, lon, m)
                val gap = Math.toDegrees(AstroGeo.angleGap(expected, m.litDirection))
                assertTrue("lat $lat t=$t litDirection off by $gap degrees", gap < 4.0)
                checked++
                if (lat < 0) south++
            }
        }
        assertTrue("checked $checked", checked >= 100)
        assertTrue("southern $south", south >= 40)
    }
}
