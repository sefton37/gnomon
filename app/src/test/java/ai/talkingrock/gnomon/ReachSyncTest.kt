package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.reach.ContactOpens
import ai.talkingrock.gnomon.reach.Proposal
import ai.talkingrock.gnomon.reach.QuietDiscovery
import ai.talkingrock.gnomon.reach.ReachAccess
import ai.talkingrock.gnomon.reach.ReachCounter
import ai.talkingrock.gnomon.reach.ReachDay
import ai.talkingrock.gnomon.reach.ReachStore
import ai.talkingrock.gnomon.reach.UsageAccess
import ai.talkingrock.gnomon.reach.UsageAccessProbe
import ai.talkingrock.gnomon.reach.UsageEvent
import ai.talkingrock.gnomon.reach.UsageEventKind.BACKGROUND
import ai.talkingrock.gnomon.reach.UsageEventKind.FOREGROUND
import ai.talkingrock.gnomon.reach.ProposalStore
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review fixes for K4: counts survive sync boundaries, a failed write is not skipped over, and access starts from now. */
class ReachSyncTest {
    private val day = 24L * 3600 * 1000
    private val t0 = 20_000L * day
    private val d0 = t0 / day

    private class MemStore : ReachStore {
        var rows: List<ReachDay> = emptyList()
        var failing = false
        override fun load() = rows
        override fun save(rows: List<ReachDay>) {
            check(!failing) { "not written" }
            this.rows = rows
        }
        override fun clear() { rows = emptyList() }
    }

    private fun fg(p: String, at: Long) = UsageEvent(p, FOREGROUND, at)
    private fun bg(p: String, at: Long) = UsageEvent(p, BACKGROUND, at)

    /** What sync does, over a fixed event log: read [since, now), count, and move the point to where the counter says. */
    private fun sync(log: List<UsageEvent>, counter: ReachCounter, since: Long, now: Long): Long {
        val resume = counter.ingest(log.filter { it.atMs in since until now }, now)
        return resume ?: now
    }

    @Test
    fun pauseAndResumeAtOneInstantAreOneVisit() {
        val store = MemStore()
        // Listed with the resume first, as the system may hand them over.
        ReachCounter(store, ZoneOffset.UTC).ingest(
            listOf(fg("org.mail", t0 + 1_000), fg("org.mail", t0 + 5_000), bg("org.mail", t0 + 5_000), bg("org.mail", t0 + 9_000)),
        )
        assertEquals(listOf(ReachDay("org.mail", d0, 1, 8_000L)), store.rows)
    }

    @Test
    fun aVisitStillInFrontIsCountedOnceWholeOnTheNextSync() {
        val store = MemStore()
        val c = ReachCounter(store, ZoneOffset.UTC)
        val log = listOf(
            fg("org.maps", t0 + 1_000), bg("org.maps", t0 + 3_000),
            fg("org.mail", t0 + 10_000), // in front when the first sync runs
            fg("org.maps", t0 + 50_000), bg("org.maps", t0 + 52_000), // after mail started, finished before the second sync
            bg("org.mail", t0 + 90_000),
        )
        var since = t0
        since = sync(log, c, since, t0 + 20_000)
        assertEquals("the read point stops at the start of the visit still in front", t0 + 10_000, since)
        assertEquals(listOf(ReachDay("org.maps", d0, 1, 2_000L)), store.rows)

        since = sync(log, c, since, t0 + 100_000)
        assertEquals(t0 + 100_000, since)
        assertEquals(
            listOf(ReachDay("org.mail", d0, 1, 80_000L), ReachDay("org.maps", d0, 2, 4_000L)),
            store.rows.sortedBy { it.packageName },
        )
    }

    @Test
    fun aVisitThatOverlapsTheHeldOneIsHeldToo() {
        val store = MemStore()
        val log = listOf(fg("a", t0 + 1_000), fg("b", t0 + 2_000), bg("a", t0 + 3_000)) // b is still in front, a overlapped it
        val resume = ReachCounter(store, ZoneOffset.UTC).ingest(log, t0 + 10_000)
        assertEquals(t0 + 1_000, resume)
        assertEquals("nothing is counted that the next read will see again", emptyList<ReachDay>(), store.rows)
    }

    @Test
    fun aVisitThatJustLeftIsHeldSoARetunWithinASecondJoinsIt() {
        val store = MemStore()
        val c = ReachCounter(store, ZoneOffset.UTC)
        val log = listOf(fg("org.mail", t0 + 1_000), bg("org.mail", t0 + 9_500), fg("org.mail", t0 + 10_200), bg("org.mail", t0 + 20_000))
        var since = sync(log, c, t0, t0 + 10_000) // it left 500 ms before this sync
        assertEquals(t0 + 1_000, since)
        assertTrue(store.rows.isEmpty())
        since = sync(log, c, since, t0 + 30_000)
        assertEquals(listOf(ReachDay("org.mail", d0, 1, 19_000L - 0L)), store.rows) // 1000..20000 in front, 700 ms away joined
    }

