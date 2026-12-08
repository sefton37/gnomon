package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.chat.routeTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/** Runs under Robolectric because the date comes from the platform's ICU, as on the home screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolRouterTest {
    private val s = ResValues.english()
    private val facts = ToolFacts(LocalDateTime.of(2026, 12, 7, 20, 31), false, Locale.US, 14, true)

    private fun engine(llm: FakeLlm, mem: FakeMemory = FakeMemory()) =
        ChatEngine(mem, llm, ModelState.Ready, s, charCounter, "CARD")

    @Test
    fun timeQuestionAnsweredByToolNotModel() {
        val llm = FakeLlm("It is half past noon.")
        val reply = engine(llm).send("What time is it?", facts)
        assertEquals(0, llm.calls)
        assertTrue(reply.fromTool)
        assertTrue(reply.text, reply.text.contains("8:31"))
        assertTrue(routeTool(s, "what's the time right now", facts)!!.contains("8:31"))
    }

    @Test
    fun dateQuestionAnsweredByToolNotModel() {
        val llm = FakeLlm("Tuesday.")
        val reply = engine(llm).send("what is the date today?", facts)
        assertEquals(0, llm.calls)
        assertTrue(reply.fromTool)
        assertTrue(reply.text, reply.text.contains(TimeText.dateLine(LocalDate.of(2026, 12, 7), Locale.US)))
    }

    @Test
    fun heldBackCountQuotedFromHub() {
        val answer = routeTool(s, "how many notifications are held back?", facts)
        assertNotNull(answer)
        assertTrue(answer, answer!!.contains("14"))
        assertTrue(routeTool(s, "how many notifications are held back?", facts.copy(heldBackCount = 1))!!.contains("1"))
        // Without access the count is unknown, never zero and never a number.
        val none = routeTool(s, "how many notifications are held back?", facts.copy(hasAccess = false, heldBackCount = 0))!!
        assertFalse(none, none.any { it.isDigit() })
    }

    @Test
    fun calendarQuestionSaysCannotSee() {
        val llm = FakeLlm("You have a meeting at 3.")
        val reply = engine(llm).send("What's on my calendar tomorrow?", facts)
        assertEquals(0, llm.calls)
        assertEquals(s.text(R.string.tool_calendar_cannot_see), reply.text)
    }

    @Test
    fun toolsReceiveCountsNotNotificationText() {
        val allowed = setOf(LocalDateTime::class.java, Boolean::class.javaPrimitiveType, Locale::class.java, Int::class.javaPrimitiveType)
        for (f in ToolFacts::class.java.declaredFields.filter { !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }) {
            assertTrue("ToolFacts.${f.name} is a ${f.type}", f.type in allowed)
        }
        val m = Class.forName("ai.talkingrock.gnomon.chat.ToolRouterKt").declaredMethods.single { it.name == "routeTool" }
        val params = m.parameterTypes.toSet()
        assertTrue(params.toString(), params.all { it == ai.talkingrock.gnomon.Strings::class.java || it == String::class.java || it == ToolFacts::class.java })
        // A question that is not a tool question reaches the model.
        assertNull(routeTool(s, "what did I say about my dog", facts))
    }
}
