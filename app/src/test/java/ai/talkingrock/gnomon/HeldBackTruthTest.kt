package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class HeldBackTruthTest {
    private val s = ResValues.english()

    private fun day(): List<NotifInfo> = listOf(
        info("c1", conversation = true, sender = "ada"),
        info("c2", conversation = true, sender = "bob"),
        info("call", category = "call"),
        info("p1", category = "promo"),
        info("p2", category = null, pkg = "pkg.shop"),
        info("p3", category = null, pkg = "pkg.shop", channel = "other"),
        info("low", category = "event", importance = 2),
        info("low1", category = null, importance = 1),
        info("music", media = true),
        info("dl", progress = true),
        info("sync", ongoing = true),
        info("sum", groupSummary = true, conversation = true),
        info("nav", category = "transport"),
    )

    private fun eligible(items: List<NotifInfo>) = items.filterNot { isStructural(it) }

    @Test
    fun countEqualsListSize() {
        val l = freshLearner()
        for (n in listOf(0, 1, 5, 9, 14, 40)) {
            val items = (1..n).map { info("k%02d".format(it), category = if (it % 3 == 0) "call" else null, conversation = it % 4 == 0, sender = "s$it") }
            val r = rankNotifications(items, NOW, l)
            assertEquals("n=$n", r.held.size, r.heldBackCount)
        }
        val r = rankNotifications(day(), NOW, l)
        assertEquals(r.held.size, r.heldBackCount)
    }

    @Test
    fun includesLowImportance() {
        val r = rankNotifications(day(), NOW, freshLearner())
        assertTrue("low" in r.held.map { it.key })
        assertTrue("low1" in r.held.map { it.key })
    }

    @Test
    fun excludesOngoingMediaProgressAndSummaries() {
        val r = rankNotifications(day(), NOW, freshLearner())
        val shown = (r.needsYou + r.held).map { it.key }
        for (k in listOf("music", "dl", "sync", "sum", "nav")) assertFalse("$k is neither listed nor counted", k in shown)
        // The pane says so.
        assertTrue(s.text(R.string.held_list_note).contains("shade"))
    }

    @Test
    fun needsPlusHeldEqualsEligible() {
        val l = freshLearner()
        val items = day() + (1..12).map { info("x%02d".format(it), conversation = true, sender = "z$it") }
        val r = rankNotifications(items, NOW, l)
        assertEquals(eligible(items).size, r.needsYou.size + r.heldBackCount)
        assertEquals(MAX_NEEDS_YOU, r.needsYou.size)
        assertEquals(
            "the sixth surfacing item is held for room, and says so", ReasonCode.HELD_OVER_LIMIT,
            r.heldWhy.values.firstOrNull { it.code == ReasonCode.HELD_OVER_LIMIT }?.code,
        )
    }

    @Test
    fun everyHeldItemHasAHeldReason() {
        val r = rankNotifications(day(), NOW, freshLearner())
        assertEquals(r.held.map { it.key }.toSet(), r.heldWhy.keys)
        assertTrue(r.heldWhy.values.all { it.code.held })
        for (reason in r.heldWhy.values) assertTrue(Copy.reason(s, reason, "App", "").isNotBlank())
    }

    @Test
    fun noAccessClaimsNothing() {
        val claims = listOf("nothing", "none", "no ", "all clear", "waiting", "0")
        val texts = listOf(
            Copy.heldBackTitle(s, false, 0), Copy.heldBackBody(s, false, 0), Copy.needsYouEmpty(s, false),
            Copy.heldListTitle(s, false, 0), Copy.heldListEmpty(s, false),
        )
        for (t in texts) for (c in claims) assertFalse("$t / $c", t.lowercase().contains(c))
        // With access and an empty list the same screen gives a real answer.
        assertTrue(Copy.heldListEmpty(s, true).isNotBlank())
        assertFalse(Copy.heldListEmpty(s, true) == Copy.heldListEmpty(s, false))
    }

    @Test
    fun taughtNotImportantStaysListedAsHeld() {
        val l = freshLearner()
        val item = info("e", category = "event", channel = "updates")
        assertTrue(rankNotifications(listOf(item), NOW, l).needsYou.isNotEmpty())
        l.notImportant(item)
        l.notImportant(item)
        val r = rankNotifications(listOf(item), NOW, l)
        assertTrue(r.needsYou.isEmpty())
        assertEquals(listOf("e"), r.held.map { it.key })
        assertEquals(1, r.heldBackCount)
        assertEquals(ReasonCode.HELD_NOT_IMPORTANT, r.heldWhy.getValue("e").code)
    }

    // ---- residual 1 of the first phase: access truth after a disconnect ---------------------------------------

    @Test
    fun lineSaysNoAccessAfterDisconnect() {
        NotificationHub.resetForTest()
        NotificationHub.onListenerConnected()
        NotificationHub.publish(listOf(info("a", conversation = true, sender = "ada") to null))
        assertTrue(SetupState(homeHeld = true, listenerEnabled = true, connected = NotificationHub.connected).hasAccess)
        NotificationHub.onListenerDisconnected()
        val access = SetupState(homeHeld = true, listenerEnabled = true, connected = NotificationHub.connected).hasAccess
        assertFalse(access)
        val line = gnomonLine(s, 8, 31, 0, 0, access, true, Locale.US)
        assertTrue(line, "can't see" in line && "access" in line)
        assertTrue(NotificationHub.items.isEmpty())
    }

    @Test
    fun lineNeverTimedWhileDisconnected() {
        NotificationHub.resetForTest()
        NotificationHub.onListenerDisconnected()
        val access = NotificationHub.hasAccess(settingEnabled = true)
        for (hour in 0..23) for (needs in listOf(0, 2)) for (held in listOf(0, 3)) {
            val line = gnomonLine(s, hour, 5, needs, held, access, false, Locale.US)
            assertFalse(line, line.contains("as of"))
            assertFalse(line, line.contains("Nothing needs you"))
        }
    }
}
