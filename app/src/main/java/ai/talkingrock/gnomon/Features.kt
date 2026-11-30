package ai.talkingrock.gnomon

import java.util.Locale

/** At most this many entries are read from the channel-id hint list; the rest of the file is ignored. */
const val HINT_MAX_ENTRIES = 40

/** The most any one hint can lower a prior. */
const val HINT_ENTRY_CAP = 0.10

/** The most all hints together can lower a prior, however many match. */
const val HINT_TOTAL_CAP = 0.20

/** The single bar a score must reach for a notification to need the person. */
const val SURFACE_BAR = 0.50

/** One app channel posting more than [FLOOD_FREE] times inside [FLOOD_WINDOW_MS] starts to lose its non-person posts. */
const val FLOOD_WINDOW_MS = 3 * 60 * 60 * 1000L
const val FLOOD_FREE = 4
private const val FLOOD_STEP = 0.04
private const val FLOOD_MAX = 0.40

/**
 * A minor, optional feature: channel-id fragments that developers use for marketing channels, from
 * `res/raw/channel_hints.txt` (one fragment and an optional weight per line, `#` starts a comment, overridable per
 * language by a raw-xx folder). It is never required: the language-agnostic structure alone holds a flood, and the
 * tests run the same flood with this list empty. The list is capped in size and in weight.
 */
class ChannelHints private constructor(val entries: List<Pair<String, Double>>) {
    /** How much the matching fragments lower a prior for this channel id, never more than [HINT_TOTAL_CAP]. */
    fun penalty(channel: String?): Double {
        if (channel.isNullOrEmpty() || entries.isEmpty()) return 0.0
        val id = TextNorm.nfc(channel).lowercase(Locale.ROOT)
        return entries.filter { id.contains(it.first) }.sumOf { it.second }.coerceAtMost(HINT_TOTAL_CAP)
    }

    companion object {
        val NONE = ChannelHints(emptyList())

        fun parse(source: String): ChannelHints {
            val out = mutableListOf<Pair<String, Double>>()
            for (raw in source.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(Regex("\\s+"), limit = 2)
                val token = TextNorm.nfc(parts[0]).lowercase(Locale.ROOT)
                val weight = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: HINT_ENTRY_CAP
                out += token to weight.coerceIn(0.0, HINT_ENTRY_CAP)
                if (out.size == HINT_MAX_ENTRIES) break
            }
            return ChannelHints(out.filter { it.second > 0.0 })
        }
    }
}

/**
 * Everything the ranking may know about one notification, and none of it is text: the app, the channel, a hashed-later
 * sender key, the category, the channel's importance and the system's own flags.
 */
data class Features(
    val pkg: String,
    val channel: String,
    val sender: String?,
    val category: String?,
    val importance: Int,
    val conversation: Boolean,
    val messaging: Boolean,
    val canReply: Boolean,
    val ambient: Boolean,
    val sentiment: Int,
    val contactLinked: Boolean,
    val postTimeMs: Long,
)

fun featuresOf(n: NotifInfo): Features = Features(
    pkg = n.packageName,
    channel = n.channelId.orEmpty(),
    sender = n.sender,
    category = n.category,
    importance = n.importance,
    conversation = n.conversation,
    messaging = n.messaging,
    canReply = n.canReply,
    ambient = n.ambient,
    sentiment = n.sentiment,
    contactLinked = n.contactLinked,
    postTimeMs = n.postTimeMs,
)

private val STRUCTURAL_CATEGORIES = setOf("transport", "progress", "service", "sys", "status")
private val PROMO_CATEGORIES = setOf("promo", "recommendation", "social", "news")

/** Ongoing, media, progress, group summaries and system categories stay in the shade: not listed, not counted. */
fun isStructural(n: NotifInfo): Boolean =
    n.ongoing || n.media || n.progress || n.groupSummary || n.category in STRUCTURAL_CATEGORIES

/** A prior and the facts behind it, so a held-back reason can say which one applied. */
data class Prior(val value: Double, val promoLike: Boolean, val floodPenalty: Double)

/** Cold-start priors from structure only. One constant per rule, one place to read them. */
object Priors {
    fun isPromoCategory(category: String?): Boolean = category in PROMO_CATEGORIES

    fun isPerson(f: Features): Boolean = f.conversation || f.sender != null

    private fun base(f: Features): Double {
        val c = f.category
        return when {
            f.conversation -> if (f.contactLinked) 0.90 else 0.85
            c == "call" || c == "alarm" || c == "reminder" -> 0.85
            c in PROMO_CATEGORIES -> 0.10
            c == "event" -> 0.70
            f.sender != null -> if (f.contactLinked) 0.60 else 0.45
            c == "email" -> 0.45
            f.messaging || c == "msg" -> 0.45
            else -> 0.40
        }
    }

    /** [sameAppPosts] is how many notifications this app channel has posted inside [FLOOD_WINDOW_MS], this one included. */
    fun of(f: Features, hints: ChannelHints, sameAppPosts: Int): Prior {
        var p = base(f)
        if (f.importance < 3) p = minOf(p, 0.15)
        if (f.importance >= 4) p += 0.08
        if (f.sentiment < 0) p -= 0.25
        if (f.ambient) p -= 0.15
        val person = isPerson(f)
        val hint = if (person) 0.0 else hints.penalty(f.channel)
        p -= hint
        val flood = if (person) 0.0 else ((sameAppPosts - FLOOD_FREE).coerceAtLeast(0) * FLOOD_STEP).coerceAtMost(FLOOD_MAX)
        p -= flood
        return Prior(p.coerceIn(0.02, 0.98), isPromoCategory(f.category) || hint > 0.0, flood)
    }
}
