package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.ProfilePolicy
import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.PlayReferee
import ai.talkingrock.gnomon.play.Rejection
import ai.talkingrock.gnomon.play.Rung
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Spec K1 (S31), DoD-6: the legacy core profile (the `facts` table, up to 40 rows) moves into Your Story in one transaction, once,
 * keeping the old table, mapping each source to a trust rung, and the 40-fact cap now lives on the referee.
 */
class PlayMigrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun harness() = PlayHarness(tmp.newFolder())

    private fun legacy(h: PlayHarness, n: Int) = (1..n).map { "legacy fact number $it" }.also { texts ->
        texts.forEachIndexed { i, t -> h.legacyFact(t, source = if (i % 3 == 0) "chat:${100 + i}" else "you-typed") }
    }

    @Test
    fun fortyFactsMigrateIntoYourStory() {
        val h = harness()
        val texts = legacy(h, 40)
        val result = h.kernel.migrateLegacyFacts()
        assertEquals(40, result.migrated)
        val facts = h.kernel.facts(0L)
        assertEquals(texts.toSet(), facts.map { it.text }.toSet())
        assertTrue("every migrated fact sits under Your Story", facts.all { it.actId == 0L })
        val logged = h.kernel.ops().filter { it.kind == PlayKind.FACT && it.opType == "create" }
        assertEquals("each migrated fact is logged as an op", 40, logged.size)
    }

    @Test
    fun migrationIsIdempotent() {
        val h = harness()
        legacy(h, 12)
        assertEquals(12, h.kernel.migrateLegacyFacts().migrated)
        val facts = h.kernel.facts(0L)
        val ops = h.kernel.ops()
        val statementsBefore = h.db.statements.size
        assertEquals(0, h.kernel.migrateLegacyFacts().migrated)
        assertEquals(0, h.reopen().migrateLegacyFacts().migrated)
        assertEquals(facts, h.kernel.facts(0L))
        assertEquals(ops, h.kernel.ops())
        assertTrue("a finished migration writes nothing", h.db.statements.drop(statementsBefore).none { it.trimStart().startsWith("INSERT", true) || it.trimStart().startsWith("UPDATE", true) })
    }

    @Test
    fun failureRollsBackWholeTransaction() {
        val h = harness()
        val texts = legacy(h, 40)
        val opsBefore = h.kernel.ops()
        var inserts = 0
        h.db.failWhen = { sql -> sql.trimStart().startsWith("INSERT", ignoreCase = true) && ++inserts == 30 }
        val failed = runCatching { h.kernel.migrateLegacyFacts() }
        assertTrue("the failure reaches the caller", failed.isFailure)
        assertTrue("some of the copying had happened before the failure", inserts >= 30)
        h.db.failWhen = null

        assertTrue("nothing of the half-done copy is left", h.kernel.facts(0L).isEmpty())
        assertEquals(opsBefore, h.kernel.ops())
        assertEquals(40, h.db.count("facts"))

        // The next run starts from scratch and completes.
        assertEquals(40, h.kernel.migrateLegacyFacts().migrated)
        assertEquals(texts.toSet(), h.kernel.facts(0L).map { it.text }.toSet())
    }

    @Test
    fun legacyFactsTableRetained() {
        val h = harness()
        val texts = legacy(h, 8)
        h.kernel.migrateLegacyFacts()
        val rows = h.db.rows("SELECT text, source, confidence FROM facts ORDER BY id")
        assertEquals(texts, rows.map { it[0] })
        assertEquals(8, h.db.count("facts"))
        assertTrue(h.db.rows("SELECT name FROM sqlite_master WHERE name = 'facts'").isNotEmpty())
    }

    @Test
    fun noTruncationBetween141And160Chars() {
        val h = harness()
        // The old cap was 140; rows written by an older build or by hand can be longer. None may be cut on the way in.
        val texts = (141..160).map { n -> ("w$n ").repeat(n).take(n).trimEnd().padEnd(n, 'x') }
        assertTrue(texts.all { it.length in 141..160 })
        texts.forEach { h.legacyFact(it) }
        assertEquals(texts.size, h.kernel.migrateLegacyFacts().migrated)
        val stored = h.kernel.facts(0L).map { it.text }
        assertEquals(texts.toSet(), stored.toSet())
        assertEquals(texts.map { it.length }.toSet(), stored.map { it.length }.toSet())
    }

    @Test
    fun sourceMapsToTrustRung() {
        val h = harness()
        h.legacyFact("said in a chat", source = "chat:42")
        h.legacyFact("typed by the owner", source = "you-typed")
        h.legacyFact("edited by the owner", source = "edited")
        h.kernel.migrateLegacyFacts()
        val byText = h.kernel.facts(0L).associateBy { it.text }
        assertEquals(Rung.OBSERVED, byText.getValue("said in a chat").trust)
        assertEquals(Rung.SIGNED, byText.getValue("typed by the owner").trust)
        assertEquals(Rung.SIGNED, byText.getValue("edited by the owner").trust)
        assertEquals("the original source is kept as the provenance", "chat:42", byText.getValue("said in a chat").sourceRef)
        assertEquals("edited", byText.getValue("edited by the owner").sourceRef)
    }

    @Test
    fun capRehomedOnReferee() {
        assertEquals(ProfilePolicy.MAX_FACTS, PlayReferee.MAX_STORY_FACTS)
        assertEquals(40, PlayReferee.MAX_STORY_FACTS)
        val h = harness()
        repeat(40) { h.referee.signedFact("story fact $it") }
        val forty = h.referee.create(PlayDraft.Fact(0L, "one too many"), Rung.SIGNED, Actor.USER, "you-typed")
        assertTrue(forty.toString(), forty.rejection() is Rejection.TooMany)
        assertEquals(40, h.kernel.facts(0L).size)
        // A proposal cannot sneak past the cap by being kept.
        val p = h.referee.propose(PlayDraft.Fact(0L, "kept past the cap"), "test", "share") as Outcome.Proposed
        assertTrue(h.referee.keep(p.proposalId).rejection() is Rejection.TooMany)
        assertEquals("the proposal waits for the owner", 1, h.kernel.proposals().size)
        // Forgetting one makes room again.
        h.referee.forget(PlayKind.FACT, h.kernel.facts(0L).first().id).accepted()
        h.referee.keep(p.proposalId).accepted()
        assertEquals(40, h.kernel.facts(0L).size)
    }
}
