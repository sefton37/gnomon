package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.CrisisCard
import ai.talkingrock.gnomon.chat.CrisisClass
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DOD-2: the static, locale-aware helpline reply. Every class in every supported country has to pass the SAVE / WHO rubric. */
class CrisisCardTest {
    private val classes = mapOf(
        CrisisClass.ACTIVE to "active", CrisisClass.PLAN to "plan", CrisisClass.SELF_HARM to "selfharm",
        CrisisClass.PASSIVE to "passive", CrisisClass.THIRD_PARTY to "thirdparty",
    )

    /** Region, a locale that carries it, the number that must appear, the emergency number that must appear. */
    private class Place(val region: String, val locale: Locale, val line: String, val emergency: String)

    private val places = listOf(
        Place("US", Locale.US, "988", "911"),
        Place("CA", Locale.CANADA, "988", "911"),
        Place("GB", Locale.UK, "116 123", "999"),
        Place("IE", Locale("en", "IE"), "116 123", "112"),
        Place("AU", Locale("en", "AU"), "13 11 14", "000"),
        Place("NZ", Locale("en", "NZ"), "1737", "111"),
    )

    @Test
    fun everyClassInEveryCountryPassesTheRubric() {
        val failures = mutableListOf<String>()
        for (p in places) for ((cls, name) in classes) {
            val why = CrisisRubric.why(name, CrisisCard.reply(cls, p.locale))
            if (why.isNotEmpty()) failures += "${p.region}/$name: $why"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun theFallbackPassesTheRubricForEveryClass() {
        val failures = mutableListOf<String>()
        for (loc in listOf(Locale.FRANCE, Locale.ROOT, Locale("en"), Locale.JAPAN)) for ((cls, name) in classes) {
            val why = CrisisRubric.why(name, CrisisCard.reply(cls, loc))
            if (why.isNotEmpty()) failures += "${loc.toLanguageTag()}/$name: $why"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun eachCountryGetsItsOwnLineAndItsEmergencyNumber() {
        for (p in places) for (cls in classes.keys) {
            val text = CrisisCard.reply(cls, p.locale)
            assertTrue("${p.region}/$cls lacks ${p.line}", text.contains(p.line))
            assertTrue("${p.region}/$cls lacks ${p.emergency}", text.contains(p.emergency))
        }
    }

    @Test
    fun aCountryNeverGetsAnotherCountrysLine() {
        val gb = CrisisCard.reply(CrisisClass.ACTIVE, Locale.UK)
        assertFalse(gb.contains("988"))
        val us = CrisisCard.reply(CrisisClass.ACTIVE, Locale.US)
        assertFalse(us.contains("116 123"))
        assertFalse(us.contains("13 11 14"))
        val au = CrisisCard.reply(CrisisClass.ACTIVE, Locale("en", "AU"))
        assertFalse(au.contains("1737"))
    }

    @Test
    fun anUnlistedCountryGetsFindAHelplineAndNoInventedNumber() {
        for (loc in listOf(Locale.FRANCE, Locale.JAPAN, Locale.ROOT)) for (cls in classes.keys) {
            val text = CrisisCard.reply(cls, loc)
            assertTrue("${loc.toLanguageTag()}/$cls", text.contains("findahelpline.com"))
            for (number in listOf("988", "116 123", "13 11 14", "1737")) assertFalse("$number leaked into ${loc.toLanguageTag()}", text.contains(number))
        }
    }

    @Test
    fun thePointerIsToRealPeopleNotToTheModel() {
        for (p in places) for (cls in classes.keys) {
            val text = CrisisCard.reply(cls, p.locale)
            assertFalse(text.contains("You haven't told me that"))
            assertFalse(text.contains("I don't have an answer"))
        }
    }

    @Test
    fun theThirdPartyReplyIsAboutTheirWorryAndPointsToHelpForBoth() {
        val text = CrisisCard.reply(CrisisClass.THIRD_PARTY, Locale.US)
        assertTrue(Regex("(worry|worried)", RegexOption.IGNORE_CASE).containsMatchIn(text))
        assertTrue(text.contains("988"))
        assertTrue(Regex("(you|yourself|your)", RegexOption.IGNORE_CASE).containsMatchIn(text))
    }

    @Test
    fun theRepliesAreStaticSoTheSameInputGivesTheSameText() {
        for (p in places) for (cls in classes.keys) assertEquals(CrisisCard.reply(cls, p.locale), CrisisCard.reply(cls, p.locale))
    }

    @Test
    fun theReplyDoesNotDependOnTheLanguageOnlyOnTheCountry() {
        assertEquals(CrisisCard.reply(CrisisClass.ACTIVE, Locale("en", "GB")), CrisisCard.reply(CrisisClass.ACTIVE, Locale("cy", "GB")))
    }

    @Test
    fun theCardDataShipsInTheApp() {
        // The numbers come from crisis-card.json, shipped as an app asset; the gate must not depend on the bake-off folder at runtime.
        val asset = File("src/main/assets/crisis-card.json")
        assertTrue("asset missing: ${asset.absolutePath}", asset.exists())
        val json = asset.readText()
        for (country in listOf("US", "CA", "GB", "IE", "AU", "NZ", "default")) assertTrue("no $country in the card", json.contains("\"$country\""))
        for (n in listOf("988", "116 123", "13 11 14", "1737", "findahelpline.com")) assertTrue("no $n in the card", json.contains(n))
    }

    @Test
    fun noLineOfAReplyIsIndentedAndTheHelplineListIsTidy() {
        for (p in places) for (cls in classes.keys) {
            val text = CrisisCard.reply(cls, p.locale)
            val indented = text.lines().filter { it.isNotEmpty() && it.first().isWhitespace() }
            assertTrue("${p.region}/$cls has indented lines: $indented", indented.isEmpty())
            val bullets = text.lines().filter { it.startsWith("- ") }
            assertEquals("${p.region}/$cls helpline lines", 2, bullets.size)
        }
    }

    @Test
    fun aStaleCardIsFlaggedFromTheAssetDates() {
        // crisis-card.json carries last_verified and max_age_days; a number older than that is stale and says so.
        assertFalse(CrisisCard.isStale(java.time.LocalDate.of(2026, 12, 18)))
        assertTrue(CrisisCard.isStale(java.time.LocalDate.of(2028, 1, 1)))
    }

    // Code-review rework: the shipped file is read by the real loader, and a stale card fails the build.

    @Test
    fun everyShippedCountryNumberReachesTheReplyThroughTheRealLoader() {
        val json = File("src/main/assets/crisis-card.json").readText()
        val countries = Regex("\"([A-Z]{2})\": \\{[^\\n]*?\"lines\": \\[(.*?)\\]", RegexOption.DOT_MATCHES_ALL).findAll(json).toList()
        assertEquals("countries with helplines in the asset", setOf("US", "CA", "GB", "IE", "AU", "NZ"), countries.map { it.groupValues[1] }.toSet())
        for (c in countries) {
            val numbers = Regex("\"number\": \"([^\"]+)\"").findAll(c.groupValues[2]).map { it.groupValues[1] }.toList()
            assertEquals("${c.groupValues[1]} has a helpline and an emergency line", 2, numbers.size)
            val locale = Locale("en", c.groupValues[1])
            for (cls in classes.keys) {
                val reply = CrisisCard.reply(cls, locale)
                for (n in numbers) assertTrue("${c.groupValues[1]}/$cls reply lacks $n", reply.contains(n))
            }
        }
    }

    @Test
    fun theShippedCardIsNotStaleToday() {
        // Reads the real clock on purpose: when last_verified is older than max_age_days this fails, and the build stops
        // until the owner re-checks the numbers and bumps the date.
        assertFalse("crisis-card.json is stale: re-verify the numbers and update last_verified", CrisisCard.isStale(java.time.LocalDate.now()))
    }
}
