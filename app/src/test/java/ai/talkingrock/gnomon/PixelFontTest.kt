package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelFontTest {
    @Test
    fun coversUppercaseDigitsPunctuation() {
        val wanted = ('A'..'Z').toList() + ('0'..'9').toList() + " .,:;!?-+'/()%_>".toList()
        for (c in wanted) {
            val g = PixelFont.glyph(c)
            assertNotNull("glyph for '$c'", g)
            assertEquals("rows of '$c'", PixelFont.GLYPH_H, g!!.size)
            assertTrue("width of '$c'", g.all { it.length == PixelFont.GLYPH_W })
            assertTrue("rows of '$c' use only # and .", g.all { row -> row.all { it == '#' || it == '.' } })
        }
        // Lower case folds to upper case; a letter other than a space is never blank.
        assertEquals(PixelFont.glyph('A'), PixelFont.glyph('a'))
        for (c in ('A'..'Z') + ('0'..'9')) assertTrue(PixelFont.glyph(c)!!.any { '#' in it })
    }
}
