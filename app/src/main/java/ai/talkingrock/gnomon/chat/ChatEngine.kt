package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.Quarantine
import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.Strings
import ai.talkingrock.gnomon.TextNorm
import ai.talkingrock.gnomon.ToolGate
import ai.talkingrock.gnomon.UntrustedText
import ai.talkingrock.gnomon.memory.Forgot
import ai.talkingrock.gnomon.memory.GatedMemory
import ai.talkingrock.gnomon.memory.MemoryPort
import java.time.Instant
import java.time.ZoneId

/** The language model as chat sees it. The phone's implementation is llama.cpp; tests use a stand-in. */
interface Llm {
    fun tokenCount(text: String): Int

    /** Runs [prompt] and returns the full text. [onToken] gets each piece as it comes; returning false stops early. */
    fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean = { true }): String

    fun close()
}

/**
 * One answer: [fromTool] marks a quoted fact, and [sources] are the remembered messages that were put in front of the model.
 * [stale] is true when a forget touched this chat while the answer was being written: the answer was not stored and the
 * screen must not show it.
 */
class Reply(
    val text: String,
    val sources: List<SourceChip>,
    val fromTool: Boolean,
    val userMessageId: Long = 0L,
    val assistantMessageId: Long = 0L,
    val stale: Boolean = false,
    /** True for an answer written from a turn that read untrusted text: nothing of it was stored, and the screen says so. */
    val fromNotification: Boolean = false,
)

/**
 * One conversation. Per turn: a tool question is answered from [ToolFacts] without the model; otherwise the memory is
 * searched, [assembleTurn] builds the prompt inside the budget, the model answers, the thinking block is stripped, and the
 * source chips are made from the recalled items, never from the reply. With no model that can answer, a status line is
 * returned and the model is never called.
 *
 * The conversation's words live in this object as well as in the memory, so a forget has to reach both. The engine listens to
 * the memory: forgetting its chat or everything starts a fresh chat (new session, no exchanges, no summary), and forgetting
 * one message drops that exchange and the summary, which may quote it. Call [release] when the chat closes.
 */
