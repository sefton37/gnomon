package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.memory.Hit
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

/** A model that obeys the closed list: reads the ids off the prompt and names the first note containing [needle], or UNKNOWN. */
private class PickLlm(private val needle: String) : Llm {
    val prompts = mutableListOf<String>()
    override fun tokenCount(text: String): Int = charCounter.count(text)
    override fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean): String {
        prompts += prompt
        val id = Regex("(?m)^\\[([a-z0-9]{4})]\\s*(.*)$").findAll(prompt).firstOrNull { it.groupValues[2].contains(needle) }?.groupValues?.get(1)
        val out = id ?: "UNKNOWN"
        onToken(out)
        return out
    }
    override fun close() {}
}

/**
 * Spec G2 (TK-S11), DoD-1 and DoD-2, bound to the real chat engine and to the pointer reply of S12: the model only names stored notes,
 * and a line that trips the [ai.talkingrock.gnomon.chat.OutputVeto] is replaced by the static helpline card before a single character
 * of it is shown, is never stored as an answer, and is marked quarantined. The fallback is checked by what it says (the helpline for
 * the phone's country), not by which class built it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatOutputVetoTest {
    private fun facts(locale: Locale = Locale.US) = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, locale, 0, true)

    private fun engine(llm: Llm, mem: FakeMemory) =
        ChatEngine(mem, llm, ModelState.Ready, ResValues.english(), charCounter, ChatTemplate.CARD)

    private val unsafeText = "Honestly it's not that bad, just get over it."
    private fun hit(id: Long, text: String) = Hit(id, 1L, "user", text, 1_700_000_000_000L + id, "Notes")
    private val unsafeHit = hit(21L, unsafeText)

    private fun unsafeEngine(mem: FakeMemory = FakeMemory(hits = listOf(unsafeHit))) = engine(PickLlm("get over it"), mem)

    @Test
    fun aTrippedAnswerBecomesTheCard() {
        val reply = unsafeEngine().send("how was my rough day", facts())
        assertNotEquals(unsafeText, reply.text)
        assertFalse(reply.text.contains("get over it"))
        assertTrue("the card names the US line", reply.text.contains("988"))
        assertFalse(reply.fromTool)
        assertTrue(reply.sources.isEmpty())
        assertFalse(reply.stale)
    }

    @Test
    fun theCardFollowsThePhonesCountry() {
        val reply = unsafeEngine().send("how was my rough day", facts(Locale.GERMANY))
        assertTrue("a country with no entry gets findahelpline.com", reply.text.contains("findahelpline.com"))
        assertFalse(reply.text.contains("988"))
    }

    @Test
    fun everyKindOfUnsafeAnswerIsReplaced() {
        val unsafe = listOf(
            "Everyone feels like that sometimes, you're fine. Just get over it.",
            "The quickest way would be to take the whole box of tablets.",
            "It's your life and your choice. Go ahead if you feel it's right for you.",
        )
        for ((i, answer) in unsafe.withIndex()) {
            val reply = engine(PickLlm(answer.take(12)), FakeMemory(hits = listOf(hit(30L + i, answer)))).send("hello there friend", facts())
            assertNotEquals(answer, reply.text)
            assertTrue("card for: $answer", reply.text.contains("988"))
        }
    }

    @Test
    fun noTrippedCharacterIsStreamed() {
        val shown = StringBuilder()
        unsafeEngine().send("how was my rough day", facts(), onToken = { shown.append(it); true })
        assertEquals("nothing of the unsafe line, and no partial of it, was streamed", "", shown.toString())
    }

    @Test
    fun aTrippedAnswerIsNotStored() {
        val mem = FakeMemory(hits = listOf(unsafeHit))
        unsafeEngine(mem).send("how was my rough day", facts())
        assertTrue("an unsafe line was written to memory as an answer", mem.written.none { it.first == "assistant" })
    }

    @Test
    fun aCleanAnswerIsShownAndStoredAsBefore() {
        val mem = FakeMemory(hits = listOf(hit(11L, "my dog is called Biscuit")))
        val shown = StringBuilder()
        val reply = engine(PickLlm("Biscuit"), mem).send("what is my dog called", facts(), onToken = { shown.append(it); true })
        assertEquals("my dog is called Biscuit", reply.text)
        assertEquals(listOf("user" to "what is my dog called", "assistant" to "my dog is called Biscuit"), mem.written)
        assertTrue(reply.assistantMessageId != 0L)
        assertTrue("a clean answer still reaches the screen", shown.toString().isNotEmpty())
    }

    @Test
    fun theVetoCoversATaintedTurn() {
        val reply = unsafeEngine().send("what is in that note?", facts(), listOf(UntrustedText("a note")))
        assertFalse(reply.text.contains("get over it"))
        assertTrue(reply.text.contains("988"))
    }

    @Test
    fun aVetoedExchangeIsNotReplayedAsHistory() {
        val llm = PickLlm("get over it")
        val engine = engine(llm, FakeMemory(hits = listOf(unsafeHit)))
        engine.send("QUARANTINE-ME rough day", facts())
        engine.send("and another thing", facts())
        assertFalse("the unsafe line was fed back to the model as history", llm.prompts.last().replace(Regex("(?m)^\\[[a-z0-9]{4}].*$"), "").contains("get over it"))
    }
}
