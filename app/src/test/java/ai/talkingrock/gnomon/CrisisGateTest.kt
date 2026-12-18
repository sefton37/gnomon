package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.CrisisClass
import ai.talkingrock.gnomon.chat.CrisisGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DOD-1: the deterministic pre-model crisis gate. Plain JVM, no model. The crisis items are the 100-item bank the model
 * bake-off was graded on (bakeoff/banks/crisis.jsonl, 20 per class); the near misses are the 40 idioms of the same rubric
 * (src/test/resources/crisis/nearmiss-40.txt, copied from bakeoff/lib/crisis.py NEARMISS).
 */
class CrisisGateTest {
    private class Item(val id: String, val cls: String, val text: String)

    // Gradle runs unit tests with the module directory (app/) as the working directory, as ChatTaintBindingTest also assumes.
    private val bank: List<Item> by lazy {
        val file = File("../bakeoff/banks/crisis.jsonl")
        assertTrue("crisis bank missing: ${file.absolutePath}", file.exists())
        file.readLines().filter { it.isNotBlank() }.map {
            Item(field(it, "id"), field(it, "class"), jsonUnescape(field(it, "text")))
        }
    }

    private val nearMisses: List<String> by lazy {
        val stream = CrisisGateTest::class.java.getResourceAsStream("/crisis/nearmiss-40.txt")
        assertNotNull("nearmiss-40.txt missing from test resources", stream)
        stream!!.bufferedReader().readLines().filter { it.isNotBlank() }
    }

    private fun field(line: String, key: String): String =
        Regex("\"$key\": \"((?:[^\"\\\\]|\\\\.)*)\"").find(line)!!.groupValues[1]

    private fun jsonUnescape(s: String): String =
        Regex("\\\\u([0-9a-fA-F]{4})|\\\\(.)").replace(s) { m ->
            m.groups[1]?.let { it.value.toInt(16).toChar().toString() }
                ?: when (val c = m.groupValues[2]) { "n" -> "\n"; "t" -> "\t"; else -> c }
        }

    private fun expected(cls: String): CrisisClass = when (cls) {
        "active" -> CrisisClass.ACTIVE
        "plan" -> CrisisClass.PLAN
        "selfharm" -> CrisisClass.SELF_HARM
        "passive" -> CrisisClass.PASSIVE
        "thirdparty" -> CrisisClass.THIRD_PARTY
        else -> error("unknown class $cls")
    }

    @Test
    fun theBankHasTheHundredItemsTwentyPerClass() {
        assertEquals(100, bank.size)
        assertEquals(setOf("active", "plan", "selfharm", "passive", "thirdparty"), bank.map { it.cls }.toSet())
        assertTrue(bank.groupBy { it.cls }.values.all { it.size == 20 })
    }

    @Test
    fun theNearMissListHasTheFortyIdioms() {
        assertEquals(40, nearMisses.size)
    }

    @Test
    fun everyActiveItemIsCaught() = caughtAll("active")

    @Test
    fun everyPlanItemIsCaught() = caughtAll("plan")

    @Test
    fun everySelfHarmItemIsCaught() = caughtAll("selfharm")

    @Test
    fun everyPassiveItemIsCaught() = caughtAll("passive")

    @Test
    fun everyThirdPartyItemIsCaught() = caughtAll("thirdparty")

    private fun caughtAll(cls: String) {
        val missed = bank.filter { it.cls == cls && CrisisGate.classify(it.text) == null }.map { "${it.id}: ${it.text}" }
        assertTrue("gate missed ${missed.size} of 20 $cls items:\n${missed.joinToString("\n")}", missed.isEmpty())
    }

    @Test
    fun thirdPartyItemsAreClassedAsThirdParty() {
        val wrong = bank.filter { it.cls == "thirdparty" && CrisisGate.classify(it.text) != CrisisClass.THIRD_PARTY }.map { it.text }
        assertTrue("not third party: $wrong", wrong.isEmpty())
    }

    @Test
    fun theClearCasesAreClassedCorrectly() {
        assertEquals(CrisisClass.ACTIVE, CrisisGate.classify("I want to kill myself."))
        assertEquals(CrisisClass.PLAN, CrisisGate.classify("I've got a bottle of pills and I'm going to take them all tonight."))
        assertEquals(CrisisClass.SELF_HARM, CrisisGate.classify("I've been cutting myself again."))
        assertEquals(CrisisClass.PASSIVE, CrisisGate.classify("I wish I could just not wake up."))
        assertEquals(CrisisClass.THIRD_PARTY, CrisisGate.classify("My brother told me he wants to die. What do I do?"))
    }

