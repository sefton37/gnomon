package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.PlayLink
import ai.talkingrock.gnomon.play.Rejection
import ai.talkingrock.gnomon.play.Rung
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Spec K1 (S31), DoD-3: the ops log is append-only; only the scrub path may rewrite it, and it may only redact. */
class PlayOpsLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun harness() = PlayHarness(tmp.newFolder())

    @Test
    fun everyAcceptedOpAppendsOneRow() {
        val h = harness()
        fun grew(by: Int, what: String, block: () -> Unit) {
            val before = h.kernel.ops().size
            block()
            assertEquals("$what appends exactly one op row", before + by, h.kernel.ops().size)
        }
        var act = 0L
        var fact = 0L
        var person = 0L
        grew(1, "create act") { act = h.referee.signedAct("Work").entityId }
        grew(1, "create fact") { fact = h.referee.signedFact("I start at nine", act).entityId }
        grew(1, "update fact") {
            h.referee.update(PlayKind.FACT, fact, 1L, PlayDraft.Fact(act, "I start at eight"), Rung.SIGNED, Actor.USER).accepted()
        }
        grew(1, "create person") { person = h.referee.create(PlayDraft.Person("Sarah"), Rung.SIGNED, Actor.USER, "you-typed").accepted().entityId }
        val link = PlayLink(PlayKind.PERSON, person, "involved_in", PlayKind.ACT, act)
        grew(1, "link") { h.referee.link(link, Rung.SIGNED, Actor.USER).accepted() }
        grew(1, "unlink") { h.referee.unlink(link, Rung.SIGNED, Actor.USER).accepted() }
        val proposed = h.referee.propose(PlayDraft.Fact(0L, "kept words"), "test", "share") as Outcome.Proposed
        grew(1, "keep a proposal") { h.referee.keep(proposed.proposalId).accepted() }
        grew(1, "archive act") { h.referee.archive(act, 1L, Rung.SIGNED, Actor.USER).accepted() }
        grew(1, "delete person") { h.referee.delete(PlayKind.PERSON, person, 1L, Rung.SIGNED, Actor.USER).accepted() }

        // The row says what happened.
        val made = h.kernel.ops().first { it.opType == "create" && it.kind == PlayKind.FACT && it.entityId == fact }
        assertEquals(Rung.SIGNED, made.trust)
        assertEquals(Actor.USER, made.actor)
        assertEquals("you-typed", made.sourceRef)
        assertTrue("the payload carries the words, so undo and provenance have something to read", made.payloadJson.contains("I start at nine"))
        val updated = h.kernel.ops().first { it.opType == "update" && it.entityId == fact }
        assertEquals(1L, updated.basisVersion)
        // Ids go up with every op and are never reused.
        val ids = h.kernel.ops().map { it.opId }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun updateOnOpsRejectedByTrigger() {
        val h = harness()
        h.referee.signedFact("I take the 8:15 train")
        val before = h.kernel.ops()
        val id = before.last().opId
        assertSqlRefuses("rewrite a payload") { h.db.exec("UPDATE ${PlayTables.OPS} SET payload_json = '{\"x\":1}' WHERE op_id = ?", id) }
        assertSqlRefuses("rewrite the actor") { h.db.exec("UPDATE ${PlayTables.OPS} SET actor = 'device' WHERE op_id = ?", id) }
        assertSqlRefuses("rewrite the trust rung") { h.db.exec("UPDATE ${PlayTables.OPS} SET trust_rung = 'policy' WHERE op_id = ?", id) }
        assertSqlRefuses("rewrite every row") { h.db.exec("UPDATE ${PlayTables.OPS} SET entity_id = entity_id + 1") }
        assertEquals(before, h.kernel.ops())
    }

    @Test
    fun deleteOnOpsRejectedByTrigger() {
        val h = harness()
        h.referee.signedFact("I take the 8:15 train")
        h.referee.signedFact("I work from home on Fridays")
        val before = h.kernel.ops()
        assertSqlRefuses("delete one op") { h.db.exec("DELETE FROM ${PlayTables.OPS} WHERE op_id = ?", before.first().opId) }
        assertSqlRefuses("delete every op") { h.db.exec("DELETE FROM ${PlayTables.OPS}") }
        assertEquals(before, h.kernel.ops())
    }

    @Test
    fun scrubPathIsTheOnlyAllowedUpdate() {
        val h = harness()
        val keep = h.referee.signedFact("I keep bees")
        val gone = h.referee.signedFact("My locker code is zxqsecret")
        val untouched = h.kernel.ops().filter { it.entityId == keep.entityId }

        // The forget path rewrites the payloads of the forgotten entity's ops, and only that.
        h.referee.forget(PlayKind.FACT, gone.entityId).accepted()
        val scrubbed = h.kernel.ops().filter { it.kind == PlayKind.FACT && it.entityId == gone.entityId }
        assertTrue(scrubbed.isNotEmpty())
        assertTrue(scrubbed.all { it.payloadJson == """{"redacted":true}""" })
        assertTrue(scrubbed.any { it.opType == "create" })
        assertEquals(untouched, h.kernel.ops().filter { it.entityId == keep.entityId })
        // Only the payload was rewritten: the op's kind, entity, type, trust and actor stay as they were.
        assertEquals(Actor.USER, scrubbed.first { it.opType == "create" }.actor)

        // The scrub path does not leave the log open: everything else is still refused afterwards.
        assertSqlRefuses("rewrite a payload after a scrub") {
            h.db.exec("UPDATE ${PlayTables.OPS} SET payload_json = '{\"x\":1}' WHERE entity_id = ?", keep.entityId)
        }
        assertSqlRefuses("rewrite a scrubbed op's actor") {
            h.db.exec("UPDATE ${PlayTables.OPS} SET actor = 'device' WHERE entity_id = ?", gone.entityId)
        }
        assertSqlRefuses("delete after a scrub") { h.db.exec("DELETE FROM ${PlayTables.OPS}") }
    }

    @Test
    fun rejectedOpAppendsNothing() {
        val h = harness()
        val made = h.referee.signedFact("one")
        h.referee.update(PlayKind.FACT, made.entityId, 1L, PlayDraft.Fact(0L, "two"), Rung.SIGNED, Actor.USER).accepted()
        val before = h.kernel.ops()
        // stale basis
        assertTrue(h.referee.update(PlayKind.FACT, made.entityId, 1L, PlayDraft.Fact(0L, "three"), Rung.SIGNED, Actor.USER).rejection() is Rejection.StaleBasis)
        // claim rung
        assertTrue(h.referee.create(PlayDraft.Fact(0L, "claimed"), Rung.CLAIM, Actor.MODEL_PROPOSAL, "model").rejection() is Rejection.ClaimOnlyProposes)
        // protected root
        assertTrue(h.referee.archive(0L, 1L, Rung.SIGNED, Actor.USER).rejection() is Rejection.ProtectedRoot)
        // too long
        assertTrue(h.referee.create(PlayDraft.Fact(0L, "x".repeat(161)), Rung.SIGNED, Actor.USER, "you-typed").rejection() is Rejection.TooLong)
        // unknown entity
        assertTrue(h.referee.update(PlayKind.FACT, 9_999L, 1L, PlayDraft.Fact(0L, "ghost"), Rung.SIGNED, Actor.USER).rejection() is Rejection.NotFound)
        // tainted turn
        ToolGate.turn(tainted = true) {
            assertTrue(h.referee.create(PlayDraft.Fact(0L, "tainted"), Rung.SIGNED, Actor.USER, "you-typed").rejection() is Rejection.Tainted)
        }
        assertEquals(before, h.kernel.ops())
        assertEquals(listOf("two"), h.kernel.facts(0L).map { it.text })
    }
}
