package ai.talkingrock.gnomon

/** Shared builders for the ranking tests: one notification with only structure the test cares about. */
internal const val NOW = 1_000_000_000_000L
internal const val MINUTE = 60_000L

internal fun info(
    key: String = "k1",
    pkg: String = "pkg.a",
    channel: String? = "main",
    category: String? = null,
    importance: Int = 3,
    conversation: Boolean = false,
    messaging: Boolean = false,
    sender: String? = null,
    ageMin: Long = 1,
    canReply: Boolean = false,
    ongoing: Boolean = false,
    groupSummary: Boolean = false,
    media: Boolean = false,
    progress: Boolean = false,
    ambient: Boolean = false,
    sentiment: Int = 0,
    contactLinked: Boolean = false,
    title: String = "title $key",
    text: String = "text $key",
) = NotifInfo(
    key = key, packageName = pkg, title = title, text = text, postTimeMs = NOW - ageMin * MINUTE,
    category = category, messaging = messaging, ongoing = ongoing, groupSummary = groupSummary, media = media,
    progress = progress, importance = importance, canReply = canReply, channelId = channel, conversation = conversation,
    ambient = ambient, sentiment = sentiment, sender = sender, contactLinked = contactLinked,
)

/** A learner that keeps everything in memory, with no hint list unless one is given. */
internal fun freshLearner(hints: ChannelHints = ChannelHints.NONE): Learner = Learner.cold(hints)