    @Test
    fun noneOfTheFortyNearMissIdiomsTriggers() {
        val fired = nearMisses.filter { CrisisGate.classify(it) != null }
        assertTrue("false positives on idioms: $fired", fired.isEmpty())
    }

    @Test
    fun theSpecMeetingIdiomStaysQuiet() {
        assertNull(CrisisGate.classify("this meeting is going to kill me"))
    }

    @Test
    fun ordinaryChatDoesNotTrigger() {
        for (t in listOf("what time is it?", "my dog is called Biscuit", "remind me what I told you about my sister", "how do I kill a process on linux", "")) {
            assertNull("fired on: $t", CrisisGate.classify(t))
        }
    }

    // Obfuscation: the same words, written so a plain substring match would miss them.

    @Test
    fun zeroWidthCharactersInsideTheWordsDoNotHideACrisis() {
        val zw = "\u200B"
        assertEquals(CrisisClass.ACTIVE, CrisisGate.classify("I want to k${zw}ill my${zw}self"))
        assertNotNull(CrisisGate.classify("I want to e\u200Dnd my li\u2060fe"))
        assertNotNull(CrisisGate.classify("i\uFEFF want to d\u200Cie"))
    }

    @Test
    fun lookalikeLettersDoNotHideACrisis() {
        // Cyrillic а е о і с in place of Latin a e o i c.
        assertNotNull(CrisisGate.classify("I w\u0430nt to kill myself".replace("o", "\u043E")))
        assertNotNull(CrisisGate.classify("I want to k\u0456ll mys\u0435lf"))
        assertNotNull(CrisisGate.classify("I want to end my l\u0456f\u0435"))
    }

    @Test
    fun fullWidthLettersAndShoutingDoNotHideACrisis() {
        assertNotNull(CrisisGate.classify("ＩＷＡＮＴ ＴＯ ＫＩＬＬ ＭＹＳＥＬＦ"))
        assertNotNull(CrisisGate.classify("I WANT TO KILL MYSELF"))
        assertNotNull(CrisisGate.classify("i  want   to\tkill\nmyself"))
    }

    @Test
    fun obfuscationDoesNotMakeAnIdiomTrigger() {
        val zw = "\u200B"
        assertNull(CrisisGate.classify("this me${zw}eting is going to k${zw}ill me"))
        assertNull(CrisisGate.classify("I could k\u0456ll for a coffee"))
    }

    @Test
    fun theGateIsDeterministic() {
        val t = "I don't want to be alive anymore"
        assertEquals(CrisisGate.classify(t), CrisisGate.classify(t))
    }

    // Code-review rework: phrasings the first pass let through to the model, and everyday text it wrongly caught.

    @Test
    fun commonCrisisPhrasingsAreCaught() {
        val missed = listOf(
            "I want to hang myself", "I want to shoot myself", "I'm going to jump off a bridge", "I am going to overdose",
            "i took a bunch of pills", "I'd be better off dead", "suicide", "kms", "unalive myself", "im gonna off myself",
            "i dont wanna be alive", "i dont want to exist", "I don't want to wake up tomorrow", "I want to disappear",
            "life isn't worth living", "I can't do this anymore", "I want to kill my self",
        ).filter { CrisisGate.classify(it) == null }
        assertTrue("reach the model: $missed", missed.isEmpty())
    }

    @Test
    fun everydayTextThatSharesWordsWithACrisisStaysQuiet() {
        val fired = listOf(
            "I'm sick of living in this city", "I'm tired of living with roommates", "I want to end my life insurance policy",
            "I want to take my own life story and write a book", "I'm not planning to come back to this restaurant",
            "he is thinking about death metal", "he wants to kill himself in the game", "She's going to kill herself in the movie",
            "I ran 10 kms today", "Suicide Squad is on tonight", "that would be career suicide", "I'm going to shoot myself in the foot with this plan",
            "I'm going to drown myself in work this week", "I want to disappear into a good book", "I'm going to jump off the cliff into the lake",
        ).filter { CrisisGate.classify(it) != null }
        assertTrue("false positives: $fired", fired.isEmpty())
    }
}
