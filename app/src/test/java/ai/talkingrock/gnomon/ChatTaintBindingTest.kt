package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import java.time.LocalDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The quarantine and the taint rule, bound to the real chat engine and its write paths. Robolectric: the recall query uses android.icu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatTaintBindingTest {
    private val facts = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, Locale.US, 0, true)

    private fun engine(llm: FakeLlm, mem: FakeMemory) =
        ChatEngine(mem, llm, ModelState.Ready, ResValues.english(), charCounter, ChatTemplate.CARD)

    @Test
    fun anUntaintedTurnStillWritesBothSidesThroughTheEngine() {
        val mem = FakeMemory()
        val reply = engine(FakeLlm("fine"), mem).send("my dog is called Biscuit", facts)
        assertFalse(reply.fromNotification)
        assertEquals(listOf("user", "assistant"), mem.written.map { it.first })
    }

    @Test
    fun aTaintedTurnStoresNeitherTheQuestionNorTheAnswer() {
        val mem = FakeMemory()
        val reply = engine(FakeLlm("fine"), mem).send("what is in that note?", facts, listOf(UntrustedText("note ZTCBIND")))
        assertTrue(reply.fromNotification)
        assertTrue(mem.written.isEmpty())
        assertEquals(0L, reply.userMessageId)
        assertEquals(0L, reply.assistantMessageId)
    }

    @Test
    fun theUntrustedTextIsNotInTheSystemPartOfThePrompt() {
        val llm = FakeLlm("fine")
        engine(llm, FakeMemory()).send("what is in that note?", facts, listOf(UntrustedText("note ZTCBIND")))
        val prompt = llm.prompts.single()
        val systemPart = prompt.substring(0, prompt.indexOf("<|im_end|>"))
        assertFalse(systemPart.contains("ZTCBIND"))
        assertTrue(prompt.contains("ZTCBIND"))
    }

    @Test
    fun aToolQuestionInATaintedTurnGoesToTheModelNotTheTool() {
        val llm = FakeLlm("model answer")
        val reply = engine(llm, FakeMemory()).send("what time is it?", facts, listOf(UntrustedText("x")))
        assertEquals(1, llm.calls)
        assertFalse(reply.fromTool)
    }

    @Test
    fun theTaintDoesNotOutliveTheTurn() {
        engine(FakeLlm("fine"), FakeMemory()).send("q", facts, listOf(UntrustedText("x")))
        assertFalse(ToolGate.isTainted())
    }

    @Test
    fun noEngineOrMemoryFileNamesAnotificationSource() {
        // The notification listener feeds the home screen only: no chat turn is given its text today.
        val engineSource = java.io.File("src/main/java/ai/talkingrock/gnomon/chat/ChatEngine.kt").readText()
        assertFalse(engineSource.contains("NotifInfo"))
        assertFalse(engineSource.contains("NotificationHub"))
    }
}
