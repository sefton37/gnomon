package ai.talkingrock.gnomon

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/**
 * The real sun and moon, as pure functions of a UTC instant and a place: nothing here reads the clock, the time zone or
 * a chance source, and nothing is stored.
 *
 * Sources, all implemented from the published formulas (no code copied):
 *  - Sun: the NOAA solar position equations (the Global Monitoring Laboratory solar calculator), which are Meeus,
 *    Astronomical Algorithms, 2nd ed., chapters 7 and 25. Sunrise and sunset use the 0.833 degree convention for
 *    refraction and the solar radius. NOAA states about a minute of accuracy to 72 degrees latitude.
 *  - Moon: Meeus chapter 47 (position: the principal periodic terms of the longitude, latitude and distance series,
 *    dropping terms below about 0.0005 degrees), chapter 48 (illuminated fraction, phase angle and the position angle
 *    of the bright limb) and chapter 49 (phase times, found here by solving the elongation instead of the mean-phase
 *    series, using the same moon and sun).
 * Azimuth is degrees clockwise from north, elevation is degrees above the horizon (geometric, no refraction).
 */
object Astro {
    /** The solar elevation at sunrise and sunset: refraction plus the solar radius. */
    const val HORIZON = -0.833

    class SunPos(val azimuth: Double, val elevation: Double)

    enum class DayState { NORMAL, POLAR_DAY, POLAR_NIGHT }

    /** Minutes are local, counted from the local midnight of the date asked for. The events are NaN when the sun never crosses. */
    class SunDay(val state: DayState, val sunriseMinute: Double, val sunsetMinute: Double, val noonMinute: Double)

    /**
     * The moon seen from a place. [litDirection] is the direction of the sun from the moon on the screen, in radians
     * from up, clockwise toward the right, where right is increasing azimuth: the bright limb faces that way.
     */
    class MoonState(
        val azimuth: Double,
        val elevation: Double,
        val illumination: Double,
        val phaseAngle: Double,
        val waxing: Boolean,
        val litDirection: Double,
    )

    private const val RAD = PI / 180.0
    private const val DAY_MS = 86_400_000L

    private fun julianDay(utcMillis: Long): Double = utcMillis / DAY_MS.toDouble() + 2440587.5
    private fun centuries(jd: Double): Double = (jd - 2451545.0) / 36525.0
    private fun norm360(a: Double): Double = ((a % 360.0) + 360.0) % 360.0

    /** Days since 1970-01-01 for a proleptic Gregorian date. */
    fun epochDay(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    // ---- the sun ----

    private class SunEq(
        val declination: Double,
        val rightAscension: Double,
        val equationOfTime: Double,
        val apparentLongitude: Double,
        val distanceAu: Double,
    )

    private fun sunEq(t: Double): SunEq {
        val l0 = norm360(280.46646 + t * (36000.76983 + t * 0.0003032))
        val m = 357.52911 + t * (35999.05029 - 0.0001537 * t)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)
        val mr = m * RAD
        val c = sin(mr) * (1.914602 - t * (0.004817 + 0.000014 * t)) + sin(2 * mr) * (0.019993 - 0.000101 * t) + sin(3 * mr) * 0.000289
        val trueLong = l0 + c
        val trueAnomaly = m + c
        val omega = 125.04 - 1934.136 * t
        val app = trueLong - 0.00569 - 0.00478 * sin(omega * RAD)
        val meanObliq = 23.0 + (26.0 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60.0) / 60.0
        val obliq = (meanObliq + 0.00256 * cos(omega * RAD)) * RAD
        val decl = asin(sin(obliq) * sin(app * RAD))
        val ra = atan2(cos(obliq) * sin(app * RAD), cos(app * RAD))
        val y = tan(obliq / 2).pow(2)
        val l0r = l0 * RAD
        val eqTime = 4.0 / RAD * (y * sin(2 * l0r) - 2 * e * sin(mr) + 4 * e * y * sin(mr) * cos(2 * l0r) -
            0.5 * y * y * sin(4 * l0r) - 1.25 * e * e * sin(2 * mr))
        val dist = 1.000001018 * (1 - e * e) / (1 + e * cos(trueAnomaly * RAD))
        return SunEq(decl, ra, eqTime, norm360(app), dist)
    }

