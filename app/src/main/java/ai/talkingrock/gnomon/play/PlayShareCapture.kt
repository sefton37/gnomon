package ai.talkingrock.gnomon.play

import ai.talkingrock.gnomon.ToolGate
import android.content.Intent

sealed interface CaptureResult {
    data class Captured(val proposalId: Long) : CaptureResult
    object Ignored : CaptureResult

    /** The tray holds the most suggestions it keeps, so this share was not taken. The owner is told. */
    object TrayFull : CaptureResult
}

/**
 * The Android share sheet as a way in (spec K1 / S31). An ACTION_SEND intent of type text/plain needs no permission; its text
 * is somebody else's words, so it is handled as untrusted: the whole capture runs in a tainted turn, lands only in the
 * proposals tray as a CLAIM with source "share", and becomes a card only when the owner taps Keep. Anything that is not
 * plain text is ignored.
 */
class PlayShareCapture(private val referee: PlayReferee) {
    fun capture(intent: Intent): CaptureResult {
        if (intent.action != Intent.ACTION_SEND) return CaptureResult.Ignored
        if (intent.type?.substringBefore(';')?.trim()?.lowercase() != "text/plain") return CaptureResult.Ignored
        // The extra is the sender's: a malformed one (a Parcelable that cannot be read) is no text at all, never a crash.
        val words = try {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().replace(Regex("\\s+"), " ").trim()
        } catch (_: Exception) {
            return CaptureResult.Ignored
        }
        if (words.isEmpty()) return CaptureResult.Ignored
        val outcome = ToolGate.turn(tainted = true) { referee.propose(PlayDraft.Fact(0L, fit(words)), SHARE_WHY, SOURCE) }
        if (outcome is Outcome.Rejected && outcome.rejection == Rejection.TrayFull) return CaptureResult.TrayFull
        return (outcome as? Outcome.Proposed)?.let { CaptureResult.Captured(it.proposalId) } ?: CaptureResult.Ignored
    }

    /** A long share is cut at a word to a card's length; the owner sees the cut text and may edit it before keeping. */
    private fun fit(text: String): String {
        if (text.length <= PlayReferee.FACT_MAX) return text
        // Never cut between the halves of a surrogate pair.
        val end = if (Character.isHighSurrogate(text[PlayReferee.FACT_MAX - 1])) PlayReferee.FACT_MAX - 1 else PlayReferee.FACT_MAX
        val head = text.substring(0, end)
        val space = head.lastIndexOf(' ')
        return if (space > PlayReferee.FACT_MAX / 2) head.substring(0, space) else head
    }

    companion object {
        const val SOURCE = "share"
        private const val SHARE_WHY = "shared to Gnomon"
    }
}

/**
 * How fast the share sheet is taken, for the whole app (spec K1 / S31). Any app may send ACTION_SEND, and the sender is not
 * reliably known, so the cap is on the rate: at most [max] shares in any [windowMs]. A burst past it is refused before the phone
 * lock is asked for, so another app cannot keep prompting for the unlock or fill the tray faster than the owner can read it.
 */
class ShareThrottle(private val max: Int = 5, private val windowMs: Long = 60_000L, private val clock: () -> Long = System::currentTimeMillis) {
    private val taken = ArrayDeque<Long>()

    /** True when this share may go on (and is counted); false when too many came just before it. */
    @Synchronized
    fun allow(): Boolean {
        val now = clock()
        while (taken.isNotEmpty() && now - taken.first() >= windowMs) taken.removeFirst()
        if (taken.size >= max) return false
        taken.addLast(now)
        return true
    }
}
