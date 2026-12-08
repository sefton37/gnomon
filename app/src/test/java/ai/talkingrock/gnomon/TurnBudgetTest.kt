package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.Budget
import ai.talkingrock.gnomon.chat.CONTEXT_TOKENS
import ai.talkingrock.gnomon.chat.Exchange
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.MEMORIES_HEADER
import ai.talkingrock.gnomon.chat.PROFILE_HEADER
import ai.talkingrock.gnomon.chat.ProfileLine
import ai.talkingrock.gnomon.chat.RecalledItem
import ai.talkingrock.gnomon.chat.TokenCounter
import ai.talkingrock.gnomon.chat.TurnInput
import ai.talkingrock.gnomon.chat.assembleTurn
import ai.talkingrock.gnomon.memory.Fact
import ai.talkingrock.gnomon.memory.Hit
import ai.talkingrock.gnomon.memory.MemoryPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** A counter anyone can reason about: one token per four characters, rounded up. */
internal val charCounter = TokenCounter { (it.length + 3) / 4 }

/** A language model that records its calls and answers with a fixed text. */
internal class FakeLlm(var answer: String = "ok") : Llm {
    var calls = 0
    val prompts = mutableListOf<String>()
    override fun tokenCount(text: String): Int = charCounter.count(text)
    override fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean): String {
        calls++
        prompts += prompt
        onToken(answer)
        return answer
    }
    override fun close() {}
}

/** An in-memory [MemoryPort] that returns the hits it was given and remembers what was written. */
internal class FakeMemory(var hits: List<Hit> = emptyList(), var profile: List<Fact> = emptyList()) : MemoryPort {
    val written = mutableListOf<Pair<String, String>>()
    var lastQuery: String? = null
    override fun startSession(whenMs: Long): Long = 1L
    override fun addMessage(sessionId: Long, role: String, text: String, whenMs: Long): Long {
        written += role to text
        return written.size.toLong()
    }
    override fun search(matchExpr: String, limit: Int, excludeSession: Long?): List<Hit> {
        lastQuery = matchExpr
        return hits.take(limit)
    }
    override fun facts(): List<Fact> = profile
}

internal fun item(i: Int, chars: Int = 400) =
    RecalledItem(i.toLong(), "MEM$i " + "m".repeat(chars), 1_700_000_000_000L + i, "2026-01-%02d".format(i % 28 + 1), "Chat $i")

internal fun exchange(i: Int, chars: Int = 200) = Exchange("EXU$i " + "u".repeat(chars), "EXA$i " + "a".repeat(chars))

internal fun input(
    memories: List<RecalledItem> = emptyList(),
    exchanges: List<Exchange> = emptyList(),
    profile: List<ProfileLine> = emptyList(),
    summary: String = "",
    user: String = "hello there",
    card: String = "CARD You are Gnomon.",
) = TurnInput(card, profile, memories, summary, exchanges, user)

class TurnBudgetTest {
    private val limit = CONTEXT_TOKENS - Budget.ANSWER

    @Test
    fun totalNeverExceedsContextMinusReserve() {
        assertEquals(CONTEXT_TOKENS, Budget.CARD + Budget.PROFILE + Budget.MEMORIES + Budget.SUMMARY + Budget.EXCHANGES + Budget.ANSWER + Budget.SLACK)
        val rnd = Random(7)
        repeat(300) {
            val mem = (0 until rnd.nextInt(20)).map { item(it, rnd.nextInt(900)) }
            val ex = (0 until rnd.nextInt(30)).map { exchange(it, rnd.nextInt(700)) }
            val prof = (0 until rnd.nextInt(45)).map { ProfileLine("fact $it " + "f".repeat(rnd.nextInt(140)), rnd.nextDouble()) }
            val t = assembleTurn(input(mem, ex, prof, "s".repeat(rnd.nextInt(2000)), "q".repeat(rnd.nextInt(8000))), charCounter)
            assertTrue("${t.tokens} over $limit", t.tokens <= limit)
            assertEquals(charCounter.count(t.prompt), t.tokens)
        }
    }

