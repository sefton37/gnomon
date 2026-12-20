package ai.talkingrock.gnomon.play

import ai.talkingrock.gnomon.chat.RecalledItem
import ai.talkingrock.gnomon.chat.toMatchExpression
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The Play's cards as candidates for the pointer recall (spec K1 / S31, DoD-11). A card becomes a [RecalledItem] and joins the
 * chat notes in S12's closed list, so the model still only names four-character ids or UNKNOWN and the person still sees the
 * stored words. The context wall is decided here, in Kotlin, before any candidate list is built: a Rule with scope "chat" and
 * predicate "context_wall" and params {"act_id":N} keeps every card of Act N (its facts, its scenes, and people linked to it)
 * out of the list unless the question names the Act by its title.
 */
class PlayRecall(private val source: () -> PlayKernel, private val zone: ZoneId = ZoneId.systemDefault()) {
    constructor(kernel: PlayKernel, zone: ZoneId = ZoneId.systemDefault()) : this({ kernel }, zone)

    fun candidates(question: String, locale: Locale, limit: Int = LIMIT): List<RecalledItem> {
        val expr = toMatchExpression(question, locale) ?: return emptyList()
        val kernel = source()
        val walled = walledActs(kernel, question)
        val hits = kernel.search(expr, limit * OVERFETCH).filter { allowed(kernel, it, walled) }.take(limit)
        if (hits.isEmpty()) return emptyList()
        val titles = kernel.acts().associate { it.id to it.title }
        return hits.map { h ->
            val where = h.actId?.let { titles[it] } ?: PlaySchema.YOUR_STORY
            RecalledItem(cardId(h), h.text, h.whenMs, Instant.ofEpochMilli(h.whenMs).atZone(zone).toLocalDate().toString(), where)
        }
    }

    /** Acts that a wall rule covers and the question does not name. */
    private fun walledActs(kernel: PlayKernel, question: String): Set<Long> {
        val walls = kernel.rules().filter { it.enabled && it.scope == "chat" && it.predicateKind == "context_wall" }
            .mapNotNull { (PlayJson.parseObject(it.paramsJson)?.get("act_id") as? Number)?.toLong() }.toSet()
        if (walls.isEmpty()) return emptySet()
        val asked = question.lowercase(Locale.ROOT)
        return kernel.acts().filter { it.id in walls }.filterNot { named(asked, it.title) }.map { it.id }.toSet()
    }

    private fun named(asked: String, title: String): Boolean {
        val t = title.lowercase(Locale.ROOT)
        return t.isNotEmpty() && Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(t) + "(?![\\p{L}\\p{N}])").containsMatchIn(asked)
    }

    private fun allowed(kernel: PlayKernel, h: PlayHit, walled: Set<Long>): Boolean {
        if (walled.isEmpty()) return true
        h.actId?.let { return it !in walled }
        // A person belongs to the Acts they are linked to, whichever way the link was written.
        return kernel.links().none {
            (it.fromKind == h.kind && it.fromId == h.id && it.toKind == PlayKind.ACT && it.toId in walled) ||
                (it.toKind == h.kind && it.toId == h.id && it.fromKind == PlayKind.ACT && it.fromId in walled)
        }
    }

    companion object {
        const val LIMIT = 8
        private const val OVERFETCH = 3

        /** A card's id as a RecalledItem id: negative, so it can never equal a chat message's id (source chips tell them apart by it). */
        fun cardId(h: PlayHit): Long = -(h.id * 8 + h.kind.ordinal + 1)
    }
}
