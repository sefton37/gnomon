package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelFallbackTest {
    @Test
    fun canDrawIsTrueOnlyWhenEveryCharHasAGlyph() {
        assertTrue(PixelFont.canDraw("NEEDS YOU 3"))
        assertTrue(PixelFont.canDraw("Held back 12"))
        assertTrue(PixelFont.canDraw(""))
        assertTrue(PixelFont.canDraw("08:31"))
        assertFalse(PixelFont.canDraw("NÉEDS YOU"))
        assertFalse(PixelFont.canDraw("Закрыть"))
        assertFalse(PixelFont.canDraw("閉じる"))
        assertFalse(PixelFont.canDraw("إغلاق"))
        // One lacking character anywhere is enough, first, middle or last.
        for (bad in listOf("é CLOSE", "CLÓSE", "CLOSE é")) assertFalse(bad, PixelFont.canDraw(bad))
        // Every character the font has is drawable on its own, so the answer is exact.
        for (c in "ABCXYZ0189 .:") assertTrue(PixelFont.canDraw(c.toString()))
    }

    @Test
    fun fallbackIsDecidedPerLabelNotPerCharacter() {
        assertEquals(LabelMode.PIXELS, PixelFont.mode("CLOSE"))
        // A label with a single missing glyph is drawn whole in the system font: never a mix inside one label.
        assertEquals(LabelMode.SYSTEM, PixelFont.mode("CLÓSE"))
        assertEquals(LabelMode.SYSTEM, PixelFont.mode("A long label with many letters that have glyphs and one ñ"))
        assertEquals(listOf('Ó'), PixelFont.missing("CLÓSE"))
        assertEquals(emptyList<Char>(), PixelFont.missing("CLOSE"))
        // The mode is a function of the whole label only.
        val label = "NEEDS YOU 3"
        assertEquals(PixelFont.mode(label), PixelFont.mode(label))
        assertEquals(LabelMode.PIXELS, PixelFont.mode(label))
    }

    @Test
    fun pseudolocaleTextFallsBack() {
        // en-XA wraps text in brackets, accents the vowels and pads it: the accented text must never go blank.
        val samples = listOf("[Ñééðš Ýöû 3 one two]", "[Ĥéļð ƀåçķ 12 one two]", "[Çļöšé one]", "[Åþþš 4 one]")
        for (s in samples) {
            assertFalse(s, PixelFont.canDraw(s))
            assertEquals(s, LabelMode.SYSTEM, PixelFont.mode(s))
            assertTrue(s, PixelFont.missing(s).isNotEmpty())
        }
        // ar-XB is Latin letters with bidi marks: the marks have no glyph, so the label falls back too.
        val rtl = "‏NEEDS YOU 3‏"
        assertEquals(LabelMode.SYSTEM, PixelFont.mode(rtl))
    }
}