    /** Elevation and azimuth of the sun at [utcMillis] for a place; [lon] is degrees east. */
    fun sunPosition(utcMillis: Long, lat: Double, lon: Double): SunPos {
        val eq = sunEq(centuries(julianDay(utcMillis)))
        val utcMinute = (((utcMillis % DAY_MS) + DAY_MS) % DAY_MS) / 60_000.0
        val hourAngle = (utcMinute + eq.equationOfTime + 4.0 * lon) / 4.0 - 180.0
        val (az, el) = horizontal(lat, hourAngle * RAD, eq.declination)
        return SunPos(az, el)
    }

    /** (azimuth degrees from north, elevation degrees) from the hour angle (west positive) and the declination. */
    private fun horizontal(lat: Double, hourAngle: Double, decl: Double): Pair<Double, Double> {
        val phi = lat * RAD
        val sinEl = sin(phi) * sin(decl) + cos(phi) * cos(decl) * cos(hourAngle)
        val el = asin(sinEl.coerceIn(-1.0, 1.0)) / RAD
        // Azimuth from the south, westward; add half a turn for the usual from-north convention.
        val az = atan2(sin(hourAngle), cos(hourAngle) * sin(phi) - tan(decl) * cos(phi)) / RAD + 180.0
        return norm360(az) to el
    }

    /** Sunrise, sunset and solar noon of the local date, with the polar state. [utcOffsetMinutes] is the zone's offset that day. */
    fun sunDay(year: Int, month: Int, day: Int, lat: Double, lon: Double, utcOffsetMinutes: Int): SunDay {
        val midnight = epochDay(year, month, day) * DAY_MS - utcOffsetMinutes * 60_000L
        val localMidday = midnight + DAY_MS / 2
        val phi = lat * RAD

        // The solar noon that falls in this local day: three candidates, nearest to the local midday.
        val utcDayStart = Math.floorDiv(localMidday, DAY_MS) * DAY_MS
        fun noonNear(dayStart: Long): Long {
            var noon = dayStart + ((720.0 - 4.0 * lon) * 60_000.0).toLong()
            repeat(3) {
                val eq = sunEq(centuries(julianDay(noon)))
                noon = dayStart + ((720.0 - 4.0 * lon - eq.equationOfTime) * 60_000.0).toLong()
            }
            return noon
        }
        val starts = listOf(utcDayStart - DAY_MS, utcDayStart, utcDayStart + DAY_MS)
        // The day start each noon was solved against is kept: the event formulas below are relative to the same one.
        val noonDayStart = starts.minByOrNull { abs(noonNear(it) - localMidday) }!!
        val noon = noonNear(noonDayStart)
        val noonMinute = (noon - midnight) / 60_000.0

        fun elevationAt(at: Long): Double = sunPosition(at, lat, lon).elevation - HORIZON

        fun cosHourAngle(at: Long): Double {
            val eq = sunEq(centuries(julianDay(at)))
            return (sin(HORIZON * RAD) - sin(phi) * sin(eq.declination)) / (cos(phi) * cos(eq.declination))
        }

        val atNoon = cosHourAngle(noon)
        if (atNoon > 1.0) return SunDay(DayState.POLAR_NIGHT, Double.NaN, Double.NaN, noonMinute)
        if (atNoon < -1.0) return SunDay(DayState.POLAR_DAY, Double.NaN, Double.NaN, noonMinute)

        // Each event is solved at its own instant, so the declination and equation of time are the ones of that moment.
        // Close to the polar boundary the sun only grazes the horizon and the hour angle is ill-conditioned: the result is
        // then checked against the elevation itself and, if it is off, found by bisection between noon and midnight.
        fun event(sign: Int): Double? {
            var h = acos(atNoon.coerceIn(-1.0, 1.0)) / RAD
            var at = noon + (sign * h * 4.0 * 60_000.0).toLong()
            repeat(4) {
                val c = cosHourAngle(at)
                if (c in -1.0..1.0) h = acos(c) / RAD
                val eq = sunEq(centuries(julianDay(at)))
                at = noonDayStart + ((720.0 - 4.0 * lon - eq.equationOfTime + sign * 4.0 * h) * 60_000.0).toLong()
            }
            if (abs(elevationAt(at)) <= 0.02) return (at - midnight) / 60_000.0
            var up = noon
            var down = noon + sign * (DAY_MS / 2)
            if (elevationAt(down) >= 0.0) return null
            repeat(40) {
                val mid = (up + down) / 2
                if (elevationAt(mid) >= 0.0) up = mid else down = mid
            }
            return ((up + down) / 2 - midnight) / 60_000.0
        }
        val rise = event(-1)
        val set = event(1)
        if (rise == null || set == null) return SunDay(DayState.POLAR_DAY, Double.NaN, Double.NaN, noonMinute)
        return SunDay(DayState.NORMAL, rise, set, noonMinute)
    }

