package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.PointerRecall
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

    /** A model that reads the ids off the closed list and names the notes whose text contains [needle]. */
    private class PickingLlm(val needle: String) : Llm {
        val prompts = mutableListOf<String>()
        override fun tokenCount(text: String): Int = charCounter.count(text)
        override fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean): String {
            prompts += prompt
            val rows = Regex("(?m)^\\[([a-z0-9]{4})]\\s*(.*)$").findAll(prompt).map { it.groupValues[1] to it.groupValues[2] }.toList()
            return rows.filter { it.second.contains(needle) }.take(PointerRecall.MAX_IDS).joinToString(",") { it.first }.ifEmpty { "UNKNOWN" }
        }
        override fun close() {}
    }

    @Test
    fun chipsComeFromTheChosenNotesNotModelText() {
        val mem = FakeMemory(hits = listOf(hit(11), hit(12)))
        val reply = ChatEngine(mem, PickingLlm("Biscuit 12"), ModelState.Ready, ResValues.english(), charCounter, "CARD")
            .send("what is my dog called?", facts)
        assertEquals(listOf(12L), reply.sources.map { it.itemId })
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
        // Twelve long memories cannot all be offered inside the 600-token memory layer; a note that was not offered cannot be chosen or chipped.
        val long = (1..12L).map { Hit(it, 100L + it, "user", "MEMTEXT$it " + "w".repeat(900), 1_700_000_000_000L + it, "Chat $it") }
        val mem = FakeMemory(hits = long)
        val llm = PickingLlm("MEMTEXT")
        val reply = ChatEngine(mem, llm, ModelState.Ready, ResValues.english(), charCounter, "CARD").send("tell me about MEMTEXT", facts)
        val offered = long.filter { llm.prompts.single().contains("MEMTEXT${it.messageId} ") }.map { it.messageId }
        assertTrue(offered.isNotEmpty() && offered.size < long.size)
        assertEquals(offered.take(PointerRecall.MAX_IDS), reply.sources.map { it.itemId })
    }
}
