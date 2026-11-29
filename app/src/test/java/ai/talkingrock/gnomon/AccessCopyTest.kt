package ai.talkingrock.gnomon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessCopyTest {
    private val claims = listOf("nothing", "none", "no ", "all clear", "waiting", "0")

    @Test
    fun line_without_notification_access_claims_nothing() {
        for (hour in 0..23) for (needs in listOf(0, 1, 5)) for (held in listOf(0, 3)) {
            val line = gnomonLine(hour, 7, needs, held, hasAccess = false)
            assertTrue(line, "access" in line && "can't see" in line)
            for (c in claims) assertFalse("$line / $c", line.lowercase().contains(c))
            assertFalse(line, line.contains("need you") || line.contains("needs you"))
        }
    }

    @Test
    fun line_never_says_handled() {
        val texts = mutableListOf<String>()
        for (hour in 0..23) for (needs in 0..6) for (held in 0..25) for (access in listOf(true, false)) {
            texts += gnomonLine(hour, 59, needs, held, access)
            texts += Copy.heldBackTitle(access, held)
            texts += Copy.heldBackBody(access, held)
            texts += Copy.needsYouEmpty(access)
        }
        assertTrue(texts.none { it.contains("handled", ignoreCase = true) })
    }

    @Test
    fun held_back_pane_without_access_claims_nothing() {
        val body = Copy.heldBackBody(hasAccess = false, count = 0)
        val title = Copy.heldBackTitle(hasAccess = false, count = 0)
        val empty = Copy.needsYouEmpty(hasAccess = false)
        for (text in listOf(body, title, empty)) {
            for (c in claims) assertFalse("$text / $c", text.lowercase().contains(c))
        }
        assertTrue("access" in body && "access" in empty)
        // With access the same state is a real answer.
        assertTrue(Copy.heldBackBody(true, 0).startsWith("None"))
    }

    @Test
    fun emptyListWithAccessGivesATimedAnswer() {
        assertTrue(gnomonLine(8, 31, 0, 0, true).contains("Nothing needs you as of 8:31."))
    }
}
