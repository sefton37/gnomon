package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.Segmenter
import java.util.Locale

private val stopwords = setOf(
    "a", "an", "and", "are", "as", "at", "be", "by", "can", "did", "do", "does", "for", "from", "had", "has", "have", "he",
    "her", "his", "how", "i", "if", "in", "is", "it", "its", "me", "my", "of", "on", "or", "our", "she", "so", "that", "the",
    "their", "them", "then", "there", "they", "this", "to", "was", "we", "were", "what", "when", "where", "which", "who",
    "why", "will", "with", "would", "you", "your", "s", "t", "ll", "re", "ve", "d", "m", "not", "no", "yes", "tell", "about",
)

/**
 * The full-text query for [text]: every word is double-quoted and the quoted words are joined with OR, so punctuation and
 * the index's own operators (AND, NEAR, a star, a colon, a column filter) are only ever words. Null when nothing is left
 * after dropping common words, which means: do not search.
 */
fun toMatchExpression(text: String, locale: Locale): String? {
    val words = Segmenter.tokens(text, locale)
        .map { it.lowercase(Locale.ROOT).filter { c -> c.isLetterOrDigit() } }
        .filter { it.isNotEmpty() && it !in stopwords }
        .distinct()
        .take(12)
    if (words.isEmpty()) return null
    return words.joinToString(" OR ") { "\"$it\"" }
}
