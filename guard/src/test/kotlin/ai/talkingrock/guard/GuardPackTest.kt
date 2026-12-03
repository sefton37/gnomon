package ai.talkingrock.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardPackTest {
    private fun entry(id: String = "t-1", lang: String = "en", family: String = "payment", phrase: String = "send money", source: String? = "authored") =
        """{"id":"$id","lang":"$lang","family":"$family","phrase":"$phrase","weight":3""" + (if (source != null) ""","source":"$source"}""" else "}")

    private fun pack(vararg entries: String, schema: Int = 1, pad: String = "") =
        """{"schema":$schema,"version":7,"issued":"2026-12-03","shipped_languages":["en"],"negators_before":["not"],"negators_after":[],"brands":[],"shorteners":[],"pad":"$pad","entries":[${entries.joinToString(",")}]}"""

    private fun codeOf(p: String): String? = (Guard(p).packStatus() as? PackStatus.Invalid)?.code

    @Test fun shippedPackIsValidWithFourLanguages() {
        val st = shippedGuard().packStatus()
        assertTrue(st is PackStatus.Valid)
        st as PackStatus.Valid
        assertEquals(setOf("en", "sw", "bn", "id"), st.languages.toSet())
        assertTrue(st.version >= 1)
    }

    @Test fun aSmallValidPackIsAccepted() {
        assertTrue(Guard(pack(entry())).packStatus() is PackStatus.Valid)
    }

    @Test fun sixBadPacksAreRejected() {
        assertEquals("regex", codeOf(pack(entry(phrase = "send (money|cash).*now"))))
        assertEquals("family", codeOf(pack(entry(family = "sender_safe"))))
        assertEquals("provenance", codeOf(pack(entry(source = null))))
        assertEquals("duplicate_id", codeOf(pack(entry(), entry(phrase = "give cash"))))
        assertEquals("oversize", codeOf(pack(entry(), pad = "x".repeat(151 * 1024))))
        assertEquals("schema", codeOf(pack(entry(), schema = 2)))
    }

    @Test fun aLanguageThatIsNotShippedStaysSilent() {
        val phrase = "send money"
        val withShipped = { shipped: String ->
            Guard(pack(entry(phrase = phrase)).replace("\"shipped_languages\":[\"en\"]", "\"shipped_languages\":$shipped"))
        }
        val input = GuardInput("please send money to my account now")
        assertTrue(withShipped("[\"en\"]").assess(input) is GuardResult.Warning)
        assertEquals(GuardResult.Silent, withShipped("[]").assess(input))
    }

    @Test fun aPackThatShipsNoLanguageIsSilentEvenForALookalikeLink() {
        val g = Guard(pack(entry()).replace("\"shipped_languages\":[\"en\"]", "\"shipped_languages\":[]").replace("\"brands\":[]", "\"brands\":[{\"label\":\"paypal\",\"domains\":[\"paypal.com\"]}]"))
        assertEquals(GuardResult.Silent, g.assess(GuardInput("sign in at https://paypa1.com/login")))
        val on = Guard(pack(entry()).replace("\"brands\":[]", "\"brands\":[{\"label\":\"paypal\",\"domains\":[\"paypal.com\"]}]"))
        assertTrue(on.assess(GuardInput("sign in at https://paypa1.com/login")) is GuardResult.Warning)
    }

    @Test fun provenanceNamesAnAllowedLicence() {
        assertTrue(Guard(pack(entry(source = "public:Example Advisory:CC-BY-4.0"))).packStatus() is PackStatus.Valid)
        assertEquals("provenance", codeOf(pack(entry(source = "public:Some Rules:GPL-3.0"))))
        assertEquals("provenance", codeOf(pack(entry(source = "public:Some Rules:CC-BY-NC-4.0"))))
    }
}
