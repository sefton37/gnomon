package ai.talkingrock.gnomon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AccessCopyTest {
    private val claims = listOf("nothing", "none", "no ", "all clear", "waiting", "0")

    // The English text comes from res/values/strings.xml, the same file the app ships.
    private val s = ResValues.english()

    @Test
    fun line_without_notification_access_claims_nothing() {
        for (hour in 0..23) for (needs in listOf(0, 1, 5)) for (held in listOf(0, 3)) {
            val line = gnomonLine(s, hour, 7, needs, held, hasAccess = false, is24Hour = true, locale = Locale.US)
            assertTrue(line, "access" in line && "can't see" in line)
            for (c in claims) assertFalse("$line / $c", line.lowercase().contains(c))
            assertFalse(line, line.contains("need you") || line.contains("needs you"))
        }
    }

    @Test
    fun line_never_says_handled() {
        val texts = mutableListOf<String>()
        for (hour in 0..23) for (needs in 0..6) for (held in 0..25) for (access in listOf(true, false)) {
            texts += gnomonLine(s, hour, 59, needs, held, access, true, Locale.US)
            texts += Copy.heldBackTitle(s, access, held)
            texts += Copy.heldBackBody(s, access, held)
            texts += Copy.needsYouEmpty(s, access)
        }
        assertTrue(texts.none { it.contains("handled", ignoreCase = true) })
    }

    @Test
    fun held_back_pane_without_access_claims_nothing() {
        val body = Copy.heldBackBody(s, hasAccess = false, count = 0)
        val title = Copy.heldBackTitle(s, hasAccess = false, count = 0)
        val empty = Copy.needsYouEmpty(s, hasAccess = false)
        for (text in listOf(body, title, empty)) {
            for (c in claims) assertFalse("$text / $c", text.lowercase().contains(c))
        }
        assertTrue("access" in body && "access" in empty)
        // With access the same state is a real answer.
        assertTrue(Copy.heldBackBody(s, true, 0).startsWith("None"))
    }

    @Test
    fun emptyListWithAccessGivesATimedAnswer() {
        assertTrue(gnomonLine(s, 8, 31, 0, 0, true, true, Locale.US).contains("Nothing needs you as of 8:31."))
    }
}
