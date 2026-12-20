package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.ProfilePolicy
import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.CaptureResult
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.PlayLink
import ai.talkingrock.gnomon.play.PlayRecall
import ai.talkingrock.gnomon.play.PlayReferee
import ai.talkingrock.gnomon.play.PlayShareCapture
import ai.talkingrock.gnomon.play.Rejection
import ai.talkingrock.gnomon.play.Rung
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** Spec K1 (S31), code-review rework: the gaps found after the first green build, each pinned by a test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayReworkTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun harness() = PlayHarness(tmp.newFolder())

    private fun fact(h: PlayHarness, id: Long) = h.kernel.facts(0L).single { it.id == id }

    // ---- undo ----------------------------------------------------------------------------------------------------------

    @Test
    fun undoAfterUndoRestoresRightWords() {
        val h = harness()
        val a = h.referee.signedFact("A")
        val id = a.entityId
        val b = h.referee.update(PlayKind.FACT, id, 1L, PlayDraft.Fact(0L, "B"), Rung.SIGNED, Actor.USER).accepted()
        h.referee.undo(b.opId).accepted()
        assertEquals("A", fact(h, id).text)
        val c = h.referee.update(PlayKind.FACT, id, fact(h, id).version, PlayDraft.Fact(0L, "C"), Rung.SIGNED, Actor.USER).accepted()
        h.referee.undo(c.opId).accepted()
        assertEquals("undoing C puts back A (what stood before C), not B", "A", fact(h, id).text)
    }

    // ---- the proposals tray --------------------------------------------------------------------------------------------

    @Test
    fun trayCappedAndDeduped() {
        val h = harness()
        val first = h.referee.propose(PlayDraft.Fact(0L, "same words"), "t", "share") as Outcome.Proposed
        val again = h.referee.propose(PlayDraft.Fact(0L, "same words"), "t", "share") as Outcome.Proposed
        assertEquals(first.proposalId, again.proposalId)
        assertEquals(1, h.kernel.proposals().size)
        repeat(PlayReferee.MAX_PROPOSALS - 1) { h.referee.propose(PlayDraft.Fact(0L, "flood $it"), "t", "share") as Outcome.Proposed }
        assertEquals(PlayReferee.MAX_PROPOSALS, h.kernel.proposals().size)
        val over = h.referee.propose(PlayDraft.Fact(0L, "one more"), "t", "share")
        assertTrue(over.toString(), over.rejection() is Rejection.TrayFull)
        assertEquals(PlayReferee.MAX_PROPOSALS, h.kernel.proposals().size)
    }

    @Test
    fun dropAndKeepCompactTheFile() {
        val h = harness()
        val p1 = h.referee.propose(PlayDraft.Fact(0L, "dropped zq1 words"), "t", "share") as Outcome.Proposed
        val p2 = h.referee.propose(PlayDraft.Fact(0L, "kept zq2 words"), "t", "share") as Outcome.Proposed
        assertEquals(0, h.db.compacts)
        h.referee.drop(p1.proposalId).accepted()
        assertEquals(1, h.db.compacts)
        h.referee.keep(p2.proposalId, PlayDraft.Fact(0L, "edited zq3 words")).accepted()
        assertEquals(2, h.db.compacts)
        assertTrue("the dropped words are not in the file", !h.db.fileBytes().contains("zq1"))
        assertTrue("the original words of an edited keep are not in the file", !h.db.fileBytes().contains("zq2"))
    }

    // ---- the legacy copy -----------------------------------------------------------------------------------------------

    @Test
    fun legacyForgetReachesMovedCopy() {
        val h = harness()
        h.legacyFact("I keep zq4 bees")
        h.legacyFact("I live in Duluth")
        h.kernel.migrateLegacyFacts()
        val legacyId = (h.db.rows("SELECT id FROM facts WHERE text = ?", "I keep zq4 bees").single()[0] as Number).toLong()
        h.db.exec("DELETE FROM facts WHERE id = ?", legacyId)
        h.kernel.forgetLegacy(legacyId)!!.accepted()
        assertEquals(listOf("I live in Duluth"), h.kernel.facts(0L).map { it.text })
        assertTrue(h.kernel.ops().none { it.payloadJson.contains("zq4") })
        assertTrue(!h.db.fileBytes().contains("zq4"))
    }

    @Test
    fun movedCopyForgetReachesLegacyRow() {
        val h = harness()
        h.legacyFact("I keep zq5 bees")
        h.kernel.migrateLegacyFacts()
        h.referee.forget(PlayKind.FACT, h.kernel.facts(0L).single().id).accepted()
        assertEquals(0, h.db.count("facts"))
        h.kernel.migrateLegacyFacts()
        assertTrue("and it does not come back", h.kernel.facts(0L).isEmpty())
    }

    @Test
    fun legacyEditReachesMovedCopy() {
        val h = harness()
        h.legacyFact("I live in Duluth")
        h.kernel.migrateLegacyFacts()
        val legacyId = (h.db.rows("SELECT id FROM facts").single()[0] as Number).toLong()
        h.kernel.editLegacy(legacyId, "I live in Oslo")!!.accepted()
        assertEquals("I live in Oslo", h.kernel.facts(0L).single().text)
        assertEquals(ProfilePolicy.SOURCE_EDITED, h.kernel.facts(0L).single().sourceRef)
        assertNull("a fact that was never moved has no copy", h.kernel.editLegacy(9_999L, "x"))
    }

    // ---- migration -----------------------------------------------------------------------------------------------------

    @Test
    fun taintedRunMarksNothingMigrated() {
        val h = harness()
        h.legacyFact("one")
        h.legacyFact("two")
        val r = ToolGate.turn(tainted = true) { h.kernel.migrateLegacyFacts() }
        assertEquals(0, r.migrated)
        assertEquals("rows that were not moved are not marked", 0, h.db.count("play_migrated"))
        assertEquals(2, h.kernel.migrateLegacyFacts().migrated)
    }

    // ---- recall wall ---------------------------------------------------------------------------------------------------

    @Test
    fun wallCoversActToPersonLinks() {
        val h = harness()
        val medical = h.referee.signedAct("Medical").accepted()
        val dr = h.referee.create(PlayDraft.Person("Dr Quill", "zxqperson surgeon", false), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.link(PlayLink(PlayKind.ACT, medical.entityId, "involves", PlayKind.PERSON, dr.entityId), Rung.SIGNED, Actor.USER).accepted()
        h.referee.create(
            PlayDraft.Rule("chat", "context_wall", """{"act_id":${medical.entityId}}""", "wall", true), Rung.SIGNED, Actor.USER, "you-typed",
        ).accepted()
        val recall = PlayRecall(h.kernel)
        assertTrue(recall.candidates("zxqperson", Locale.ENGLISH).isEmpty())
        assertEquals(1, recall.candidates("zxqperson in my Medical act", Locale.ENGLISH).size)
    }

    // ---- the share handler ---------------------------------------------------------------------------------------------

    @Test
    fun unreadableExtraIsIgnored() {
        val h = harness()
        val bad = object : Intent(ACTION_SEND) {
            override fun getCharSequenceExtra(name: String?): CharSequence = throw IllegalStateException("bad parcelable")
        }.apply { type = "text/plain" }
        assertEquals(CaptureResult.Ignored, PlayShareCapture(h.referee).capture(bad))
        assertTrue(h.kernel.proposals().isEmpty())
    }

    // ---- rework 2: forget after delete, undo caps, the tray ---------------------------------------------------------------

    @Test
    fun forgetStillScrubsAfterDeleteAndUndoCreate() {
        val h = harness()
        val deleted = h.referee.signedFact("deleted zq9 words").entityId
        h.referee.delete(PlayKind.FACT, deleted, 1L, Rung.SIGNED, Actor.USER).accepted()
        val made = h.referee.signedFact("undone zq8 words")
        h.referee.undo(made.opId).accepted()
        for (id in listOf(deleted, made.entityId)) h.referee.forget(PlayKind.FACT, id).accepted()
        val log = h.db.rows("SELECT payload_json FROM ${PlayTables.OPS}").joinToString { it[0] as String }
        assertTrue(log, !log.contains("zq9") && !log.contains("zq8"))
        assertTrue(h.referee.forget(PlayKind.FACT, 9999L).rejection() is Rejection.NotFound)
    }

    @Test
    fun undoOfAMoveCannotPushStoryPastTheCap() {
        val h = harness()
        val act = h.referee.create(PlayDraft.Act("Move"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        val first = h.referee.signedFact("first")
        val moved = h.referee.update(PlayKind.FACT, first.entityId, 1L, PlayDraft.Fact(act.entityId, "first"), Rung.SIGNED, Actor.USER).accepted()
        repeat(PlayReferee.MAX_STORY_FACTS) { h.referee.signedFact("story $it") }
        assertTrue(h.referee.undo(moved.opId).rejection() is Rejection.TooMany)
        assertEquals(PlayReferee.MAX_STORY_FACTS, h.kernel.facts(0L).size)
    }

    @Test
    fun forgetAlsoDropsAPendingSuggestionWithTheSameWords() {
        val h = harness()
        val kept = h.referee.signedFact("zq7 shared words").entityId
        h.referee.propose(PlayDraft.Fact(0L, "zq7 shared words"), "t", "share")
        h.referee.forget(PlayKind.FACT, kept).accepted()
        assertTrue(h.kernel.proposals().isEmpty())
    }

    @Test
    fun fullTrayIsReportedNotSilentlyIgnored() {
        val h = harness()
        val capture = PlayShareCapture(h.referee)
        fun send(text: String) = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
        repeat(PlayReferee.MAX_PROPOSALS) { assertTrue(capture.capture(send("junk $it")) is CaptureResult.Captured) }
        assertEquals(CaptureResult.TrayFull, capture.capture(send("a real share")))
    }

    @Test
    fun longShareIsNotCutInsideASurrogatePair() {
        val h = harness()
        val text = "x".repeat(PlayReferee.FACT_MAX - 1) + "\uD83D\uDE00 tail"
        val r = PlayShareCapture(h.referee).capture(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) })
        assertTrue(r is CaptureResult.Captured)
        val words = h.kernel.proposals().single().payloadJson
        assertTrue(words, !words.contains("\uD83D") || words.contains("\uDE00"))
    }
}
