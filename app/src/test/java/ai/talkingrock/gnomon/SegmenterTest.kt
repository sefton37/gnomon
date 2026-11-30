package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.Normalizer
import java.util.Locale

/** Runs under Robolectric: the word breaker is the platform's ICU (android.icu), which the plain JVM stubs lack. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SegmenterTest {
    private fun nospace(s: String) = s.filterNot { it.isWhitespace() }

    @Test
    fun segmentsChineseIntoWords() {
        val text = "我喜欢北京天安门"
        val tokens = Segmenter.tokens(text, Locale.CHINESE)
        assertTrue(tokens.toString(), tokens.size >= 3)
        assertTrue(tokens.toString(), tokens.size < text.length)
        assertEquals(text, tokens.joinToString(""))
        assertTrue(tokens.toString(), "北京" in tokens)
        assertEquals(tokens.joinToString(" "), Segmenter.words(text, Locale.CHINESE))
    }

    @Test
    fun segmentsJapaneseIntoWords() {
        val text = "私は東京に住んでいます"
        val tokens = Segmenter.tokens(text, Locale.JAPANESE)
        assertTrue(tokens.toString(), tokens.size >= 4)
        assertEquals(text, tokens.joinToString(""))
        assertTrue(tokens.toString(), "東京" in tokens)
    }

    @Test
    fun segmentsThaiIntoWords() {
        val text = "ฉันรักภาษาไทย"
        val tokens = Segmenter.tokens(text, Locale.forLanguageTag("th"))
        assertTrue(tokens.toString(), tokens.size >= 3)
        assertEquals(text, tokens.joinToString(""))
        assertTrue(tokens.toString(), "ภาษา" in tokens)
    }

    @Test
    fun spaceSeparatedTextKeepsItsWords() {
        val out = Segmenter.words("Lunch at noon, Ada? It's 12.30.", Locale.US)
        assertEquals(listOf("Lunch", "at", "noon", "Ada", "It's", "12.30"), out.split(" "))
        assertEquals("", Segmenter.words("", Locale.US))
        assertEquals("", Segmenter.words("  ...  ", Locale.US))
    }

    @Test
    fun segmentationNormalisesFirst() {
        // The same Vietnamese words typed composed and decomposed index identically.
        val composed = "Tiếng Việt"
        val decomposed = Normalizer.normalize(composed, Normalizer.Form.NFD)
        assertTrue(decomposed != composed)
        val a = Segmenter.words(decomposed, Locale.forLanguageTag("vi"))
        val b = Segmenter.words(composed, Locale.forLanguageTag("vi"))
        assertEquals(b, a)
        assertEquals(listOf("Tiếng", "Việt"), a.split(" "))
        assertEquals(nospace(composed), nospace(a))
    }
}
