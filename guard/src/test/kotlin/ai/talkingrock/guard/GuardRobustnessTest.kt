package ai.talkingrock.guard

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardRobustnessTest {
    private val samples = listOf(
        scamText(), "see you at six", "Your code is 123456. Never share it with anyone.",
        "Verify your account at http://paypa1.com/login now", "Congratulations you have won a prize, pay the fee to claim your prize",
        "tuma pesa sasa hivi", "ওটিপি আমাকে পাঠান", "kirim uang ke rekening ini", "bit.ly/abc", "",
    )

    @Test
    fun deterministicAcrossPackReloads() {
        val first = samples.map { shippedGuard().assess(GuardInput(it, senderSavedContact = false)) }
        repeat(3) {
            val g = shippedGuard()
            repeat(1000) { i ->
                val s = samples[i % samples.size]
                assertEquals(first[i % samples.size], g.assess(GuardInput(s, senderSavedContact = false)))
            }
        }
    }

    @Test
    fun fuzzNeverThrows() {
        val rnd = Random(20261203)
        val g = shippedGuard()
        val alphabet = "abcdefghij klmnop. ,:/@-_0123456789​‮‭‍𐀀\uDFFFаοত́\n\t%".toList()
        repeat(5000) { n ->
            val len = if (n % 500 == 0) 100_000 else rnd.nextInt(0, 400)
            val sb = StringBuilder()
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.size)]) }
            if (n % 7 == 0) sb.append(" http://").append(sb.take(20)).append(".com/x")
            val title = if (n % 3 == 0) sb.take(30).toString() else null
            g.assess(GuardInput(sb.toString(), title, if (n % 2 == 0) null else n % 4 == 1, if (n % 5 == 0) "\uD800" else null))
        }
    }

    @Test
    fun inputCapApplied() {
        assertEquals(4000, Guard.MAX_INPUT_CHARS)
        val g = shippedGuard()
        val tail = " " + scamText()
        assertTrue(g.assess(GuardInput(scamText())) is GuardResult.Warning)
        assertEquals(GuardResult.Silent, g.assess(GuardInput("a ".repeat(2500) + tail)))
        assertTrue(g.assess(GuardInput("a ".repeat(1500) + tail)) is GuardResult.Warning)
    }

    @Test
    fun worstCaseTimeBounded() {
        val g = shippedGuard()
        val adversarial = listOf(
            "send ".repeat(800), "a ".repeat(2000), "s e n d ".repeat(500), "http://".repeat(570), "a.b.c.d.e.f.".repeat(333),
            ("send money to " + "x".repeat(10)).repeat(250), "​".repeat(4000), "bit.ly/".repeat(570),
        )
        adversarial.forEach { g.assess(GuardInput(it)) }
        for (t in adversarial) {
            val t0 = System.nanoTime()
            g.assess(GuardInput(t, senderSavedContact = false))
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("took $ms ms on <${t.take(12)}>", ms < 100)
        }
    }

    @Test
    fun hostileUnicodeHandled() {
        val g = shippedGuard()
        // Zero-width and bidi controls inside a phrase do not hide it.
        assertTrue(g.assess(GuardInput("Please tran​sfer mo‮ney to this ac‍count number now")) is GuardResult.Warning)
        // Lookalike letters from other scripts (Cyrillic a, o, e) do not hide it.
        assertTrue(g.assess(GuardInput("Please trаnsfеr mоney to this аccount number now")) is GuardResult.Warning)
        // Fullwidth forms fold to plain letters.
        assertTrue(g.assess(GuardInput("Please ｔｒａｎｓｆｅｒ ｍｏｎｅｙ to this account number now")) is GuardResult.Warning)
        // Lone surrogates and an empty input are silent, not errors.
        assertEquals(GuardResult.Silent, g.assess(GuardInput("\uD800𐏿")))
        assertEquals(GuardResult.Silent, g.assess(GuardInput("")))
    }
}
