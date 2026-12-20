package ai.talkingrock.gnomon.play

import ai.talkingrock.gnomon.memory.ProfilePolicy
import ai.talkingrock.gnomon.play.PlaySchema.ACTS
import ai.talkingrock.gnomon.play.PlaySchema.FACTS
import ai.talkingrock.gnomon.play.PlaySchema.FTS
import ai.talkingrock.gnomon.play.PlaySchema.LINKS
import ai.talkingrock.gnomon.play.PlaySchema.MIGRATED
import ai.talkingrock.gnomon.play.PlaySchema.OPS
import ai.talkingrock.gnomon.play.PlaySchema.PEOPLE
import ai.talkingrock.gnomon.play.PlaySchema.PROPOSALS
import ai.talkingrock.gnomon.play.PlaySchema.RULES
import ai.talkingrock.gnomon.play.PlaySchema.SCENES

/**
 * The Play (spec K1 / S31): what Gnomon knows about its owner as atomic cards, in the memory's own encrypted database. Five
 * entity types (Act, Fact, Rule, Person, Scene), typed links between them, a tray of proposals and an append-only log of ops.
 * This class reads; every change goes through [referee], the single way in. [words] prepares a card's words for the full-text
 * index (the phone passes its word segmenter) and [clock] is the time source.
 */
class PlayKernel(internal val db: PlayDb, internal val words: (String) -> String = { it }, internal val clock: () -> Long) {
    init {
        PlaySchema.ensure(db, clock())
    }

    val referee: PlayReferee = PlayReferee(this)

    /** Called inside a forget's transaction, before anything is deleted: the memory counts it as a forget (see MemoryPort.generation). */
    var onForgetStart: () -> Unit = {}

    /** Called after a forget has compacted the file, with the ids of the chat answers it deleted because they quoted the forgotten words. */
    var onAnswersForgotten: (List<Long>) -> Unit = {}

    internal fun beforeForget() = onForgetStart()

    internal fun afterAnswersScrubbed(ids: List<Long>) = onAnswersForgotten(ids)

    internal fun now(): Long = clock()

    private fun long(v: Any?): Long = (v as Number).toLong()
    private fun text(v: Any?): String = v as String

    fun acts(): List<PlayAct> =
        db.rows("SELECT id, title, intent, status, trust_rung, version FROM $ACTS ORDER BY id").map {
            PlayAct(long(it[0]), text(it[1]), text(it[2]), ActStatus.of(text(it[3])), Rung.of(text(it[4])), long(it[5]))
        }

    /** The facts of act [actId], or of every act when it is null, oldest first. */
    fun facts(actId: Long? = null): List<PlayFact> {
        val sql = "SELECT id, act_id, text, kind, trust_rung, source_ref, version FROM $FACTS" + (if (actId != null) " WHERE act_id = ?" else "") + " ORDER BY id"
        val rows = if (actId != null) db.rows(sql, actId) else db.rows(sql)
        return rows.map { PlayFact(long(it[0]), long(it[1]), text(it[2]), FactKind.of(text(it[3])), Rung.of(text(it[4])), text(it[5]), long(it[6])) }
    }

    fun rules(): List<PlayRule> =
        db.rows("SELECT id, scope, predicate_kind, params_json, label, enabled, trust_rung, version FROM $RULES ORDER BY id").map {
            PlayRule(long(it[0]), text(it[1]), text(it[2]), text(it[3]), text(it[4]), long(it[5]) != 0L, Rung.of(text(it[6])), long(it[7]))
        }

    fun people(): List<PlayPerson> =
        db.rows("SELECT id, display_label, note, inner_circle, trust_rung, version FROM $PEOPLE ORDER BY id").map {
            PlayPerson(long(it[0]), text(it[1]), text(it[2]), long(it[3]) != 0L, Rung.of(text(it[4])), long(it[5]))
        }

    fun scenes(): List<PlayScene> =
        db.rows("SELECT id, act_id, title, due_at_ms, trust_rung, version FROM $SCENES ORDER BY id").map {
            PlayScene(long(it[0]), long(it[1]), text(it[2]), it[3]?.let(::long), Rung.of(text(it[4])), long(it[5]))
        }

    fun links(): List<PlayLink> =
        db.rows("SELECT from_kind, from_id, rel, to_kind, to_id FROM $LINKS ORDER BY rowid").map {
            PlayLink(PlayKind.of(text(it[0])), long(it[1]), text(it[2]), PlayKind.of(text(it[3])), long(it[4]))
        }

    fun proposals(): List<Proposal> =
        db.rows("SELECT id, kind, payload_json, trust_rung, source_ref, why, created_ms FROM $PROPOSALS ORDER BY id").map {
            Proposal(long(it[0]), PlayKind.of(text(it[1])), text(it[2]), Rung.of(text(it[3])), text(it[4]), text(it[5]), long(it[6]))
        }

    fun pendingCount(): Int = long(db.rows("SELECT COUNT(*) FROM $PROPOSALS").single()[0]).toInt()

    fun ops(): List<PlayOpRow> =
        db.rows("SELECT op_id, op_type, entity_kind, entity_id, basis_version, trust_rung, actor, source_ref, payload_json, when_ms FROM $OPS ORDER BY op_id").map {
            PlayOpRow(
                long(it[0]), text(it[1]), PlayKind.of(text(it[2])), long(it[3]), it[4]?.let(::long), Rung.of(text(it[5])), Actor.of(text(it[6])),
                text(it[7]), text(it[8]), long(it[9]),
            )
        }

