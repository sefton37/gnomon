package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RankingTest {
    private val now = 1_000_000_000L
    private val minute = 60_000L

    // A plain notification now starts held back unless its structure gives it a surfacing prior. The "plain" fixture
    // therefore carries the event category (prior 0.70); a conversation is a notification the system flags as one.
    private fun n(
        key: String,
        ageMin: Long = 1,
        messaging: Boolean = false,
        category: String? = "event",
        ongoing: Boolean = false,
        groupSummary: Boolean = false,
        media: Boolean = false,
        progress: Boolean = false,
        importance: Int = 3,
        canReply: Boolean = false,
    ) = NotifInfo(
        key = key, packageName = "pkg.$key", title = "t$key", text = "x$key",
        postTimeMs = now - ageMin * minute, category = category, messaging = messaging,
        ongoing = ongoing, groupSummary = groupSummary, media = media, progress = progress,
        importance = importance, canReply = canReply, channelId = "main", conversation = messaging,
    )

    @Test
    fun messagingStyleOutranksPlain() {
        val r = rankNotifications(listOf(n("a-plain"), n("b-chat", messaging = true)), now)
        assertEquals(listOf("b-chat", "a-plain"), r.needsYou.map { it.key })
    }

    @Test
    fun ongoingNeverNeedsYou() {
        val r = rankNotifications(listOf(n("a", ongoing = true), n("b")), now)
        assertEquals(listOf("b"), r.needsYou.map { it.key })
        assertEquals(0, r.heldBackCount)
    }

    @Test
    fun groupSummaryExcluded() {
        val r = rankNotifications(listOf(n("a", groupSummary = true, messaging = true)), now)
        assertTrue(r.needsYou.isEmpty())
        assertEquals(0, r.heldBackCount)
    }

    @Test
    fun mediaAndProgressExcluded() {
        val r = rankNotifications(listOf(n("a", media = true), n("b", progress = true), n("c", category = "transport")), now)
        assertTrue(r.needsYou.isEmpty())
        assertEquals(0, r.heldBackCount)
    }

    @Test
    fun needsYouCappedAtFive() {
        val items = (1..9).map { n("k%02d".format(it), messaging = true) }
        val r = rankNotifications(items, now)
        assertEquals(5, r.needsYou.size)
        assertEquals(5, MAX_NEEDS_YOU)
    }

    @Test
    fun handledIsEligibleMinusNeedsYou() {
        val items = (1..9).map { n("k%02d".format(it)) } +
            listOf(n("ongoing", ongoing = true), n("quiet", importance = 2))
        val r = rankNotifications(items, now)
        assertEquals(5, r.needsYou.size)
        // Four surfacing items did not fit; the low-importance one is held back and counted too.
        assertEquals(5, r.heldBackCount)
    }

    @Test
    fun tieBreakStableByKey() {
        val items = listOf(n("c"), n("a"), n("b"))
        val first = rankNotifications(items, now).needsYou.map { it.key }
        val again = rankNotifications(items.reversed(), now).needsYou.map { it.key }
        assertEquals(listOf("a", "b", "c"), first)
        assertEquals(first, again)
    }

    @Test
    fun olderNotificationsDecay() {
        val r = rankNotifications(listOf(n("a-old", ageMin = 600), n("b-new", ageMin = 2)), now)
        assertEquals(listOf("b-new", "a-old"), r.needsYou.map { it.key })
        assertFalse(r.needsYou.isEmpty())
    }

    @Test
    fun callAndReminderRankAboveEmail() {
        val r = rankNotifications(
            listOf(n("a-mail", category = "email"), n("b-call", category = "call"), n("c-rem", category = "reminder")), now,
        )
        assertEquals(setOf("b-call", "c-rem"), r.needsYou.take(2).map { it.key }.toSet())
    }

    @Test
    fun replyCapableRanksHigher() {
        val r = rankNotifications(listOf(n("a-no"), n("b-reply", canReply = true)), now)
        assertEquals("b-reply", r.needsYou.first().key)
    }
}
