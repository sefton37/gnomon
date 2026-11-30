package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnerTest {
    private val bar = SURFACE_BAR

    // ---- cold start: priors from structure only -------------------------------------------------------------

    @Test
    fun coldStartPersonConversationSurfaces() {
        val l = freshLearner()
        val d = l.decide(info(conversation = true, sender = "ada"), NOW)
        assertTrue(d.surface)
        assertTrue("score ${d.score}", d.score >= 0.85 - 1e-9)
    }

    @Test
    fun coldStartCallAlarmReminderSurface() {
        val l = freshLearner()
        for (c in listOf("call", "alarm", "reminder")) {
            val d = l.decide(info(key = c, category = c), NOW)
            assertTrue("$c surfaces, score ${d.score}", d.surface)
        }
        assertTrue("an event surfaces too", l.decide(info(category = "event"), NOW).surface)
    }

    @Test
    fun coldStartPromoCategoryHeld() {
        val l = freshLearner()
        for (c in listOf("promo", "recommendation", "social", "news")) {
            val d = l.decide(info(key = c, category = c), NOW)
            assertFalse("$c is held", d.surface)
            assertEquals(ReasonCode.HELD_PROMOTIONAL, d.reason.code)
        }
    }

    @Test
    fun coldStartUnknownAppHeldNotSurfaced() {
        val d = freshLearner().decide(info(category = null), NOW)
        assertFalse(d.surface)
        assertEquals(ReasonCode.HELD_UNKNOWN, d.reason.code)
        // It is counted: held is eligible minus needs-you.
        assertEquals(1, rankNotifications(listOf(info()), NOW).heldBackCount)
    }

    @Test
    fun lowImportanceHeldAndCounted() {
        val l = freshLearner()
        for (c in listOf("call", "reminder", null)) {
            val d = l.decide(info(category = c, importance = 2), NOW)
            assertFalse("importance 2 with category $c is held", d.surface)
            assertEquals(ReasonCode.HELD_LOW_IMPORTANCE, d.reason.code)
        }
        val r = rankNotifications(listOf(info("a", category = "call", importance = 1), info("b", category = "call")), NOW)
        assertEquals(listOf("b"), r.needsYou.map { it.key })
        assertEquals(1, r.heldBackCount)
    }

    @Test
    fun negativeUserSentimentLowersPrior() {
        val l = freshLearner()
        val plain = l.decide(info(category = "event"), NOW)
        val negative = l.decide(info(category = "event", sentiment = -1), NOW)
        assertTrue(negative.score < plain.score)
        assertFalse("0.70 minus the sentiment step is under the bar", negative.surface)
        assertTrue(l.decide(info(category = "event", ambient = true), NOW).score < plain.score)
    }

    @Test
    fun floodOfOneAppDemotesItsNonPersonPosts() {
        val l = freshLearner()
        val flood = (1..14).map { info("e$it", pkg = "pkg.shop", category = "event", ageMin = it.toLong() * 4) }
        l.observePosted(flood, NOW)
        val decisions = l.decideAll(flood, NOW)
        assertTrue("the first posts of a quiet app surface, the flood does not", decisions.none { it.surface })
        assertTrue(decisions.all { it.reason.code == ReasonCode.HELD_POSTING_A_LOT })
        // A person from the same app is not penalised by the flood.
        val chat = info("c1", pkg = "pkg.shop", conversation = true, sender = "ada")
        assertTrue(l.decide(chat, NOW, flood + chat).surface)
    }

    // ---- learning ------------------------------------------------------------------------------------------

    @Test
    fun twoNotImportantTapsDemoteAChannelBelowTheBar() {
        val l = freshLearner()
        val item = info(category = "event", channel = "updates")
        assertTrue(l.decide(item, NOW).surface)
        l.notImportant(item)
        l.notImportant(item)
        val d = l.decide(item, NOW)
        assertTrue("score ${d.score} must be under the bar $bar", d.score < bar)
        assertFalse(d.surface)
        assertEquals(ReasonCode.HELD_NOT_IMPORTANT, d.reason.code)
        // A person's conversation also drops after two taps.
        val chat = info("c", pkg = "pkg.chat", channel = "dm", conversation = true, sender = "ada")
        l.notImportant(chat)
        l.notImportant(chat)
        assertFalse(l.decide(chat, NOW).surface)
    }

    @Test
    fun alwaysShowSurvivesAFloodOfNegatives() {
        val l = freshLearner()
        val item = info(channel = "orders", category = null)
        assertFalse(l.decide(item, NOW).surface)
        l.alwaysShow(item)
        assertTrue(l.decide(item, NOW).surface)
        repeat(100) { l.onSwipe(item); l.onExpire(item) }
        val d = l.decide(item, NOW)
        assertTrue(d.surface)
        assertEquals(ReasonCode.ALWAYS_SHOW, d.reason.code)
        // The user's latest explicit word wins: Not important takes the pin away.
        l.notImportant(item)
        assertFalse(l.decide(item, NOW).surface)
    }

    @Test
    fun openRaisesChannelAndPerson() {
        val l = freshLearner()
        val item = info(channel = "dm", sender = "ada", conversation = true)
        assertEquals(Elo.REFERENCE, l.channelRating(item), 0.0)
        assertEquals(Elo.REFERENCE, l.personRating(item), 0.0)
        l.onOpen(item, NOW)
        assertTrue(l.channelRating(item) > Elo.REFERENCE)
        assertTrue(l.personRating(item) > Elo.REFERENCE)
        assertTrue(l.appRating(item) > Elo.REFERENCE)
    }

    @Test
    fun swipeDismissLowersChannel() {
        val l = freshLearner()
        val item = info(category = "event")
        l.onSwipe(item)
        assertTrue(l.channelRating(item) < Elo.REFERENCE)
        assertTrue(l.appRating(item) < Elo.REFERENCE)
    }

    @Test
    fun ignoredExpiryIsWeakerThanSwipe() {
        val a = freshLearner()
        val b = freshLearner()
        val item = info()
        a.onSwipe(item)
        b.onExpire(item)
        val swipeDrop = Elo.REFERENCE - a.channelRating(item)
        val expiryDrop = Elo.REFERENCE - b.channelRating(item)
        assertTrue("expiry $expiryDrop is smaller than swipe $swipeDrop and still negative", expiryDrop in 0.0001..swipeDrop)
        assertNotEquals(expiryDrop, swipeDrop, 1e-9)
    }

    @Test
    fun explicitOutweighsImplicit() {
        val item = info()
        val neg = freshLearner().also { it.notImportant(item) }
        val swipe = freshLearner().also { it.onSwipe(item) }
        assertTrue(Elo.REFERENCE - neg.channelRating(item) > Elo.REFERENCE - swipe.channelRating(item))
        val pos = freshLearner().also { it.alwaysShow(item) }
        val open = freshLearner().also { it.onOpen(item, NOW) }
        assertTrue(pos.channelRating(item) > open.channelRating(item))
    }

    @Test
    fun channelShrinksTowardApp() {
        val taught = freshLearner()
        val hot = info("a", pkg = "pkg.fav", channel = "alerts", category = "event")
        repeat(6) { taught.onOpen(hot, NOW) }
        val sibling = info("b", pkg = "pkg.fav", channel = "other", category = "event")
        val stranger = info("c", pkg = "pkg.none", channel = "other", category = "event")
        // The new channel has no evidence of its own, so it borrows the app's good name.
        assertTrue(taught.score(sibling, NOW) > taught.score(stranger, NOW))
        // A person borrows from the channel in the same way.
        val known = info("d", pkg = "pkg.chat", channel = "dm", sender = "ada", conversation = true)
        repeat(5) { taught.onOpen(known, NOW) }
        val newcomer = info("e", pkg = "pkg.chat", channel = "dm", sender = "bob", conversation = true)
        val outsider = info("f", pkg = "pkg.chat", channel = "elsewhere", sender = "bob", conversation = true)
        assertTrue(taught.score(newcomer, NOW) > taught.score(outsider, NOW))
    }

    @Test
    fun appsDoNotLeakAcrossChannels() {
        val l = freshLearner()
        val before = l.score(info("x", pkg = "pkg.other", channel = "c", category = "event"), NOW)
        val taught = info("a", pkg = "pkg.one", channel = "c1", category = "event")
        repeat(10) { l.notImportant(taught); l.onSwipe(taught) }
        assertEquals(before, l.score(info("x", pkg = "pkg.other", channel = "c", category = "event"), NOW), 1e-12)
        // And a different channel of the same app is hurt less than the taught channel itself.
        val sameApp = info("b", pkg = "pkg.one", channel = "c2", category = "event")
        assertTrue(l.score(sameApp, NOW) > l.score(taught, NOW))
    }

    @Test
    fun ratingsStayBounded() {
        val l = freshLearner()
        val item = info(sender = "ada", conversation = true)
        repeat(5000) { l.notImportant(item) }
        assertTrue(l.channelRating(item) >= Elo.MIN_RATING)
        assertTrue(l.appRating(item) >= Elo.MIN_RATING)
        assertTrue(l.personRating(item) >= Elo.MIN_RATING)
        repeat(20000) { l.alwaysShow(item) }
        assertTrue(l.channelRating(item) <= Elo.MAX_RATING)
        assertTrue(l.personRating(item) <= Elo.MAX_RATING)
        val d = l.decide(item, NOW)
        assertTrue(d.score in 0.0..1.0)
    }

    // ---- inner circle ---------------------------------------------------------------------------------------

    @Test
    fun markedPersonAlwaysSurfacesEvenWithPromoFeatures() {
        val l = freshLearner()
        val item = info(category = "promo", importance = 2, sender = "ada", sentiment = -1, ambient = true)
        assertFalse(l.decide(item, NOW).surface)
        l.markInner(item)
        val d = l.decide(item, NOW)
        assertTrue(d.surface)
        assertEquals(ReasonCode.INNER_MARKED, d.reason.code)
        // Structural exclusions still apply: an ongoing notification never needs you.
        assertFalse(rankNotifications(listOf(item.copy(ongoing = true)), NOW, l).needsYou.isNotEmpty())
    }

    private fun openFast(l: Learner, sender: String, times: Int, latencyMin: Long, extraUnopened: Int = 0) {
        for (i in 1..times) {
            val n = info("o$i", sender = sender, ageMin = latencyMin)
            l.observePosted(listOf(n), NOW)
            l.onOpen(n, NOW)
        }
        for (i in 1..extraUnopened) l.observePosted(listOf(info("u$i", sender = sender, ageMin = 1)), NOW)
    }

    @Test
    fun learnedInnerCircleNeedsThreeOpensAndFastMedian() {
        val probe = info("probe", sender = "ada")
        val twoOpens = freshLearner().also { openFast(it, "ada", 2, 2) }
        assertEquals(InnerTag.NONE, twoOpens.innerTag(probe))
        val three = freshLearner().also { openFast(it, "ada", 3, 2) }
        assertEquals(InnerTag.LEARNED, three.innerTag(probe))
        assertTrue(three.decide(probe, NOW).surface)
        val slow = freshLearner().also { openFast(it, "ada", 4, 30) }
        assertEquals("a slow median is not an inner circle", InnerTag.NONE, slow.innerTag(probe))
        val rarely = freshLearner().also { openFast(it, "ada", 3, 2, extraUnopened = 4) }
        assertEquals("under half opened is not an inner circle", InnerTag.NONE, rarely.innerTag(probe))
    }

    @Test
    fun innerCircleTagSaysMarkedOrLearned() {
        val probe = info("probe", sender = "ada")
        val l = freshLearner().also { openFast(it, "ada", 3, 2) }
        assertEquals(InnerTag.LEARNED, l.innerTag(probe))
        l.markInner(probe)
        assertEquals(InnerTag.MARKED, l.innerTag(probe))
        assertEquals(ReasonCode.INNER_MARKED, l.decide(probe, NOW).reason.code)
        val other = freshLearner().also { openFast(it, "bob", 3, 2) }
        assertEquals(ReasonCode.INNER_LEARNED, other.decide(info("p", sender = "bob"), NOW).reason.code)
    }

    @Test
    fun unmarkingReturnsToLearnedRating() {
        val probe = info("probe", sender = "ada")
        val l = freshLearner().also { openFast(it, "ada", 3, 2) }
        val learnedScore = l.score(probe, NOW)
        l.markInner(probe)
        l.unmarkInner(probe)
        assertEquals(InnerTag.LEARNED, l.innerTag(probe))
        assertEquals(learnedScore, l.score(probe, NOW), 1e-12)
        val never = freshLearner()
        never.markInner(probe)
        never.unmarkInner(probe)
        assertEquals(InnerTag.NONE, never.innerTag(probe))
        assertEquals(Elo.REFERENCE, never.personRating(probe), 0.0)
    }
}