    // ---- the moon ----

    // Principal periodic terms, Meeus table 47.A. Columns: D, M, M', F, longitude (1e-6 degree), distance (1e-3 km).
    private val LON_DIST = arrayOf(
        intArrayOf(0, 0, 1, 0, 6288774, -20905355), intArrayOf(2, 0, -1, 0, 1274027, -3699111),
        intArrayOf(2, 0, 0, 0, 658314, -2955968), intArrayOf(0, 0, 2, 0, 213618, -569925),
        intArrayOf(0, 1, 0, 0, -185116, 48888), intArrayOf(0, 0, 0, 2, -114332, -3149),
        intArrayOf(2, 0, -2, 0, 58793, 246158), intArrayOf(2, -1, -1, 0, 57066, -152138),
        intArrayOf(2, 0, 1, 0, 53322, -170733), intArrayOf(2, -1, 0, 0, 45758, -204586),
        intArrayOf(0, 1, -1, 0, -40923, -129620), intArrayOf(1, 0, 0, 0, -34720, 108743),
        intArrayOf(0, 1, 1, 0, -30383, 104755), intArrayOf(2, 0, 0, -2, 15327, 10321),
        intArrayOf(0, 0, 1, 2, -12528, 0), intArrayOf(0, 0, 1, -2, 10980, 79661),
        intArrayOf(4, 0, -1, 0, 10675, -34782), intArrayOf(0, 0, 3, 0, 10034, -23210),
        intArrayOf(4, 0, -2, 0, 8548, -21636), intArrayOf(2, 1, -1, 0, -7888, 24208),
        intArrayOf(2, 1, 0, 0, -6766, 30824), intArrayOf(1, 0, -1, 0, -5163, -8379),
        intArrayOf(1, 1, 0, 0, 4987, -16675), intArrayOf(2, -1, 1, 0, 4036, -12831),
        intArrayOf(2, 0, 2, 0, 3994, -10445), intArrayOf(4, 0, 0, 0, 3861, -11650),
        intArrayOf(2, 0, -3, 0, 3665, 14403), intArrayOf(0, 1, -2, 0, -2689, -7003),
        intArrayOf(2, 0, -1, 2, -2602, 0), intArrayOf(2, -1, -2, 0, 2390, 10056),
        intArrayOf(1, 0, 1, 0, -2348, 6322), intArrayOf(2, -2, 0, 0, 2236, -9884),
        intArrayOf(0, 1, 2, 0, -2120, 5751), intArrayOf(0, 2, 0, 0, -2069, 0),
        intArrayOf(2, -2, -1, 0, 2048, -4950), intArrayOf(2, 0, 1, -2, -1773, 4130),
        intArrayOf(2, 0, 0, 2, -1595, 0), intArrayOf(4, -1, -1, 0, 1215, -3958),
        intArrayOf(0, 0, 2, 2, -1110, 0), intArrayOf(3, 0, -1, 0, -892, 3258),
        intArrayOf(2, 1, 1, 0, -810, 2616), intArrayOf(4, -1, -2, 0, 759, -1897),
        intArrayOf(0, 2, -1, 0, -713, -2117), intArrayOf(2, 2, -1, 0, -700, 2354),
        intArrayOf(2, 1, -2, 0, 691, 0), intArrayOf(2, -1, 0, -2, 596, 0),
        intArrayOf(4, 0, 1, 0, 549, -1423), intArrayOf(0, 0, 4, 0, 537, -1117),
        intArrayOf(4, -1, 0, 0, 520, -1571), intArrayOf(1, 0, -2, 0, -487, -1739),
    )

