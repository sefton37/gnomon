package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.reach.Proposal
import ai.talkingrock.gnomon.reach.ProposalStore
import ai.talkingrock.gnomon.reach.QuietDiscovery
import ai.talkingrock.gnomon.reach.ReachAccess
import ai.talkingrock.gnomon.reach.ReachDay
import ai.talkingrock.gnomon.reach.ReachStore
import ai.talkingrock.gnomon.reach.UsageAccess
import ai.talkingrock.gnomon.reach.UsageAccessProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec K4-4. Contract under test (package ai.talkingrock.gnomon.reach):
 *
 *   enum class UsageAccess { GRANTED, DENIED, UNKNOWN };  fun interface UsageAccessProbe { fun state(): UsageAccess }
 *   interface ProposalStore { fun load(): List<Proposal>; fun save(rows: List<Proposal>); fun clear() }
 *   class ReachAccess(settings: EraSettings, probe: UsageAccessProbe, reach: ReachStore, proposals: ProposalStore) {
 *       fun active(): Boolean   // the setting is on AND the probe says GRANTED, read fresh each call
 *       fun turnOn(); fun turnOff(); fun forget()
 *   }
 *
 * The on/off choice lives in the same private settings file as the era (EraSettings); no key means off.
 */
class ReachAccessTest {
    private class FakeSettings : EraSettings {
        val values = linkedMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
    }

    private class MemReach(var rows: List<ReachDay> = emptyList()) : ReachStore {
        override fun load() = rows
        override fun save(rows: List<ReachDay>) { this.rows = rows }
        override fun clear() { rows = emptyList() }
    }

    private class MemProposals(var rows: List<Proposal> = emptyList()) : ProposalStore {
        override fun load() = rows
        override fun save(rows: List<Proposal>) { this.rows = rows }
        override fun clear() { rows = emptyList() }
    }

    private class Probe(var state: UsageAccess) : UsageAccessProbe { override fun state() = state }

    private val seedDays = listOf(ReachDay("org.mail", 20_000L, 3, 90_000L), ReachDay("org.maps", 20_000L, 1, 5_000L))
    private val seedProposals: List<Proposal> = QuietDiscovery.discover(
        nowMs = 1_000L,
        contacts = listOf(ai.talkingrock.gnomon.reach.ContactOpens("c1", "Alex", 6)),
        events = emptyList(),
    )

    @Test
    fun defaultOff() {
        val settings = FakeSettings()
        // Access is granted in Android, and Gnomon has still never been told to look: off.
        val a = ReachAccess(settings, Probe(UsageAccess.GRANTED), MemReach(seedDays), MemProposals(seedProposals))
        assertFalse(a.active())
        assertTrue("nothing is written just by asking", settings.values.isEmpty())
    }

    @Test
    fun deniedIsOff() {
        val settings = FakeSettings()
        val probe = Probe(UsageAccess.DENIED)
        val a = ReachAccess(settings, probe, MemReach(), MemProposals())
        a.turnOn()
        assertFalse("turned on in Gnomon but denied in Android is off", a.active())
        probe.state = UsageAccess.UNKNOWN
        assertFalse("an unreadable answer is off, never on", a.active())
        probe.state = UsageAccess.GRANTED
        assertTrue(a.active())
        probe.state = UsageAccess.DENIED // revoked in Android settings afterwards
        assertFalse("revoked access is off at the next look", a.active())
        // A probe that throws is an unknown answer.
        val broken = ReachAccess(settings, UsageAccessProbe { throw SecurityException("no") }, MemReach(), MemProposals())
        assertFalse(broken.active())
    }

    @Test
    fun turnOffDeletesCounts() {
        val settings = FakeSettings()
        val reach = MemReach(seedDays)
        val proposals = MemProposals(seedProposals)
        val a = ReachAccess(settings, Probe(UsageAccess.GRANTED), reach, proposals)
        a.turnOn()
        assertTrue(a.active())
        assertEquals(2, reach.load().size)
        assertTrue(proposals.load().isNotEmpty())

        a.turnOff()
        assertFalse(a.active())
        assertEquals("counts are deleted when it is turned off", emptyList<ReachDay>(), reach.load())
        assertEquals("pending discovery proposals are deleted too", emptyList<Proposal>(), proposals.load())

        // FORGET does the same and also leaves the switch off.
        reach.rows = seedDays
        proposals.rows = seedProposals
        a.turnOn()
        a.forget()
        assertFalse(a.active())
        assertEquals(emptyList<ReachDay>(), reach.load())
        assertEquals(emptyList<Proposal>(), proposals.load())
    }
}
