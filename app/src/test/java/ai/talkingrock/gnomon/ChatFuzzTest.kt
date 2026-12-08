package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.Budget
import ai.talkingrock.gnomon.chat.CONTEXT_TOKENS
import ai.talkingrock.gnomon.chat.ProfileLine
import ai.talkingrock.gnomon.chat.SessionWindow
import ai.talkingrock.gnomon.chat.assembleTurn
import ai.talkingrock.gnomon.chat.toMatchExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.Random

/**
 * Seeded property tests for the turn budget and the recall query. Each prints one FUZZ line (cases, shape hits, violations)
 * that `make fuzz-report` reads back, so a fuzzer that never reached its interesting shape shows a low hit count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatFuzzTest {
    @Test
    fun turnBudgetHoldsOnEveryShape() {
        val rnd = Random(655)
        val limit = CONTEXT_TOKENS - Budget.ANSWER
        var cases = 0
        var hits = 0
        var violations = 0
        repeat(2400) {
            cases++
            val big = rnd.nextInt(3) != 0
            val mem = (0 until rnd.nextInt(if (big) 16 else 4)).map { item(it, rnd.nextInt(if (big) 1200 else 200)) }
            val ex = (0 until rnd.nextInt(if (big) 26 else 4)).map { exchange(it, rnd.nextInt(if (big) 900 else 150)) }
            val prof = (0 until rnd.nextInt(48)).map { ProfileLine("PF$it " + "f".repeat(rnd.nextInt(140)), rnd.nextInt(100) / 100.0) }
            val summary = if (rnd.nextBoolean()) "s".repeat(rnd.nextInt(1500)) else ""
            val user = "q".repeat(rnd.nextInt(if (big && rnd.nextInt(3) == 0) 20000 else 600))
            val inp = input(mem, ex, prof, summary, user)
            val t = assembleTurn(inp, charCounter)
            var bad = false
            if (t.tokens > limit || charCounter.count(t.prompt) != t.tokens) bad = true
            if (!t.prompt.contains("CARD You are Gnomon.")) bad = true
            // Profile: whatever was cut for the cap, the lowest confidences went first.
            val shown = prof.filter { t.prompt.contains(it.text) }
            val cut = prof.filter { !t.prompt.contains(it.text) }
            if (shown.isNotEmpty() && cut.isNotEmpty() && shown.minOf { it.confidence } < cut.maxOf { it.confidence }) bad = true
            // Drop order: memories only go beyond their own cap after every exchange is gone.
            val memCap = assembleTurn(input(mem), charCounter).usedMemories.size
            val exCap = SessionWindow.split(ex, charCounter).kept.size
            if (t.usedMemories.size < memCap && t.keptExchanges != 0) bad = true
            if (t.keptExchanges < exCap && t.droppedExchanges == 0) bad = true
            if (summary.isNotEmpty() && !t.summaryKept && summary.length < 300 && (t.usedMemories.isNotEmpty() || t.keptExchanges != 0)) bad = true
            // The usedMemories list is exactly the memories that appear in the prompt, in rank order.
            if (mem.filter { t.prompt.contains("MEM${it.id} ") } != t.usedMemories) bad = true
            if (bad) violations++
            if (t.droppedExchanges + t.droppedMemories > 0 || t.tokens > limit - 80) hits++
        }
        println("FUZZ name=TurnBudget cases=$cases shape_hits=$hits violations=$violations")
        assertEquals(0, violations)
        assertTrue("only $hits cases reached a full prompt", hits >= 200)
    }

    @Test
    fun recallQueryHoldsOnHostileText() {
        val rnd = Random(656)
        val shape = Regex("^\"[^\"]+\"( OR \"[^\"]+\")*$")
        val hostile = listOf("\"", "'", "(", ")", "*", "^", ":", "-", "+", "AND", "OR", "NOT", "NEAR", "NEAR/2", "{", "}", "col:", "\\", ";", "--", "%", "_", "“", "”")
        val plain = listOf("zorp", "Biscuit", "Duluth", "dog-name", "café", "犬", "東京", "naïve", "x́")
        var cases = 0
        var hits = 0
        var violations = 0
        var firstBad: String? = null
        repeat(2400) {
            cases++
            val parts = (0 until 1 + rnd.nextInt(12)).map { if (rnd.nextInt(3) == 0) plain[rnd.nextInt(plain.size)] else hostile[rnd.nextInt(hostile.size)] }
            val spaced = rnd.nextBoolean()
            val q = parts.joinToString(if (spaced) " " else "")
            val e = toMatchExpression(q, Locale.US)
            val hasWord = parts.any { it in plain }
            val hasHostile = parts.any { it in hostile && it.any { c -> !c.isLetterOrDigit() } }
            var bad = false
            if (e != null && !shape.matches(e)) bad = true
            if (e != null && e.count { it == '"' } % 2 != 0) bad = true
            if (spaced && e == null && parts.any { it == "zorp" || it == "Biscuit" || it == "Duluth" }) bad = true
            if (spaced && hasWord && hasHostile && e != null && parts.any { it == "zorp" } && !e.contains("\"zorp\"")) bad = true
            if (bad) { violations++; if (firstBad == null) firstBad = "q=[$q] e=[$e]" }
            if (hasWord && hasHostile && e != null) hits++
        }
        println("FUZZ name=RecallQuery cases=$cases shape_hits=$hits violations=$violations")
        assertEquals(firstBad, 0, violations)
        assertTrue("only $hits cases mixed hostile text with a real word", hits >= 200)
    }
}