    @Test
    fun cardAndCoreLoadedBeforeAnythingElse() {
        val prof = listOf(ProfileLine("PF-ONE likes tea", 1.0), ProfileLine("PF-TWO has a dog", 1.0), ProfileLine("PF-THREE lives north", 1.0))
        val t = assembleTurn(
            input((0 until 12).map { item(it, 800) }, (0 until 25).map { exchange(it, 600) }, prof, "s".repeat(1500), "q".repeat(20000)),
            charCounter,
        )
        assertTrue(t.prompt.contains("CARD You are Gnomon."))
        for (f in listOf("PF-ONE", "PF-TWO", "PF-THREE")) assertTrue("$f missing", t.prompt.contains(f))
        assertTrue(t.prompt.indexOf("CARD") < t.prompt.indexOf("PF-ONE"))
    }

    @Test
    fun dropOrderOldestExchangesThenLowestRankedMemories() {
        val mem = (0 until 5).map { item(it) }
        val ex = (0 until 6).map { exchange(it) }
        val base = assembleTurn(input(mem, ex, user = ""), charCounter)
        assertEquals(0, base.droppedExchanges + base.droppedMemories)
        var sawExchangeDrop = false
        var sawMemoryDrop = false
        var lastKeptMemories = mem.size
        var lastKeptExchanges = ex.size
        for (extra in 0..2400 step 40) {
            val user = "q".repeat((limit - base.tokens + extra) * 4)
            val t = assembleTurn(input(mem, ex, user = user), charCounter)
            // The newest exchange outlives every older one; the best-ranked memory outlives every lower one.
            for (i in 0 until ex.size - 1) {
                if (t.prompt.contains("EXU$i ")) assertTrue("older kept over newer at $extra", t.prompt.contains("EXU${i + 1} "))
            }
            for (i in 1 until mem.size) {
                if (t.prompt.contains("MEM$i ")) assertTrue("lower rank kept over better at $extra", t.prompt.contains("MEM${i - 1} "))
            }
            // No memory goes while any exchange is still in.
            if (t.droppedMemories > 0) assertEquals("memory dropped before exchanges at $extra", 0, t.keptExchanges)
            assertTrue(t.usedMemories.size <= lastKeptMemories && t.keptExchanges <= lastKeptExchanges)
            lastKeptMemories = t.usedMemories.size
            lastKeptExchanges = t.keptExchanges
            sawExchangeDrop = sawExchangeDrop || t.droppedExchanges > 0
            sawMemoryDrop = sawMemoryDrop || t.droppedMemories > 0
        }
        assertTrue("the sweep never dropped an exchange", sawExchangeDrop)
        assertTrue("the sweep never dropped a memory", sawMemoryDrop)
    }

    @Test
    fun emptyMemoriesAddsNoHeader() {
        val t = assembleTurn(input(), charCounter)
        assertFalse(t.prompt.contains(MEMORIES_HEADER))
        assertFalse(t.prompt.contains(PROFILE_HEADER))
        val withMemory = assembleTurn(input(listOf(item(1))), charCounter)
        assertTrue(withMemory.prompt.contains(MEMORIES_HEADER))
    }

    @Test
    fun sameInputsSameOutput() {
        val a = input((0 until 6).map { item(it) }, (0 until 9).map { exchange(it) }, listOf(ProfileLine("x", 0.5)), "sum", "why?")
        val b = input((0 until 6).map { item(it) }, (0 until 9).map { exchange(it) }, listOf(ProfileLine("x", 0.5)), "sum", "why?")
        assertEquals(assembleTurn(a, charCounter).prompt, assembleTurn(b, charCounter).prompt)
        assertEquals(assembleTurn(a, charCounter).tokens, assembleTurn(a, charCounter).tokens)
    }

    @Test
    fun answerReserveAlwaysKept() {
        val t = assembleTurn(input((0 until 20).map { item(it, 2000) }, (0 until 40).map { exchange(it, 2000) }, user = "q".repeat(200_000)), charCounter)
        assertTrue("${t.tokens} leaves less than the answer reserve", CONTEXT_TOKENS - t.tokens >= Budget.ANSWER)
        assertTrue(t.prompt.endsWith("assistant\n"))
    }
}
