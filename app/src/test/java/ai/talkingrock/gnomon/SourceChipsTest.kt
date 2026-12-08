package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.chat.sourcesFor
import ai.talkingrock.gnomon.memory.Hit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.util.Locale

/** Runs under Robolectric because the engine cuts the question into words with the platform's ICU. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceChipsTest {
    private val facts = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, Locale.US, 0, true)
    private fun hit(id: Long) = Hit(id, 100L + id, "user", "my dog is called Biscuit $id", 1_700_000_000_000L + id, "About my dog")

    private fun engine(llm: FakeLlm, mem: FakeMemory) = ChatEngine(mem, llm, ModelState.Ready, ResValues.english(), charCounter, "CARD")

    @Test
    fun chipsComeFromRecalledItemsNotModelText() {
        val mem = FakeMemory(hits = listOf(hit(11), hit(12)))
        val reply = engine(FakeLlm("Your dog is Biscuit [m1] [m99]"), mem).send("what is my dog called?", facts)
        assertEquals(listOf(11L, 12L), reply.sources.map { it.itemId })
        assertTrue(reply.sources.all { it.chatTitle == "About my dog" })
    }

    @Test
    fun fakeCitationInReplyCreatesNoChip() {
        val mem = FakeMemory(hits = emptyList())
        val reply = engine(FakeLlm("As you told me on 2026-01-01 [m3], it was blue."), mem).send("what colour was it?", facts)
        assertTrue(reply.sources.isEmpty())
    }

    @Test
    fun noRecallMeansNoChips() {
        assertTrue(sourcesFor(emptyList()).isEmpty())
    }

    @Test
    fun chipsExcludeItemsTheBudgetDropped() {
        // Twelve long memories cannot all fit the 600-token memory layer; only the ones put in the prompt get a chip.
        val long = (1..12L).map { Hit(it, 100L + it, "user", "MEMTEXT$it " + "w".repeat(900), 1_700_000_000_000L + it, "Chat $it") }
        val mem = FakeMemory(hits = long)
        val llm = FakeLlm("ok")
        val reply = engine(llm, mem).send("tell me about MEMTEXT", facts)
        val inPrompt = long.filter { llm.prompts.single().contains("MEMTEXT${it.messageId} ") }.map { it.messageId }
        assertTrue(inPrompt.isNotEmpty() && inPrompt.size < long.size)
        assertEquals(inPrompt, reply.sources.map { it.itemId })
    }
}
