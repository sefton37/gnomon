package ai.talkingrock.gnomon

/** What the ranking needs to know about one notification. Holds no intents and nothing that can act. */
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
)

data class Ranked(val needsYou: List<NotifInfo>, val heldBackCount: Int)

const val MAX_NEEDS_YOU = 5
private const val MIN_IMPORTANCE = 3

private val QUIET_CATEGORIES = setOf("transport", "progress", "service", "sys", "status", "recommendation", "promo")

/** Ongoing, media, progress, group summaries, quiet categories and low importance never need you. */
private fun eligible(n: NotifInfo): Boolean =
    !n.ongoing && !n.media && !n.progress && !n.groupSummary &&
        n.importance >= MIN_IMPORTANCE && n.category !in QUIET_CATEGORIES

private fun score(n: NotifInfo, nowMs: Long): Double {
    var s = when {
        n.messaging || n.category == "msg" -> 100.0
        n.category == "call" || n.category == "reminder" || n.category == "alarm" -> 95.0
        n.category == "email" || n.category == "event" -> 60.0
        else -> 40.0
    }
    if (n.canReply) s += 10.0
    val ageHours = ((nowMs - n.postTimeMs).coerceAtLeast(0L)) / 3_600_000.0
    s -= minOf(30.0, ageHours * 3.0)
    return s
}

/**
 * Deterministic needs-you ranking. Eligible notifications are scored (people and messages, calls and reminders first,
 * reply-capable and recent higher), the top [MAX_NEEDS_YOU] need you, and the rest of the eligible ones are held back.
 * Ties break by key so the order is stable.
 */
fun rankNotifications(items: List<NotifInfo>, nowMs: Long): Ranked {
    val ranked = items.filter(::eligible)
        .sortedWith(compareByDescending<NotifInfo> { score(it, nowMs) }.thenBy { it.key })
    val top = ranked.take(MAX_NEEDS_YOU)
    return Ranked(top, ranked.size - top.size)
}
