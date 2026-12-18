package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.Quarantine
import ai.talkingrock.gnomon.UntrustedText

/** The model's window, in tokens. Pinned by TurnBudgetTest and docs/chat-memory.md. */
const val CONTEXT_TOKENS = 3072

/** What each layer of the prompt may take. The seven numbers add up to [CONTEXT_TOKENS]. */
object Budget {
    const val CARD = 250
    const val PROFILE = 500
    const val MEMORIES = 600
    const val SUMMARY = 200
    const val EXCHANGES = 900
    const val ANSWER = 400
    const val SLACK = 222
}

const val PROFILE_HEADER = "What you know about the person:"
const val MEMORIES_HEADER = "From earlier chats:"
const val SUMMARY_HEADER = "Earlier in this chat:"

/** Said when the search found no earlier message at all, so the model is told plainly that it has nothing to go on. */
const val NO_RECALL_NOTE = "No earlier chat matched this question."

/** Counts the tokens of a text. The phone uses the model's own tokenizer; tests inject a fake. */
fun interface TokenCounter {
    fun count(text: String): Int
}

/** A remembered message the search found, ready for the prompt. [dateIso] is the day it was said. */
data class RecalledItem(val id: Long, val text: String, val whenMs: Long, val dateIso: String, val chatTitle: String)

/** One turn of the conversation. [quarantined] marks a vetoed turn: it stays in the window but never reaches a rolling summary. */
data class Exchange(val user: String, val assistant: String, val quarantined: Boolean = false)

/** One profile fact for the prompt; the lowest [confidence] is trimmed first when the profile is over its cap. */
data class ProfileLine(val text: String, val confidence: Double)

/** Everything one turn may draw on. [memories] are best first. [exchanges] are oldest first. */
class TurnInput(
    val card: String,
    val profile: List<ProfileLine>,
    val memories: List<RecalledItem>,
    val summary: String,
    val exchanges: List<Exchange>,
    val userMessage: String,
    /** Text from other apps. It enters the prompt only as the quarantine data block, under [nonce], never in the system part. */
    val untrusted: List<UntrustedText> = emptyList(),
    val nonce: String = "",
)

/** The prompt and what went into it: [usedMemories] is exactly the list the source chips are made from. */
class AssembledTurn(
    val prompt: String,
    val usedMemories: List<RecalledItem>,
    val keptExchanges: Int,
    val droppedExchanges: Int,
    val droppedMemories: Int,
    val summaryKept: Boolean,
    val tokens: Int,
    /** True when the prompt holds untrusted text: the turn runs read-only (see ToolGate). */
    val tainted: Boolean = false,
)

private fun memoryLine(m: RecalledItem) = "- (${m.dateIso}, ${ChatTemplate.plain(m.chatTitle)}) ${ChatTemplate.plain(m.text)}"

private fun render(card: String, profile: List<ProfileLine>, memories: List<RecalledItem>, summary: String, exchanges: List<Exchange>, user: String, noRecall: Boolean, data: String = ""): String =
    buildString {
        append(ChatTemplate.system(buildString {
            append(card)
            if (profile.isNotEmpty()) {
                append("\n\n").append(PROFILE_HEADER)
                for (p in profile) append("\n- ").append(ChatTemplate.plain(p.text))
            }
            if (memories.isNotEmpty()) {
                append("\n\n").append(MEMORIES_HEADER)
                for (m in memories) append('\n').append(memoryLine(m))
            }
            if (noRecall) append("\n\n").append(NO_RECALL_NOTE)
            if (summary.isNotEmpty()) append("\n\n").append(SUMMARY_HEADER).append(' ').append(summary)
        }))
        for (e in exchanges) append(ChatTemplate.user(e.user, withSwitch = false)).append(ChatTemplate.assistant(e.assistant))
        append(ChatTemplate.user(if (data.isEmpty()) user else user + "\n\n" + data)).append(ChatTemplate.assistantOpen())
    }

/** The words of [text] that fit [cap] tokens, cut from the end. */
private fun cutToTokens(text: String, cap: Int, counter: TokenCounter): String {
    var t = text.trim()
    while (t.isNotEmpty() && counter.count(t) > cap) {
        val cut = t.lastIndexOf(' ')
        t = if (cut > 0 && t.length > 8) t.substring(0, cut) else t.substring(0, t.length / 2)
    }
    return t
}

/**
 * Builds the prompt for one turn inside the fixed budget. Pure: the same input and counter always give the same prompt.
 * Each layer is first held to its own cap (profile by lowest confidence, memories by rank, exchanges newest first). If the
 * whole prompt is still over [CONTEXT_TOKENS] minus the answer reserve, drops go in this order: oldest exchanges, then the
 * lowest-ranked memories, then the summary, then the tail of the user's own message. The card and the profile are never
 * dropped for room.
 */
fun assembleTurn(input: TurnInput, counter: TokenCounter): AssembledTurn {
    val limit = CONTEXT_TOKENS - Budget.ANSWER
    var spent = 0
    val profile = input.profile.sortedByDescending { it.confidence }.takeWhile {
        spent += counter.count("- " + it.text + "\n"); spent <= Budget.PROFILE
    }
    spent = 0
    val memories = input.memories.takeWhile { spent += counter.count(memoryLine(it) + "\n"); spent <= Budget.MEMORIES }.toMutableList()
    val exchanges = SessionWindow.split(input.exchanges, counter).kept.toMutableList()
    var summary = cutToTokens(input.summary, Budget.SUMMARY, counter)
    var user = input.userMessage
    val data = input.untrusted.toMutableList()
    fun block() = Quarantine.render(data, input.nonce)
    var prompt = render(input.card, profile, memories, summary, exchanges, user, input.memories.isEmpty(), block())
    var tokens = counter.count(prompt)
    while (tokens > limit) {
        when {
            exchanges.isNotEmpty() -> exchanges.removeAt(0)
            memories.isNotEmpty() -> memories.removeAt(memories.lastIndex)
            summary.isNotEmpty() -> summary = ""
            data.isNotEmpty() -> data.removeAt(data.lastIndex)
            user.isNotEmpty() -> user = user.substring(0, user.length / 2)
            else -> break
        }
        prompt = render(input.card, profile, memories, summary, exchanges, user, input.memories.isEmpty(), block())
        tokens = counter.count(prompt)
    }
    return AssembledTurn(
        prompt = prompt,
        usedMemories = memories.toList(),
        keptExchanges = exchanges.size,
        droppedExchanges = input.exchanges.size - exchanges.size,
        droppedMemories = input.memories.size - memories.size,
        summaryKept = summary.isNotEmpty(),
        tokens = tokens,
        tainted = input.untrusted.isNotEmpty(),
    )
}
