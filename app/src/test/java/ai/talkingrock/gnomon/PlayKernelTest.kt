package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.ActStatus
import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.FactKind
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

/** Spec K1 (S31), DoD-1: the schema, Your Story as Act 0, five entity types and typed links round-trip. */
class PlayKernelTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun harness() = PlayHarness(tmp.newFolder())

    @Test
    fun yourStorySeededAsActZero() {
        val h = harness()
        val root = h.kernel.acts().single { it.id == 0L }
        assertEquals("Your Story", root.title)
        assertEquals(ActStatus.ACTIVE, root.status)
        // Opening the kernel again (a restart) does not seed a second root.
        val again = h.reopen()
        assertEquals(1, again.acts().count { it.id == 0L })
        assertEquals(1, again.acts().size)
    }

    @Test
    fun yourStoryCannotBeArchived() {
        val h = harness()
        // The database refuses it on its own (a trigger), not only the referee.
        assertSqlRefuses("archive Act 0 by raw SQL") { h.db.exec("UPDATE ${PlayTables.ACTS} SET status = 'archived' WHERE id = 0") }
        assertEquals(ActStatus.ACTIVE, h.kernel.acts().single { it.id == 0L }.status)
        // And the referee says so with a typed rejection.
        val basis = h.kernel.acts().single { it.id == 0L }.version
        val out = h.referee.archive(0L, basis, Rung.SIGNED, Actor.USER)
        assertTrue(out.toString(), out.rejection() is Rejection.ProtectedRoot)
        assertEquals(ActStatus.ACTIVE, h.kernel.acts().single { it.id == 0L }.status)
    }

    @Test
    fun yourStoryCannotBeDeleted() {
        val h = harness()
        assertSqlRefuses("delete Act 0 by raw SQL") { h.db.exec("DELETE FROM ${PlayTables.ACTS} WHERE id = 0") }
        assertEquals(1, h.kernel.acts().count { it.id == 0L })
        val basis = h.kernel.acts().single { it.id == 0L }.version
        assertTrue(h.referee.delete(PlayKind.ACT, 0L, basis, Rung.SIGNED, Actor.USER).rejection() is Rejection.ProtectedRoot)
        assertTrue(h.referee.forget(PlayKind.ACT, 0L).rejection() is Rejection.ProtectedRoot)
        assertEquals(1, h.kernel.acts().count { it.id == 0L })
    }

    @Test
    fun fiveEntityTypesRoundTrip() {
        val h = harness()
        val act = h.referee.signedAct("Dad's estate", "Settle the house and the accounts").accepted()
        val fact = h.referee.create(PlayDraft.Fact(act.entityId, "The solicitor is called Marsh", FactKind.DECISION), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        val rule = h.referee.create(
            PlayDraft.Rule("ranking", "quiet_window", """{"from":"21:00","to":"07:00"}""", "Quiet after nine"), Rung.SIGNED, Actor.USER, "you-typed",
        ).accepted()
        val person = h.referee.create(PlayDraft.Person("Dave", "Dad's brother", innerCircle = true), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        val scene = h.referee.create(PlayDraft.Scene(act.entityId, "Meet the solicitor", dueAtMs = 1_800_100_000_000L), Rung.SIGNED, Actor.USER, "you-typed").accepted()

        val storedAct = h.kernel.acts().single { it.id == act.entityId }
        assertEquals("Dad's estate", storedAct.title)
        assertEquals("Settle the house and the accounts", storedAct.intent)
        assertEquals(ActStatus.ACTIVE, storedAct.status)
        assertEquals(Rung.SIGNED, storedAct.trust)

        val storedFact = h.kernel.facts(act.entityId).single { it.id == fact.entityId }
        assertEquals("The solicitor is called Marsh", storedFact.text)
        assertEquals(FactKind.DECISION, storedFact.kind)
        assertEquals("you-typed", storedFact.sourceRef)

        val storedRule = h.kernel.rules().single { it.id == rule.entityId }
        assertEquals("quiet_window", storedRule.predicateKind)
        assertEquals("""{"from":"21:00","to":"07:00"}""", storedRule.paramsJson)
        assertEquals("Quiet after nine", storedRule.label)
        assertTrue(storedRule.enabled)

        val storedPerson = h.kernel.people().single { it.id == person.entityId }
        assertEquals("Dave", storedPerson.displayLabel)
        assertTrue(storedPerson.innerCircle)
        assertEquals("Dad's brother", storedPerson.note)

        val storedScene = h.kernel.scenes().single { it.id == scene.entityId }
        assertEquals(act.entityId, storedScene.actId)
        assertEquals("Meet the solicitor", storedScene.title)
        assertEquals(1_800_100_000_000L, storedScene.dueAtMs)

        // Everything is in the database file, not in the object: a kernel opened afterwards reads the same rows.
        val after = h.reopen()
        assertEquals(storedAct, after.acts().single { it.id == act.entityId })
        assertEquals(storedFact, after.facts(act.entityId).single())
        assertEquals(storedRule, after.rules().single())
        assertEquals(storedPerson, after.people().single())
        assertEquals(storedScene, after.scenes().single())
    }

    @Test
    fun typedLinksRoundTrip() {
        val h = harness()
        val act = h.referee.signedAct("Work").accepted()
        val person = h.referee.create(PlayDraft.Person("Sarah"), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        val scene = h.referee.create(PlayDraft.Scene(act.entityId, "Review with Sarah"), Rung.SIGNED, Actor.USER, "you-typed").accepted()

        val personInAct = PlayLink(PlayKind.PERSON, person.entityId, "involved_in", PlayKind.ACT, act.entityId)
        val sceneWithPerson = PlayLink(PlayKind.SCENE, scene.entityId, "waiting_on", PlayKind.PERSON, person.entityId)
        h.referee.link(personInAct, Rung.SIGNED, Actor.USER).accepted()
        h.referee.link(sceneWithPerson, Rung.SIGNED, Actor.USER).accepted()
        assertEquals(setOf(personInAct, sceneWithPerson), h.kernel.links().toSet())
        assertEquals(setOf(personInAct, sceneWithPerson), h.reopen().links().toSet())

        // A link to something that does not exist is refused with a typed rejection, and nothing is stored.
        val dangling = PlayLink(PlayKind.PERSON, person.entityId, "involved_in", PlayKind.ACT, 9_999L)
        assertTrue(h.referee.link(dangling, Rung.SIGNED, Actor.USER).rejection() is Rejection.NotFound)
        assertEquals(2, h.kernel.links().size)

        h.referee.unlink(personInAct, Rung.SIGNED, Actor.USER).accepted()
        assertEquals(listOf(sceneWithPerson), h.kernel.links())
    }

    @Test
    fun theKernelIsAnAdditionToTheExistingMemoryFile() {
        // The Play lives in the same database as the chat memory and the legacy facts: nothing of the chat tables is touched.
        val h = harness()
        h.legacyFact("I live in Duluth")
        h.reopen()
        assertEquals(1, h.db.count("facts"))
        val names = h.db.rows("SELECT name FROM sqlite_master WHERE type = 'table'").map { it[0] as String }
        for (t in PlayTables.ENTITIES + listOf(PlayTables.LINKS, PlayTables.PROPOSALS, PlayTables.OPS)) assertTrue("missing table $t", t in names)
    }
}