    /** The cards whose words match [matchExpr] (a full-text query built by toMatchExpression), best first. */
    fun search(matchExpr: String, limit: Int): List<PlayHit> =
        db.rows("SELECT kind, eid FROM $FTS WHERE $FTS MATCH ? ORDER BY bm25($FTS) LIMIT ?", matchExpr, limit).mapNotNull { card(PlayKind.of(text(it[0])), long(it[1])) }

    /** One card as a hit, or null when it is gone. Only facts, people and scenes are searchable cards. */
    internal fun card(kind: PlayKind, id: Long): PlayHit? = when (kind) {
        PlayKind.FACT -> db.rows("SELECT text, act_id, updated_ms FROM $FACTS WHERE id = ?", id).firstOrNull()?.let { PlayHit(kind, id, text(it[0]), long(it[1]), long(it[2])) }
        PlayKind.PERSON -> db.rows("SELECT display_label, note, updated_ms FROM $PEOPLE WHERE id = ?", id).firstOrNull()
            ?.let { PlayHit(kind, id, if (text(it[1]).isEmpty()) text(it[0]) else text(it[0]) + ": " + text(it[1]), null, long(it[2])) }
        PlayKind.SCENE -> db.rows("SELECT title, act_id, updated_ms FROM $SCENES WHERE id = ?", id).firstOrNull()?.let { PlayHit(kind, id, text(it[0]), long(it[1]), long(it[2])) }
        else -> null
    }

    internal fun index(kind: PlayKind, id: Long, text: String) {
        unindex(kind, id)
        db.exec("INSERT INTO $FTS(kind, eid, words) VALUES (?, ?, ?)", kind.db, id, words(text))
    }

    internal fun unindex(kind: PlayKind, id: Long) {
        db.exec("DELETE FROM $FTS WHERE kind = ? AND eid = ?", kind.db, id)
    }

    /**
     * Copies the legacy core profile (the `facts` table) into Your Story, once per row and in one transaction: either every
     * pending row moves or none does. The old table is kept. A source of chat:<id> becomes an OBSERVED fact, one the owner typed
     * or edited becomes SIGNED, and the original source stays as the card's provenance. A second run finds nothing to move
     * and writes nothing.
     */
    fun migrateLegacyFacts(): MigrationResult {
        if (db.rows("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'facts'").isEmpty()) return MigrationResult(0)
        val pending = db.rows("SELECT id, text, source, created_ms FROM facts WHERE id NOT IN (SELECT legacy_id FROM $MIGRATED) ORDER BY id")
        if (pending.isEmpty()) return MigrationResult(0)
        return db.inTransaction {
            var moved = 0
            for (row in pending) {
                val legacyId = long(row[0])
                val source = text(row[2])
                val observed = source.startsWith("chat:")
                val outcome = referee.createMigrated(
                    PlayDraft.Fact(0L, fit(text(row[1]))), if (observed) Rung.OBSERVED else Rung.SIGNED, if (observed) Actor.DEVICE else Actor.USER,
                    source, long(row[3]),
                )
                when {
                    outcome is Outcome.Accepted -> {
                        moved++
                        db.exec("INSERT INTO $MIGRATED(legacy_id, fact_id) VALUES (?, ?)", legacyId, outcome.entityId)
                    }
                    // A row that can never be a card (blank) is marked, with no card, so it is not retried on every run.
                    outcome is Outcome.Rejected && outcome.rejection == Rejection.Empty ->
                        db.exec("INSERT INTO $MIGRATED(legacy_id, fact_id) VALUES (?, NULL)", legacyId)
                    // Anything else (the cap is full, a tainted turn) leaves this row and the rest waiting, unmarked: nothing is
                    // skipped without being moved, and the legacy table stays.
                    else -> break
                }
            }
            MigrationResult(moved)
        }
    }

    /** The Play card a legacy fact was moved to, or null when it was not moved (or was blank). */
    fun cardOfLegacy(legacyId: Long): Long? =
        db.rows("SELECT fact_id FROM $MIGRATED WHERE legacy_id = ?", legacyId).firstOrNull()?.get(0)?.let(::long)

    /** The owner forgot legacy fact [legacyId] in the old list: its moved copy is forgotten too, with everything that comes with a forget. */
    fun forgetLegacy(legacyId: Long): Outcome? = cardOfLegacy(legacyId)?.let { referee.forget(PlayKind.FACT, it) }

    /** The owner edited legacy fact [legacyId] in the old list: its moved copy reads the same. */
    fun editLegacy(legacyId: Long, text: String): Outcome? = cardOfLegacy(legacyId)?.let { card ->
        val row = facts(0L).firstOrNull { it.id == card } ?: return null
        referee.update(PlayKind.FACT, card, row.version, PlayDraft.Fact(0L, text), Rung.SIGNED, Actor.USER, ProfilePolicy.SOURCE_EDITED)
    }

    /** [s] cut at a word to the fact limit; rows older builds wrote are at most 140, so this only guards a hand-edited file. */
    private fun fit(s: String): String {
        val t = s.trim().replace(Regex("\\s+"), " ")
        if (t.length <= PlayReferee.FACT_MAX) return t
        val head = t.substring(0, PlayReferee.FACT_MAX)
        val space = head.lastIndexOf(' ')
        return if (space > PlayReferee.FACT_MAX / 2) head.substring(0, space) else head
    }
}
