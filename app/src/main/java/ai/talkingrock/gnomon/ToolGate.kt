package ai.talkingrock.gnomon

/**
 * The taint rule, in code. A turn whose context holds any untrusted text runs read-only: while [turn] is entered with
 * `tainted = true` on a thread, every memory write and every action asked of that thread is refused here, whatever the
 * model's reply says. The flag belongs to the thread that runs the turn, so the owner's own taps on another thread are
 * never blocked. The write paths consult it: `GatedMemory` (the chat engine's memory port) and `ProfilePolicy.admit`.
 */
object ToolGate {
    private val tainted = ThreadLocal<Boolean>()

    fun isTainted(): Boolean = tainted.get() == true

    /** Whether a memory write may go ahead on this thread right now. */
    fun allowWrite(): Boolean = !isTainted()

    /** Runs [block] with the taint set for its duration; the previous state is restored even when [block] throws. */
    fun <T> turn(tainted: Boolean, block: () -> T): T {
        val before = this.tainted.get()
        this.tainted.set(tainted || before == true)
        try {
            return block()
        } finally {
            if (before == null) this.tainted.remove() else this.tainted.set(before)
        }
    }

    /** Runs [block] unless the turn is tainted; returns null when it was refused. */
    fun <T> action(@Suppress("UNUSED_PARAMETER") name: String, block: () -> T): T? = if (isTainted()) null else block()
}
