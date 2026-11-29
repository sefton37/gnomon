package ai.talkingrock.gnomon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EraPaletteTest {
    private val minutes = (0 until 1440 step 20).toList()

    private fun colours(era: Era, w: Int = 64, h: Int = 140): Set<Int> {
        val seen = HashSet<Int>()
        for (m in minutes) for (c in era.sky(w, h, m)) seen += c
        return seen
    }

    @Test
    fun declaredColourCountsMatch() {
        val declared = mapOf("phosphor70" to 2, "home4" to 16, "console8" to 32, "field16" to 20)
        for (era in Eras.all) {
            val n = declared.getValue(era.id)
            assertEquals(era.id, n, era.palette.size)
            assertEquals(era.id + " distinct", n, era.palette.toSet().size)
            assertTrue(era.id + " opaque", era.palette.all { (it ushr 24) == 0xFF })
            val bits = Integer.numberOfTrailingZeros(Integer.highestOneBit(n))
            val expectBits = mapOf("phosphor70" to 1, "home4" to 4, "console8" to 8, "field16" to 16).getValue(era.id)
            assertEquals(era.id + " depth line", "$expectBits-bit, $n colours", era.depth)
            // A palette that is declared must be used: every colour shows up in some frame across the day.
            assertEquals(era.id + " used", era.palette.toSet(), colours(era))
            assertTrue(bits >= 1)
        }
    }

    @Test
    fun everyFrameStaysInItsEraPalette() {
        for (era in Eras.all) {
            val allowed = era.palette.toSet()
            for (m in 0 until 1440 step 45) {
                val frame = era.sky(48, 96, m)
                assertEquals(48 * 96, frame.size)
                assertTrue(era.id + " minute " + m, frame.all { it in allowed })
            }
        }
    }

    @Test
    fun phosphorFrameIsOneBit() {
        assertEquals(2, EraPhosphor70.palette.size)
        val seen = colours(EraPhosphor70)
        assertEquals(setOf(EraPhosphor70.OFF, EraPhosphor70.LIT), seen)
        // The baked scanline copy doubles the rows and adds the darker variant of each colour: four colours at most.
        val frame = EraPhosphor70.sky(48, 96, 12 * 60)
        val baked = bakeScanlines(frame, 48, 96)
        assertEquals(48 * 96 * 2, baked.size)
        assertTrue(baked.toSet().size <= 4)
        assertEquals(setOf(EraPhosphor70.OFF, EraPhosphor70.LIT, darken(EraPhosphor70.OFF), darken(EraPhosphor70.LIT)), baked.toSet())
        // Even rows of each pair are the frame itself; odd rows are never brighter.
        for (y in 0 until 96) for (x in 0 until 48) assertEquals(frame[y * 48 + x], baked[(2 * y) * 48 + x])
    }

    private fun channels(c: Int) = intArrayOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)

    private fun hue(c: Int): Double {
        val (r, g, b) = channels(c).map { it / 255.0 }
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        if (max == min) return 0.0
        val d = max - min
        val h = when (max) { r -> ((g - b) / d) % 6; g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
        return (h * 60 + 360) % 360
    }

    private fun luma(c: Int): Int = channels(c).sum()

    @Test
    fun phosphorChromeIsOneHueFourSteps() {
        val chrome = EraPhosphor70.tokens.values.toSet() + EraPhosphor70.chrome.shadow
        assertTrue("chrome colours: " + chrome.size, chrome.size <= 4)
        assertTrue(chrome.size >= 3)
        for (c in chrome) {
            val (r, g, b) = channels(c)
            assertTrue(g >= r && g >= b)
            assertTrue("hue of " + Integer.toHexString(c), hue(c) in 130.0..142.0)
        }
        // Four steps of intensity, darkest first, and the sky's two colours are the two ends.
        val steps = chrome.sortedBy { luma(it) }
        assertEquals(EraPhosphor70.OFF, EraPhosphor70.tokens.getValue("bg"))
        assertEquals(EraPhosphor70.LIT, EraPhosphor70.tokens.getValue("fg"))
        assertTrue(luma(steps.first()) <= luma(EraPhosphor70.OFF))
        assertTrue(luma(steps.last()) >= luma(EraPhosphor70.LIT))
    }

    @Test
    fun home4PaletteIsTheSixteenRgbiColours() {
        // The standard sixteen intensity-RGB colours: each channel 0 or 0xAA, plus the 0x55 intensity lift,
        // with dark yellow shown as brown (green channel 0x55).
        val expected = setOf(
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xAA5500, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
        ).map { 0xFF000000.toInt() or it }.toSet()
        assertEquals(expected, EraHome4.palette.toSet())
        assertEquals(16, EraHome4.palette.size)
        // The chrome draws from the same sixteen.
        assertTrue(EraHome4.tokens.values.all { it in expected })
        assertTrue(EraHome4.chrome.shadow in expected)
    }

    @Test
    fun console8TilesHoldAtMostFourColours() {
        for ((w, h) in listOf(80 to 172, 61 to 137, 80 to 80)) {
            for (m in 0 until 1440 step 60) {
                val frame = EraConsole8.sky(w, h, m)
                var ty = 0
                while (ty < h) {
                    var tx = 0
                    while (tx < w) {
                        val seen = HashSet<Int>()
                        for (y in ty until minOf(h, ty + 8)) for (x in tx until minOf(w, tx + 8)) seen += frame[y * w + x]
                        assertTrue("tile ($tx,$ty) of ${w}x$h at minute $m holds ${seen.size}", seen.size <= 4)
                        tx += 8
                    }
                    ty += 8
                }
            }
        }
    }

    @Test
    fun field16SkyIsByteIdenticalToP1() {
        for ((w, h) in listOf(90 to 200, 48 to 96, 64 to 128)) {
            for (m in 0 until 1440 step 17) {
                assertArrayEquals("${w}x$h at $m", skyFrame(w, h, m), EraField16.sky(w, h, m))
            }
        }
        assertEquals(SkyPalette.colors, EraField16.palette.toSet())
        assertEquals(20, EraField16.palette.size)
        assertEquals(SKY_COLUMNS, EraField16.columns)
    }
}
