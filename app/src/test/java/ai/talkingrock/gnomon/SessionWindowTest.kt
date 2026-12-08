package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.Budget
import ai.talkingrock.gnomon.chat.SessionWindow
import ai.talkingrock.gnomon.chat.needsRollingSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionWindowTest {
    @Test
    fun overflowTriggersRollingSummary() {
        assertFalse(needsRollingSummary((0 until 3).map { exchange(it) }, charCounter))
        assertTrue(needsRollingSummary((0 until 30).map { exchange(it) }, charCounter))
        assertFalse(needsRollingSummary(emptyList(), charCounter))
    }

    @Test
    fun lastExchangesKeptVerbatim() {
        val all = (0 until 30).map { exchange(it) }
        val w = SessionWindow.split(all, charCounter)
        assertTrue(w.kept.isNotEmpty() && w.older.isNotEmpty())
        assertEquals(all, w.older + w.kept)
        assertEquals(all.last(), w.kept.last())
        val tokens = w.kept.sumOf { charCounter.count(it.user) + charCounter.count(it.assistant) }
        assertTrue("$tokens over ${Budget.EXCHANGES}", tokens <= Budget.EXCHANGES)
        // One exchange larger than the whole window is still kept: the last turn is never lost.
        val huge = listOf(exchange(0, 20_000))
        assertEquals(huge, SessionWindow.split(huge, charCounter).kept)
    }
}
