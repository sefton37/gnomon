package ai.talkingrock.gnomon.reach

import java.time.Instant
import java.time.ZoneId

enum class UsageEventKind { FOREGROUND, BACKGROUND }

/** One app coming to the front or leaving it. Seen only while counting; never written down. */
data class UsageEvent(val packageName: String, val kind: UsageEventKind, val atMs: Long)

/**
 * The only thing reach keeps: for one package on one day, how many visits and how many milliseconds in front.
 * No timestamp, title or content, so the row cannot say when in the day, or what was on screen.
 */
data class ReachDay(val packageName: String, val dayIndex: Long, val visits: Int, val foregroundMs: Long)

interface ReachStore {
    fun load(): List<ReachDay>
    fun save(rows: List<ReachDay>)
    fun clear()
}

/**
 * Turns a batch of usage events into per-package per-day counts and adds them to what the store already holds.
 * A visit is one FOREGROUND event and counts on the day it began; its duration runs to the next BACKGROUND event of the
 * same package. Moving between two screens of one app leaves it for under [JOIN_MS]; that is one visit, not two. At the same
 * instant a package's BACKGROUND is read before its FOREGROUND, so a pause and a resume at one timestamp are one visit.
 *
 * Nothing but the store is remembered between calls, and the store holds only counts. So a visit that may still change is
 * not counted yet: one still in front at [untilMs], one that left less than [JOIN_MS] before it, or any visit that overlaps
 * those. [ingest] returns where the next read of events must start so those are read again whole (null when everything
 * was counted), and counts nothing at or after that point, so no event is ever counted twice or left half-counted.
 * Without [untilMs] the batch is taken as complete and every visit is counted.
 *
 * A lost event (a reboot, a crash, events Android dropped) must not stall counting or stretch a later visit across the gap.
 * No visit is taken to last [MAX_VISIT_MS] or more: one that long is a visit whose end was lost, so it is counted as a
 * visit with no duration, it is never held back, and a later event of that package starts a new visit.
 *
 * Known limit: Android reports one resume and one pause per activity, with no way to tell two windows of one app from one
 * window without reading the activity class, which reach never does. A visit that spans several windows of one app is
 * therefore counted once and may be a little short. The counts are a mirror, not a measurement.
 *
 * Only the last [WINDOW_DAYS] days are kept.
 */
class ReachCounter(private val store: ReachStore, private val zone: ZoneId) {

    fun days(): List<ReachDay> = store.load()

    private class Visit(val packageName: String, val startMs: Long, var endMs: Long?)

    fun ingest(events: List<UsageEvent>, untilMs: Long? = null): Long? {
        if (events.isEmpty()) {
            if (untilMs != null) prune(store.load(), dayOf(untilMs))
            return null
        }
        val visits = visitsOf(events, untilMs)
        var cut: Long? = null
        if (untilMs != null) {
            // Held back while it can still change: still in front, or left less than JOIN_MS ago.
            cut = visits.filter { it.endMs.let { end -> end == null || untilMs - end < JOIN_MS } }.minOfOrNull { it.startMs }
            // A visit that straddles the cut is held back too, which moves the cut earlier.
            while (cut != null) {
                val at = cut
                cut = visits.filter { it.startMs < at && it.endMs.let { end -> end == null || end >= at } }.minOfOrNull { it.startMs } ?: break
            }
        }
        val totals = linkedMapOf<Pair<String, Long>, LongArray>() // visits, foregroundMs
        for (r in store.load()) totals[r.packageName to r.dayIndex] = longArrayOf(r.visits.toLong(), r.foregroundMs)
        var counted = 0
        for (v in visits) {
            if (cut != null && v.startMs >= cut) continue
            val t = totals.getOrPut(v.packageName to dayOf(v.startMs)) { LongArray(2) }
            t[0]++
            t[1] += ((v.endMs ?: v.startMs) - v.startMs).coerceAtLeast(0L)
            counted++
        }
        if (counted > 0) {
            val rows = totals.map { (k, v) -> ReachDay(k.first, k.second, v[0].toInt(), v[1]) }
                .sortedWith(compareBy({ it.dayIndex }, { it.packageName }))
            val today = untilMs?.let(::dayOf) ?: rows.last().dayIndex
            store.save(rows.filter { it.dayIndex > today - WINDOW_DAYS })
        }
        return cut
    }

    /** Rolling window: rows older than [WINDOW_DAYS] days before [today] are deleted, even when nothing new was counted. */
    private fun prune(rows: List<ReachDay>, today: Long) {
        val kept = rows.filter { it.dayIndex > today - WINDOW_DAYS }
        if (kept.size != rows.size) store.save(kept)
    }

    /** Pairs each package's FOREGROUND with its next BACKGROUND, joining a return within [JOIN_MS]. */
    private fun visitsOf(events: List<UsageEvent>, untilMs: Long?): List<Visit> {
        val all = mutableListOf<Visit>()
        val current = HashMap<String, Visit>()
        for (e in events.sortedWith(compareBy({ it.atMs }, { it.kind != UsageEventKind.BACKGROUND }, { it.packageName }))) {
            var v = current[e.packageName]
            if (v != null && e.atMs - v.startMs >= MAX_VISIT_MS) {
                // The end of this visit was lost: it counts, with no duration, and this event is about a later visit.
                if (v.endMs == null) v.endMs = v.startMs
                v = null
            }
            when (e.kind) {
                UsageEventKind.FOREGROUND -> when {
                    v == null || v.endMs.let { end -> end != null && e.atMs - end >= JOIN_MS } -> {
                        val fresh = Visit(e.packageName, e.atMs, null)
                        all += fresh
                        current[e.packageName] = fresh
                    }
                    v.endMs != null -> v.endMs = null // back within the join window: the same visit goes on
                    // else: already in front, the same visit
                }
                UsageEventKind.BACKGROUND -> if (v != null && v.endMs == null) v.endMs = e.atMs
            }
        }
        for (v in all) {
            val end = v.endMs
            val lost = if (end == null) untilMs != null && untilMs - v.startMs >= MAX_VISIT_MS else end - v.startMs >= MAX_VISIT_MS
            if (lost) v.endMs = v.startMs
        }
        return all
    }

    private fun dayOf(atMs: Long): Long = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate().toEpochDay()

    companion object {
        const val JOIN_MS = 1_000L

        /** Counts are kept for this many days, today included; older rows are deleted at the next sync. */
        const val WINDOW_DAYS = 28L
        const val MAX_VISIT_MS = 6L * 3600 * 1000
    }
}