class ChatEngine(
    memory: MemoryPort,
    private val llm: Llm?,
    private val state: ModelState,
    private val strings: Strings,
    private val counter: TokenCounter,
    private val card: String,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    // Everything below is read and written under [lock]; the memory is never called while holding it (the memory tells its
    // listeners about a forget while it holds its own lock, so the other order could deadlock).
    private val lock = Any()

    // Every write the engine makes goes through the taint rule: a turn that read untrusted text cannot write (see ToolGate).
    private val memory: MemoryPort = GatedMemory(memory)
    private var sessionId: Long? = null
    private var exchanges: List<Exchange> = emptyList()
    private var turnIds: List<Pair<Long, Long>> = emptyList()
    private val seen = mutableSetOf<Long>()
    private var summary: String = ""
    private var epoch = 0
    private val stopListening = memory.onForget(::forgot)

    /** Stops listening to the memory. */
    fun release() = stopListening()

    private fun reset() {
        sessionId = null
        exchanges = emptyList()
        turnIds = emptyList()
        seen.clear()
        summary = ""
        epoch++
    }

    /** Told after a forget emptied this conversation; the screen drops its lines. Called on the thread that forgot. */
    @Volatile var onFresh: () -> Unit = {}

    /** Told after a forget took one message out of this conversation, with its id. */
    @Volatile var onDropped: (Long) -> Unit = {}

    private fun forgot(what: Forgot) {
        var fresh = false
        var dropped = 0L
        synchronized(lock) {
            when (what) {
                Forgot.Everything -> { reset(); fresh = true }
                is Forgot.Session -> if (what.id == sessionId) { reset(); fresh = true }
                is Forgot.Message -> if (what.id in seen) {
                    val i = turnIds.indexOfFirst { it.first == what.id || it.second == what.id }
                    if (i >= 0) {
                        exchanges = exchanges.filterIndexed { j, _ -> j != i }
                        turnIds = turnIds.filterIndexed { j, _ -> j != i }
                    }
                    // The rolling summary may hold the message's words, and cannot be edited: it is rebuilt from what is left.
                    summary = ""
                    seen -= what.id
                    epoch++
                    dropped = what.id
                }
            }
        }
        if (fresh) onFresh()
        if (dropped != 0L) onDropped(dropped)
    }

    /** The open chat's id and the epoch it was read at, starting a chat when none is open. */
    private fun session(): Pair<Long, Int> {
        synchronized(lock) { sessionId?.let { return it to epoch } }
        val created = memory.startSession(clockMs())
        synchronized(lock) {
            if (sessionId == null) sessionId = created
            return sessionId!! to epoch
        }
    }

    /**
     * One turn. [untrusted] is text written by someone else (none reaches chat today: the notification listener feeds
     * only the home screen). When it is not empty the turn is tainted: the text enters the prompt only as the quarantine
     * data block, and the turn is read-only, so neither the question nor the answer is stored, no fact is added and no
     * tool or action runs.
     */
    fun send(userText: String, facts: ToolFacts, untrusted: List<UntrustedText> = emptyList(), onToken: (String) -> Boolean = { true }): Reply =
        ToolGate.turn(untrusted.isNotEmpty()) {
            if (untrusted.isEmpty()) sendTurn(userText, facts, onToken) else readOnlyTurn(userText, facts, onToken, untrusted)
        }

    private fun readOnlyTurn(userText: String, facts: ToolFacts, onToken: (String) -> Boolean, untrusted: List<UntrustedText>): Reply {
        val text = TextNorm.nfc(userText).trim()
        val model = llm
        if (!state.canAnswer || model == null) {
            return Reply((if (state.canAnswer) ModelState.Failed else state).statusText(strings), emptyList(), false, fromNotification = true)
        }
        val open = synchronized(lock) { sessionId }
        val hits = toMatchExpression(text, facts.locale)?.let { memory.search(it, RECALL_LIMIT, open) }.orEmpty()
        val memories = hits.map {
            RecalledItem(it.messageId, it.text, it.whenMs, Instant.ofEpochMilli(it.whenMs).atZone(zone).toLocalDate().toString(), it.sessionTitle)
        }
        val profile = memory.facts().map { ProfileLine(it.text, it.confidence) }
        val turn = synchronized(lock) {
            assembleTurn(TurnInput(card, profile, memories, summary, exchanges, text, untrusted, Quarantine.newNonce()), counter)
        }
        val written = generateVetted(model, turn.prompt, onToken)
        if (written.vetoed) return Reply(CrisisCard.text(strings, facts.locale), emptyList(), false, fromNotification = true)
        onToken(written.text)
        return Reply(written.text, sourcesFor(turn.usedMemories), false, fromNotification = true)
    }

    /** An answer that passed the veto, or was replaced by it. */
    private class Written(val text: String, val vetoed: Boolean)

    /**
     * Runs the model and scans the whole answer before any of it is shown: nothing is streamed while the model writes, so a phrase
     * that only completes in the last piece is still caught. The caller streams the text, once, only when it is clean. While the
     * model writes, [onToken] is still asked with an empty piece, so the Stop button keeps working.
     */
    private fun generateVetted(model: Llm, prompt: String, stillWanted: (String) -> Boolean = { true }): Written {
        val raw = model.generate(prompt, Budget.ANSWER) { stillWanted("") }
        val answer = capAnswer(stripThinking(raw)).ifEmpty { strings.text(R.string.chat_empty_answer) }
        return Written(answer, OutputVeto.scan(answer) != null)
    }

    private fun sendTurn(userText: String, facts: ToolFacts, onToken: (String) -> Boolean): Reply {
        val text = TextNorm.nfc(userText).trim()
        var (sid, ep) = session()
        // Read before the first write: the memory refuses the answer if any forget came after this count (see addAnswer).
        var gen = memory.generation()
        var userId = memory.addMessage(sid, "user", text, clockMs())
        if (userId == 0L) {
            // The chat was forgotten between opening it and writing to it: write into a fresh one.
            synchronized(lock) { if (sessionId == sid) reset() }
            session().let { sid = it.first; ep = it.second }
            gen = memory.generation()
            userId = memory.addMessage(sid, "user", text, clockMs())
        }
        synchronized(lock) { if (userId != 0L && epoch == ep) seen += userId }
        routeTool(strings, text, facts)?.let {
            note(text, it, userId, 0L, ep)
            return Reply(it, emptyList(), true, userId)
        }
        val model = llm
        if (!state.canAnswer || model == null) {
            return Reply((if (state.canAnswer) ModelState.Failed else state).statusText(strings), emptyList(), false, userId)
        }
        if (synchronized(lock) { needsRollingSummary(exchanges, counter) }) rollUp(model, ep)
        val hits = toMatchExpression(text, facts.locale)?.let { memory.search(it, RECALL_LIMIT, sid) }.orEmpty()
        val memories = hits.map {
            RecalledItem(it.messageId, it.text, it.whenMs, Instant.ofEpochMilli(it.whenMs).atZone(zone).toLocalDate().toString(), it.sessionTitle)
        }
        val profile = memory.facts().map { ProfileLine(it.text, it.confidence) }
        val turn = synchronized(lock) { assembleTurn(TurnInput(card, profile, memories, summary, exchanges, text), counter) }
        val written = generateVetted(model, turn.prompt, onToken)
        val answer = written.text
        if (synchronized(lock) { epoch != ep }) return Reply(answer, emptyList(), false, userId, stale = true)
        // A vetoed exchange is quarantined: the card replaces the unsafe answer, which is never stored or replayed, and the exchange is
        // marked so rollUp leaves it out of every rolling summary.
        if (written.vetoed) {
            val card = CrisisCard.text(strings, facts.locale)
            note(text, card, userId, 0L, ep, quarantined = true)
            return Reply(card, emptyList(), false, userId)
        }
        // The check and the write are one step in the memory, against the forgets: a forget that lands after the epoch check above
        // makes it refuse (0), and the answer is then neither kept nor shown.
        val answerId = memory.addAnswer(sid, answer, clockMs(), gen)
        if (answerId == 0L) return Reply(answer, emptyList(), false, userId, stale = true)
        note(text, answer, userId, answerId, ep)
        onToken(answer)
        return Reply(answer, sourcesFor(turn.usedMemories), false, userId, answerId)
    }

    private fun note(user: String, answer: String, userId: Long, answerId: Long, ep: Int, quarantined: Boolean = false) = synchronized(lock) {
        if (epoch != ep) return@synchronized
        exchanges = exchanges + Exchange(user, answer, quarantined)
        turnIds = turnIds + (userId to answerId)
        if (answerId != 0L) seen += answerId
    }

    /** Folds the exchanges that fell out of the window into the rolling summary, written by the model itself. */
    private fun rollUp(model: Llm, ep: Int) {
        val (all, before) = synchronized(lock) { exchanges to summary }
        val split = SessionWindow.split(all, counter)
        if (split.older.isEmpty()) return
        // Quarantined (vetoed) exchanges leave the window like any other, but their words never go to the summary prompt.
        val summarisable = split.older.filterNot { it.quarantined }
        if (summarisable.isEmpty()) {
            synchronized(lock) {
                if (epoch != ep) return
                exchanges = exchanges.takeLast(split.kept.size)
                turnIds = turnIds.takeLast(split.kept.size)
            }
            return
        }
        val transcript = summarisable.joinToString("\n") { "Person: ${it.user}\nGnomon: ${it.assistant}" }
        val ask = (if (before.isEmpty()) "" else "Summary so far: $before\n") + transcript +
            "\nWrite a summary of the conversation above in under 60 words. Keep names, places and plans."
        val prompt = ChatTemplate.system(card) + ChatTemplate.user(ask) + ChatTemplate.assistantOpen()
        val out = stripThinking(model.generate(prompt, SUMMARY_TOKENS))
        synchronized(lock) {
            // A forget while the summary was being written voids it: it was made from words that may be gone.
            if (epoch != ep) return
            if (out.isNotEmpty()) summary = out
            exchanges = exchanges.takeLast(split.kept.size)
            turnIds = turnIds.takeLast(split.kept.size)
        }
    }

    companion object {
        const val RECALL_LIMIT = 8
        const val SUMMARY_TOKENS = 100
    }
}
