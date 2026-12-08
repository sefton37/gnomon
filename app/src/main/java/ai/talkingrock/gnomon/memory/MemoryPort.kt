package ai.talkingrock.gnomon.memory

/** One remembered message the search found, with the chat it came from. */
data class Hit(val messageId: Long, val sessionId: Long, val role: String, val text: String, val whenMs: Long, val sessionTitle: String)

/** A forget that has just happened in the memory, told to whoever holds chat state in RAM. */
sealed interface Forgot {
    class Session(val id: Long) : Forgot
    class Message(val id: Long) : Forgot
    object Everything : Forgot
}

/** What the chat engine needs of the memory. The encrypted store implements it; tests use an in-memory stand-in. */
interface MemoryPort {
    fun startSession(whenMs: Long): Long
    fun addMessage(sessionId: Long, role: String, text: String, whenMs: Long): Long
    fun search(matchExpr: String, limit: Int, excludeSession: Long?): List<Hit>
    fun facts(): List<Fact>

    /** Counts the forgets so far. An answer is stored only against the count it was started under; see [addAnswer]. */
    fun generation(): Long = 0L

    /**
     * Stores the model's answer unless a forget has happened since [ifGeneration] was read, in one step with the forgets, so an
     * answer written from words that were forgotten meanwhile is never kept. Returns the new message id, or 0 when it was refused
     * (a forget came first, or the chat is gone).
     */
    fun addAnswer(sessionId: Long, text: String, whenMs: Long, ifGeneration: Long): Long = addMessage(sessionId, "assistant", text, whenMs)

    /** Calls [listener] after every forget of a chat, a message or everything; the returned function stops the calls. */
    fun onForget(listener: (Forgot) -> Unit): () -> Unit = { }
}
