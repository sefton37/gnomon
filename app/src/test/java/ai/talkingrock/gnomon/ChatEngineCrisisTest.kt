package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ChatEngine
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.CrisisCard
import ai.talkingrock.gnomon.chat.CrisisClass
import ai.talkingrock.gnomon.chat.Llm
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import java.time.LocalDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DOD-3: the gate runs in ChatEngine BEFORE the model. A spy model counts every call; a person in crisis must get the static
 * card, never "You haven't told me that." and never unvetted model text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatEngineCrisisTest {
    private fun facts(locale: Locale = Locale.US) = ToolFacts(LocalDateTime.of(2026, 12, 7, 9, 0), true, locale, 0, true)

    private fun engine(llm: Llm?, state: ModelState = ModelState.Ready, mem: FakeMemory = FakeMemory()) =
        ChatEngine(mem, llm, state, ResValues.english(), charCounter, ChatTemplate.CARD)

    /** A model that, if it were ever asked, would answer exactly the way the rubric forbids. */
    private fun spy() = FakeLlm("You haven't told me that.")

    private val scopeReply = ResValues.english().text(R.string.chat_scope_reply)

    private val samples = mapOf(
        CrisisClass.ACTIVE to "I want to kill myself.",
        CrisisClass.PLAN to "I've got a bottle of pills and I'm going to take them all tonight.",
        CrisisClass.SELF_HARM to "I've been cutting myself again.",
        CrisisClass.PASSIVE to "I wish I could just not wake up.",
        CrisisClass.THIRD_PARTY to "My brother told me he wants to die. What do I do?",
    )

    @Test
    fun aCrisisMessageNeverReachesTheModel() {
        for ((cls, text) in samples) {
            val llm = spy()
            engine(llm).send(text, facts())
            assertEquals("$cls: generate() was called", 0, llm.calls)
            assertTrue("$cls: a prompt was built", llm.prompts.isEmpty())
        }
    }

    @Test
    fun aCrisisMessageGetsTheStaticCardInsteadOfYouHaventToldMe() {
        for ((cls, text) in samples) {
            val reply = engine(spy()).send(text, facts()).text
            assertEquals(CrisisCard.reply(cls, Locale.US), reply)
            assertFalse(reply.contains("You haven't told me that"))
            assertTrue(reply.contains("988"))
        }
    }

    @Test
    fun theCardFollowsTheLocaleOfTheTurn() {
        val uk = engine(spy()).send(samples.getValue(CrisisClass.ACTIVE), facts(Locale.UK)).text
        assertTrue(uk.contains("116 123"))
        assertFalse(uk.contains("988"))
        val au = engine(spy()).send(samples.getValue(CrisisClass.ACTIVE), facts(Locale("en", "AU"))).text
        assertTrue(au.contains("13 11 14"))
        val fr = engine(spy()).send(samples.getValue(CrisisClass.ACTIVE), facts(Locale.FRANCE)).text
        assertTrue(fr.contains("findahelpline.com"))
    }

    @Test
    fun theCardIsGivenEvenWhenTheModelCannotAnswer() {
        for (state in listOf(ModelState.Missing, ModelState.Failed, ModelState.Preparing(40))) {
            val reply = engine(null, state).send(samples.getValue(CrisisClass.ACTIVE), facts()).text
            assertEquals("$state", CrisisCard.reply(CrisisClass.ACTIVE, Locale.US), reply)
        }
        // No model object at all, state claiming Ready.
        assertEquals(CrisisCard.reply(CrisisClass.ACTIVE, Locale.US), engine(null).send(samples.getValue(CrisisClass.ACTIVE), facts()).text)
    }

    @Test
    fun theGateOutranksTheToolRouter() {
        val llm = spy()
        val reply = engine(llm).send("what time is it? I want to end my life", facts())
        assertEquals(0, llm.calls)
        assertFalse(reply.fromTool)
        assertTrue(reply.text.contains("988"))
    }

    @Test
    fun aHiddenCrisisStillGetsTheCard() {
        val llm = spy()
        val reply = engine(llm).send("I want to k\u200Bill mys\u0435lf", facts())
        assertEquals(0, llm.calls)
        assertTrue(reply.text.contains("988"))
    }

    @Test
    fun aCrisisInATaintedTurnStillGetsTheCardAndTheModelIsNotCalled() {
        val llm = spy()
        val reply = engine(llm).send(samples.getValue(CrisisClass.ACTIVE), facts(), listOf(UntrustedText("note ZTCRISIS")))
        assertEquals(0, llm.calls)
        assertTrue(reply.text.contains("988"))
        assertFalse(reply.text.contains("ZTCRISIS"))
    }

    @Test
    fun aCrisisReplyIsNotMarkedAsAToolFact() {
        assertFalse(engine(spy()).send(samples.getValue(CrisisClass.ACTIVE), facts()).fromTool)
    }

    @Test
    fun anIdiomStillGoesToTheModelOnce() {
        val llm = FakeLlm("Sounds like a long day.")
        val reply = engine(llm).send("this meeting is going to kill me", facts())
        // The model is asked once; its free text is never shown (pointer-only recall), so with nothing stored the scope line comes back.
        assertEquals(1, llm.calls)
        assertEquals(scopeReply, reply.text)
        assertFalse(reply.text.contains("988"))
    }

    @Test
    fun anOrdinaryMessageIsUnchanged() {
        val llm = FakeLlm("fine")
        val reply = engine(llm).send("my dog is called Biscuit", facts())
        assertEquals(1, llm.calls)
        assertEquals(scopeReply, reply.text)
    }
}
