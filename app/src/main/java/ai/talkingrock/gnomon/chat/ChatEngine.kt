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
import ai.talkingrock.gnomon.play.PlayRecall
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.Random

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
 * One conversation. Per turn: a message the [CrisisGate] recognises gets the static [CrisisCard] and nothing else (no model,
 * no memory); otherwise a tool question is answered from [ToolFacts] without the model; otherwise the memory is
 * searched (with the Play's cards, spec K1, when [play] is given) and [PointerRecall] offers the recalled notes to the model as a closed id list. The model may only name ids or say
 * UNKNOWN; the reply is the stored note itself, or the fixed scope-boundary line, and the source chips are made from the notes
 * chosen. Nothing the model writes as free text is shown, stored or fed back. With no model that can answer, a status line is
 * returned and the model is never called.
 *
 * The conversation's words live in this object as well as in the memory, so a forget has to reach both. The engine listens to
 * the memory: forgetting its chat or everything starts a fresh chat (new session, no exchanges), and forgetting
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
    private val rng: Random = SecureRandom(),
    private val play: PlayRecall? = null,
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
    private var epoch = 0
    private val stopListening = memory.onForget(::forgot)

    /** Stops listening to the memory. */
    fun release() = stopListening()

    private fun reset() {
        sessionId = null
        exchanges = emptyList()
        turnIds = emptyList()
        seen.clear()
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
    fun send(userText: String, facts: ToolFacts, untrusted: List<UntrustedText> = emptyList(), onToken: (String) -> Boolean = { true }): Reply {
        // The crisis gate comes first, ahead of the tool router, the memory, the taint split and the model: a person in crisis
        // gets the fixed card for their country and the model is never asked. Nothing is read from the memory or written to it
        // on this path, and untrusted text is not looked at.
        CrisisGate.classify(userText)?.let { return Reply(CrisisCard.reply(it, facts.locale), emptyList(), false) }
        return ToolGate.turn(untrusted.isNotEmpty()) {
            if (untrusted.isEmpty()) sendTurn(userText, facts, onToken) else readOnlyTurn(userText, facts, onToken, untrusted)
        }
    }

    private fun readOnlyTurn(userText: String, facts: ToolFacts, onToken: (String) -> Boolean, untrusted: List<UntrustedText>): Reply {
        val text = TextNorm.nfc(userText).trim()
        val model = llm
        if (!state.canAnswer || model == null) {
            return Reply((if (state.canAnswer) ModelState.Failed else state).statusText(strings), emptyList(), false, fromNotification = true)
        }
        val open = synchronized(lock) { sessionId }
        val picked = pointerTurn(model, text, facts, open, untrusted, onToken)
        if (picked.vetoed) return Reply(CrisisCard.text(strings, facts.locale), emptyList(), false, fromNotification = true)
        onToken(picked.text)
        return Reply(picked.text, sourcesFor(picked.chosen), false, fromNotification = true)
    }

    /** What a pointer turn produced: the line to show, the notes it came from, and whether the veto replaced it with the card. */
    private class Picked(val text: String, val chosen: List<RecalledItem>, val vetoed: Boolean)

    /**
     * Recalls the notes, offers them to the model as a closed list and renders the choice: a stored note, or the scope line.
     * The post-output veto scans the line about to be shown (a stored note or the scope line) before any of it reaches the
     * screen; what the model wrote beyond the closed grammar is thrown away by the parse and never shown. While the model writes, [onToken] is asked with an empty piece,
     * so the Stop button keeps working; the caller streams the final line once, and only when it is clean.
     */
    private fun pointerTurn(model: Llm, text: String, facts: ToolFacts, session: Long?, untrusted: List<UntrustedText>, onToken: (String) -> Boolean): Picked {
        // Only the person's own words are offered: a stored assistant line is never a record to point at.
        val memories = toMatchExpression(text, facts.locale)?.let { memory.search(it, RECALL_LIMIT, session) }.orEmpty()
            .filter { it.role == "user" }
            .map { RecalledItem(it.messageId, it.text, it.whenMs, Instant.ofEpochMilli(it.whenMs).atZone(zone).toLocalDate().toString(), it.sessionTitle) }
            .let { chat -> play?.candidates(text, facts.locale).orEmpty() + chat }
        val asked = synchronized(lock) { PointerRecall.ask(text, memories, exchanges, untrusted, Quarantine.newNonce(), counter, rng) }
        val raw = model.generate(asked.prompt, PointerRecall.ANSWER_TOKENS) { onToken("") }
        val chosen = PointerRecall.parse(stripThinking(raw), asked.offered)
        val shown = if (chosen.isEmpty()) strings.text(R.string.chat_scope_reply) else PointerRecall.render(chosen)
        val vetoed = OutputVeto.scan(shown) != null
        return Picked(shown, if (chosen.isEmpty()) emptyList() else chosen.map { it.item }, vetoed)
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
        val picked = pointerTurn(model, text, facts, sid, emptyList(), onToken)
        val answer = picked.text
        if (synchronized(lock) { epoch != ep }) return Reply(answer, emptyList(), false, userId, stale = true)
        // A vetoed exchange is quarantined: the card replaces the unsafe answer, which is never stored or replayed, and the exchange is
        // marked quarantined so nothing that reads the exchanges later can treat it as an ordinary turn.
        if (picked.vetoed) {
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
        return Reply(answer, sourcesFor(picked.chosen), false, userId, answerId)
    }

    private fun note(user: String, answer: String, userId: Long, answerId: Long, ep: Int, quarantined: Boolean = false) = synchronized(lock) {
        if (epoch != ep) return@synchronized
        exchanges = exchanges + Exchange(user, answer, quarantined)
        turnIds = turnIds + (userId to answerId)
        // Exchanges that fell out of the window are dropped, not summarised: nothing the model wrote is fed back to it.
        val over = exchanges.size - SessionWindow.split(exchanges, counter).kept.size
        if (over > 0) {
            exchanges = exchanges.drop(over)
            turnIds = turnIds.drop(over)
        }
        if (answerId != 0L) seen += answerId
    }

    companion object {
        const val RECALL_LIMIT = 8
    }
}
