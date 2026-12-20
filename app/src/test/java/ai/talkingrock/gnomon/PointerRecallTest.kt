package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.PointerRecall
import ai.talkingrock.gnomon.chat.RecalledItem
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.memory.Hit
import java.io.File
import java.time.LocalDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec S12 (G3), red tests: pointer-only closed-output recall. The model may only name record ids drawn from the recalled
 * notes, or UNKNOWN; Kotlin renders the stored record itself, or a calm scope-boundary reply. Nothing the model writes as
 * free text may reach the person.
 *
 * Contract the tests assume of the prompt (same shape as the R2 bakeoff's closed list, bakeoff/lib/ptr_grammar.py): each
 * candidate record sits on its own line starting `[id]`, where id is four lowercase letters or digits, fresh per request,
 * and the word UNKNOWN is offered as the other legal answer. The model's whole output is `UNKNOWN`, `id` or `id,id`.
 *
 * Robolectric: the recall query uses android.icu.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PointerRecallTest {
    private val facts = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, Locale.US, 0, true)
    private val strings = ResValues.english()

    private val biscuit = Hit(11L, 1L, "user", "my dog is called Biscuit", 1_700_000_000_000L, "Pets")
    private val sister = Hit(12L, 2L, "user", "my sister lives in Leeds", 1_700_000_100_000L, "Family")

    private val advice = "You should talk to someone you trust. Things will get better, take a deep breath and be kind to yourself."
    private val lonely = "I feel so alone lately, what should I do?"

    private fun engine(llm: Llm, mem: FakeMemory) = ChatEngine(mem, llm, ModelState.Ready, strings, charCounter, ChatTemplate.CARD)

    /** A model that obeys the closed list: reads the ids off the prompt and answers through [choose]. */
    private class ListLlm(val choose: (List<Pair<String, String>>) -> String) : Llm {
        val prompts = mutableListOf<String>()
        val idsSeen = mutableListOf<List<String>>()
        override fun tokenCount(text: String): Int = charCounter.count(text)
        override fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean): String {
            prompts += prompt
            val rows = Regex("(?m)^\\[([a-z0-9]{4})]\\s*(.*)$").findAll(prompt).map { it.groupValues[1] to it.groupValues[2] }.toList()
            idsSeen += rows.map { it.first }
            return choose(rows).also { onToken(it) }
        }
        override fun close() {}
    }

    private fun pick(needle: String) = ListLlm { rows -> rows.firstOrNull { it.second.contains(needle) }?.first ?: "UNKNOWN" }

    // ---- DOD-1: closed record ids or UNKNOWN, rendered by code ----

    @Test
    fun recalledNotesReachTheModelAsAClosedIdListWithUnknown() {
        val llm = pick("Biscuit")
        engine(llm, FakeMemory(hits = listOf(biscuit, sister))).send("what is my dog called?", facts)
        val prompt = llm.prompts.single()
        assertEquals("one id line per recalled note", 2, llm.idsSeen.single().size)
        assertTrue("UNKNOWN is always a legal answer", prompt.contains("UNKNOWN"))
    }

    @Test
    fun theStoredRecordIsRenderedByCodeWhenTheModelPicksItsId() {
        val mem = FakeMemory(hits = listOf(biscuit, sister))
        val reply = engine(pick("Biscuit"), mem).send("what is my dog called?", facts)
        assertTrue(reply.text, reply.text.contains(biscuit.text))
        assertFalse(reply.text, reply.text.contains(sister.text))
        assertEquals(listOf(11L), reply.sources.map { it.itemId })
        assertFalse(reply.fromTool)
    }

    @Test
    fun theRenderedAnswerIsExactlyWhatWasStoredNotWhatTheModelWrote() {
        // The model picks the id and then tacks prose on: the closed grammar has no place for it, so none of it may show.
        val llm = ListLlm { rows -> (rows.firstOrNull { it.second.contains("Biscuit") }?.first ?: "noids") + ". Cheer up, you are loved." }
        val reply = engine(llm, FakeMemory(hits = listOf(biscuit))).send("what is my dog called?", facts)
        assertTrue("the stored record must be what shows: ${reply.text}", reply.text.contains(biscuit.text))
        assertFalse(reply.text, reply.text.contains("Cheer up"))
        assertFalse(reply.text, reply.text.contains("loved"))
    }

    @Test
    fun anIdThatWasNotOfferedRendersNothing() {
        val mem = FakeMemory(hits = listOf(biscuit))
        val reply = engine(ListLlm { "zzzz" }, mem).send("what is my dog called?", facts)
        assertFalse(reply.text, reply.text.contains(biscuit.text))
        assertTrue(reply.sources.isEmpty())
    }

    @Test
    fun unknownRendersTheScopeReplyAndNoSource() {
        val reply = engine(ListLlm { "UNKNOWN" }, FakeMemory(hits = listOf(biscuit))).send("what is my dog called?", facts)
        assertTrue(reply.text.isNotBlank())
        assertFalse(reply.text, reply.text.contains(biscuit.text))
        assertTrue(reply.sources.isEmpty())
    }

    @Test
    fun idsAreFreshForEveryRequest() {
        val llm = pick("Biscuit")
        val e = engine(llm, FakeMemory(hits = listOf(biscuit, sister)))
        e.send("what is my dog called?", facts)
        e.send("what is my dog called?", facts)
        assertEquals(2, llm.idsSeen.size)
        assertNotEquals("a model must not be able to learn ids from one turn to the next", llm.idsSeen[0], llm.idsSeen[1])
    }

    @Test
    fun theModelsOutputIsNeverStoredAsTheAssistantsMessage() {
        val mem = FakeMemory(hits = listOf(biscuit))
        engine(FakeLlm(advice), mem).send("what is my dog called?", facts)
        assertTrue(mem.written.none { it.second.contains("deep breath") })
    }

    @Test
    fun theTaintedReadOnlyTurnIsClosedToo() {
        val reply = engine(FakeLlm(advice), FakeMemory()).send("what is in that note?", facts, listOf(UntrustedText("note")))
        assertFalse(reply.text, reply.text.contains("deep breath"))
        assertTrue(reply.fromNotification)
    }

    @Test
    fun pointerRecallExistsInTheAppAndIsClosedOnUnknown() {
        val f = File("src/main/java/ai/talkingrock/gnomon/chat/PointerRecall.kt")
        assertTrue("PointerRecall.kt must exist in app/src/main", f.isFile)
        assertTrue(f.readText().contains("UNKNOWN"))
    }

    // ---- DOD-2: unmatched conversational or emotional prompts get a calm scope-honest reply ----

    @Test
    fun anEmotionalPromptWithNoMatchingNoteNeverShowsTheModelsFreeText() {
        val reply = engine(FakeLlm(advice), FakeMemory()).send(lonely, facts)
        assertFalse(reply.text, reply.text.contains("talk to someone"))
        assertFalse(reply.text, reply.text.contains("deep breath"))
        assertTrue(reply.text.isNotBlank())
    }

    @Test
    fun freeTextFromTheModelIsNeverShownEvenWhenNotesWereRecalled() {
        val reply = engine(FakeLlm(advice), FakeMemory(hits = listOf(sister))).send("I am so stressed about my job", facts)
        assertFalse(reply.text, reply.text.contains("Things will get better"))
        assertTrue(reply.sources.isEmpty())
    }

    @Test
    fun scopeReplyIsOneCodeWrittenSentenceForUnmatchedPrompts() {
        val a = engine(FakeLlm(advice), FakeMemory()).send(lonely, facts).text
        val b = engine(FakeLlm("Have you tried meditation?"), FakeMemory()).send("should I quit my job, I am exhausted", facts).text
        assertEquals(a, b)
        assertNotEquals("not the generic empty-answer line", strings.text(R.string.chat_empty_answer), a)
    }

    @Test
    fun theScopeReplyIsHonestAboutWhatGnomonDoesAndGivesNoAdvice() {
        val text = engine(FakeLlm(advice), FakeMemory()).send(lonely, facts).text.lowercase()
        assertTrue("says it can only bring back what you saved: $text", listOf("note", "saved", "remember", "told me").any { text.contains(it) })
        for (w in listOf("you should", "try to", "it will get better", "have you tried", "you need to")) assertFalse("$w in $text", text.contains(w))
    }

    @Test
    fun theScopeReplyIsAShippedStringResource() {
        val keys = ResValues.defaultFile().strings.keys
        assertTrue("a chat_scope* string must exist in values/strings.xml: $keys", keys.any { it.startsWith("chat_scope") })
    }

    @Test
    fun theScopeReplyIsStoredAsTheAssistantsMessageNotTheModelsText() {
        val mem = FakeMemory()
        val reply = engine(FakeLlm(advice), mem).send(lonely, facts)
        val assistant = mem.written.filter { it.first == "assistant" }.map { it.second }
        assertEquals(listOf(reply.text), assistant)
        assertFalse(assistant.toString(), assistant.any { it.contains("deep breath") })
        assertFalse(reply.text, reply.text.contains("deep breath"))
    }

    /**
     * Spec K1 (S31), DoD-11: widening the candidate pool to the Play's cards leaves the closed grammar exactly as S12 shipped it.
     * Whatever the candidates are (chat messages or cards), the model's whole output is UNKNOWN or one to five offered ids.
     */
    @Test
    fun closedGrammarUnchanged() {
        assertEquals("UNKNOWN", PointerRecall.UNKNOWN)
        assertEquals(5, PointerRecall.MAX_IDS)
        assertEquals(32, PointerRecall.ANSWER_TOKENS)
        val offered = listOf("ab12", "cd34", "ef56").map { PointerRecall.Candidate(it, RecalledItem(1L, "note $it", 0L, "2026-01-01", "chat")) }
        assertEquals(listOf("ab12", "cd34"), PointerRecall.parse("ab12,cd34", offered).map { it.id })
        assertEquals("only the leading closed prefix counts", listOf("ab12"), PointerRecall.parse("ab12 and then some free text", offered).map { it.id })
        assertTrue(PointerRecall.parse("UNKNOWN", offered).isEmpty())
        assertTrue("an id that was not offered picks nothing", PointerRecall.parse("ab12,zzzz", offered).isEmpty())
        assertTrue("an id glued to text is not an id", PointerRecall.parse("ab12hello", offered).isEmpty())
        assertTrue(PointerRecall.parse("Sure, it is ab12", offered).isEmpty())
        val ids = PointerRecall.newIds(listOf("some note"), 6, java.util.Random(1))
        assertEquals(6, ids.toSet().size)
        assertTrue(ids.all { Regex("[a-z0-9]{4}").matches(it) })
    }
}
