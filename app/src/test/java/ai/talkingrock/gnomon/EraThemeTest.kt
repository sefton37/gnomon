package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class EraThemeTest {
    private val names = listOf("bg", "panel", "over", "rule", "fg", "dim", "sun", "ember", "lav", "sage", "coral")

    private fun lin(v: Int): Double {
        val s = v / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    private fun lum(c: Int): Double = 0.2126 * lin((c shr 16) and 0xFF) + 0.7152 * lin((c shr 8) and 0xFF) + 0.0722 * lin(c and 0xFF)

    private fun contrast(a: Int, b: Int): Double {
        val x = lum(a)
        val y = lum(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    @Test
    fun themeFollowsTheCurrentEra() {
        val saved = Theme.current
        try {
            for (era in Eras.all) {
                Theme.current = era
                assertSame(era, Theme.current)
                assertEquals(era.tokens, Theme.TOKENS)
                assertEquals(era.tokens.getValue("bg"), Theme.BG)
                assertEquals(era.tokens.getValue("fg"), Theme.FG)
                assertEquals(era.tokens.getValue("sun"), Theme.SUN)
                assertEquals(era.chrome.shadow, Theme.SHADOW)
            }
            val bgs = Eras.all.map { it.tokens.getValue("bg") }
            assertEquals(Eras.all.size, bgs.toSet().size)
            Theme.current = Eras.default
            assertEquals(0xFF140A12.toInt(), Theme.BG)
            assertEquals(0xFF3D2814.toInt(), Theme.SHADOW)
            assertNotEquals(0, Theme.TOKENS.size)
        } finally {
            Theme.current = saved
        }
    }

    @Test
    fun everyEraTextContrastIsLegible() {
        for (era in Eras.all) {
            val t = era.tokens
            fun c(name: String) = t.getValue(name)
            // Body text on every surface it is drawn over (the pane ground, the prompt bar, a quiet button).
            for (ground in listOf("bg", "panel", "over")) {
                val r = contrast(c("fg"), c(ground))
                assertTrue("${era.id} fg on $ground $r", r >= 4.5)
            }
            // Dim text sits on the pane ground and the prompt bar.
            for (ground in listOf("bg", "panel")) {
                val r = contrast(c("dim"), c(ground))
                assertTrue("${era.id} dim on $ground $r", r >= 3.0)
            }
            // Title, clock and accent colours on the ground; the primary button's ink on its fill.
            for (accent in listOf("sun", "ember", "sage")) {
                val r = contrast(c(accent), c("bg"))
                assertTrue("${era.id} $accent on bg $r", r >= 3.0)
            }
            for (accent in listOf("sun", "ember")) {
                val r = contrast(c("bg"), c(accent))
                assertTrue("${era.id} bg ink on $accent $r", r >= 3.0)
            }
            val prompt = contrast(c("sage"), c("panel"))
            assertTrue("${era.id} prompt arrow $prompt", prompt >= 3.0)
        }
    }

    @Test
    fun everyEraDefinesAllTokens() {
        for (era in Eras.all) {
            assertEquals(era.id, names, era.tokens.keys.toList())
            assertTrue(era.id, era.tokens.values.all { (it ushr 24) == 0xFF })
            assertTrue(era.id, (era.chrome.shadow ushr 24) == 0xFF)
            assertTrue(era.id, era.chrome.panelAlpha in 0.5f..1.0f)
            assertTrue(era.id, era.chrome.borderDp in 1..6)
        }
        // The default era's tokens are the P1 values, so P1's own theme test is unchanged.
        assertEquals(Theme.TOKENS.keys, Eras.default.tokens.keys)
        assertEquals(0.86f, EraField16.chrome.panelAlpha)
        assertEquals(2, EraField16.chrome.borderDp)
        assertTrue(EraPhosphor70.chrome.scanlines)
        assertTrue(Eras.all.filter { it.id != "phosphor70" }.none { it.chrome.scanlines })
    }
}
