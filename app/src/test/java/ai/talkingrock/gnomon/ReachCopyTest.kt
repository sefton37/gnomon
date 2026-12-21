package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.reach.ReachCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec K4-6 (copy half). Contract under test: ReachCopy.line(label: String, visits: Int, foregroundMs: Long): String, one
 * sentence of counts and durations about one app on one day, and ReachCopy.empty(): String for a day with nothing to report.
 * The mirror says what happened and never what it thinks of it: no scolding, no goal, no streak, no comparison, no "!".
 */
class ReachCopyTest {
    private val banned = listOf(
        "should", "shouldn't", "too", "much", "many", "excess", "excessive", "addict", "addicted", "addiction", "waste", "wasted",
        "stop", "limit", "reduce", "cut", "less", "more", "goal", "streak", "target", "try", "great", "good", "bad", "well done",
        "congrat", "only", "just", "avoid", "improve", "better", "worse", "compared", "average", "record", "best", "beat", "lost",
        "guilt", "habit", "problem", "careful", "warning", "overuse", "binge", "hooked", "distract",
    )

    private fun scan(text: String): List<String> {
        val lower = text.lowercase()
        val hits = banned.filter { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(lower) }.toMutableList()
        if (text.contains("!")) hits += "!"
        return hits
    }

    @Test
    fun neutralWording() {
        val cases = listOf(
            Triple("Mail", 0, 0L), Triple("Mail", 1, 1_000L), Triple("Mail", 12, 41 * 60_000L),
            Triple("Maps", 500, 20 * 3_600_000L), Triple("Video", 3, 5 * 3_600_000L),
        )
        for ((label, visits, ms) in cases) {
            val line = ReachCopy.line(label, visits, ms)
            assertTrue("names the app: $line", line.contains(label))
            assertTrue("states the count: $line", line.contains(visits.toString()))
            assertEquals("no scolding, goal, streak or comparison in: $line", emptyList<String>(), scan(line))
        }
        // The count and the duration are both there for a real day: 12 visits, 41 minutes.
        val line = ReachCopy.line("Mail", 12, 41 * 60_000L)
        assertTrue(line, line.contains("12") && line.contains("41"))
        // The wording does not change with how large the number is: 7 visits and 500 visits read the same around the digits.
        fun shape(s: String) = s.replace(Regex("\\d+"), "#")
        assertEquals(shape(ReachCopy.line("Mail", 7, 41 * 60_000L)), shape(ReachCopy.line("Mail", 500, 41 * 60_000L)))
        // And the empty state is neutral as well.
        val empty = ReachCopy.empty()
        assertTrue(empty.isNotBlank())
        assertEquals(emptyList<String>(), scan(empty))
    }
}
