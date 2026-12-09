package ai.talkingrock.gnomon

/**
 * The unlock state of the sensitive stores (the chat memory). Locked until the owner opens it with the device credential;
 * locked again by inactivity, by the screen turning off, or by Lock now. Locking drops the key handle (its bytes are
 * overwritten) and tells every registered cache to drop what it decrypted. The clock is injected so the tests need no
 * waiting. An inactivity window of zero means every open needs the credential (the posture shortens the window to that
 * when the phone looks compromised).
 *
 * Work in progress is activity: while an answer is being written (see [beginWork]) the inactivity window does not run, and
 * it starts again when the work ends. The screen turning off, Lock now and the zero window still lock at once.
 */
class Vault(private val clock: () -> Long = System::currentTimeMillis, private val inactivityMs: Long = INACTIVITY_MS) {

    /** Something that holds decrypted data and must let go when the vault locks. */
    fun interface Lockable {
        fun lockNow()
    }

    private val caches = mutableListOf<Lockable>()
    private var key: ByteArray? = null
    private var openedAt = 0L
    private var lastUse = 0L
    private var open = false

    // Work in progress. [session] changes at every lock, so a hold taken before a lock never pins a later session open.
    private var session = 0L
    private var holds = 0

    @Synchronized
    fun register(cache: Lockable) {
        caches += cache
    }

    @Synchronized
    fun unlock(keyHandle: ByteArray?) {
        key?.fill(0)
        key = keyHandle
        open = true
        openedAt = clock()
        lastUse = openedAt
    }

    /**
     * Marks work in progress (an answer being written): the vault does not idle-lock until the matching [endWork]. Returns the
     * hold to give back; with the vault locked it returns [NO_HOLD], which holds nothing.
     */
    @Synchronized
    fun beginWork(): Long {
        if (!open) return NO_HOLD
        holds++
        return session
    }

    /** Ends the work [hold] stands for and restarts the inactivity window from now. A hold from before a lock does nothing. */
    @Synchronized
    fun endWork(hold: Long) {
        if (hold == NO_HOLD || hold != session || holds == 0) return
        holds--
        lastUse = clock()
    }

    /** Counts a use of the vault as activity, extending the window. */
    @Synchronized
    fun touch() {
        if (isOpen()) lastUse = clock()
    }

    @Synchronized
    fun isOpen(): Boolean {
        // A window of zero is never held open: it exists so that every open needs the credential.
        val held = holds > 0 && inactivityMs > 0
        if (open && !held && clock() - lastUse > inactivityMs) lockNow()
        return open
    }

    /** The key handle while open, else null. */
    @Synchronized
    fun key(): ByteArray? = if (isOpen()) key else null

    @Synchronized
    fun onScreenOff() = lockNow()

    /** Drops the key handle and every decrypted cache. A failing cache never stops the others. Safe to call twice. */
    @Synchronized
    fun lockNow() {
        if (!open && key == null) return
        key?.fill(0)
        key = null
        open = false
        holds = 0
        session++
        for (c in caches) {
            try {
                c.lockNow()
            } catch (_: RuntimeException) {
                // One cache failing to clear must not leave the others holding plaintext.
            }
        }
    }

    companion object {
        /** Idle time before the vault locks itself. */
        const val INACTIVITY_MS = 60_000L

        /** The hold [beginWork] returns when the vault is locked. */
        const val NO_HOLD = -1L

        /** The vault of this process. */
        val shared = Vault()
    }
}