    @Test
    fun aFinishedBatchMovesTheReadPointToNow() {
        val store = MemStore()
        val resume = ReachCounter(store, ZoneOffset.UTC).ingest(listOf(fg("a", t0 + 1_000), bg("a", t0 + 2_000)), t0 + 60_000)
        assertNull(resume)
        assertEquals(1, store.rows.size)
    }

    @Test
    fun aFailedWriteIsNotSkippedOver() {
        val store = MemStore().apply { failing = true }
        val c = ReachCounter(store, ZoneOffset.UTC)
        val log = listOf(fg("a", t0 + 1_000), bg("a", t0 + 2_000))
        val threw = try { c.ingest(log, t0 + 60_000); false } catch (_: IllegalStateException) { true }
        assertTrue("the failure reaches the caller, which then keeps the old read point", threw)
        store.failing = false
        c.ingest(log, t0 + 60_000)
        assertEquals(listOf(ReachDay("a", d0, 1, 1_000L)), store.rows)
    }

    // ---- access ----

    private class FakeSettings : EraSettings {
        val values = linkedMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
    }

    private class NoReach : ReachStore {
        override fun load() = emptyList<ReachDay>()
        override fun save(rows: List<ReachDay>) {}
        override fun clear() {}
    }

    private class NoProposals : ProposalStore {
        override fun load() = emptyList<Proposal>()
        override fun save(rows: List<Proposal>) {}
        override fun clear() {}
    }

    private class Probe(var state: UsageAccess) : UsageAccessProbe { override fun state() = state }

    private fun access(settings: FakeSettings, probe: Probe, now: () -> Long) = ReachAccess(settings, probe, NoReach(), NoProposals(), now)

    @Test
    fun turningOnAgainDoesNotMoveTheReadPoint() {
        var now = 1_000L
        val settings = FakeSettings()
        val a = access(settings, Probe(UsageAccess.GRANTED), { now })
        a.turnOn()
        assertEquals(1_000L, a.since())
        now = 5_000L
        a.turnOn()
        assertEquals(1_000L, a.since())
        assertEquals(1_000L, a.cursor())
    }

    @Test
    fun aRevokeForgetsTheReadPointSoAGrantCountsFromThenOn() {
        var now = 1_000L
        val probe = Probe(UsageAccess.GRANTED)
        val a = access(FakeSettings(), probe, { now })
        a.turnOn()
        now = 2_000L
        probe.state = UsageAccess.DENIED
        assertNull(a.cursor())
        assertNull("the old point is gone", a.since())
        now = 9_000L
        probe.state = UsageAccess.GRANTED
        assertNull("the first look after a grant reads nothing", a.cursor())
        assertEquals("and starts from now, not from before the revoke", 9_000L, a.since())
        now = 9_500L
        assertEquals(9_000L, a.cursor())
    }

    @Test
    fun aClockThatWentBackStartsOverInsteadOfStopping() {
        var now = 10_000L
        val a = access(FakeSettings(), Probe(UsageAccess.GRANTED), { now })
        a.turnOn()
        a.markSynced(50_000L)
        assertNull(a.cursor())
        assertEquals(10_000L, a.since())
        now = 12_000L
        assertEquals(10_000L, a.cursor())
    }

    @Test
    fun offReadsNothingAndWritesNothing() {
        val settings = FakeSettings()
        val a = access(settings, Probe(UsageAccess.GRANTED), { 1L })
        assertNull(a.cursor())
        assertFalse(settings.values.isNotEmpty())
    }

    // ---- discovery ----

    @Test
    fun runningDiscoveryAgainDoesNotStackOrExtendRows() {
        val contacts = listOf(ContactOpens("c1", "Alex", 6))
        val first = QuietDiscovery.discover(1_000L, contacts, emptyList())
        val kept = QuietDiscovery.merge(emptyList(), first, 1_000L)
        val later = 1_000L + 3 * 24 * 3600 * 1000
        val again = QuietDiscovery.merge(kept, QuietDiscovery.discover(later, contacts, emptyList()), later)
        assertEquals(first, again)
        assertEquals("the original expiry stands", 1_000L + QuietDiscovery.EXPIRY_MS, again.single().expiresAtMs)
    }

