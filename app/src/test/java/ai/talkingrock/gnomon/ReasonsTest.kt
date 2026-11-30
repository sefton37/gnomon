package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasonsTest {
    private val s = ResValues.english()

    private fun matrix(): List<NotifInfo> = listOf(
        info("conv", conversation = true, sender = "ada"),
        info("call", category = "call"),
        info("alarm", category = "alarm"),
        info("rem", category = "reminder"),
        info("event", category = "event"),
        info("urgent", category = "email", importance = 4),
        info("promo", category = "promo"),
        info("plain", category = null),
        info("low", category = "call", importance = 2),
        info("social", category = "social"),
    )

    @Test
    fun everySurfacedItemHasAReason() {
        val l = freshLearner()
        val items = matrix()
        val decisions = l.decideAll(items, NOW)
        assertTrue(decisions.any { it.surface } && decisions.any { !it.surface })
        for (d in decisions) {
            assertEquals("${d.item.key} reason is a held reason exactly when it is held", !d.surface, d.reason.code.held)
        }
        val r = rankNotifications(items, NOW, l)
        assertEquals(r.needsYou.map { it.key }.toSet(), r.why.keys)
        assertEquals(r.held.map { it.key }.toSet(), r.heldWhy.keys)
        // Taught and pinned items are explained too.
        val taught = freshLearner()
        val one = info("x", channel = "orders")
        taught.alwaysShow(one)
        assertEquals(ReasonCode.ALWAYS_SHOW, taught.decide(one, NOW).reason.code)
    }

    @Test
    fun usuallyOpensRequiresThreeOpensAndSixtyPercent() {
        fun run(opens: Int, seen: Int): ReasonCode {
            val l = freshLearner()
            // Slow opens (30 minutes) so the learned inner circle does not take the reason first.
            val all = (1..seen).map { info("n$it", conversation = true, sender = "ada", ageMin = 30) }
            l.observePosted(all, NOW)
            for (n in all.take(opens)) l.onOpen(n, NOW)
            return l.decide(info("probe", conversation = true, sender = "ada"), NOW).reason.code
        }
        assertEquals(ReasonCode.USUALLY_OPENS, run(opens = 3, seen = 5))
        assertEquals(ReasonCode.USUALLY_OPENS, run(opens = 4, seen = 4))
        assertNotEquals("two opens are not enough", ReasonCode.USUALLY_OPENS, run(opens = 2, seen = 2))
        assertNotEquals("three of six is under sixty percent", ReasonCode.USUALLY_OPENS, run(opens = 3, seen = 6))
    }

    @Test
    fun reasonNeverNamesAnythingNotInFeatures() {
        val l = freshLearner()
        val pinned = info("pin", channel = "orders")
        l.alwaysShow(pinned)
        val marked = info("mark", sender = "zed", category = "promo")
        l.markInner(marked)
        val muted = info("mute", channel = "noisy", category = "event")
        repeat(2) { l.notImportant(muted) }
        val items = matrix() + pinned + marked + muted +
            info("flood", pkg = "pkg.f", category = "event").let { listOf(it) }
        val predicates: Map<ReasonCode, (NotifInfo) -> Boolean> = mapOf(
            ReasonCode.CALL to { it.category == "call" },
            ReasonCode.ALARM to { it.category == "alarm" },
            ReasonCode.REMINDER to { it.category == "reminder" },
            ReasonCode.EVENT to { it.category == "event" },
            ReasonCode.CONVERSATION to { it.conversation },
            ReasonCode.URGENT to { it.importance >= 4 },
            ReasonCode.ALWAYS_SHOW to { it.key == "pin" },
            ReasonCode.INNER_MARKED to { it.key == "mark" },
            ReasonCode.HELD_LOW_IMPORTANCE to { it.importance < 3 },
            ReasonCode.HELD_PROMOTIONAL to { it.category in setOf("promo", "recommendation", "social", "news") },
            ReasonCode.HELD_NOT_IMPORTANT to { it.key == "mute" },
        )
        for (d in l.decideAll(items, NOW)) {
            val check = predicates[d.reason.code] ?: continue
            assertTrue("${d.item.key} is explained as ${d.reason.code} but its features do not say so", check(d.item))
        }
    }

    @Test
    fun reasonsAreDeterministic() {
        val items = matrix()
        val a = freshLearner().decideAll(items, NOW).associate { it.item.key to it.reason }
        val b = freshLearner().decideAll(items.reversed(), NOW).associate { it.item.key to it.reason }
        assertEquals(a, b)
        val r1 = rankNotifications(items, NOW, freshLearner())
        val r2 = rankNotifications(items.shuffled(java.util.Random(7)), NOW, freshLearner())
        assertEquals(r1.why, r2.why)
        assertEquals(r1.heldWhy, r2.heldWhy)
    }

    @Test
    fun markedAndLearnedTagsDiffer() {
        val marked = Copy.reason(s, Reason(ReasonCode.INNER_MARKED), "Messages", "Ada")
        val learned = Copy.reason(s, Reason(ReasonCode.INNER_LEARNED), "Messages", "Ada")
        assertNotEquals(marked, learned)
        assertTrue(marked.contains("Inner circle"))
        assertFalse(learned.contains("Inner circle"))
    }

    @Test
    fun everyReasonCodeHasAString() {
        val en = ResValues.defaultFile()
        val names = ReasonCode.values().map { ResValues.stringName(it.res) }
        assertEquals("one string per code", names.size, names.toSet().size)
        for (n in names) {
            assertTrue("$n is a reason string", n.startsWith("reason_"))
            assertTrue("values/$n is missing", n in en.strings)
        }
        assertEquals(en.strings.keys.filter { it.startsWith("reason_") }.toSet(), names.toSet())
        for (code in ReasonCode.values()) assertTrue(Copy.reason(s, Reason(code), "App", "Person").isNotBlank())
    }

    @Test
    fun noReasonImpliesDealtWith() {
        val banned = listOf("handled", "dealt with", "cleared", "resolved", "taken care", "dismissed", "snoozed", "removed", "will be", "probably", "might")
        for (code in ReasonCode.values()) {
            val text = Copy.reason(s, Reason(code), "App", "Person").lowercase()
            for (w in banned) assertFalse("${code.name} says '$w': $text", text.contains(w))
        }
    }
}
