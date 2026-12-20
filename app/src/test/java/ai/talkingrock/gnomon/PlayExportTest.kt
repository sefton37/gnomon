package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayExport
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.PlayLink
import ai.talkingrock.gnomon.play.Rung
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec K1 (S31), DoD-10: the open-book export (plain JSON and Markdown, written to a file the owner picks through the system
 * file dialog). Robolectric: the JSON is read back with the platform's org.json.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun harness() = PlayHarness(tmp.newFolder())

    @Test
    fun jsonHasVersionedSchemaHeader() {
        val h = harness()
        val act = h.referee.signedAct("Dad's estate", "Settle the accounts").accepted()
        h.referee.signedFact("I am the executor", 0L)
        val dave = h.referee.create(PlayDraft.Person("Dave", "Dad's brother"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.create(PlayDraft.Rule("ranking", "quiet_window", """{"from":"21:00","to":"07:00"}""", "Quiet after nine"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.link(PlayLink(PlayKind.PERSON, dave.entityId, "involved_in", PlayKind.ACT, act.entityId), Rung.SIGNED, Actor.USER).accepted()

        val json = JSONObject(PlayExport.json(h.kernel))
        assertEquals("gnomon-play", json.getString("schema"))
        assertEquals(PlayExport.SCHEMA_VERSION, json.getInt("version"))
        assertTrue(PlayExport.SCHEMA_VERSION >= 1)
        // The entities, the links and the rules are all in it.
        assertTrue(json.getJSONArray("acts").toString().contains("Dad's estate"))
        assertTrue(json.getJSONArray("acts").toString().contains("Your Story"))
        assertTrue(json.getJSONArray("facts").toString().contains("I am the executor"))
        assertTrue(json.getJSONArray("people").toString().contains("Dave"))
        assertTrue(json.getJSONArray("rules").toString().contains("Quiet after nine"))
        assertEquals(1, json.getJSONArray("links").length())
        assertTrue("the op log is exported too", json.getJSONArray("ops").length() >= 4)
    }

    @Test
    fun markdownRendersYourStory() {
        val h = harness()
        h.referee.signedFact("I live in Duluth")
        h.referee.signedFact("I take my coffee black")
        val act = h.referee.signedAct("Work", "Ship the thing").accepted()
        h.referee.signedFact("Standup is at nine", act.entityId)
        val md = PlayExport.markdown(h.kernel)
        assertTrue(md, md.contains("Your Story"))
        assertTrue(md.contains("I live in Duluth"))
        assertTrue(md.contains("I take my coffee black"))
        assertTrue(md.contains("Work"))
        assertTrue(md.contains("Standup is at nine"))
        assertTrue("Your Story comes before the other acts", md.indexOf("Your Story") < md.indexOf("Standup is at nine"))
        assertTrue("plain text, headings in Markdown", md.lines().any { it.startsWith("# ") })
    }

    @Test
    fun proposalsExcludedByDefault() {
        val h = harness()
        h.referee.signedFact("I keep bees")
        h.referee.propose(PlayDraft.Fact(0L, "zxqpending suggestion from a share"), "shared", "share")
        val json = PlayExport.json(h.kernel)
        assertFalse(json.contains("zxqpending"))
        assertFalse(JSONObject(json).has("proposals"))
        assertFalse(PlayExport.markdown(h.kernel).contains("zxqpending"))
        // Control: the owner can ask for them, so their absence above is the default and not a missing feature.
        val withThem = PlayExport.json(h.kernel, includeProposals = true)
        assertTrue(withThem.contains("zxqpending"))
        assertTrue(JSONObject(withThem).has("proposals"))
    }

    @Test
    fun forgottenEntitiesAbsent() {
        val h = harness()
        val gone = h.referee.signedFact("My locker code is zxqforgotten")
        val person = h.referee.create(PlayDraft.Person("Zxqgone", "an old friend"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.link(PlayLink(PlayKind.PERSON, person.entityId, "involved_in", PlayKind.ACT, 0L), Rung.SIGNED, Actor.USER).accepted()
        h.referee.signedFact("I keep bees")
        assertTrue("control: both are in the export before", PlayExport.json(h.kernel).contains("zxqforgotten") && PlayExport.json(h.kernel).contains("Zxqgone"))

        h.referee.forget(PlayKind.FACT, gone.entityId).accepted()
        h.referee.forget(PlayKind.PERSON, person.entityId).accepted()

        for (out in listOf(PlayExport.json(h.kernel), PlayExport.markdown(h.kernel), PlayExport.json(h.kernel, includeProposals = true))) {
            assertFalse(out.contains("zxqforgotten"))
            assertFalse(out.contains("Zxqgone"))
            assertTrue(out.contains("I keep bees"))
        }
        assertEquals(0, JSONObject(PlayExport.json(h.kernel)).getJSONArray("links").length())
    }

    @Test
    fun scrubbedOpPayloadsAbsent() {
        val h = harness()
        val gone = h.referee.signedFact("My locker code is zxqscrubbed")
        h.referee.update(PlayKind.FACT, gone.entityId, 1L, PlayDraft.Fact(0L, "My locker code is zxqscrubbed2"), Rung.SIGNED, Actor.USER).accepted()
        h.referee.forget(PlayKind.FACT, gone.entityId).accepted()
        val json = PlayExport.json(h.kernel)
        assertFalse(json.contains("zxqscrubbed"))
        val ops = JSONObject(json).getJSONArray("ops").toString()
        assertTrue("the log still shows that something was there, with the payload redacted", ops.contains("redacted"))
    }
}
