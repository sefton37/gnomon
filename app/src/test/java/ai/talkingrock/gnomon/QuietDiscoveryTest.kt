package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.reach.CalendarOccurrence
import ai.talkingrock.gnomon.reach.ContactOpens
import ai.talkingrock.gnomon.reach.QuietDiscovery
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec K4-5. Contract under test (package ai.talkingrock.gnomon.reach):
 *
 *   data class ContactOpens(contactRef: String, displayName: String, opens: Int)        // opens in the last 7 days
 *   data class CalendarOccurrence(title: String, startMs: Long)
 *   data class Proposal(entityKind, proposedOp, payloadJson, reasonText, sourceRef, trustRung: String, createdAtMs, expiresAtMs: Long)
 *   object QuietDiscovery {
 *       const val EXPIRY_MS = 7 days;  const val TRUST_RUNG_CLAIM = "claim"
 *       fun discover(nowMs: Long, contacts: List<ContactOpens>, events: List<CalendarOccurrence>, zone: ZoneId = UTC): List<Proposal>
 *       fun visible(rows: List<Proposal>, nowMs: Long): List<Proposal>      // drops rows whose expiresAtMs <= nowMs
 *   }
 *
 * Pure and deterministic: no clock, no randomness, no model. A proposal is only ever a claim; it never touches a card.
 */
class QuietDiscoveryTest {
    private val day = 24L * 3600 * 1000
    private val now = 20_000L * day + 9 * 3600 * 1000 // a Tuesday-ish 09:00 UTC; only the 7-day spacing below matters

    private fun weekly(title: String, n: Int, atHour: Int = 10) =
        (1..n).map { w -> CalendarOccurrence(title, now - w * 7 * day + (atHour - 9) * 3600 * 1000L) }

    @Test
    fun frequentContactProposal() {
        val ps = QuietDiscovery.discover(
            now,
            contacts = listOf(ContactOpens("lookup/1", "Alex", 6), ContactOpens("lookup/2", "Sam", 1)),
            events = emptyList(),
        )
        assertEquals("only the contact opened often is proposed", 1, ps.size)
        val p = ps.single()
        assertEquals(QuietDiscovery.TRUST_RUNG_CLAIM, p.trustRung)
        assertEquals("claim", p.trustRung)
        assertEquals("create", p.proposedOp)
        assertTrue(p.entityKind.isNotBlank())
        assertTrue(p.reasonText, p.reasonText.contains("Alex") && p.reasonText.contains("6"))
        assertTrue(p.payloadJson, p.payloadJson.contains("Alex"))
        assertTrue(p.sourceRef.contains("lookup/1"))
        assertEquals(now, p.createdAtMs)
        // Nobody opened often enough: nothing to say.
        assertEquals(emptyList<Any>(), QuietDiscovery.discover(now, listOf(ContactOpens("lookup/2", "Sam", 1)), emptyList()))
    }

    @Test
    fun recurringEventProposal() {
        val ps = QuietDiscovery.discover(now, emptyList(), weekly("Pottery class", 4), ZoneOffset.UTC)
        assertEquals(1, ps.size)
        val p = ps.single()
        assertEquals("claim", p.trustRung)
        assertTrue(p.reasonText, p.reasonText.contains("Pottery class") && p.reasonText.contains("4"))
        assertTrue(p.payloadJson.contains("Pottery class"))

        // One-off events, and same-titled events that do not recur on one weekday, are not a pattern.
        val oneOff = listOf(CalendarOccurrence("Dentist", now - 3 * day))
        val scattered = listOf(1L, 2L, 4L, 5L).map { CalendarOccurrence("Coffee", now - it * day) }
        assertEquals(emptyList<Any>(), QuietDiscovery.discover(now, emptyList(), oneOff + scattered, ZoneOffset.UTC))

        // Deterministic: the same input in any order gives the same answer, twice.
        val contacts = listOf(ContactOpens("a", "Alex", 7), ContactOpens("b", "Bo", 9))
        val events = weekly("Pottery class", 4) + weekly("Choir", 5, atHour = 19)
        val first = QuietDiscovery.discover(now, contacts, events, ZoneOffset.UTC)
        assertEquals(first, QuietDiscovery.discover(now, contacts, events, ZoneOffset.UTC))
        assertEquals(first, QuietDiscovery.discover(now, contacts.reversed(), events.reversed(), ZoneOffset.UTC))
        assertEquals(4, first.size)
    }

    @Test
    fun expiresAfterSevenDays() {
        val ps = QuietDiscovery.discover(now, listOf(ContactOpens("a", "Alex", 6)), weekly("Pottery class", 4), ZoneOffset.UTC)
        assertEquals(2, ps.size)
        assertEquals(7 * day, QuietDiscovery.EXPIRY_MS)
        assertTrue(ps.all { it.expiresAtMs == now + 7 * day })
        assertEquals("shown on the first day", ps, QuietDiscovery.visible(ps, now))
        assertEquals("shown until the last millisecond", ps, QuietDiscovery.visible(ps, now + 7 * day - 1))
        assertEquals("gone at seven days", emptyList<Any>(), QuietDiscovery.visible(ps, now + 7 * day))
        assertEquals("and stays gone", emptyList<Any>(), QuietDiscovery.visible(ps, now + 30 * day))
        // A mixed list keeps only the rows still in date.
        val old = ps[0].copy(createdAtMs = now - 8 * day, expiresAtMs = now - day)
        assertEquals(listOf(ps[1]), QuietDiscovery.visible(listOf(old, ps[1]), now))
    }
}
