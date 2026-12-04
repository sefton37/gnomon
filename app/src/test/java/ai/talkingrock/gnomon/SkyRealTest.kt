package ai.talkingrock.gnomon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class SkyRealTest {
    private val chicago = Place("Chicago", 41.88, -87.63, PlaceSource.PICKED)
    private val sydney = Place("Sydney", -33.87, 151.21, PlaceSource.PICKED)

    private fun moon(el: Double, illum: Double = 0.5, az: Double = 180.0, dir: Double = Math.PI / 2) =
        Astro.MoonState(az, el, illum, Math.toDegrees(Math.acos(2 * illum - 1)), true, dir)

    private fun scene(sunAz: Double, sunEl: Double, moon: Astro.MoonState = moon(-40.0), southern: Boolean = false) =
        SkyScene(Astro.SunPos(sunAz, sunEl), moon, southern)

    private fun moment(date: LocalDate, minute: Int, offsetMin: Int): SkyMoment =
        SkyMoment(AstroRef.utc(date, 0, 0) - offsetMin * 60_000L + minute * 60_000L, date.toEpochDay(), minute)

    @Test
    fun bandsFollowElevationBoundaries() {
        val edges = listOf(-18.0, -12.0, -6.0, Astro.HORIZON, 6.0)
        val order = listOf(SkyBand.NIGHT, SkyBand.ASTRONOMICAL, SkyBand.NAUTICAL, SkyBand.CIVIL, SkyBand.GOLDEN, SkyBand.DAY)
        assertEquals(order[0], SkyBand.of(-90.0))
        assertEquals(order[5], SkyBand.of(90.0))
        for ((i, e) in edges.withIndex()) {
            assertEquals("just below $e", order[i], SkyBand.of(e - 0.001))
            assertEquals("at $e", order[i + 1], SkyBand.of(e))
            assertEquals("just above $e", order[i + 1], SkyBand.of(e + 0.001))
        }
        // The bands reach the pixels: every neighbouring pair of bands gives a different sky in every era.
        for (era in Eras.all) {
            val frames = listOf(-30.0, -15.0, -9.0, -3.0, 3.0, 20.0).map { era.skyReal(60, 120, scene(180.0, it)) }
            for (i in 0 until frames.size - 1) {
                assertFalse("${era.id}: band ${order[i]} and ${order[i + 1]} look the same", frames[i].contentEquals(frames[i + 1]))
            }
        }
    }

    /** The scene definition, written out again here: the horizon is 70 percent down, 90 degrees is 12 percent down. */
    private fun expectedCell(width: Int, height: Int, az: Double, el: Double, southern: Boolean): Pair<Double, Double> {
        val eq = if (southern) 0.0 else 180.0
        val rel = ((az - eq + 540.0) % 360.0) - 180.0
        val x = (rel + 180.0) / 360.0 * width
        val y = height * 0.70 - el / 90.0 * (height * 0.70 - height * 0.12)
        return x to y
    }

    private fun centroid(px: IntArray, width: Int, colour: Int): Pair<Double, Double>? {
        var n = 0; var sx = 0.0; var sy = 0.0
        for (i in px.indices) if (px[i] == colour) { n++; sx += i % width; sy += i / width }
        return if (n == 0) null else (sx / n + 0.5) to (sy / n + 0.5)
    }

    @Test
    fun sunPixelFollowsAzimuthAndElevation() {
        val w = 90
        val h = 200
        for (southern in listOf(false, true)) {
            // Away from the wrap edge: the view is centred on the equator, so the edge is the pole-side azimuth.
            val cases = if (southern) listOf(20.0 to 30.0, 340.0 to 45.0, 60.0 to 35.0, 300.0 to 40.0, 0.0 to 60.0)
            else listOf(90.0 to 30.0, 150.0 to 45.0, 200.0 to 28.0, 270.0 to 40.0, 120.0 to 60.0)
            for ((az, el) in cases) {
                val px = EraField16.skyReal(w, h, scene(az, el, southern = southern))
                val c = centroid(px, w, SkyPalette.SUN_DISC)
                assertNotNull("sun at $az/$el southern=$southern", c)
                val (ex, ey) = expectedCell(w, h, az, el, southern)
                assertEquals("column at $az/$el southern=$southern", ex, c!!.first, 1.0)
                assertEquals("row at $az/$el southern=$southern", ey, c.second, 1.0)
            }
        }
        // Real instants: the sun is higher in June than in December in Chicago, and it travels the right way in each hemisphere.
        fun cellAt(place: Place, date: LocalDate, minute: Int, offset: Int): Pair<Double, Double> {
            val s = SkyScene.at(place, moment(date, minute, offset).utcMillis)
            val c = centroid(EraField16.skyReal(w, h, s), w, SkyPalette.SUN_DISC)
            return assertNotNull("sun at $date $minute", c).let { c!! }
        }
        val june = cellAt(chicago, LocalDate.of(2026, 6, 21), 12 * 60 + 30, -300)
        val december = cellAt(chicago, LocalDate.of(2026, 12, 21), 12 * 60, -360)
        assertTrue("June row ${june.second} must sit well above December row ${december.second}", december.second - june.second > 10.0)
        val noonN = cellAt(chicago, LocalDate.of(2026, 3, 20), 12 * 60, -300)
        val laterN = cellAt(chicago, LocalDate.of(2026, 3, 20), 15 * 60, -300)
        assertTrue("north: sun moves right (${noonN.first} to ${laterN.first})", laterN.first > noonN.first + 2.0)
        val noonS = cellAt(sydney, LocalDate.of(2026, 3, 20), 12 * 60 + 30, 660)
        val laterS = cellAt(sydney, LocalDate.of(2026, 3, 20), 15 * 60 + 30, 660)
        assertTrue("south: sun moves left (${noonS.first} to ${laterS.first})", laterS.first < noonS.first - 2.0)
    }

    private fun litCentroidAngle(r: Int, m: Astro.MoonState): Double? {
        var n = 0; var sx = 0.0; var sy = 0.0
        for (dy in -r..r) for (dx in -r..r) {
            if (dx * dx + dy * dy <= r * r && SkyReal.moonLit(dx, dy, r, m)) { n++; sx += dx; sy -= dy }
        }
        return if (n == 0) null else Math.atan2(sx / n, sy / n)
    }

    @Test
    fun moonLitSideMirrorsBetweenHemispheres() {
        var north = 0
        var south = 0
        for ((lat, lon) in listOf(51.51 to -0.13, 40.71 to -74.01, -33.87 to 151.21, -54.8 to -68.3)) {
            for (h in 0 until 24 * 20) {
                val t = AstroRef.utc(LocalDate.of(2026, 5, 1), 0, 0) + h * 3_600_000L
                val m = Astro.moonState(t, lat, lon)
                if (m.elevation < 5.0 || m.elevation > 85.0 || m.illumination < 0.2 || m.illumination > 0.8) continue
                val seen = litCentroidAngle(20, m)!!
                val expected = AstroGeo.sunDirectionFromMoon(t, lat, lon, m)
                val gap = Math.toDegrees(AstroGeo.angleGap(seen, expected))
                assertTrue("lat $lat t=$t: drawn lit side is $gap degrees from the sun's direction", gap < 15.0)
                if (lat > 0) north++ else south++
            }
        }
        assertTrue("north $north south $south", north >= 10 && south >= 10)
        // The same crescent, mirrored: a waxing crescent seen with its lit limb to the right, and the opposite limb to the left.
        val right = litCentroidAngle(20, moon(30.0, illum = 0.25, dir = Math.PI / 2))!!
        val left = litCentroidAngle(20, moon(30.0, illum = 0.25, dir = -Math.PI / 2))!!
        assertEquals(Math.PI / 2, right, 0.1)
        assertEquals(-Math.PI / 2, left, 0.1)
    }

    @Test
    fun moonShownOnlyAboveHorizon() {
        for (era in Eras.all) {
            for (sunEl in listOf(-30.0, 40.0)) {
                val none = era.skyReal(60, 120, scene(180.0, sunEl, moon(-40.0, illum = 1.0)))
                for (below in listOf(-5.0, -30.0, -1.5)) {
                    val px = era.skyReal(60, 120, scene(180.0, sunEl, moon(below, illum = 1.0)))
                    assertArrayEquals("${era.id} sun $sunEl moon at $below", none, px)
                }
                val up = era.skyReal(60, 120, scene(180.0, sunEl, moon(30.0, illum = 1.0)))
                assertFalse("${era.id} sun $sunEl: a moon at 30 degrees must be drawn", none.contentEquals(up))
            }
        }
        assertTrue(SkyReal.moonVisible(moon(0.0)))
        assertFalse(SkyReal.moonVisible(moon(-1.5)))
    }

    @Test
    fun terminatorIsPerPixel() {
        val r = 14
        val total = (-r..r).sumOf { dy -> (-r..r).count { dx -> dx * dx + dy * dy <= r * r } }
        val counts = HashSet<Int>()
        var worst = 0.0
        for (k in 0 until 30) {
            val illum = (k + 0.5) / 30.0
            val m = moon(30.0, illum = illum)
            val lit = (-r..r).sumOf { dy -> (-r..r).count { dx -> dx * dx + dy * dy <= r * r && SkyReal.moonLit(dx, dy, r, m) } }
            counts.add(lit)
            worst = maxOf(worst, Math.abs(lit.toDouble() / total - illum))
        }
        assertTrue("30 phases gave only ${counts.size} distinct lit-pixel counts", counts.size >= 24)
        assertTrue("lit fraction is $worst from the illuminated fraction", worst <= 0.08)
        // A new moon shows nothing and a full moon shows the whole disc.
        assertTrue((-r..r).none { dy -> (-r..r).any { dx -> dx * dx + dy * dy <= r * r && SkyReal.moonLit(dx, dy, r, moon(30.0, illum = 0.0)) } })
        assertTrue((-r..r).all { dy -> (-r..r).all { dx -> dx * dx + dy * dy > r * r || SkyReal.moonLit(dx, dy, r, moon(30.0, illum = 1.0)) } })
    }

    private fun tileLimitHolds(px: IntArray, w: Int, h: Int): Boolean {
        var ty = 0
        while (ty < h) {
            var tx = 0
            while (tx < w) {
                val set = HashSet<Int>()
                for (y in ty until minOf(h, ty + 8)) for (x in tx until minOf(w, tx + 8)) set.add(px[y * w + x])
                if (set.size > 4) return false
                tx += 8
            }
            ty += 8
        }
        return true
    }

    @Test
    fun everyEraDrawsRealSkyInItsPalette() {
        for (era in Eras.all) {
            val allowed = era.palette.toSet()
            val seen = HashSet<Int>()
            for (el in listOf(-30.0, -15.0, -9.0, -3.0, 2.0, 10.0, 45.0)) {
                for (w in listOf(era.columns, 61)) {
                    val h = w * 2
                    val s = scene(150.0, el, moon(35.0, illum = 0.6, az = 215.0))
                    val px = era.skyReal(w, h, s)
                    assertEquals(w * h, px.size)
                    for (c in px) { seen.add(c); assertTrue("${era.id} sun $el: colour %08x outside the palette".format(c), c in allowed) }
                    if (era.id == "console8") assertTrue("console8 tile limit at sun $el", tileLimitHolds(px, w, h))
                }
            }
            assertTrue("${era.id} used only ${seen.size} colours", seen.size >= 2)
            assertTrue(seen.size <= era.palette.size)
        }
        assertEquals(20, EraField16.palette.size)
        // Sun and moon differ between eras in style, and each draws something at its own position.
        val a = EraPhosphor70.skyReal(48, 96, scene(150.0, 40.0, moon(-40.0)))
        val b = EraPhosphor70.skyReal(48, 96, scene(210.0, 40.0, moon(-40.0)))
        assertFalse(a.contentEquals(b))
    }

    @Test
    fun field16LandscapeMatchesP1() {
        val land = setOf(SkyPalette.RIDGE_FAR, SkyPalette.RIDGE_NEAR, SkyPalette.GROUND, SkyPalette.FOOT, SkyPalette.CACTUS, SkyPalette.CACTUS_FAR)
        for ((w, h) in listOf(90 to 200, 48 to 96, 64 to 128)) {
            val p1 = skyFrame(w, h, 12 * 60)
            for (s in listOf(scene(180.0, 45.0), scene(100.0, 2.0), scene(260.0, -3.0, moon(25.0, 0.7, 190.0)), scene(180.0, -40.0, moon(40.0, 0.5, 170.0)))) {
                val real = EraField16.skyReal(w, h, s)
                for (i in p1.indices) {
                    assertEquals("${w}x$h pixel $i: landscape membership", p1[i] in land, real[i] in land)
                    if (p1[i] in land) assertEquals("${w}x$h pixel $i", p1[i], real[i])
                }
            }
        }
    }

    @Test
    fun fallbackSkyIsUnchangedWithoutAPlace() {
        val m = moment(LocalDate.of(2026, 6, 21), 13 * 60 + 7, -300)
        for (era in Eras.all) {
            val cache = EraFrameCache()
            val none = cache.frame(era, 40, 80, m, null)
            assertArrayEquals(era.id, era.sky(40, 80, era.frameKey(m.minuteOfDay)), none)
            assertEquals("no astronomy without a place", 0, cache.astroRuns)
            val real = cache.frame(era, 40, 80, m, chicago)
            assertFalse("${era.id}: a place must change the sky", none.contentEquals(real))
            assertEquals(1, cache.astroRuns)
        }
    }

    @Test
    fun astronomyRunsOnCacheMissOnly() {
        for (era in Eras.all) {
            val cache = EraFrameCache()
            val m = moment(LocalDate.of(2026, 9, 1), 9 * 60 + 3, -300)
            repeat(200) { cache.frame(era, 30, 60, m, chicago) }
            assertEquals(1, cache.builds)
            assertEquals("astronomy ran ${cache.astroRuns} times for one frame", 1, cache.astroRuns)
            cache.frame(era, 30, 60, moment(LocalDate.of(2026, 9, 1), 9 * 60 + 9, -300), chicago)
            assertEquals("same ten-minute step", 1, cache.astroRuns)
            cache.frame(era, 30, 60, moment(LocalDate.of(2026, 9, 1), 9 * 60 + 10, -300), chicago)
            assertEquals(2, cache.astroRuns)
            assertEquals(cache.builds, cache.astroRuns)
            cache.frame(era, 30, 60, m, sydney)
            assertEquals("another place", 3, cache.astroRuns)
        }
    }

    @Test
    fun aFullDayBuildsAtMost144RealFrames() {
        for (era in Eras.all) {
            val cache = EraFrameCache()
            val june = LocalDate.of(2026, 6, 21)
            var noonJune: IntArray? = null
            for (minute in 0 until 1440) {
                val f = cache.frame(era, 30, 60, moment(june, minute, -300), chicago)
                if (minute == 12 * 60) noonJune = f
            }
            assertTrue("${era.id} built ${cache.builds}", cache.builds <= 144)
            assertEquals(144, cache.builds)
            val before = cache.builds
            for (minute in 1410 until 1440) cache.frame(era, 30, 60, moment(june, minute, -300), chicago)
            assertEquals(before, cache.builds)
            // The date is part of the key: the same minute on another day is a new frame with a different sun.
            val december = LocalDate.of(2026, 12, 21)
            val noonDecember = cache.frame(era, 30, 60, moment(december, 12 * 60, -360), chicago)
            assertEquals("another date", before + 1, cache.builds)
            assertFalse("${era.id}: noon in June and December must differ", noonJune!!.contentEquals(noonDecember))
            // Back to back, with nothing evicted in between, the same minute on two dates must not share a frame.
            val c1 = EraFrameCache()
            val a = c1.frame(era, 30, 60, moment(june, 12 * 60, -300), chicago)
            val b = c1.frame(era, 30, 60, moment(december, 12 * 60, -360), chicago)
            assertEquals("${era.id}: two dates, two builds", 2, c1.builds)
            assertFalse("${era.id}: stale sun on a new date", a.contentEquals(b))
            // A day in a 45-minute-offset zone still stays inside 144 frames.
            val c2 = EraFrameCache()
            val kathmandu = Place("Kathmandu", 27.7, 85.32, PlaceSource.PICKED)
            for (minute in 0 until 1440) c2.frame(era, 30, 60, moment(june, minute, 345), kathmandu)
            assertTrue(c2.builds <= 144)
        }
    }

    @Test
    fun homeLineCarriesNoSunTimes() {
        val s = ResValues.english()
        val banned = Regex("sun|moon|dawn|dusk|twilight|rise|set\\b", RegexOption.IGNORE_CASE)
        for (hour in 0 until 24) for ((needs, held) in listOf(0 to 0, 1 to 0, 2 to 14)) for (access in listOf(true, false)) {
            val line = gnomonLine(s, hour, 5, needs, held, access, true, Locale.US)
            assertFalse("home line '$line' names the sky", banned.containsMatchIn(line))
        }
        // The line is unchanged by anything in this feature.
        assertEquals("Good morning. Nothing needs you as of 6:05.", gnomonLine(s, 6, 5, 0, 0, true, true, Locale.US))
        assertEquals("Good evening. 2 things need you; 14 held back.", gnomonLine(s, 19, 0, 2, 14, true, true, Locale.US))
    }
}
