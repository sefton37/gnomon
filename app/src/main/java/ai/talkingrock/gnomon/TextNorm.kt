package ai.talkingrock.gnomon

import java.text.Normalizer

/**
 * Unicode normalisation for text that reaches a tokenizer, a search index or a profile. Pasted and imported text is not
 * always composed: the same Vietnamese sentence in decomposed form costs about four times the tokens of the composed
 * form, and two spellings of one word would never match in an index. Everything is made NFC first.
 */
object TextNorm {
    fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
}
