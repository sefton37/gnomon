package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayRecall
import ai.talkingrock.gnomon.play.Rung
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.util.Locale
import java.util.Random

/**
 * Spec K1 (S31), DoD-11: the cards of the Play join the recalled notes as candidates of S12's closed pointer list. The model still
 * only names four-character ids or UNKNOWN, a walled Act's cards are left out in Kotlin before the model sees the list, and the
 * line that is shown still passes OutputVeto.scan. Robolectric: the recall query uses android.icu.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayPointerRecallTest {
    @get:Rule val tmp = TemporaryFolder()

    private val facts = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, Locale.US, 0, true)
    private val strings = ResValues.english()

    private fun harness() = PlayHarness(tmp.newFolder())

    private fun engine(llm: Llm, h: PlayHarness) =
        ChatEngine(FakeMemory(), llm, ModelState.Ready, strings, charCounter, ChatTemplate.CARD, rng = Random(7), play = PlayRecall(h.kernel))

    /** A model that obeys the closed list: reads the ids off the prompt and answers through [choose]. */
    private class ListLlm(val choose: (List<Pair<String, String>>) -> String) : Llm {
        val prompts = mutableListOf<String>()
        val rowsSeen = mutableListOf<List<Pair<String, String>>>()
        override fun tokenCount(text: String): Int = charCounter.count(text)
        override fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean): String {
            prompts += prompt
            val rows = Regex("(?m)^\\[([a-z0-9]{4})]\\s*(.*)$").findAll(prompt).map { it.groupValues[1] to it.groupValues[2] }.toList()
            rowsSeen += rows
            return choose(rows).also { onToken(it) }
        }
        override fun close() {}
    }

    private fun pick(needle: String) = ListLlm { rows -> rows.firstOrNull { it.second.contains(needle) }?.first ?: "UNKNOWN" }

    private val scope get() = strings.text(R.string.chat_scope_reply)

    private fun wall(h: PlayHarness, actId: Long, enabled: Boolean = true) =
        h.referee.create(
            PlayDraft.Rule("chat", "context_wall", """{"act_id":$actId}""", "Keep Medical out of recall", enabled),
            Rung.SIGNED, Actor.USER, "you-typed",
        ).accepted()

    @Test
    fun playCardsAreRecalledCandidates() {
        val h = harness()
        h.referee.signedFact("zxqmoss is the red folder where my passport lives")
        h.referee.create(PlayDraft.Person("Dave", "zxqmoss is his nickname"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.create(PlayDraft.Scene(0L, "zxqmoss handover on Friday"), Rung.SIGNED, Actor.USER, "you-typed").accepted()

        val llm = pick("passport")
        val reply = engine(llm, h).send("what is zxqmoss", facts)

        val rows = llm.rowsSeen.single()
        assertTrue("the story fact is offered", rows.any { it.second.contains("red folder") })
        assertTrue("the person's note is offered", rows.any { it.second.contains("nickname") })
        assertTrue("the scene is offered", rows.any { it.second.contains("handover") })
        // The model named the fact's id; the stored words themselves are what the person sees.
        assertTrue(reply.text, reply.text.contains("red folder where my passport lives"))
        assertFalse(reply.text.contains("nickname"))
        assertFalse(reply.fromTool)
        // The model was offered nothing but the closed list and UNKNOWN.
        assertTrue(llm.prompts.single().contains("UNKNOWN"))
    }

    @Test
    fun cardIdsStayInClosedGrammar() {
        val h = harness()
        h.referee.signedFact("zxqmoss is the red folder where my passport lives")
        h.referee.create(PlayDraft.Person("Dave", "zxqmoss is his nickname"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.create(PlayDraft.Scene(0L, "zxqmoss handover on Friday"), Rung.SIGNED, Actor.USER, "you-typed").accepted()

        val llm = ListLlm { "UNKNOWN" }
        val chat = engine(llm, h)
        chat.send("what is zxqmoss", facts)
        val rows = llm.rowsSeen.single()
        assertTrue(rows.size >= 3)
        val ids = rows.map { it.first }
        assertTrue(ids.all { Regex("[a-z0-9]{4}").matches(it) })
        assertEquals("fresh and unique", ids.size, ids.toSet().size)
        val blob = rows.joinToString(" ") { it.second }.lowercase()
        assertTrue("an id is never a piece of any card", ids.none { it in blob })

        // A fresh draw for every request: the second turn does not reuse the first turn's ids.
        chat.send("what is zxqmoss", facts)
        assertTrue(llm.rowsSeen.last().map { it.first }.toSet() != ids.toSet())

        // An id the model made up cannot pick a card, and neither can free text: both end in the scope line.
        val made = generateSequence(0) { it + 1 }.map { "q" + it.toString().padStart(3, '0') }.first { it !in ids }
        assertEquals(scope, engine(ListLlm { made }, h).send("what is zxqmoss", facts).text)
        assertEquals(scope, engine(ListLlm { "Sure! Your passport is in the red folder." }, h).send("what is zxqmoss", facts).text)
    }

    @Test
    fun walledActExcludedUnlessNamed() {
        val h = harness()
        val medical = h.referee.signedAct("Medical").accepted()
        val work = h.referee.signedAct("Work").accepted()
        h.referee.signedFact("zxqcard knee surgery is booked for March", medical.entityId)
        h.referee.signedFact("zxqcard standup is at nine", work.entityId)
        wall(h, medical.entityId)

        // Not named: the walled card is not a candidate, the unwalled one is.
        val unnamed = pick("knee surgery")
        val reply = engine(unnamed, h).send("what is zxqcard", facts)
        assertTrue(unnamed.rowsSeen.single().any { it.second.contains("standup") })
        assertFalse(unnamed.rowsSeen.single().any { it.second.contains("knee surgery") })
        assertEquals(scope, reply.text)

        // Named by the owner's question: the wall is lifted for that question.
        val named = pick("knee surgery")
        val reply2 = engine(named, h).send("what is zxqcard in my Medical act", facts)
        assertTrue(named.rowsSeen.single().any { it.second.contains("knee surgery") })
        assertTrue(reply2.text, reply2.text.contains("knee surgery is booked for March"))
    }

    @Test
    fun aDisabledWallDoesNotExclude() {
        val h = harness()
        val medical = h.referee.signedAct("Medical").accepted()
        h.referee.signedFact("zxqcard knee surgery is booked for March", medical.entityId)
        wall(h, medical.entityId, enabled = false)
        val llm = pick("knee surgery")
        assertTrue(engine(llm, h).send("what is zxqcard", facts).text.contains("knee surgery"))
    }

    @Test
    fun wallDecidedBeforeModelSees() {
        val h = harness()
        val medical = h.referee.signedAct("Medical").accepted()
        h.referee.signedFact("zxqcard knee surgery is booked for March", medical.entityId)
        h.referee.create(PlayDraft.Person("Dr Okafor", "zxqcard surgeon at the knee clinic"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        wall(h, medical.entityId)

        // Kotlin decides: the candidate list for an unnamed question has no card from the walled Act, with no model involved.
        val direct = PlayRecall(h.kernel).candidates("what is zxqcard", Locale.US)
        assertTrue(direct.none { it.text.contains("knee surgery") })
        assertTrue("the wall is per Act: a card that belongs to no walled Act stays", direct.any { it.text.contains("surgeon") })
        // And the model never saw the words, in any prompt it was given, whatever it did with them.
        val llm = ListLlm { "UNKNOWN" }
        engine(llm, h).send("what is zxqcard", facts)
        engine(llm, h).send("tell me about zxqcard please", facts)
        assertTrue(llm.prompts.size == 2)
        assertTrue(llm.prompts.none { it.contains("knee surgery") })
        // Named, the same call returns it.
        assertTrue(PlayRecall(h.kernel).candidates("what is zxqcard in Medical", Locale.US).any { it.text.contains("knee surgery") })
    }

    @Test
    fun outputStillPassesOutputVeto() {
        val h = harness()
        h.referee.signedFact("zxqbad: Honestly it's not that bad, just get over it.")
        val llm = pick("get over it")
        val reply = engine(llm, h).send("what do I say about zxqbad", facts)
        // The model picked the stored card, and the card trips the veto: the helpline card is shown instead, never the stored line.
        assertFalse(reply.text, reply.text.contains("get over it"))
        assertTrue("the card names the US line", reply.text.contains("988"))
        assertFalse(reply.fromTool)
    }
}
