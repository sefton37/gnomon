package ai.talkingrock.gnomon.reach

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Locale

/**
 * A contact and how many times it was opened in the last 7 days. UsageStatsManager cannot say which contact was opened, so
 * nothing in this build produces these. Scope waiver: the sources (contacts and calendar overlay, S32) and the staging
 * banner that shows the result (THE PLAY, S31) are other stories; this story ships the engine, the store and the
 * [ReachDevice.propose] and [ReachDevice.suggestions] seam they call, and shows suggestions nowhere else.
 */
data class ContactOpens(val contactRef: String, val displayName: String, val opens: Int)

data class CalendarOccurrence(val title: String, val startMs: Long)

/**
 * A suggestion for THE PLAY's staging banner. It is only ever a claim (the lowest trust rung), it expires, and it touches
 * no card until the person accepts it.
 */
data class Proposal(
    val entityKind: String,
    val proposedOp: String,
    val payloadJson: String,
    val reasonText: String,
    val sourceRef: String,
    val trustRung: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
)

interface ProposalStore {
    fun load(): List<Proposal>
    fun save(rows: List<Proposal>)
    fun clear()
}

/**
 * Deterministic suggestions from what the phone already holds: a contact opened often, an event that recurs on one weekday.
 * Pure: no clock, no randomness, no model. The same input in any order gives the same output.
 */
object QuietDiscovery {
    const val EXPIRY_MS = 7L * 24 * 3600 * 1000
    const val TRUST_RUNG_CLAIM = "claim"
    const val MIN_OPENS = 5
    const val MIN_RECURRENCES = 3
    private const val LOOKBACK_MS = 8L * 7 * 24 * 3600 * 1000

    fun discover(
        nowMs: Long,
        contacts: List<ContactOpens>,
        events: List<CalendarOccurrence>,
        zone: ZoneId = ZoneOffset.UTC,
    ): List<Proposal> {
        val out = mutableListOf<Proposal>()
        for (c in contacts.filter { it.opens >= MIN_OPENS }.sortedWith(compareBy({ it.contactRef }, { it.displayName }))) {
            out += claim(
                nowMs, "person", """{"name":${json(c.displayName)}}""",
                "${c.displayName} was opened ${c.opens} times in the last 7 days.", "contact:${c.contactRef}",
            )
        }
        val recent = events.filter { it.startMs in (nowMs - LOOKBACK_MS)..nowMs }
        val byTitle = recent.groupBy { it.title.trim().lowercase() }.filterKeys { it.isNotEmpty() }
        for (key in byTitle.keys.sorted()) {
            val list = byTitle.getValue(key)
            val title = list.map { it.title.trim() }.min()
            val dates = list.map { Instant.ofEpochMilli(it.startMs).atZone(zone).toLocalDate() }.distinct()
            val byDay = dates.groupBy { it.dayOfWeek }
            val best = byDay.entries.sortedWith(compareBy({ -it.value.size }, { it.key.value })).first()
            if (best.value.size < MIN_RECURRENCES) continue
            out += claim(
                nowMs, "event", """{"title":${json(title)},"weekday":${json(best.key.name)}}""",
                "$title happened ${best.value.size} times on ${weekday(best.key)}s.", "calendar:$key",
            )
        }
        return out
    }

    /** The rows still in date: a row whose expiry has come is not shown. */
    fun visible(rows: List<Proposal>, nowMs: Long): List<Proposal> = rows.filter { it.expiresAtMs > nowMs }

    /**
     * What to keep after a new run: the rows still in date, plus each fresh suggestion that is not already pending (same kind
     * and same source). A pending row keeps its own dates, so running discovery again never stacks copies or pushes an
     * expiry out; once a row has expired the same suggestion may come back as a new one.
     */
    fun merge(existing: List<Proposal>, fresh: List<Proposal>, nowMs: Long): List<Proposal> {
        val kept = visible(existing, nowMs).toMutableList()
        val seen = kept.map { it.entityKind to it.sourceRef }.toMutableSet()
        for (p in fresh) if (seen.add(p.entityKind to p.sourceRef)) kept += p
        return kept
    }

    /**
     * The one write path for suggestions: runs [discover], merges with what is pending, and saves. The caller supplies the
     * contacts and events (no source for them exists in this build) and has already checked that reach is on.
     */
    fun refresh(
        store: ProposalStore,
        nowMs: Long,
        contacts: List<ContactOpens>,
        events: List<CalendarOccurrence>,
        zone: ZoneId = ZoneOffset.UTC,
    ): List<Proposal> {
        val kept = merge(store.load(), discover(nowMs, contacts, events, zone), nowMs)
        store.save(kept)
        return kept
    }

    private fun claim(nowMs: Long, kind: String, payload: String, reason: String, source: String) =
        Proposal(kind, "create", payload, reason, source, TRUST_RUNG_CLAIM, nowMs, nowMs + EXPIRY_MS)

    private fun weekday(d: DayOfWeek) = d.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

    private fun json(s: String): String = buildString {
        append('"')
        for (ch in s) when {
            ch == '"' -> append("\\\"")
            ch == '\\' -> append("\\\\")
            ch < ' ' -> append("\\u%04x".format(ch.code))
            else -> append(ch)
        }
        append('"')
    }
}
