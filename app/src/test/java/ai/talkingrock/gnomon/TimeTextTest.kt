package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.Locale

/** Runs under Robolectric because the date line asks the platform's ICU for the locale's own pattern. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimeTextTest {
    private val us: Locale = Locale.US

    private fun tag(t: String): Locale = Locale.forLanguageTag(t)

    @Test
    fun clockHonoursTwelveAndTwentyFourHour() {
        val a = TimeText.clock(8, 31, true, us)
        assertEquals("08:31", a.digits)
        assertNull(a.period)
        val b = TimeText.clock(20, 5, false, us)
        assertEquals("8:05", b.digits)
        assertEquals("PM", b.period)
        val midnight = TimeText.clock(0, 7, false, us)
        assertEquals("12:07", midnight.digits)
        assertEquals("AM", midnight.period)
        val noon = TimeText.clock(12, 0, false, us)
        assertEquals("12:00", noon.digits)
        assertEquals("PM", noon.period)
        // The drawn text is the same in both modes for a morning hour apart from the leading zero and the mark.
        assertNotEquals(TimeText.clock(20, 5, true, us).digits, TimeText.clock(20, 5, false, us).digits)
    }

    @Test
    fun clockIsNeverBlankIn25Locales() {
        val tags = listOf(
            "en-US", "en-GB", "es", "pt-BR", "fr", "de", "ja", "ko", "zh-CN", "zh-TW", "id", "hi-IN", "ar",
            "ar-EG", "ar-SA", "fa-IR", "mr-IN", "bn-BD", "ne-NP", "my-MM", "th-TH", "th-TH-u-nu-thai", "ru", "tr", "he",
        )
        assertEquals(25, tags.size)
        for (t in tags) for (is24 in listOf(true, false)) for ((h, m) in listOf(0 to 0, 8 to 31, 12 to 5, 23 to 59)) {
            val c = TimeText.clock(h, m, is24, tag(t))
            val where = "$t is24=$is24 $h:$m -> '${c.digits}'"
            assertTrue(where, c.digits.length in 4..5)
            for (ch in c.digits) assertNotNull("$where: no glyph for U+%04X".format(ch.code), PixelFont.glyph(ch))
            assertTrue("$where: spoken text is blank", c.spoken.isNotBlank())
            if (!is24) assertTrue("$where: 12-hour mode needs a mark", !c.period.isNullOrBlank())
        }
    }

    @Test
    fun arabicIndicExtendedAndDevanagariDigitsAreDrawn() {
        val arabic = TimeText.clock(8, 31, true, tag("ar-u-nu-arab"))
        assertEquals("٠٨:٣١", arabic.digits)
        val persian = TimeText.clock(8, 31, true, tag("fa-u-nu-arabext"))
        assertEquals("۰۸:۳۱", persian.digits)
        val hindi = TimeText.clock(8, 31, true, tag("hi-u-nu-deva"))
        assertEquals("०८:३१", hindi.digits)
        for (c in listOf(arabic, persian, hindi)) for (ch in c.digits) assertNotNull("glyph for ${ch.code}", PixelFont.glyph(ch))
        // Each of the three systems draws ten different, lit glyphs.
        for (zero in listOf('٠', '۰', '०')) {
            val shapes = (0..9).map { PixelFont.glyph(zero + it) }
            assertTrue(shapes.none { it == null })
            assertEquals("ten distinct digits from U+%04X".format(zero.code), 10, shapes.toSet().size)
            for (g in shapes) assertTrue(g!!.any { '#' in it })
            for (g in shapes) assertTrue(g!!.size == PixelFont.GLYPH_H && g.all { it.length == PixelFont.GLYPH_W })
        }
    }

    @Test
    fun otherNumberingSystemsFallBackToLatin() {
        for (t in listOf("th-u-nu-thai", "bn-u-nu-beng", "my-u-nu-mymr", "en-u-nu-latn", "ta-u-nu-tamldec")) {
            val c = TimeText.clock(8, 31, true, tag(t))
            assertEquals("08:31", c.digits)
        }
        assertEquals('0', TimeText.drawableZero(tag("bn-u-nu-beng")))
        assertEquals('٠', TimeText.drawableZero(tag("ar-u-nu-arab")))
    }

    @Test
    fun spokenTimeUsesTheSystemHourSetting() {
        assertEquals("20:05", TimeText.clock(20, 5, true, us).spoken)
        assertEquals("6:05", TimeText.clock(6, 5, true, us).spoken)
        assertEquals("8:05 PM", TimeText.clock(20, 5, false, us).spoken)
        assertEquals("6:05 AM", TimeText.clock(6, 5, false, us).spoken)
        assertEquals(TimeText.lineTime(20, 5, false, us), TimeText.clock(20, 5, false, us).spoken)
        // The same minute reads differently in the two settings.
        assertNotEquals(TimeText.clock(20, 5, true, us).spoken, TimeText.clock(20, 5, false, us).spoken)
    }

    @Test
    fun dateLineIsLocalised() {
        val d = LocalDate.of(2026, 11, 29)
        val en = TimeText.dateLine(d, us)
        assertTrue(en, en.contains("29") && en.contains("Nov") && en.contains("Sun"))
        val fr = TimeText.dateLine(d, tag("fr"))
        assertTrue(fr, fr.contains("29") && fr.contains("nov") && !fr.contains("Nov") && !fr.contains("Sun"))
        val ja = TimeText.dateLine(d, tag("ja"))
        assertTrue(ja, ja.contains("11") && ja.contains("29") && !ja.contains("Nov"))
        assertNotEquals(en, fr)
        assertNotEquals(fr, ja)
        // Not forced upper case: capitals are the pixel font's business, only where it draws the label.
        assertFalse(en, en == en.uppercase())
    }

    @Test
    fun allClearLineCarriesTheLocalTime() {
        val s = ResValues.english()
        assertEquals("Good morning. Nothing needs you as of 8:31.", gnomonLine(s, 8, 31, 0, 0, true, true, us))
        assertEquals("Good morning. Nothing needs you as of 8:31 AM.", gnomonLine(s, 8, 31, 0, 0, true, false, us))
        assertEquals("Good evening. Nothing needs you as of 20:31.", gnomonLine(s, 20, 31, 0, 0, true, true, us))
        // The locale's own time separator is used inside the one translated sentence.
        assertEquals("Good morning. Nothing needs you as of 8.31.", gnomonLine(s, 8, 31, 0, 0, true, true, tag("id")))
        // With items held back the time is still there.
        assertTrue(gnomonLine(s, 8, 31, 0, 4, true, true, us).contains("as of 8:31"))
    }
}
