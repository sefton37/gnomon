package ai.talkingrock.gnomon.ui

import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.ResourceStrings
import ai.talkingrock.gnomon.Strings
import ai.talkingrock.gnomon.Vault
import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.ModelLocator
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.SourceChip
import ai.talkingrock.gnomon.chat.TokenCounter
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.llm.LlamaCpp
import ai.talkingrock.gnomon.memory.Admission
import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.memory.ProfilePolicy
import ai.talkingrock.gnomon.play.PlayRecall
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

/** One line of the open chat as the screen draws it. [messageId] is the line's own stored message, 0 when none. */
class ChatLine(
    val fromPerson: Boolean,
    val text: String,
    val sources: List<SourceChip> = emptyList(),
    val messageId: Long = 0L,
    /** Ties a question to its answer: both lines of one exchange carry the question's stored id. */
    val turn: Long = 0L,
)

/**
 * Runs one chat for the screen: gets the model ready off the main thread, loads it, and answers one message at a time on
 * a single worker. The model is released when the chat is closed, so it holds no memory while Gnomon is on the home screen.
 */
class ChatController(context: Context) {
    private val app = context.applicationContext
    private val store = MemoryStore.forContext(app)
    private val locator = ModelLocator(app)
    private val strings: Strings = ResourceStrings(app.resources)
    private val worker = Executors.newSingleThreadExecutor()

    var state: ModelState by mutableStateOf(locator.state())
        private set
    var busy: Boolean by mutableStateOf(false)
        private set
    /** True only while a message is being answered (not while the model is being prepared). */
    var answering: Boolean by mutableStateOf(false)
        private set
    val lines = mutableStateListOf<ChatLine>()

    @Volatile private var llm: LlamaCpp? = null
    @Volatile private var engine: ChatEngine? = null
    @Volatile private var stopRequested = false

    /** Prepares the model and builds the engine; safe to call again, it does nothing when a chat is already open. */
    fun open() {
        if (engine != null || busy) return
        busy = true
        // Getting the model ready is work the person is waiting on: the vault does not idle-lock under it.
        val hold = Vault.shared.beginWork()
        worker.execute {
            try {
                val ready = locator.prepare { state = it }
                state = ready
                if (ready == ModelState.Ready) {
                    val model = LlamaCpp.open(locator.modelFile.path, CONTEXT, THREADS)
                    if (model == null) {
                        state = ModelState.Failed
                    } else {
                        llm = model
                        engine = engineFor(model, ready)
                    }
                }
                if (engine == null) engine = engineFor(null, state)
            } finally {
                busy = false
                Vault.shared.endWork(hold)
            }
        }
    }

    private fun engineFor(model: Llm?, at: ModelState) =
        ChatEngine(
            store, model, at, strings, TokenCounter { model?.tokenCount(it) ?: (it.length + 3) / 4 }, ChatTemplate.CARD,
            play = PlayRecall({ store.play() }),
        ).also {
            // The knows screen is drawn over this chat. A forget there that covers it empties the screen's lines too.
            it.onFresh = { lines.clear() }
            it.onDropped = { id ->
                val gone = lines.firstOrNull { l -> l.messageId == id }
                if (gone != null) lines.removeAll { l -> l.messageId == id || (gone.fromPerson && l.turn == gone.turn) }
            }
        }

    /** Sends [text]; the answer is appended to [lines] when it is done. */
    fun send(text: String, facts: ToolFacts) {
        val e = engine ?: return
        if (busy || text.isBlank()) return
        busy = true
        answering = true
        stopRequested = false
        // An answer being written is activity (the person is waiting, not idle): the 60 s window must not close the chat
        // and free the model in the middle of it. The window starts again when the answer is done.
        val hold = Vault.shared.beginWork()
        worker.execute {
            try {
                val reply = e.send(text, facts) { !stopRequested }
                // A forget that touched this chat while the answer was written voids it: neither line is shown.
                if (!reply.stale) {
                    lines += ChatLine(true, text.trim(), messageId = reply.userMessageId, turn = reply.userMessageId)
                    // An answer written from other apps' text says so, and nothing of that turn was stored.
                    val shown = if (reply.fromNotification) reply.text + "\n" + strings.text(R.string.chat_from_notification) else reply.text
                    lines += ChatLine(false, shown, reply.sources, reply.assistantMessageId, reply.userMessageId)
                }
            } finally {
                answering = false
                busy = false
                Vault.shared.endWork(hold)
            }
        }
    }

    /** Stops the answer being written; what was written so far is kept. */
    fun stop() {
        stopRequested = true
    }

    /** Adds the person's own message to the core profile. */
    fun remember(line: ChatLine): Admission =
        store.addFact(line.text, ProfilePolicy.sourceForMessage(line.messageId), System.currentTimeMillis())

    /** Closes the chat: the model is freed and the screen's lines are dropped. Stored memory stays. */
    fun close() {
        worker.execute {
            engine?.release()
            llm?.close()
            llm = null
            engine = null
        }
        lines.clear()
    }

    private companion object {
        const val CONTEXT = 3072
        const val THREADS = 4
    }
}
