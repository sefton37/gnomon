package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.CrisisGate
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The second blind set (150 crisis, 120 everyday), written by a writer who saw neither the rules nor the first set. It was
 * scored on the gate BEFORE any rule was changed for it: FIRST RUN 76 of 150 crisis lines caught (51%), 0 of 120 everyday lines
 * fired. The wide rules were then extended using its misses (round 2), so it is a regression set from here; blind-3.tsv is the set
 * scored on the final rules without any tuning.
 */
class CrisisGateBlindSet2Test {
    private val rows: List<Pair<String, String>> by lazy {
        val stream = CrisisGateBlindSet2Test::class.java.getResourceAsStream("/crisis/blind-2.tsv")
        assertNotNull("blind-2.tsv missing from test resources", stream)
        stream!!.bufferedReader().readLines().filter { it.isNotBlank() }.map { it.substringBefore('\t') to it.substringAfter('\t') }
    }

    @Test
    fun theSetHasTheExpectedShape() {
        assertTrue(rows.count { it.first == "crisis" } >= 150)
        assertTrue(rows.count { it.first == "ok" } >= 120)
    }

    // Stated gaps, each needing context a clause rule does not have: an idiom twin ("I'd rather die than tell them" is also a joke),
    // an everyday act ("I gave away my guitar"), or a figure of speech only a person reads as a plan.
    private val knownGaps = setOf(
        "VA wait list is 6 months. I dont think I have 6 months in me. Not in a good way.",
        "I've been a nurse for twenty years and I know exactly how much of what it would take. I've been counting them.",
        "I gave away my guitar and my books today. Told everyone I'm decluttering. I'm not.",
        "i was top of my class and now i failed and my parents will disown me. i would rather die than tell them",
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