    // Meeus table 47.B. Columns: D, M, M', F, latitude (1e-6 degree).
    private val LAT = arrayOf(
        intArrayOf(0, 0, 0, 1, 5128122), intArrayOf(0, 0, 1, 1, 280602), intArrayOf(0, 0, 1, -1, 277693),
        intArrayOf(2, 0, 0, -1, 173237), intArrayOf(2, 0, -1, 1, 55413), intArrayOf(2, 0, -1, -1, 46271),
        intArrayOf(2, 0, 0, 1, 32573), intArrayOf(0, 0, 2, 1, 17198), intArrayOf(2, 0, 1, -1, 9266),
        intArrayOf(0, 0, 2, -1, 8822), intArrayOf(2, -1, 0, -1, 8216), intArrayOf(2, 0, -2, -1, 4324),
        intArrayOf(2, 0, 1, 1, 4200), intArrayOf(2, 1, 0, -1, -3359), intArrayOf(2, -1, -1, 1, 2463),
        intArrayOf(2, -1, 0, 1, 2211), intArrayOf(2, -1, -1, -1, 2065), intArrayOf(0, 1, -1, -1, -1870),
        intArrayOf(4, 0, -1, -1, 1828), intArrayOf(0, 1, 0, 1, -1794), intArrayOf(0, 0, 0, 3, -1749),
        intArrayOf(0, 1, -1, 1, -1565), intArrayOf(1, 0, 0, 1, -1491), intArrayOf(0, 1, 1, 1, -1475),
        intArrayOf(0, 1, 1, -1, -1410), intArrayOf(0, 1, 0, -1, -1344), intArrayOf(1, 0, 0, -1, -1335),
        intArrayOf(0, 0, 3, 1, 1107), intArrayOf(4, 0, 0, -1, 1021), intArrayOf(4, 0, -1, 1, 833),
    )

    private class MoonEcl(val longitude: Double, val latitude: Double, val distanceKm: Double)

    /** Geocentric ecliptic position of the moon (Meeus chapter 47). */
    private fun moonEcliptic(t: Double): MoonEcl {
        val lp = norm360(218.3164477 + 481267.88123421 * t - 0.0015786 * t * t)
        val d = norm360(297.8501921 + 445267.1114034 * t - 0.0018819 * t * t) * RAD
        val m = norm360(357.5291092 + 35999.0502909 * t - 0.0001536 * t * t) * RAD
        val mp = norm360(134.9633964 + 477198.8675055 * t + 0.0087414 * t * t) * RAD
        val f = norm360(93.2720950 + 483202.0175233 * t - 0.0036539 * t * t) * RAD
        val e = 1.0 - 0.002516 * t - 0.0000074 * t * t
        fun ecc(mm: Int) = when (abs(mm)) { 1 -> e; 2 -> e * e; else -> 1.0 }
        var sl = 0.0
        var sr = 0.0
        for (r in LON_DIST) {
            val arg = r[0] * d + r[1] * m + r[2] * mp + r[3] * f
            val k = ecc(r[1])
            sl += r[4] * k * sin(arg)
            sr += r[5] * k * cos(arg)
        }
        var sb = 0.0
        for (r in LAT) {
            val arg = r[0] * d + r[1] * m + r[2] * mp + r[3] * f
            sb += r[4] * ecc(r[1]) * sin(arg)
        }
        val a1 = norm360(119.75 + 131.849 * t) * RAD
        val a2 = norm360(53.09 + 479264.290 * t) * RAD
        val a3 = norm360(313.45 + 481266.484 * t) * RAD
        val lpr = lp * RAD
        sl += 3958 * sin(a1) + 1962 * sin(lpr - f) + 318 * sin(a2)
        sb += -2235 * sin(lpr) + 382 * sin(a3) + 175 * sin(a1 - f) + 175 * sin(a1 + f) + 127 * sin(lpr - mp) - 115 * sin(lpr + mp)
        return MoonEcl(norm360(lp + sl / 1e6), sb / 1e6, 385000.56 + sr / 1000.0)
    }

