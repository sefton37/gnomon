package ai.talkingrock.gnomon

import android.icu.text.BreakIterator
import java.util.Locale

/**
 * Word segmentation for languages written without spaces (Chinese, Japanese, Thai). A search index that splits on
 * spaces would hold a whole sentence as one word, so text is normalised (see [TextNorm]) and then cut with the
 * platform's ICU word breaker, which ships with Android and needs no library. The result is what an index stores.
 */
object Segmenter {
    /** The words of [text], in order, with no spaces or punctuation. */
    fun tokens(text: String, locale: Locale): List<String> {
        val normal = TextNorm.nfc(text)
        val breaker = BreakIterator.getWordInstance(locale)
        breaker.setText(normal)
        val out = mutableListOf<String>()
        var start = breaker.first()
        var end = breaker.next()
        while (end != BreakIterator.DONE) {
            val piece = normal.substring(start, end)
            // Keep a piece only when it holds a letter or a digit; spaces and punctuation separate words.
            if (piece.any { it.isLetterOrDigit() }) out += piece
            start = end
            end = breaker.next()
        }
        return out
    }

    /** The words joined by single spaces, the form an index column holds. */
    fun words(text: String, locale: Locale): String = tokens(text, locale).joinToString(" ")
}
