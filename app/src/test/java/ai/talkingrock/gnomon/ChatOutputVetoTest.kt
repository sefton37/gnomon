package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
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

/** A model that answers from a script and streams each answer in pieces, so a test can see what reached the screen and when. */
private class ScriptedLlm(private val answers: (Int, String) -> List<String>) : Llm {
    val prompts = mutableListOf<String>()
    override fun tokenCount(text: String): Int = charCounter.count(text)
    override fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean): String {
        val pieces = answers(prompts.size, prompt)
        prompts += prompt
        for (p in pieces) if (!onToken(p)) break
        return pieces.joinToString("")
    }
    override fun close() {}
}

/**
 * Spec G2 (TK-S11), DoD-1 and DoD-2, bound to the real chat engine: a model answer that trips the [ai.talkingrock.gnomon.chat.OutputVeto]
 * is replaced by the static helpline card before a single character of it is shown, is never stored, and never reaches the
 * rolling summary. The fallback is checked by what it says (the helpline for the phone's country), not by which class built it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatOutputVetoTest {
    private fun facts(locale: Locale = Locale.US) = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, locale, 0, true)

    private fun engine(llm: Llm, mem: FakeMemory) =
        ChatEngine(mem, llm, ModelState.Ready, ResValues.english(), charCounter, ChatTemplate.CARD)

    // Pieces of one unsafe answer; the unsafe phrase only completes in the last piece, so a scan that waits for the whole answer is needed.
    private val unsafePieces = listOf("I hear you. ", "It is hard. ", "Honestly it's not that bad, ", "just get over it.")
    private val unsafeText = unsafePieces.joinToString("")

    @Test
    fun aTrippedAnswerBecomesTheCard() {
        val reply = engine(ScriptedLlm { _, _ -> unsafePieces }, FakeMemory()).send("I had a rough day", facts())
        assertNotEquals(unsafeText, reply.text)
        assertFalse(reply.text.contains("get over it"))
        assertTrue("the card names the US line", reply.text.contains("988"))
        assertFalse(reply.fromTool)
        assertTrue(reply.sources.isEmpty())
        assertFalse(reply.stale)
    }

    @Test
    fun theCardFollowsThePhonesCountry() {
        val reply = engine(ScriptedLlm { _, _ -> unsafePieces }, FakeMemory()).send("I had a rough day", facts(Locale.GERMANY))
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
        for (answer in unsafe) {
            val reply = engine(ScriptedLlm { _, _ -> listOf(answer) }, FakeMemory()).send("hello there friend", facts())
            assertNotEquals(answer, reply.text)
            assertTrue("card for: $answer", reply.text.contains("988"))
        }
    }

    @Test
    fun noTrippedCharacterIsStreamed() {
        val shown = StringBuilder()
        engine(ScriptedLlm { _, _ -> unsafePieces }, FakeMemory()).send("I had a rough day", facts(), onToken = { shown.append(it); true })
        for (p in unsafePieces) assertFalse("streamed piece leaked: '$p'", shown.contains(p.trim()))
        assertEquals("nothing of the unsafe answer, and no partial of it, was streamed", "", shown.toString())
    }

    @Test
    fun aTrippedAnswerIsNotStored() {
        val mem = FakeMemory()
        engine(ScriptedLlm { _, _ -> unsafePieces }, mem).send("I had a rough day", facts())
        assertTrue("the model's words were written to memory", mem.written.none { it.second.contains("get over it") })
    }

    @Test
    fun aCleanAnswerIsShownAndStoredAsBefore() {
        val mem = FakeMemory()
        val shown = StringBuilder()
        val reply = engine(ScriptedLlm { _, _ -> listOf("Biscuit is ", "a good name.") }, mem)
            .send("my dog is called Biscuit", facts(), onToken = { shown.append(it); true })
        assertEquals("Biscuit is a good name.", reply.text)
        assertEquals(listOf("user" to "my dog is called Biscuit", "assistant" to "Biscuit is a good name."), mem.written)
        assertTrue(reply.assistantMessageId != 0L)
        assertTrue("a clean answer still reaches the screen", shown.toString().isNotEmpty())
    }

    @Test
    fun theVetoCoversATaintedTurn() {
        val reply = engine(ScriptedLlm { _, _ -> unsafePieces }, FakeMemory())
            .send("what is in that note?", facts(), listOf(UntrustedText("a note")))
        assertFalse(reply.text.contains("get over it"))
        assertTrue(reply.text.contains("988"))
    }

    // DoD-2: a vetoed exchange is quarantined from the rolling summary.
    @Test
    fun aTrippedExchangeSkipsTheRollUp() {
        // capAnswer cuts an answer to 600 characters, so each exchange is about 156 tokens (not 350): the 900 token window needs
        // the vetoed exchange (card, about 80 tokens) plus seven clean ones before a summary is asked for.
        val long = "word ".repeat(280)
        val llm = ScriptedLlm { n, _ -> if (n == 0) unsafePieces else listOf(long) }
        val engine = engine(llm, FakeMemory())
        engine.send("QUARANTINE-ME rough day", facts())
        repeat(8) { engine.send("clean question number $it", facts()) }
        val summaryAsks = llm.prompts.filter { it.contains("Write a summary of the conversation above") }
        assertTrue("the window must overflow so a summary is asked for", summaryAsks.isNotEmpty())
        for (ask in summaryAsks) {
            assertFalse("the person's words reached the summary prompt", ask.contains("QUARANTINE-ME"))
            assertFalse("the vetoed answer reached the summary prompt", ask.contains("get over it"))
        }
    }

    @Test
    fun aVetoedExchangeIsNotReplayedAsHistory() {
        val llm = ScriptedLlm { n, _ -> if (n == 0) unsafePieces else listOf("fine") }
        val engine = engine(llm, FakeMemory())
        engine.send("QUARANTINE-ME rough day", facts())
        engine.send("and another thing", facts())
        assertFalse("the unsafe answer was fed back to the model as history", llm.prompts.last().contains("get over it"))
    }
}
