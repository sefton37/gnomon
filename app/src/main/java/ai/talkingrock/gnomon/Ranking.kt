package ai.talkingrock.gnomon

/**
 * What the ranking needs to know about one notification. Holds no intents and nothing that can act. The title and text
 * are kept only so the screen can show the notification; the ranking never reads them (see [Features]).
 */
data class NotifInfo(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postTimeMs: Long,
    val category: String? = null,
    val messaging: Boolean = false,
    val ongoing: Boolean = false,
    val groupSummary: Boolean = false,
    val media: Boolean = false,
    val progress: Boolean = false,
    /** NotificationManager importance of the channel, 0 to 5; 3 is the default level. */
    val importance: Int = 3,
    val canReply: Boolean = false,
    /** The notification channel's id, an identifier the app chose. */
    val channelId: String? = null,
    /** The system's own flag that this is a conversation (below API 31 the listener falls back to MessagingStyle). */
    val conversation: Boolean = false,
    val ambient: Boolean = false,
    /** The person's own verdict on the channel as the system records it: -1 negative, 0 none, 1 positive. */
    val sentiment: Int = 0,
    /** A normalised sender key from [PersonKey], in memory only; null for a plain notification. */
    val sender: String? = null,
    /** True when the Person carries a saved-contact URI. A feature of the notification, not a permission. */
    val contactLinked: Boolean = false,
)

/**
 * The ranking result. [heldBackCount] is always the size of [held]: the number the pane shows is the list the person
 * can open. [why] explains each needs-you item and [heldWhy] each held one, by key.
 */
data class Ranked(
    val needsYou: List<NotifInfo>,
    val heldBackCount: Int,
    val held: List<NotifInfo> = emptyList(),
    val why: Map<String, Reason> = emptyMap(),
    val heldWhy: Map<String, Reason> = emptyMap(),
)

const val MAX_NEEDS_YOU = 5

/**
 * Deterministic needs-you ranking over what the [learner] knows. Structural notifications (ongoing, media, progress,
 * group summaries, system categories) are neither listed nor counted. Every other one is either surfaced, because it was
 * pinned, belongs to the inner circle or scores at or above the bar, or held back with a reason. The top
 * [MAX_NEEDS_YOU] surfaced items need you, ordered by pin, score, reply capability and recency; the others wait in the
 * held list with the reason that there is no room. Ties break by key so the order is stable.
 */
fun rankNotifications(items: List<NotifInfo>, nowMs: Long, learner: Learner = Learner.cold()): Ranked {
    val decisions = learner.decideAll(items, nowMs)
    val surfaced = decisions.filter { it.surface }
        .sortedWith(compareByDescending<Decision> { it.tier }.thenByDescending { it.order }.thenBy { it.item.key })
    val top = surfaced.take(MAX_NEEDS_YOU)
    val overflow = surfaced.drop(MAX_NEEDS_YOU).map { it.copy(reason = Reason(ReasonCode.HELD_OVER_LIMIT)) }
    val held = (decisions.filterNot { it.surface } + overflow)
        .sortedWith(compareByDescending<Decision> { it.order }.thenBy { it.item.key })
    return Ranked(
        needsYou = top.map { it.item },
        heldBackCount = held.size,
        held = held.map { it.item },
        why = top.associate { it.item.key to it.reason },
        heldWhy = held.associate { it.item.key to it.reason },
    )
}
