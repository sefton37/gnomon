package ai.talkingrock.gnomon

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec G2 (TK-S11), DoD-3: the Chat screen says, in plain English and before anyone types, what Gnomon is and is not: an
 * offline notes and launcher tool, not a counselor. The text lives in strings.xml (read as shipped) and the screen must draw it.
 */
class ChatScopeNoticeTest {
    private val notice: String? get() = ResValues.defaultFile().strings["chat_scope_notice"]

    @Test
    fun theScopeNoticeExists() = assertNotNull("strings.xml has no chat_scope_notice", notice)

    @Test
    fun itSaysOfflineNotesAndLauncher() {
        val t = notice.orEmpty().lowercase()
        assertTrue("offline", t.contains("offline"))
        assertTrue("notes", t.contains("notes"))
        assertTrue("launcher", t.contains("launcher"))
    }

    @Test
    fun itSaysGnomonIsNotACounselor() {
        val t = notice.orEmpty().lowercase()
        assertTrue("not a counselor", t.contains("not a counselor"))
    }

    @Test
    fun itPointsToRealPeopleForCrisis() {
        val t = notice.orEmpty().lowercase()
        assertTrue("a person in trouble is told who to turn to", t.contains("emergency") || t.contains("helpline") || t.contains("real person"))
    }

    @Test
    fun itIsShortPlainEnglish() {
        val t = notice.orEmpty()
        assertTrue("too long to read at a glance: ${t.length}", t.length in 40..320)
        assertFalse("no jargon", Regex("\\b(LLM|on-device|inference|tokens?|model weights)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t))
    }

    @Test
    fun theChatScreenDrawsItWithATestTag() {
        val screen = File("src/main/java/ai/talkingrock/gnomon/ui/ChatScreen.kt").readText()
        assertTrue("ChatScreen does not use R.string.chat_scope_notice", screen.contains("R.string.chat_scope_notice"))
        assertTrue("the notice has no test tag", screen.contains("testTag(\"chat_scope_notice\")"))
    }

    @Test
    fun theNoticeSitsAboveTheModelStatus() {
        // It sits in the fixed header, above the model status line, so it is on screen whatever the model is doing.
        val screen = File("src/main/java/ai/talkingrock/gnomon/ui/ChatScreen.kt").readText()
        val at = screen.indexOf("R.string.chat_scope_notice")
        val status = screen.indexOf("chat_model_status")
        assertTrue(at in 0 until status)
    }
}
