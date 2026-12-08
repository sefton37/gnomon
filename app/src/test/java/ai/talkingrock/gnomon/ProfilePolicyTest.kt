package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.Admission
import ai.talkingrock.gnomon.memory.Fact
import ai.talkingrock.gnomon.memory.ProfilePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePolicyTest {
    private fun facts(n: Int) = (1..n).map { Fact(it.toLong(), "fact $it", ProfilePolicy.SOURCE_TYPED, 1.0) }

    @Test
    fun capsAtFortyFacts() {
        assertEquals(40, ProfilePolicy.MAX_FACTS)
        assertTrue(ProfilePolicy.admit(facts(39), "one more", ProfilePolicy.SOURCE_TYPED) is Admission.Ok)
        assertTrue(ProfilePolicy.admit(facts(40), "one too many", ProfilePolicy.SOURCE_TYPED) is Admission.TooMany)
    }

    @Test
    fun factLengthCapped() {
        val ok = ProfilePolicy.admit(emptyList(), "word ".repeat(100), ProfilePolicy.SOURCE_TYPED) as Admission.Ok
        assertTrue(ok.text.length <= ProfilePolicy.MAX_FACT_CHARS)
        assertTrue(ok.text.isNotBlank())
        assertTrue(ProfilePolicy.admit(emptyList(), "   ", ProfilePolicy.SOURCE_TYPED) is Admission.Empty)
        assertEquals("a b", (ProfilePolicy.admit(emptyList(), "  a \n  b ", ProfilePolicy.SOURCE_TYPED) as Admission.Ok).text)
    }

    @Test
    fun everyFactCarriesSourceAndConfidence() {
        val typed = ProfilePolicy.admit(emptyList(), "I live in Duluth", ProfilePolicy.SOURCE_TYPED) as Admission.Ok
        assertEquals("you-typed", typed.source)
        assertEquals(1.0, typed.confidence, 0.0)
        val fromChat = ProfilePolicy.admit(emptyList(), "I have a dog", ProfilePolicy.sourceForMessage(42)) as Admission.Ok
        assertEquals("chat:42", fromChat.source)
        assertTrue(ProfilePolicy.admit(emptyList(), "no source", "") is Admission.BadSource)
        assertTrue(ProfilePolicy.admit(emptyList(), "odd source", "the-model-said") is Admission.BadSource)
        assertTrue(ProfilePolicy.admit(emptyList(), "edited fact", ProfilePolicy.SOURCE_EDITED) is Admission.Ok)
    }
}
