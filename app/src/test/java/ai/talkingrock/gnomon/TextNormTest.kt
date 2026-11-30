package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class TextNormTest {
    private val samples = listOf(
        "café", "ñandú", "Ångström", "ệ", "한국어", "Việt Nam", "ﬁnal", "Å", "é", "각",
    )

    @Test
    fun nfdAndNfcInputsGiveIdenticalOutput() {
        for (s in samples) {
            val composed = Normalizer.normalize(s, Normalizer.Form.NFC)
            val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
            assertEquals(s, TextNorm.nfc(composed), TextNorm.nfc(decomposed))
            assertEquals(composed, TextNorm.nfc(decomposed))
        }
        // The decomposed form really is a different string first, so the equality above proves something.
        assertNotEquals("café", Normalizer.normalize("café", Normalizer.Form.NFD))
    }

    @Test
    fun normalisationIsIdempotent() {
        for (s in samples) {
            val once = TextNorm.nfc(s)
            assertEquals(s, once, TextNorm.nfc(once))
        }
        assertEquals("", TextNorm.nfc(""))
    }

    @Test
    fun vietnameseSampleIsComposed() {
        val decomposed = Normalizer.normalize("Tiếng Việt: Mọi người", Normalizer.Form.NFD)
        assertTrue(decomposed.any { Character.getType(it) == Character.NON_SPACING_MARK.toInt() })
        val composed = TextNorm.nfc(decomposed)
        assertEquals("Tiếng Việt: Mọi người", composed)
        assertTrue(composed.none { Character.getType(it) == Character.NON_SPACING_MARK.toInt() })
        assertTrue(composed.length < decomposed.length)
    }
}