    @Test
    fun anExpiredRowIsDroppedAndTheSameSuggestionMayComeBack() {
        val contacts = listOf(ContactOpens("c1", "Alex", 6))
        val kept = QuietDiscovery.merge(emptyList(), QuietDiscovery.discover(1_000L, contacts, emptyList()), 1_000L)
        val later = 1_000L + QuietDiscovery.EXPIRY_MS + 1
        val again = QuietDiscovery.merge(kept, QuietDiscovery.discover(later, contacts, emptyList()), later)
        assertEquals(1, again.size)
        assertEquals(later, again.single().createdAtMs)
        assertEquals(emptyList<Proposal>(), QuietDiscovery.merge(kept, emptyList(), later))
    }

    // ---- lost events, and the one write path for suggestions ----

    private val hour = 3_600_000L

    @Test
    fun aVisitWhoseEndWasLostDoesNotHoldBackLaterCounting() {
        val store = MemStore()
        val counter = ReachCounter(store, ZoneOffset.UTC)
        // org.old came to the front and its BACKGROUND never arrived (a reboot); org.new came later and is finished.
        val log = listOf(fg("org.old", t0), fg("org.new", t0 + 7 * hour), bg("org.new", t0 + 7 * hour + 5_000))
        val resume = counter.ingest(log, t0 + 8 * hour)
        assertNull("nothing is held back", resume)
        assertEquals(
            listOf(ReachDay("org.new", d0, 1, 5_000L), ReachDay("org.old", d0, 1, 0L)).sortedBy { it.packageName },
            store.rows.sortedBy { it.packageName },
        )
    }

    @Test
    fun aLaterEventDoesNotStretchAVisitAcrossTheGap() {
        val store = MemStore()
        ReachCounter(store, ZoneOffset.UTC).ingest(listOf(fg("org.mail", t0), fg("org.mail", t0 + 9 * hour), bg("org.mail", t0 + 9 * hour + 4_000)))
        assertEquals(listOf(ReachDay("org.mail", d0, 2, 4_000L)), store.rows)
        val other = MemStore()
        ReachCounter(other, ZoneOffset.UTC).ingest(listOf(fg("org.mail", t0), bg("org.mail", t0 + 9 * hour)))
        assertEquals("a pause 9 hours on is a lost end, not nine hours of use", listOf(ReachDay("org.mail", d0, 1, 0L)), other.rows)
    }

    @Test
    fun aRecentVisitStillInFrontIsStillHeldBack() {
        val store = MemStore()
        val resume = ReachCounter(store, ZoneOffset.UTC).ingest(listOf(fg("org.mail", t0)), t0 + hour)
        assertEquals(t0, resume)
        assertEquals(emptyList<ReachDay>(), store.rows)
    }

    private class MemProposals : ProposalStore {
        var rows: List<Proposal> = emptyList()
        override fun load() = rows
        override fun save(rows: List<Proposal>) { this.rows = rows }
        override fun clear() { rows = emptyList() }
    }

    @Test
    fun refreshSavesClaimsAndKeepsPendingOnesUnstacked() {
        val store = MemProposals()
        val contacts = listOf(ContactOpens("c1", "Alex", 6))
        val first = QuietDiscovery.refresh(store, 1_000L, contacts, emptyList())
        assertEquals(1, first.size)
        assertEquals(first, store.rows)
        assertEquals("claim", store.rows.single().trustRung)
        QuietDiscovery.refresh(store, 2_000L, contacts, emptyList())
        assertEquals("a second run does not stack or move the expiry", first, store.rows)
        val later = 1_000L + QuietDiscovery.EXPIRY_MS + 1
        QuietDiscovery.refresh(store, later, emptyList(), emptyList())
        assertEquals("an expired row is dropped", emptyList<Proposal>(), store.rows)
    }

    // ---- wiring ----

    @Test
    fun theReachFilesAreDeclaredAndTheAppUsesReach() {
        for (n in listOf("reach_counts", "reach_proposals", "reach_counts.tmp", "reach_proposals.tmp")) assertTrue(n, StorageInventory.allowed(n))
        val main = listOf("src/main/java", "app/src/main/java").map { java.io.File(it) }.first { it.isDirectory }
        val outside = main.walkTopDown().filter { it.isFile && it.extension == "kt" && it.parentFile?.name != "reach" }.map { it.readText() }.toList()
        assertTrue("sync is called, one thread at a time", outside.any { it.contains("ReachDevice.syncAsync(") })
        assertTrue("the wipe holds the reach lock", outside.any { it.contains("ReachDevice.exclusive") })
        assertFalse("suggestions are not drawn in the Security screen", outside.any { it.contains("ReachDevice.suggestions(") })
        assertTrue("the opt-in switch is drawn", outside.any { it.contains("ReachDevice.turnOn(") && it.contains("ReachDevice.turnOff(") })
        assertTrue("the counts are shown", outside.any { it.contains("ReachCopy.line(") })
    }
}
