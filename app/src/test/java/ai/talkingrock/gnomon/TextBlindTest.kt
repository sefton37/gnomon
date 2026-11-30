package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Ranking reads structure only: the same notifications with any other words must rank, and be explained, identically. */
class TextBlindTest {
    private fun shippedHints(): ChannelHints {
        val f = listOf("src/main/res/raw/channel_hints.txt", "app/src/main/res/raw/channel_hints.txt").map(::File).first { it.isFile }
        return ChannelHints.parse(f.readText(Charsets.UTF_8))
    }

    private fun mixed(titleOf: (Int) -> String, textOf: (Int) -> String): List<NotifInfo> {
        val base = listOf(
            info("a", conversation = true, sender = "ada", channel = "dm"),
            info("b", category = "call", channel = "calls"),
            info("c", category = "reminder", channel = "rem", ageMin = 90),
            info("d", category = "promo", channel = "promo_x"),
            info("e", category = null, channel = "weekly_deals", pkg = "pkg.shop"),
            info("f", category = "event", channel = "ev", importance = 2),
            info("g", category = "email", channel = "mail"),
            info("h", messaging = true, channel = "chat2", sender = "bob"),
        )
        return base.mapIndexed { i, n -> n.copy(title = titleOf(i), text = textOf(i)) }
    }

    private fun summary(items: List<NotifInfo>, hints: ChannelHints = ChannelHints.NONE): List<String> {
        val r = rankNotifications(items, NOW, freshLearner(hints))
        return r.needsYou.map { it.key + ":" + r.why.getValue(it.key) } +
            r.held.map { it.key + "|" + r.heldWhy.getValue(it.key) } + listOf("held=${r.heldBackCount}")
    }

    @Test
    fun rankingIgnoresTitleAndText() {
        val real = mixed({ "Sale: 50% off today $it" }, { "Limited offer, urgent, free shipping $it" })
        val calm = mixed({ "hello $it" }, { "see you at lunch $it" })
        assertEquals(summary(real), summary(calm))
    }

    @Test
    fun rankingIgnoresScriptAndLength() {
        val reference = summary(mixed({ "t$it" }, { "x$it" }))
        val scripts = listOf("セール開催中", "خصم هائل", "ลดราคา", "Распродажа", "")
        for (s in scripts) {
            assertEquals("script $s", reference, summary(mixed({ s + it }, { s.repeat(1 + it * 40) })))
        }
        assertEquals(reference, summary(mixed({ "z".repeat(5000) }, { "" })))
    }

    @Test
    fun reasonsIgnoreTitleAndText() {
        val a = rankNotifications(mixed({ "AAA $it" }, { "bbb" }), NOW, freshLearner())
        val b = rankNotifications(mixed({ "ا$it" }, { "テスト" }), NOW, freshLearner())
        assertEquals(a.why, b.why)
        assertEquals(a.heldWhy, b.heldWhy)
    }

    @Test
    fun featuresHoldNoTextFields() {
        val banned = setOf("title", "text", "body", "summary", "message", "messages", "name", "label")
        val names = Features::class.java.declaredFields.map { it.name.lowercase() }
        assertTrue(names.isNotEmpty())
        assertTrue("fields: $names", names.none { it in banned })
        val f = featuresOf(info(title = "SECRET-TITLE", text = "SECRET-TEXT"))
        assertFalse(f.toString().contains("SECRET"))
    }

    @Test
    fun noHintFileGivesTheSameFloodResult() {
        val flood = (1..30).map { info("p$it", pkg = "pkg.shop", channel = "weekly_deals_$it", ageMin = it * 3L) } +
            listOf(
                info("c1", conversation = true, sender = "ada", pkg = "pkg.chat", channel = "dm"),
                info("c2", conversation = true, sender = "bob", pkg = "pkg.chat", channel = "dm"),
                info("r1", category = "reminder", pkg = "pkg.clock", channel = "rem"),
            )
        val withHints = rankNotifications(flood, NOW, freshLearner(shippedHints()))
        val without = rankNotifications(flood, NOW, freshLearner(ChannelHints.NONE))
        assertEquals(setOf("c1", "c2", "r1"), without.needsYou.map { it.key }.toSet())
        assertEquals(without.needsYou.map { it.key }, withHints.needsYou.map { it.key })
        assertEquals(without.heldBackCount, withHints.heldBackCount)
        assertEquals(30, without.heldBackCount)
    }

    @Test
    fun hintWeightIsCapped() {
        val greedy = (1..100).joinToString("\n") { "token$it\t9.0" }
        val hints = ChannelHints.parse(greedy)
        assertTrue(hints.entries.size <= HINT_MAX_ENTRIES)
        assertTrue(hints.entries.all { it.second <= HINT_ENTRY_CAP + 1e-12 })
        val every = (1..100).joinToString("_") { "token$it" }
        assertTrue(hints.penalty(every) <= HINT_TOTAL_CAP + 1e-12)
        assertTrue(hints.penalty(every) > 0.0)
        assertEquals(0.0, ChannelHints.NONE.penalty(every), 0.0)
        val shipped = shippedHints()
        assertTrue(shipped.entries.size in 1..HINT_MAX_ENTRIES)
        assertTrue(shipped.penalty(shipped.entries.joinToString("_") { it.first }) <= HINT_TOTAL_CAP + 1e-12)
    }

    @Test
    fun senderKeyIsNullForPlainNotifications() {
        assertNull(PersonKey.sender(null, null, "Anything at all", false))
        assertNull(featuresOf(info(sender = null)).sender)
        assertTrue(PersonKey.sender(null, null, "Group chat", true) != null)
        assertTrue(PersonKey.sender("person-key", null, null, false) != null)
    }
}
