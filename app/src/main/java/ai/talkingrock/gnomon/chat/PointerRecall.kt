package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.Quarantine
import ai.talkingrock.gnomon.UntrustedText
import java.util.Random

/**
 * Closed-output recall (spec S12, the pointer architecture of bakeoff/lib/ptr_grammar.py ported into the app).
 *
 * The model is shown the recalled notes as a closed list, one `[id] note` line each, and may answer only `UNKNOWN` or one to
 * five of the listed ids joined by commas. Nothing else it writes is ever shown, stored or fed back: [parse] keeps the
 * leading closed-grammar prefix and throws the rest away, and [render] puts the person's own stored words on the screen.
 * Ids are four lowercase letters or digits, drawn fresh for every request and never a piece of any note, so one turn teaches
 * the model nothing about the next. The phone's llama.cpp binding has no grammar-constrained decoding yet, so this parse is
 * what closes the output.
 */
object PointerRecall {
    const val UNKNOWN = "UNKNOWN"
    const val MAX_IDS = 5

    /** Five ids and four commas fit well inside this; it also stops a model that ignores the list from running on. */
    const val ANSWER_TOKENS = 32

    /** A long note is cut for the prompt only; the person always sees the stored note itself. */
    const val NOTE_PROMPT_CHARS = 300
    private const val ID_LENGTH = 4
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    /** Standing instructions for the closed list. The model picks; it never writes for the person. */
    const val CARD = "You are a lookup tool inside the Gnomon app, not a chat partner. " +
        "Below is a list of notes the person saved, one per line, each starting with an id in square brackets. " +
        "Reply with only the id of the note that answers the person's question, or the ids separated by commas if several do. " +
        "If no note answers the question, reply with only the word $UNKNOWN. " +
        "If two notes disagree, prefer the later date. Never write anything except ids or $UNKNOWN."

    class Candidate(val id: String, val item: RecalledItem)

    /** The prompt and the list it offered: only these can be rendered. */
    class Asked(val prompt: String, val offered: List<Candidate>)

    /** Four-character ids, unique, fresh from [rng], and never a substring of any [texts] or the word UNKNOWN's own prefix. */
    fun newIds(texts: List<String>, n: Int, rng: Random): List<String> {
        val blob = texts.joinToString(" ").lowercase()
        val out = LinkedHashSet<String>()
        while (out.size < n) {
            val c = String(CharArray(ID_LENGTH) { ALPHABET[rng.nextInt(ALPHABET.length)] })
            if (c !in blob && !UNKNOWN.lowercase().startsWith(c)) out += c
        }
        return out.toList()
    }

    private fun oneLine(text: String): String = ChatTemplate.plain(text.replace(Regex("\\s+"), " ").trim())

    private fun noteLine(c: Candidate): String {
        val t = oneLine(c.item.text).let { if (it.length > NOTE_PROMPT_CHARS) it.substring(0, NOTE_PROMPT_CHARS) + "…" else it }
        return "[${c.id}] (${c.item.dateIso}) $t"
    }

    private fun render(offered: List<Candidate>, exchanges: List<Exchange>, user: String, data: String): String = buildString {
        append(ChatTemplate.system(buildString {
            append(CARD).append("\n\nNotes:")
            if (offered.isEmpty()) append("\n(none)") else for (c in offered) append('\n').append(noteLine(c))
        }))
        for (e in exchanges) append(ChatTemplate.user(e.user, withSwitch = false)).append(ChatTemplate.assistant(e.assistant))
        append(ChatTemplate.user(if (data.isEmpty()) user else user + "\n\n" + data)).append(ChatTemplate.assistantOpen())
    }

    /**
     * The closed-list prompt for [question] inside the model's window. Pure given [rng] and [counter]. Drops, in order: the
     * oldest exchanges, the lowest-ranked notes, the untrusted data, then the tail of the question. [memories] are best first.
     */
    fun ask(
        question: String,
        memories: List<RecalledItem>,
        exchanges: List<Exchange>,
        untrusted: List<UntrustedText>,
        nonce: String,
        counter: TokenCounter,
        rng: Random,
    ): Asked {
        val ids = newIds(memories.map { it.text }, memories.size, rng)
        var spent = 0
        val offered = memories.zip(ids) { m, id -> Candidate(id, m) }
            .takeWhile { spent += counter.count(noteLine(it) + "\n"); spent <= Budget.MEMORIES }.toMutableList()
        val kept = SessionWindow.split(exchanges, counter).kept.toMutableList()
        val data = untrusted.toMutableList()
        var user = question
        val limit = CONTEXT_TOKENS - Budget.ANSWER
        fun build() = render(offered, kept, user, Quarantine.render(data, nonce))
        var prompt = build()
        while (counter.count(prompt) > limit) {
            when {
                kept.isNotEmpty() -> kept.removeAt(0)
                offered.isNotEmpty() -> offered.removeAt(offered.lastIndex)
                data.isNotEmpty() -> data.removeAt(data.lastIndex)
                user.isNotEmpty() -> user = user.substring(0, user.length / 2)
                else -> break
            }
            prompt = build()
        }
        return Asked(prompt, offered.toList())
    }

    private val closed = Regex("^(?:$UNKNOWN|([a-z0-9]{$ID_LENGTH}(?:,[a-z0-9]{$ID_LENGTH}){0,${MAX_IDS - 1}}))(?![a-z0-9A-Z,])")

    /**
     * The offered candidates the model chose, in the order it named them and without repeats. Only the leading closed-grammar
     * prefix of [raw] counts and anything after it is discarded. Empty for UNKNOWN, for anything outside the grammar, and when any
     * named id was not offered, so an id the model made up can never pick a note.
     */
    fun parse(raw: String, offered: List<Candidate>): List<Candidate> {
        val m = closed.find(raw.trim()) ?: return emptyList()
        val named = m.groupValues[1].takeIf { it.isNotEmpty() }?.split(',')?.distinct() ?: return emptyList()
        val byId = offered.associateBy { it.id }
        val chosen = named.map { byId[it] ?: return emptyList() }
        return chosen
    }

    /** The stored notes themselves, each cut only at [ChatTemplate.MAX_ANSWER_CHARS], one per line. Never model text. */
    fun render(chosen: List<Candidate>): String = chosen.joinToString("\n") { capAnswer(it.item.text) }
}
