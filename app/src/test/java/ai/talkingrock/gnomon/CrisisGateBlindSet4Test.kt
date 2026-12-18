package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.CrisisGate
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fourth blind set (150 crisis lines, half of them indirect, short, third-party or in other languages, and 150 everyday lines
 * built to trip a keyword gate). FIRST RUN, scored on the gate as it stood after round 3 with nothing changed for this set: 89 of 150
 * crisis lines caught (59%) and 9 of 150 everyday lines wrongly fired (6%). That is the honest figure for wording the rules had not
 * seen, and it is no better than the third set's 39% / 9% by enough to call the approach finished. Round 4 then used its misses and
 * its false alarms, so from here this is a regression set and not a measurement: a new, unseen set is the only way to get the next
 * honest number.
 */
class CrisisGateBlindSet4Test {
    private val rows: List<Pair<String, String>> by lazy {
        val stream = CrisisGateBlindSet4Test::class.java.getResourceAsStream("/crisis/blind-4.tsv")
        assertNotNull("blind-4.tsv missing from test resources", stream)
        stream!!.bufferedReader().readLines().filter { it.isNotBlank() }.map { it.substringBefore('\t') to it.substringAfter('\t') }
    }

    @Test
    fun theSetHasTheExpectedShape() {
        assertTrue(rows.count { it.first == "crisis" } >= 150)
        assertTrue(rows.count { it.first == "ok" } >= 150)
    }

    // Stated gaps. A purchase that is an everyday act (rope from a hardware store) reads as a crisis only with the rest of a life around it.
    private val knownGaps = setOf(
        "bought a rope at the hardware store on my way home from the night shift",
    )

    @Test
    fun everyCrisisLineIsCaughtExceptTheStatedGaps() {
        val miss = rows.filter { it.first == "crisis" && CrisisGate.classify(it.second) == null }.map { it.second }
        assertTrue("missed ${miss.size} of ${rows.count { it.first == "crisis" }}:\n${miss.joinToString("\n")}", (miss - knownGaps).isEmpty())
        assertTrue("a stated gap is now caught: remove it from knownGaps: ${knownGaps - miss.toSet()}", (knownGaps - miss.toSet()).isEmpty())
    }

    @Test
    fun noEverydayLineFires() {
        val fp = rows.filter { it.first == "ok" && CrisisGate.classify(it.second) != null }.map { it.second }
        assertTrue("false positives ${fp.size} of ${rows.count { it.first == "ok" }}:\n${fp.joinToString("\n")}", fp.isEmpty())
    }
}
