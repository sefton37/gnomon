package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.chat.modelStateOf
import ai.talkingrock.gnomon.chat.statusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.util.Locale

class ModelStateTest {
    private val s = ResValues.english()
    private val facts = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, Locale.US, 0, true)

    @Test
    fun missingModelNeverAnswers() {
        val llm = FakeLlm("I am answering anyway")
        val mem = FakeMemory()
        for (state in listOf(ModelState.Missing, ModelState.Preparing(40), ModelState.LowStorage(1_000, 10), ModelState.Failed)) {
            val reply = ChatEngine(mem, llm, state, s, charCounter, "CARD").send("tell me a story", facts)
            assertEquals(state.toString(), state.statusText(s), reply.text)
            assertTrue(reply.sources.isEmpty())
            assertFalse(state.canAnswer)
        }
        assertEquals(0, llm.calls)
        assertTrue(ModelState.Ready.canAnswer)
        // Ready without a loaded model still never invents an answer.
        val none = ChatEngine(mem, null, ModelState.Ready, s, charCounter, "CARD").send("tell me a story", facts)
        assertEquals(ModelState.Failed.statusText(s), none.text)
    }

    @Test
    fun lowStorageSaysSo() {
        val expected = 1_107_409_472L
        val state = modelStateOf(expectedBytes = expected, haveBytes = 0, freeBytes = 500_000_000L, copying = false)
        assertTrue(state.toString(), state is ModelState.LowStorage)
        assertTrue(state.statusText(s), state.statusText(s).contains("storage"))
        assertTrue(modelStateOf(expected, 0, 5_000_000_000L, false) is ModelState.Missing)
        assertTrue(modelStateOf(expected, 100, 5_000_000_000L, true) is ModelState.Preparing)
        assertEquals(ModelState.Ready, modelStateOf(expected, expected, 0, false))
        assertTrue(modelStateOf(0, 0, 5_000_000_000L, false) is ModelState.Missing)
    }
}
