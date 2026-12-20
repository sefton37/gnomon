package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.Rejection
import ai.talkingrock.gnomon.play.Rung
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Spec K1 (S31), DoD-2: the referee is the one way in. Compare-and-set by version, the trust ladder, claims only in proposals. */
class PlayRefereeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun harness() = PlayHarness(tmp.newFolder())

    @Test
    fun staleBasisVersionRejectedWithCurrentVersion() {
        val h = harness()
        val made = h.referee.signedFact("I take my coffee black")
        assertEquals(1L, made.version)
        val first = h.referee.update(PlayKind.FACT, made.entityId, 1L, PlayDraft.Fact(0L, "I take my coffee with oat milk"), Rung.SIGNED, Actor.USER).accepted()
        assertEquals(2L, first.version)
        // A second writer still holding version 1 is turned away and told what the version is now.
        val stale = h.referee.update(PlayKind.FACT, made.entityId, 1L, PlayDraft.Fact(0L, "stale write"), Rung.SIGNED, Actor.USER)
        val rejection = stale.rejection()
        assertTrue(rejection.toString(), rejection is Rejection.StaleBasis)
        assertEquals(2L, (rejection as Rejection.StaleBasis).currentVersion)
        assertEquals("I take my coffee with oat milk", h.kernel.facts(0L).single().text)
        assertEquals(2L, h.kernel.facts(0L).single().version)
    }

    @Test
    fun trustLadderOrdering() {
        // signed > policy > observed > claim
        assertTrue(Rung.SIGNED > Rung.POLICY)
        assertTrue(Rung.POLICY > Rung.OBSERVED)
        assertTrue(Rung.OBSERVED > Rung.CLAIM)
        assertEquals(listOf(Rung.SIGNED, Rung.POLICY, Rung.OBSERVED, Rung.CLAIM), Rung.values().sortedDescending())

        // The ladder bites: a write from a lower rung cannot overwrite what a higher rung put there.
        val h = harness()
        val made = h.referee.signedFact("My dentist is Dr Okafor")
        val low = h.referee.update(PlayKind.FACT, made.entityId, made.version, PlayDraft.Fact(0L, "My dentist is Dr Smith"), Rung.OBSERVED, Actor.DEVICE)
        assertTrue(low.toString(), low.rejection() is Rejection.LowerTrust)
        assertEquals("My dentist is Dr Okafor", h.kernel.facts(0L).single().text)
        // The same rung may write again, and a higher rung may overwrite a lower one.
        val same = h.referee.update(PlayKind.FACT, made.entityId, made.version, PlayDraft.Fact(0L, "My dentist is Dr Okafor (Elm St)"), Rung.SIGNED, Actor.USER).accepted()
        val observed = h.referee.create(PlayDraft.Fact(0L, "Sarah writes to me most days"), Rung.OBSERVED, Actor.DEVICE, "device").accepted()
        val up = h.referee.update(PlayKind.FACT, observed.entityId, observed.version, PlayDraft.Fact(0L, "Sarah is my sister"), Rung.SIGNED, Actor.USER).accepted()
        assertEquals(Rung.SIGNED, h.kernel.facts(0L).single { it.id == observed.entityId }.trust)
        assertEquals(2L, up.version)
        assertEquals(2L, same.version)
    }

    @Test
    fun claimWritesOnlyToProposals() {
        val h = harness()
        val opsBefore = h.kernel.ops().size
        // A claim cannot create, update or delete anything in an entity table.
        val created = h.referee.create(PlayDraft.Fact(0L, "The model thinks I like jazz"), Rung.CLAIM, Actor.MODEL_PROPOSAL, "model")
        assertTrue(created.toString(), created.rejection() is Rejection.ClaimOnlyProposes)
        val real = h.referee.signedFact("I like folk")
        val updated = h.referee.update(PlayKind.FACT, real.entityId, real.version, PlayDraft.Fact(0L, "I like jazz"), Rung.CLAIM, Actor.MODEL_PROPOSAL, "model")
        assertTrue(updated.toString(), updated.rejection() is Rejection.ClaimOnlyProposes)
        assertEquals(listOf("I like folk"), h.kernel.facts(0L).map { it.text })
        assertEquals("a refused claim appends nothing to the log", opsBefore + 1, h.kernel.ops().size)

        // The one place a claim may land is the proposals tray, with trust_rung = claim.
        val proposed = h.referee.propose(PlayDraft.Fact(0L, "The model thinks I like jazz"), "from a chat", "model")
        assertTrue(proposed.toString(), proposed is Outcome.Proposed)
        val row = h.kernel.proposals().single()
        assertEquals(Rung.CLAIM, row.trust)
        assertEquals("model", row.sourceRef)
        assertEquals(listOf("I like folk"), h.kernel.facts(0L).map { it.text })
    }

    @Test
    fun claimRowInEntityTableViolatesCheck() {
        val h = harness()
        val opsBefore = h.kernel.ops().size
        val act = h.referee.signedAct("Health").accepted()
        h.referee.signedFact("I walk every morning")
        h.referee.create(PlayDraft.Rule("chat", "context_wall", """{"act_id":${act.entityId}}""", "Health stays out"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.create(PlayDraft.Person("Dave"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        h.referee.create(PlayDraft.Scene(act.entityId, "Check-up"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        for (table in PlayTables.ENTITIES) {
            val id = (h.db.rows("SELECT MAX(id) FROM $table").single()[0] as Number).toLong()
            // Control: the same UPDATE to a real rung works, so the failure below is the CHECK and nothing else.
            h.db.exec("UPDATE $table SET trust_rung = 'observed' WHERE id = ?", id)
            assertSqlRefuses("trust_rung = 'claim' in $table") { h.db.exec("UPDATE $table SET trust_rung = 'claim' WHERE id = ?", id) }
            assertEquals("observed", h.db.rows("SELECT trust_rung FROM $table WHERE id = ?", id).single()[0])
        }
        assertEquals("the CHECK refusals appended nothing to the log", opsBefore + 5, h.kernel.ops().size)
    }

    @Test
    fun entityWritesAreRefusedWhileTheTurnIsTainted() {
        val h = harness()
        val made = h.referee.signedFact("I live in Duluth")
        ToolGate.turn(tainted = true) {
            assertTrue(h.referee.create(PlayDraft.Fact(0L, "planted"), Rung.SIGNED, Actor.USER, "you-typed").rejection() is Rejection.Tainted)
            assertTrue(h.referee.update(PlayKind.FACT, made.entityId, made.version, PlayDraft.Fact(0L, "planted"), Rung.SIGNED, Actor.USER).rejection() is Rejection.Tainted)
            assertTrue(h.referee.forget(PlayKind.FACT, made.entityId).rejection() is Rejection.Tainted)
            // The quarantine tray is the one write a tainted turn may make.
            assertTrue(h.referee.propose(PlayDraft.Fact(0L, "a suggestion"), "shared", "share") is Outcome.Proposed)
        }
        assertEquals(listOf("I live in Duluth"), h.kernel.facts(0L).map { it.text })
    }

    @Test
    fun limitsAreEnforcedByTheReferee() {
        val h = harness()
        assertTrue(h.referee.create(PlayDraft.Act("a".repeat(49)), Rung.SIGNED, Actor.USER, "you-typed").rejection() is Rejection.TooLong)
        h.referee.create(PlayDraft.Act("a".repeat(48)), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        assertTrue(h.referee.create(PlayDraft.Fact(0L, "x".repeat(161)), Rung.SIGNED, Actor.USER, "you-typed").rejection() is Rejection.TooLong)
        h.referee.create(PlayDraft.Fact(0L, "x".repeat(160)), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        assertTrue(h.referee.create(PlayDraft.Person("p", note = "n".repeat(121)), Rung.SIGNED, Actor.USER, "you-typed").rejection() is Rejection.TooLong)
        assertTrue(h.referee.create(PlayDraft.Scene(0L, "s".repeat(81)), Rung.SIGNED, Actor.USER, "you-typed").rejection() is Rejection.TooLong)
    }
}
