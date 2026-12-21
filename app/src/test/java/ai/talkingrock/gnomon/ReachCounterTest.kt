package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.reach.ReachCounter
import ai.talkingrock.gnomon.reach.ReachDay
import ai.talkingrock.gnomon.reach.ReachStore
import ai.talkingrock.gnomon.reach.UsageEvent
import ai.talkingrock.gnomon.reach.UsageEventKind.BACKGROUND
import ai.talkingrock.gnomon.reach.UsageEventKind.FOREGROUND
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec K4-3. Contract under test (package ai.talkingrock.gnomon.reach):
 *
 *   data class UsageEvent(packageName: String, kind: UsageEventKind /* FOREGROUND | BACKGROUND */, atMs: Long)
 *   data class ReachDay(packageName: String, dayIndex: Long /* epoch day in the counter's zone */, visits: Int, foregroundMs: Long)
 *   interface ReachStore { fun load(): List<ReachDay>; fun save(rows: List<ReachDay>); fun clear() }
 *   class ReachCounter(store: ReachStore, zone: ZoneId) { fun ingest(events: List<UsageEvent>); fun days(): List<ReachDay> }
 *
 * A visit is one FOREGROUND event; its duration runs to the next BACKGROUND event of the same package. Only the per-package
 * per-day integers are kept.
 */
class ReachCounterTest {
    private val day = 24L * 3600 * 1000
    private val t0 = 20_000L * day // midnight UTC of an epoch day

    private class MemStore : ReachStore {
        var rows: List<ReachDay> = emptyList()
        var saves = 0
        override fun load() = rows
        override fun save(rows: List<ReachDay>) { this.rows = rows; saves++ }
        override fun clear() { rows = emptyList() }
    }

    private fun fg(p: String, at: Long) = UsageEvent(p, FOREGROUND, at)
    private fun bg(p: String, at: Long) = UsageEvent(p, BACKGROUND, at)

    @Test
    fun countsVisitsAndDurations() {
        val store = MemStore()
        val c = ReachCounter(store, ZoneOffset.UTC)
        c.ingest(
            listOf(
                fg("org.mail", t0 + 1_000), bg("org.mail", t0 + 61_000),                       // 60 s
                fg("org.mail", t0 + 3_600_000), bg("org.mail", t0 + 3_630_000),                // 30 s
                fg("org.maps", t0 + 7_200_000), bg("org.maps", t0 + 7_205_000),                // 5 s
                fg("org.mail", t0 + day + 5_000), bg("org.mail", t0 + day + 15_000),           // next day, 10 s
            ),
        )
        val got = c.days().sortedWith(compareBy({ it.dayIndex }, { it.packageName }))
        val d0 = t0 / day
        assertEquals(
            listOf(
                ReachDay("org.mail", d0, 2, 90_000L),
                ReachDay("org.maps", d0, 1, 5_000L),
                ReachDay("org.mail", d0 + 1, 1, 10_000L),
            ),
            got,
        )
        assertEquals("what days() answers is what was saved", got.toSet(), store.load().toSet())
    }

    @Test
    fun countsAccumulateAcrossIngests() {
        val store = MemStore()
        val c = ReachCounter(store, ZoneOffset.UTC)
        c.ingest(listOf(fg("org.mail", t0 + 1_000), bg("org.mail", t0 + 2_000)))
        // A new counter over the same store carries on from what is saved.
        val again = ReachCounter(store, ZoneOffset.UTC)
        again.ingest(listOf(fg("org.mail", t0 + 5_000), bg("org.mail", t0 + 8_000)))
        assertEquals(listOf(ReachDay("org.mail", t0 / day, 2, 4_000L)), again.days())
    }

    @Test
    fun persistsNoRawEvents() {
        val store = MemStore()
        val c = ReachCounter(store, ZoneOffset.UTC)
        // 500 visits to one package in one day, each with its own timestamp.
        val events = (0 until 500).flatMap { i -> listOf(fg("org.mail", t0 + i * 10_000L), bg("org.mail", t0 + i * 10_000L + 1_000)) }
        c.ingest(events)
        assertEquals("one row per package per day, however many events", 1, store.load().size)
        assertEquals(500, store.load().single().visits)
        assertEquals(500_000L, store.load().single().foregroundMs)

        // The row type itself holds the package, the day and two counters, and nothing else: no timestamp, no title, no content.
        val fields = ReachDay::class.java.declaredFields.filter { !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertEquals(setOf("packageName", "dayIndex", "visits", "foregroundMs"), fields.map { it.name }.toSet())
        val types = fields.associate { it.name to it.type }
        assertEquals(String::class.java, types["packageName"])
        assertEquals(Long::class.javaPrimitiveType, types["dayIndex"])
        assertEquals(Int::class.javaPrimitiveType, types["visits"])
        assertEquals(Long::class.javaPrimitiveType, types["foregroundMs"])

        // Nothing the counter hands to the store mentions an event time: every saved number is a day or a sum.
        val stamps = events.map { it.atMs.toString() }.toSet()
        assertTrue(store.load().none { r -> listOf(r.dayIndex, r.visits.toLong(), r.foregroundMs).any { it.toString() in stamps } })
    }

    @Test
    fun keepsOnlyTwentyEightDays() {
        val store = MemStore()
        val c = ReachCounter(store, ZoneOffset.UTC)
        val d0 = t0 / day
        c.ingest(listOf(fg("org.mail", t0 + 1_000), bg("org.mail", t0 + 2_000)))
        c.ingest(listOf(fg("org.mail", t0 + 27 * day + 1_000), bg("org.mail", t0 + 27 * day + 2_000)), untilMs = t0 + 27 * day + 3_600_000)
        assertEquals("day 0 is still inside the window on day 27", listOf(d0, d0 + 27), store.load().map { it.dayIndex })
        c.ingest(listOf(fg("org.maps", t0 + 28 * day + 1_000), bg("org.maps", t0 + 28 * day + 2_000)), untilMs = t0 + 28 * day + 3_600_000)
        assertEquals("day 0 falls out on day 28", listOf(d0 + 27, d0 + 28), store.load().map { it.dayIndex })
    }

    @Test
    fun prunesEvenWhenNothingNewWasCounted() {
        val store = MemStore()
        store.rows = listOf(ReachDay("org.mail", t0 / day, 3, 9_000L))
        ReachCounter(store, ZoneOffset.UTC).ingest(emptyList(), untilMs = t0 + 40 * day)
        assertTrue(store.load().isEmpty())
    }
}
