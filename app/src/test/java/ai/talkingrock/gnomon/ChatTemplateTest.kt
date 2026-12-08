package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.capAnswer
import ai.talkingrock.gnomon.chat.stripThinking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTemplateTest {
    @Test
    fun thinkingBlockStrippedFromAnswer() {
        assertEquals("Hello.", stripThinking("<think>\n\n</think>\n\nHello."))
        assertEquals("Hi", stripThinking("<think>she wants a greeting</think>Hi"))
        assertEquals("", stripThinking("<think>never closed and long"))
        assertEquals("Plain.", stripThinking("  Plain.  "))
        assertFalse(stripThinking("<think>a</think>b<think>c</think>d").contains("think"))
        // The no-think switch rides on the user turn.
        assertTrue(ChatTemplate.user("hi").contains("/no_think"))
    }

    @Test
    fun answerLengthCapped() {
        val long = (1..200).joinToString(" ") { "Sentence number $it ends here." }
        val capped = capAnswer(long)
        assertTrue(capped.length <= ChatTemplate.MAX_ANSWER_CHARS)
        assertTrue(capped, capped.endsWith("."))
        assertEquals("Short.", capAnswer("Short."))
        val noStop = "w".repeat(5000)
        assertTrue(capAnswer(noStop).length <= ChatTemplate.MAX_ANSWER_CHARS)
    }
}
