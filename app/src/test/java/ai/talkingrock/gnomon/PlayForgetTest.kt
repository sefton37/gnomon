package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.PlayLink
import ai.talkingrock.gnomon.play.Rejection
import ai.talkingrock.gnomon.play.Rung
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Spec K1 (S31), DoD-4: forgetting an entity at unit level. The ops payloads are rewritten to a tombstone, the rows and their
 * links are deleted, the memory's own compact() runs after, undo is refused, and the full-text index no longer finds the words.
 * The same claim on a real SQLCipher file is the instrumented PlayForgetBytesTest (make e2e-store).
 */
class PlayForgetTest {
    @get:Rule val tmp = TemporaryFolder()

    private val secret = "zxqvortex locker code"

    private fun harness() = PlayHarness(tmp.newFolder())

    @Test
    fun forgetRedactsOpPayloads() {
        val h = harness()
        val made = h.referee.signedFact("My $secret is 4471")
        h.referee.update(PlayKind.FACT, made.entityId, 1L, PlayDraft.Fact(0L, "My $secret is 9902"), Rung.SIGNED, Actor.USER).accepted()
        val other = h.referee.signedFact("I keep bees")
        // Positive control: before the forget the words are in the log.
        assertTrue(h.kernel.ops().filter { it.entityId == made.entityId }.all { it.payloadJson.contains("zxqvortex") })

        h.referee.forget(PlayKind.FACT, made.entityId).accepted()

        val mine = h.kernel.ops().filter { it.kind == PlayKind.FACT && it.entityId == made.entityId }
        assertTrue("the op rows stay, as a record that something was here", mine.size >= 2)
        assertTrue(mine.all { it.payloadJson == """{"redacted":true}""" })
        assertEquals("an unrelated entity's payload is not touched", true, h.kernel.ops().single { it.entityId == other.entityId }.payloadJson.contains("I keep bees"))
        assertFalse(h.db.dumpAll().contains("zxqvortex"))
    }

    @Test
    fun forgetRemovesEntityAndLinks() {
        val h = harness()
        val act = h.referee.signedAct("Work").accepted()
        val dave = h.referee.create(PlayDraft.Person("Dave"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        val sarah = h.referee.create(PlayDraft.Person("Sarah"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        val daveInWork = PlayLink(PlayKind.PERSON, dave.entityId, "involved_in", PlayKind.ACT, act.entityId)
        val sarahInWork = PlayLink(PlayKind.PERSON, sarah.entityId, "involved_in", PlayKind.ACT, act.entityId)
        h.referee.link(daveInWork, Rung.SIGNED, Actor.USER).accepted()
        h.referee.link(sarahInWork, Rung.SIGNED, Actor.USER).accepted()

        h.referee.forget(PlayKind.PERSON, dave.entityId).accepted()

        assertEquals(listOf("Sarah"), h.kernel.people().map { it.displayLabel })
        assertEquals("only the forgotten entity's links go", listOf(sarahInWork), h.kernel.links())
        assertEquals(1, h.db.count(PlayTables.LINKS))
        assertTrue(h.referee.forget(PlayKind.PERSON, dave.entityId).rejection() is Rejection.NotFound)
    }

    @Test
    fun forgetRunsCompact() {
        val h = harness()
        val made = h.referee.signedFact("My $secret is 4471")
        assertEquals(0, h.db.compacts)
        val mark = h.db.statements.size
        h.referee.forget(PlayKind.FACT, made.entityId).accepted()
        assertEquals("one compact per forget", 1, h.db.compacts)
        val after = h.db.statements.drop(mark)
        val at = after.indexOf("COMPACT")
        assertTrue("compact ran", at >= 0)
        assertTrue("the delete and the scrub come before it", after.take(at).any { it.contains("DELETE", ignoreCase = true) } && after.take(at).any { it.contains("UPDATE", ignoreCase = true) })
        assertFalse("nothing is written after the compact", after.drop(at + 1).any { it.trimStart().startsWith("INSERT", ignoreCase = true) })
        // A refused forget does not compact.
        val before = h.db.compacts
        h.referee.forget(PlayKind.ACT, 0L)
        assertEquals(before, h.db.compacts)
    }

    @Test
    fun undoRefusedForForgottenOp() {
        val h = harness()
        val made = h.referee.signedFact("My $secret is 4471")
        val created = h.kernel.ops().single { it.entityId == made.entityId }
        h.referee.forget(PlayKind.FACT, made.entityId).accepted()
        assertTrue(h.referee.undo(created.opId).rejection() is Rejection.Forgotten)
        assertTrue(h.kernel.facts(0L).isEmpty())

        // Contrast: an op that was not forgotten can be undone, so the refusal above is the forget and not a missing feature.
        val kept = h.referee.signedFact("I keep bees")
        val keptOp = h.kernel.ops().single { it.entityId == kept.entityId }
        h.referee.undo(keptOp.opId).accepted()
        assertTrue(h.kernel.facts(0L).isEmpty())
    }

    @Test
    fun ftsNoLongerReturnsForgottenText() {
        val h = harness()
        val made = h.referee.signedFact("My $secret is 4471")
        h.referee.signedFact("I keep bees on the roof")
        // Positive control: the index finds the words before the forget.
        assertEquals(listOf(made.entityId), h.kernel.search("\"zxqvortex\"", 8).map { it.id })

        h.referee.forget(PlayKind.FACT, made.entityId).accepted()

        assertTrue(h.kernel.search("\"zxqvortex\"", 8).isEmpty())
        assertTrue(h.kernel.search("\"locker\"", 8).isEmpty())
        assertEquals("other cards are still found", 1, h.kernel.search("\"bees\"", 8).size)
    }

    @Test
    fun forgetLeavesNoBytesInThePlainFile() {
        val h = harness()
        val made = h.referee.signedFact("My $secret is 4471")
        h.referee.update(PlayKind.FACT, made.entityId, 1L, PlayDraft.Fact(0L, "My $secret is 9902"), Rung.SIGNED, Actor.USER).accepted()
        // Positive control: the words are in the file's bytes before the forget.
        assertTrue(h.db.fileBytes().contains("zxqvortex"))
        h.referee.forget(PlayKind.FACT, made.entityId).accepted()
        assertFalse("the file, its -wal and its -journal hold no trace", h.db.fileBytes().contains("zxqvortex"))
    }

    @Test
    fun forgettingAnActTakesItsFactsAndScenesWithIt() {
        val h = harness()
        val act = h.referee.signedAct("Medical").accepted()
        h.referee.signedFact("Knee surgery zxqvortex in March", act.entityId)
        h.referee.create(PlayDraft.Scene(act.entityId, "Pre-op zxqvortex visit"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.signedFact("I keep bees")

        h.referee.forget(PlayKind.ACT, act.entityId).accepted()

        assertEquals(listOf(0L), h.kernel.acts().map { it.id })
        assertEquals(listOf("I keep bees"), h.kernel.facts().map { it.text })
        assertTrue(h.kernel.scenes().isEmpty())
        assertFalse(h.db.dumpAll().contains("zxqvortex"))
        assertFalse(h.db.fileBytes().contains("zxqvortex"))
    }
}
