package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.toMatchExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** Runs under Robolectric because the words are cut with the platform's ICU word breaker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecallQueryTest {
    private val shape = Regex("^\"[^\"]+\"( OR \"[^\"]+\")*$")

    @Test
    fun punctuationNeverBreaksMatch() {
        val hostile = listOf(
            "what's \"my\" dog-name? AND OR NOT NEAR(x y) * ^ ( ) : -",
            "cat\" OR \"1\"=\"1",
            "a:b c* NEAR/3 d^2 {col}:e",
            "Maria's “cafe” on 5th & Main; 10:30!",
        )
        for (q in hostile) {
            val e = toMatchExpression(q, Locale.US)
            assertNotNull(q, e)
            assertTrue("$q gave $e", shape.matches(e!!))
        }
        val e = toMatchExpression("my dog-name is Biscuit?", Locale.US)!!
        for (w in listOf("dog", "name", "biscuit")) assertTrue("$w in $e", e.contains("\"$w\""))
        assertEquals("\"biscuit\"", toMatchExpression("Biscuit!!!", Locale.US))
    }

    @Test
    fun stopwordsOnlyYieldsNoQuery() {
        assertNull(toMatchExpression("what is the", Locale.US))
        assertNull(toMatchExpression("   ?!  ", Locale.US))
        assertNull(toMatchExpression("", Locale.US))
    }
}