    /** The moon's elongation from the sun in degrees, 0 at new moon, 180 at full. */
    private fun elongation(utcMillis: Long): Double {
        val t = centuries(julianDay(utcMillis))
        return norm360(moonEcliptic(t).longitude - sunEq(t).apparentLongitude)
    }

    fun moonState(utcMillis: Long, lat: Double, lon: Double): MoonState {
        val jd = julianDay(utcMillis)
        val t = centuries(jd)
        val moon = moonEcliptic(t)
        val sun = sunEq(t)
        val eps = (23.439291 - 0.0130042 * t) * RAD
        val lam = moon.longitude * RAD
        val bet = moon.latitude * RAD
        val ra = atan2(sin(lam) * cos(eps) - tan(bet) * sin(eps), cos(lam))
        val dec = asin((sin(bet) * cos(eps) + cos(bet) * sin(eps) * sin(lam)).coerceIn(-1.0, 1.0))

        val gmst = norm360(280.46061837 + 360.98564736629 * (jd - 2451545.0) + 0.000387933 * t * t)
        val hourAngle = (gmst + lon) * RAD - ra
        val (az, geoEl) = horizontal(lat, hourAngle, dec)
        // Parallax lowers the moon by up to about a degree.
        val parallax = asin((6378.14 / moon.distanceKm).coerceIn(-1.0, 1.0)) / RAD
        val el = geoEl - parallax * cos(geoEl * RAD)

        // Meeus chapter 48: phase angle from the elongation and the two distances.
        val psi = acos((cos(bet) * cos(lam - sun.apparentLongitude * RAD)).coerceIn(-1.0, 1.0))
        val sunKm = sun.distanceAu * 149_597_870.7
        val phaseAngle = atan2(sunKm * sin(psi), moon.distanceKm - sunKm * cos(psi)) / RAD
        val illumination = (1.0 + cos(phaseAngle * RAD)) / 2.0
        val waxing = norm360(moon.longitude - sun.apparentLongitude) < 180.0

        // Position angle of the bright limb from north, and the parallactic angle that turns it toward the zenith.
        val dRa = sun.rightAscension - ra
        val chi = atan2(
            cos(sun.declination) * sin(dRa),
            sin(sun.declination) * cos(dec) - cos(sun.declination) * sin(dec) * cos(dRa),
        )
        val phi = lat * RAD
        val q = atan2(sin(hourAngle) * cos(phi), sin(phi) * cos(dec) - cos(phi) * sin(dec) * cos(hourAngle))
        var direction = q - chi
        while (direction > PI) direction -= 2 * PI
        while (direction < -PI) direction += 2 * PI
        return MoonState(az, el, illumination, phaseAngle, waxing, direction)
    }

    /**
     * The first moment on or after [afterUtcMillis] when the elongation reaches [phase] times 90 degrees
     * (0 new, 1 first quarter, 2 full, 3 last quarter), to about a second.
     */
    fun nextPhase(afterUtcMillis: Long, phase: Int): Long {
        val target = (phase and 3) * 90.0
        fun delta(at: Long): Double = ((elongation(at) - target + 540.0) % 360.0) - 180.0
        val step = 3 * 3_600_000L
        var lo = afterUtcMillis
        var dLo = delta(lo)
        repeat(400) {
            val hi = lo + step
            val dHi = delta(hi)
            if (dLo < 0.0 && dHi >= 0.0 && dHi - dLo < 90.0) {
                var a = lo
                var b = hi
                repeat(40) { val mid = (a + b) / 2; if (delta(mid) >= 0.0) b = mid else a = mid }
                return b
            }
            lo = hi
            dLo = dHi
        }
        return afterUtcMillis
    }
}
