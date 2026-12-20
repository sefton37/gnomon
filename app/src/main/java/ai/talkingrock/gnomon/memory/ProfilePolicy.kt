package ai.talkingrock.gnomon.memory

import ai.talkingrock.gnomon.TextNorm
import ai.talkingrock.gnomon.ToolGate
import ai.talkingrock.gnomon.play.PlayReferee

/** One line of the core profile. [source] says where it came from and [confidence] how sure Gnomon is (1.0: you said it). */
data class Fact(val id: Long, val text: String, val source: String, val confidence: Double)

sealed interface Admission {
    data class Ok(val text: String, val source: String, val confidence: Double) : Admission
    object TooMany : Admission
    object Empty : Admission
    object BadSource : Admission

    /** The turn that asked read untrusted text, so it may not write (see ToolGate). */
    object Tainted : Admission
}

/** The rules for the core profile: at most 40 short facts, each with a known source and a confidence. */
object ProfilePolicy {
    /** The cap now lives on the Play referee (spec K1); this stays the same number for the legacy path. */
    const val MAX_FACTS = PlayReferee.MAX_STORY_FACTS
    const val MAX_FACT_CHARS = 140
    const val SOURCE_TYPED = "you-typed"
    const val SOURCE_EDITED = "edited"
    private const val CHAT_PREFIX = "chat:"

    fun sourceForMessage(messageId: Long): String = "$CHAT_PREFIX$messageId"

    private fun knownSource(s: String): Boolean =
        s == SOURCE_TYPED || s == SOURCE_EDITED || (s.startsWith(CHAT_PREFIX) && s.length > CHAT_PREFIX.length && s.substring(CHAT_PREFIX.length).all { it.isDigit() })

    /** Normalised, single-spaced and cut at a word to at most [MAX_FACT_CHARS]. */
    fun clean(text: String): String {
        val t = TextNorm.nfc(text).trim().replace(Regex("\\s+"), " ")
        if (t.length <= MAX_FACT_CHARS) return t
        val head = t.substring(0, MAX_FACT_CHARS)
        val space = head.lastIndexOf(' ')
        return if (space > MAX_FACT_CHARS / 2) head.substring(0, space) else head
    }

    /** Whether a new fact may join [existing]. Everything the person adds is full confidence: they said it. */
    fun admit(existing: List<Fact>, text: String, source: String): Admission {
        if (!ToolGate.allowWrite()) return Admission.Tainted
        if (!knownSource(source)) return Admission.BadSource
        val t = clean(text)
        if (t.isEmpty()) return Admission.Empty
        if (existing.size >= MAX_FACTS) return Admission.TooMany
        return Admission.Ok(t, source, 1.0)
    }
}
