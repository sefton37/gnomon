package ai.talkingrock.gnomon.play

import ai.talkingrock.gnomon.TextNorm
import ai.talkingrock.gnomon.ToolGate
import ai.talkingrock.gnomon.memory.ProfilePolicy
import ai.talkingrock.gnomon.play.PlaySchema.ACTS
import ai.talkingrock.gnomon.play.PlaySchema.FACTS
import ai.talkingrock.gnomon.play.PlaySchema.LINKS
import ai.talkingrock.gnomon.play.PlaySchema.MIGRATED
import ai.talkingrock.gnomon.play.PlaySchema.OPS
import ai.talkingrock.gnomon.play.PlaySchema.PEOPLE
import ai.talkingrock.gnomon.play.PlaySchema.PROPOSALS
import ai.talkingrock.gnomon.play.PlaySchema.RULES
import ai.talkingrock.gnomon.play.PlaySchema.SCENES
import ai.talkingrock.gnomon.play.PlaySchema.SCRUB
import ai.talkingrock.gnomon.play.PlaySchema.TOMBSTONE

/**
 * The single way into the Play (spec K1 / S31). Every write is checked here, in this order: the taint rule (a turn that read
 * untrusted text may not write), the trust ladder (a CLAIM may only be proposed), the entity, the basis version (compare and
 * set: a stale writer is told the current version), the ladder against what is stored, then the limits. An accepted write
 * changes the card and appends exactly one op to the log in one transaction; a refused one changes and appends nothing.
 * Forget is the one thing that rewrites the log, and only to blank a payload.
 */
class PlayReferee internal constructor(private val kernel: PlayKernel) {
    private val db get() = kernel.db

    private fun reject(r: Rejection) = Outcome.Rejected(r)

    // ---- create -------------------------------------------------------------------------------------------------------

    fun create(draft: PlayDraft, rung: Rung, actor: Actor, sourceRef: String): Outcome =
        createCore(draft, rung, actor, sourceRef, kernel.now())

    /** The migration's create: the same checks, with the card dated as the legacy row was. */
    internal fun createMigrated(draft: PlayDraft, rung: Rung, actor: Actor, sourceRef: String, createdMs: Long): Outcome =
        createCore(draft, rung, actor, sourceRef, createdMs)

    private fun createCore(draft: PlayDraft, rung: Rung, actor: Actor, sourceRef: String, createdMs: Long): Outcome {
        gate(rung)?.let { return reject(it) }
        val clean = clean(draft).let { if (it is Cleaned.Bad) return reject(it.why) else (it as Cleaned.Ok).draft }
        return db.inTransaction {
            admit(clean, null)?.let { return@inTransaction reject(it) }
            val id = insert(clean, rung, sourceRef, createdMs)
            val op = appendOp("create", clean.kind, id, null, rung, actor, sourceRef, payload(clean))
            Outcome.Accepted(id, 1L, op)
        }
    }

    // ---- update, archive, delete ---------------------------------------------------------------------------------------

    fun update(kind: PlayKind, id: Long, basisVersion: Long, draft: PlayDraft, rung: Rung, actor: Actor, sourceRef: String = ""): Outcome {
        gate(rung)?.let { return reject(it) }
        if (draft.kind != kind) return reject(Rejection.BadDraft)
        val clean = clean(draft).let { if (it is Cleaned.Bad) return reject(it.why) else (it as Cleaned.Ok).draft }
        return db.inTransaction {
            val row = load(kind, id) ?: return@inTransaction reject(Rejection.NotFound)
            if (kind == PlayKind.ACT && id == 0L && (clean as PlayDraft.Act).title != PlaySchema.YOUR_STORY) return@inTransaction reject(Rejection.ProtectedRoot)
            guard(row, basisVersion, rung)?.let { return@inTransaction reject(it) }
            admit(clean, id)?.let { return@inTransaction reject(it) }
            val version = row.version + 1
            val ref = sourceRef.ifBlank { row.sourceRef }
            write(clean, id, version, rung, ref)
            if (clean is PlayDraft.Fact) syncLegacyText(id, clean.text, ref)
            val op = appendOp("update", kind, id, basisVersion, rung, actor, ref, payload(clean))
            Outcome.Accepted(id, version, op)
        }
    }

    fun archive(actId: Long, basisVersion: Long, rung: Rung, actor: Actor): Outcome {
        gate(rung)?.let { return reject(it) }
        if (actId == 0L) return reject(Rejection.ProtectedRoot)
        return db.inTransaction {
            val row = load(PlayKind.ACT, actId) ?: return@inTransaction reject(Rejection.NotFound)
            guard(row, basisVersion, rung)?.let { return@inTransaction reject(it) }
            val version = row.version + 1
            val now = kernel.now()
            db.exec("UPDATE $ACTS SET status = 'archived', version = ?, trust_rung = ?, updated_ms = ? WHERE id = ?", version, rung.db, now, actId)
            val op = appendOp("archive", PlayKind.ACT, actId, basisVersion, rung, actor, "", "{}")
            Outcome.Accepted(actId, version, op)
        }
    }

    fun delete(kind: PlayKind, id: Long, basisVersion: Long, rung: Rung, actor: Actor): Outcome {
        gate(rung)?.let { return reject(it) }
        if (kind == PlayKind.ACT && id == 0L) return reject(Rejection.ProtectedRoot)
        return db.inTransaction {
            val row = load(kind, id) ?: return@inTransaction reject(Rejection.NotFound)
            guard(row, basisVersion, rung)?.let { return@inTransaction reject(it) }
            if (kind == PlayKind.ACT && children(id).isNotEmpty()) return@inTransaction reject(Rejection.NotEmpty)
            remove(kind, id)
            val op = appendOp("delete", kind, id, basisVersion, rung, actor, "", "{}")
            Outcome.Accepted(id, row.version, op)
        }
    }

    // ---- links ------------------------------------------------------------------------------------------------------------

    fun link(link: PlayLink, rung: Rung, actor: Actor): Outcome {
        gate(rung)?.let { return reject(it) }
        val rel = link.rel.trim()
        if (rel.isEmpty()) return reject(Rejection.Empty)
        if (rel.length > REL_MAX) return reject(Rejection.TooLong)
        return db.inTransaction {
            if (load(link.fromKind, link.fromId) == null || load(link.toKind, link.toId) == null) return@inTransaction reject(Rejection.NotFound)
            if (linkRows(link.copy(rel = rel)).isNotEmpty()) return@inTransaction reject(Rejection.Duplicate)
            db.exec(
                "INSERT INTO $LINKS(from_kind, from_id, rel, to_kind, to_id, trust_rung, created_ms) VALUES (?, ?, ?, ?, ?, ?, ?)",
                link.fromKind.db, link.fromId, rel, link.toKind.db, link.toId, rung.db, kernel.now(),
            )
            val op = appendOp("link", link.fromKind, link.fromId, null, rung, actor, "", linkPayload(link.copy(rel = rel)))
            Outcome.Accepted(link.fromId, 1L, op)
        }
    }

    fun unlink(link: PlayLink, rung: Rung, actor: Actor): Outcome {
        gate(rung)?.let { return reject(it) }
        return db.inTransaction {
            if (linkRows(link).isEmpty()) return@inTransaction reject(Rejection.NotFound)
            db.exec("DELETE FROM $LINKS WHERE from_kind = ? AND from_id = ? AND rel = ? AND to_kind = ? AND to_id = ?", link.fromKind.db, link.fromId, link.rel, link.toKind.db, link.toId)
            val op = appendOp("unlink", link.fromKind, link.fromId, null, rung, actor, "", linkPayload(link))
            Outcome.Accepted(link.fromId, 1L, op)
        }
    }

    // ---- the proposals tray ------------------------------------------------------------------------------------------------

    /**
     * Puts [draft] in the tray as a CLAIM. This is the one write a tainted turn may make and the one place a claim may land.
     * Nothing is logged: a proposal is not yet part of the story, and a dropped one leaves no trace of its words (drop and keep compact the file).
     */
    fun propose(draft: PlayDraft, why: String, sourceRef: String): Outcome {
        val clean = clean(draft).let { if (it is Cleaned.Bad) return reject(it.why) else (it as Cleaned.Ok).draft }
        val json = payload(clean)
        return db.inTransaction {
            // The same words again are the same suggestion; and the tray holds at most MAX_PROPOSALS, so an app that floods the
            // share sheet cannot grow the encrypted file without limit.
            db.rows("SELECT id FROM $PROPOSALS WHERE kind = ? AND payload_json = ?", clean.kind.db, json).firstOrNull()
                ?.let { return@inTransaction Outcome.Proposed((it[0] as Number).toLong()) }
            if ((db.rows("SELECT COUNT(*) FROM $PROPOSALS").single()[0] as Number).toInt() >= MAX_PROPOSALS) return@inTransaction reject(Rejection.TrayFull)
            db.exec(
                "INSERT INTO $PROPOSALS(kind, payload_json, trust_rung, source_ref, why, created_ms) VALUES (?, ?, 'claim', ?, ?, ?)",
                clean.kind.db, json, sourceRef, why.take(WHY_MAX), kernel.now(),
            )
            Outcome.Proposed(insertedId())
        }
    }

    /** The owner's Keep: the proposal (or [edited] words in its place) becomes a SIGNED card through the same checks as any write. */
    fun keep(proposalId: Long, edited: PlayDraft? = null): Outcome {
        if (!ToolGate.allowWrite()) return reject(Rejection.Tainted)
        val done = db.inTransaction {
            val row = db.rows("SELECT kind, payload_json, source_ref FROM $PROPOSALS WHERE id = ?", proposalId).firstOrNull()
                ?: return@inTransaction reject(Rejection.NotFound)
            val kind = PlayKind.of(row[0] as String)
            val draft = edited ?: draftFrom(kind, row[1] as String) ?: return@inTransaction reject(Rejection.BadDraft)
            if (draft.kind != kind) return@inTransaction reject(Rejection.BadDraft)
            val made = createCore(draft, Rung.SIGNED, Actor.USER, row[2] as String, kernel.now())
            if (made is Outcome.Accepted) db.exec("DELETE FROM $PROPOSALS WHERE id = ?", proposalId)
            made
        }
        // The proposal's own words (the shared text, when the owner edited it) must not stay in a freed page.
        if (done is Outcome.Accepted) db.compact()
        return done
    }

    fun drop(proposalId: Long): Outcome {
        if (!ToolGate.allowWrite()) return reject(Rejection.Tainted)
        val done = db.inTransaction {
            if (db.rows("SELECT 1 FROM $PROPOSALS WHERE id = ?", proposalId).isEmpty()) return@inTransaction reject(Rejection.NotFound)
            db.exec("DELETE FROM $PROPOSALS WHERE id = ?", proposalId)
            Outcome.Accepted(proposalId, 0L, 0L)
        }
        if (done is Outcome.Accepted) db.compact()
        return done
    }

    // ---- forget and undo -----------------------------------------------------------------------------------------------------

    /**
     * Forgets a card for good: its ops keep their rows but lose their words (payload becomes {"redacted":true}), the card, its
     * links and its index entry are deleted (an Act takes its facts and scenes with it, including ones deleted or undone earlier,
     * which the log still remembers), and the chat answers that quoted any of those words (a recalled card is stored as the
     * assistant's line) are deleted too. Then the memory's compact() merges the full-text index and vacuums the file with
     * secure_delete on, so the words are not left in the file.
     */
    fun forget(kind: PlayKind, id: Long): Outcome {
        if (!ToolGate.allowWrite()) return reject(Rejection.Tainted)
        if (kind == PlayKind.ACT && id == 0L) return reject(Rejection.ProtectedRoot)
        var scrubbed = emptyList<Long>()
        val done = db.inTransaction {
            // A card already deleted (or undone) has no row, but its ops still hold its words: forget reaches them by (kind, id).
            val exists = load(kind, id) != null
            if (!exists && db.rows("SELECT 1 FROM $OPS WHERE entity_kind = ? AND entity_id = ? AND payload_json != '$TOMBSTONE'", kind.db, id).isEmpty()) return@inTransaction reject(Rejection.NotFound)
            val victims = linkedSetOf(kind to id)
            if (kind == PlayKind.ACT) {
                if (exists) victims += children(id)
                victims += pastChildren(id)
            }
            // The store counts this as a forget before anything is deleted, in the same lock, so an answer still being written from
            // these words is refused instead of stored behind the scrub.
            kernel.beforeForget()
            val words = victims.flatMapTo(linkedSetOf()) { (k, i) -> wordsOf(k, i) }
            // A pending suggestion with the same words would bring them back, so it goes too (before the ops lose their payloads).
            for ((k, i) in victims) {
                for (r in db.rows("SELECT payload_json FROM $OPS WHERE entity_kind = ? AND entity_id = ? AND op_type IN ('create', 'update')", k.db, i)) {
                    db.exec("DELETE FROM $PROPOSALS WHERE kind = ? AND payload_json = ?", k.db, r[0] as String)
                }
            }
            scrubbed = scrubAnswers(words)
            db.exec("UPDATE $SCRUB SET active = 1")
            try {
                for ((k, i) in victims) db.exec("UPDATE $OPS SET payload_json = '$TOMBSTONE' WHERE entity_kind = ? AND entity_id = ?", k.db, i)
            } finally {
                db.exec("UPDATE $SCRUB SET active = 0")
            }
            for ((k, i) in victims) if (load(k, i) != null) remove(k, i)
            Outcome.Accepted(id, 0L, 0L)
        }
        // VACUUM cannot run inside a transaction, and nothing is written after it.
        if (done is Outcome.Accepted) {
            db.compact()
            kernel.afterAnswersScrubbed(scrubbed)
        }
        return done
    }

    /** Facts and scenes the log says once belonged to Act [actId] (created or moved into it), whether or not they still exist. */
    private fun pastChildren(actId: Long): List<Pair<PlayKind, Long>> =
        db.rows("SELECT entity_kind, entity_id, payload_json FROM $OPS WHERE entity_kind IN ('fact', 'scene') AND op_type IN ('create', 'update')")
            .filter { (PlayJson.parseObject(it[2] as String)?.get("act_id") as? Number)?.toLong() == actId }
            .map { PlayKind.of(it[0] as String) to (it[1] as Number).toLong() }
            .distinct()

    /** Every wording a card has had that the chat can recall: what it says now and what any op in the log recorded it saying. */
    private fun wordsOf(kind: PlayKind, id: Long): List<String> {
        val out = mutableListOf<String>()
        kernel.card(kind, id)?.let { out += it.text }
        for (r in db.rows("SELECT payload_json FROM $OPS WHERE entity_kind = ? AND entity_id = ? AND op_type IN ('create', 'update')", kind.db, id)) {
            when (val d = draftFrom(kind, r[0] as String)) {
                is PlayDraft.Fact -> out += d.text
                is PlayDraft.Scene -> out += d.title
                is PlayDraft.Person -> out += if (d.note.isEmpty()) d.displayLabel else d.displayLabel + ": " + d.note
                else -> {}
            }
        }
        return out.map { TextNorm.nfc(it) }.filter { it.isNotEmpty() }
    }

    /**
     * A recalled card is stored in the chat as the assistant's line, word for word (the model never writes free text). Forgetting
     * the card therefore deletes those lines, and their entries in the chat's full-text index. Returns the ids deleted, so the
     * open chat can drop them too. Nothing happens when this file has no chat tables (the unit tests' bare kernel).
     */
    private fun scrubAnswers(words: Collection<String>): List<Long> {
        if (words.isEmpty() || db.rows("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'messages'").isEmpty()) return emptyList()
        val ids = linkedSetOf<Long>()
        for (w in words) for (r in db.rows("SELECT id FROM messages WHERE role = 'assistant' AND instr(text, ?) > 0", w)) ids += (r[0] as Number).toLong()
        val indexed = db.rows("SELECT 1 FROM sqlite_master WHERE name = 'msg_fts'").isNotEmpty()
        for (id in ids) {
            if (indexed) db.exec("DELETE FROM msg_fts WHERE rowid = ?", id)
            db.exec("DELETE FROM messages WHERE id = ?", id)
        }
        return ids.toList()
    }

    /** Takes back op [opId] as one new op. Refused when its words were forgotten, when something newer touched the card, or for ops that cannot be undone. */
    fun undo(opId: Long): Outcome {
        if (!ToolGate.allowWrite()) return reject(Rejection.Tainted)
        return db.inTransaction {
            val row = db.rows("SELECT op_type, entity_kind, entity_id, payload_json FROM $OPS WHERE op_id = ?", opId).firstOrNull()
                ?: return@inTransaction reject(Rejection.NotFound)
            val type = row[0] as String
            val kind = PlayKind.of(row[1] as String)
            val id = (row[2] as Number).toLong()
            val payload = row[3] as String
            if (payload == TOMBSTONE) return@inTransaction reject(Rejection.Forgotten)
            val newer = db.rows("SELECT 1 FROM $OPS WHERE entity_kind = ? AND entity_id = ? AND op_id > ?", kind.db, id, opId).isNotEmpty()
            if (newer) return@inTransaction reject(Rejection.NotUndoable)
            when (type) {
                "create" -> {
                    val current = load(kind, id) ?: return@inTransaction reject(Rejection.NotFound)
                    if (kind == PlayKind.ACT && id == 0L) return@inTransaction reject(Rejection.ProtectedRoot)
                    if (kind == PlayKind.ACT && children(id).isNotEmpty()) return@inTransaction reject(Rejection.NotEmpty)
                    remove(kind, id)
                    Outcome.Accepted(id, current.version, appendOp("undo", kind, id, null, Rung.SIGNED, Actor.USER, "", undoPayload(opId)))
                }
                "update" -> {
                    val current = load(kind, id) ?: return@inTransaction reject(Rejection.NotFound)
                    val before = stateBefore(kind, id, opId) ?: return@inTransaction reject(Rejection.NotUndoable)
                    if (before == TOMBSTONE) return@inTransaction reject(Rejection.Forgotten)
                    val draft = draftFrom(kind, before) ?: return@inTransaction reject(Rejection.BadDraft)
                    // Putting the old words back is a write like any other: the cap and the target act are checked again.
                    admit(draft, id)?.let { return@inTransaction reject(it) }
                    val version = current.version + 1
                    write(draft, id, version, Rung.SIGNED, current.sourceRef)
                    if (draft is PlayDraft.Fact) syncLegacyText(id, draft.text, current.sourceRef)
                    Outcome.Accepted(id, version, appendOp("undo", kind, id, current.version, Rung.SIGNED, Actor.USER, "", undoPayload(opId)))
                }
                "link", "unlink" -> {
                    val l = linkFrom(payload) ?: return@inTransaction reject(Rejection.BadDraft)
                    if (type == "link") {
                        if (linkRows(l).isEmpty()) return@inTransaction reject(Rejection.NotFound)
                        db.exec("DELETE FROM $LINKS WHERE from_kind = ? AND from_id = ? AND rel = ? AND to_kind = ? AND to_id = ?", l.fromKind.db, l.fromId, l.rel, l.toKind.db, l.toId)
                    } else {
                        if (load(l.fromKind, l.fromId) == null || load(l.toKind, l.toId) == null) return@inTransaction reject(Rejection.NotFound)
                        if (linkRows(l).isNotEmpty()) return@inTransaction reject(Rejection.Duplicate)
                        db.exec(
                            "INSERT INTO $LINKS(from_kind, from_id, rel, to_kind, to_id, trust_rung, created_ms) VALUES (?, ?, ?, ?, ?, 'signed', ?)",
                            l.fromKind.db, l.fromId, l.rel, l.toKind.db, l.toId, kernel.now(),
                        )
                    }
                    Outcome.Accepted(id, 1L, appendOp("undo", kind, id, null, Rung.SIGNED, Actor.USER, "", undoPayload(opId)))
                }
                else -> reject(Rejection.NotUndoable)
            }
        }
    }

    /**
     * The words the card had just before op [opId], found by replaying its log: a create or update sets them, and an undo puts back
     * what stood before the op it took back. (Reading "the latest earlier create or update" is wrong once an undo is in the log.)
     */
    private fun stateBefore(kind: PlayKind, id: Long, opId: Long): String? {
        val before = HashMap<Long, String?>()
        var current: String? = null
        for (r in db.rows("SELECT op_id, op_type, payload_json FROM $OPS WHERE entity_kind = ? AND entity_id = ? AND op_id < ? ORDER BY op_id", kind.db, id, opId)) {
            val at = (r[0] as Number).toLong()
            before[at] = current
            val json = r[2] as String
            when (r[1] as String) {
                "create", "update" -> current = json
                "undo" -> current = (PlayJson.parseObject(json)?.get("undo_of") as? Number)?.let { before[it.toLong()] } ?: if (json == TOMBSTONE) TOMBSTONE else current
            }
        }
        return current
    }

    // ---- the checks ----------------------------------------------------------------------------------------------------------

    private fun gate(rung: Rung): Rejection? = when {
        !ToolGate.allowWrite() -> Rejection.Tainted
        rung == Rung.CLAIM -> Rejection.ClaimOnlyProposes
        else -> null
    }

    /** The stored version and rung against the writer's basis and rung. */
    private fun guard(row: Row, basis: Long, rung: Rung): Rejection? = when {
        basis != row.version -> Rejection.StaleBasis(row.version)
        rung < row.trust -> Rejection.LowerTrust
        else -> null
    }

    /** Limits that need the database: the target act exists, and Your Story holds at most [MAX_STORY_FACTS] facts. [selfId] is the fact being rewritten. */
    private fun admit(draft: PlayDraft, selfId: Long?): Rejection? {
        val actId = when (draft) {
            is PlayDraft.Fact -> draft.actId
            is PlayDraft.Scene -> draft.actId
            else -> return null
        }
        if (load(PlayKind.ACT, actId) == null) return Rejection.NotFound
        if (draft is PlayDraft.Fact && actId == 0L) {
            val others = (db.rows("SELECT COUNT(*) FROM $FACTS WHERE act_id = 0" + (if (selfId != null) " AND id != ?" else ""), *(if (selfId != null) arrayOf<Any?>(selfId) else emptyArray<Any?>())).single()[0] as Number).toInt()
            if (others >= MAX_STORY_FACTS) return Rejection.TooMany
        }
        return null
    }

    private class Row(val version: Long, val trust: Rung, val sourceRef: String)

    private fun table(kind: PlayKind) = when (kind) {
        PlayKind.ACT -> ACTS
        PlayKind.FACT -> FACTS
        PlayKind.RULE -> RULES
        PlayKind.PERSON -> PEOPLE
        PlayKind.SCENE -> SCENES
    }

    private fun load(kind: PlayKind, id: Long): Row? =
        db.rows("SELECT version, trust_rung, source_ref FROM ${table(kind)} WHERE id = ?", id).firstOrNull()
            ?.let { Row((it[0] as Number).toLong(), Rung.of(it[1] as String), it[2] as String) }

    private fun children(actId: Long): List<Pair<PlayKind, Long>> =
        db.rows("SELECT id FROM $FACTS WHERE act_id = ?", actId).map { PlayKind.FACT to (it[0] as Number).toLong() } +
            db.rows("SELECT id FROM $SCENES WHERE act_id = ?", actId).map { PlayKind.SCENE to (it[0] as Number).toLong() }

    private fun linkRows(l: PlayLink) =
        db.rows("SELECT 1 FROM $LINKS WHERE from_kind = ? AND from_id = ? AND rel = ? AND to_kind = ? AND to_id = ?", l.fromKind.db, l.fromId, l.rel, l.toKind.db, l.toId)

    // ---- cleaning ---------------------------------------------------------------------------------------------------------------

    private sealed interface Cleaned {
        class Ok(val draft: PlayDraft) : Cleaned
        class Bad(val why: Rejection) : Cleaned
    }

    private fun one(s: String) = TextNorm.nfc(s).trim().replace(Regex("\\s+"), " ")

    /** The draft with its words normalised and single-spaced, or why it cannot be a card. Nothing is ever cut: too long is refused. */
    private fun clean(draft: PlayDraft): Cleaned {
        fun fits(vararg pairs: Pair<String, Int>): Rejection? = if (pairs.any { it.first.length > it.second }) Rejection.TooLong else null
        return when (draft) {
            is PlayDraft.Act -> {
                val c = draft.copy(title = one(draft.title), intent = one(draft.intent))
                when {
                    c.title.isEmpty() -> Cleaned.Bad(Rejection.Empty)
                    else -> fits(c.title to ACT_TITLE_MAX, c.intent to ACT_INTENT_MAX)?.let { Cleaned.Bad(it) } ?: Cleaned.Ok(c)
                }
            }
            is PlayDraft.Fact -> {
                val c = draft.copy(text = one(draft.text))
                when {
                    c.text.isEmpty() -> Cleaned.Bad(Rejection.Empty)
                    else -> fits(c.text to FACT_MAX)?.let { Cleaned.Bad(it) } ?: Cleaned.Ok(c)
                }
            }
            is PlayDraft.Rule -> {
                val c = draft.copy(scope = one(draft.scope), predicateKind = one(draft.predicateKind), label = one(draft.label), paramsJson = draft.paramsJson.trim())
                when {
                    c.scope.isEmpty() || c.predicateKind.isEmpty() || c.label.isEmpty() -> Cleaned.Bad(Rejection.Empty)
                    PlayJson.parseObject(c.paramsJson) == null -> Cleaned.Bad(Rejection.BadDraft)
                    else -> fits(c.scope to KEY_MAX, c.predicateKind to KEY_MAX, c.label to RULE_LABEL_MAX, c.paramsJson to RULE_PARAMS_MAX)?.let { Cleaned.Bad(it) } ?: Cleaned.Ok(c)
                }
            }
            is PlayDraft.Person -> {
                val c = draft.copy(displayLabel = one(draft.displayLabel), note = one(draft.note))
                when {
                    c.displayLabel.isEmpty() -> Cleaned.Bad(Rejection.Empty)
                    else -> fits(c.displayLabel to PERSON_LABEL_MAX, c.note to PERSON_NOTE_MAX)?.let { Cleaned.Bad(it) } ?: Cleaned.Ok(c)
                }
            }
            is PlayDraft.Scene -> {
                val c = draft.copy(title = one(draft.title))
                when {
                    c.title.isEmpty() -> Cleaned.Bad(Rejection.Empty)
                    else -> fits(c.title to SCENE_TITLE_MAX)?.let { Cleaned.Bad(it) } ?: Cleaned.Ok(c)
                }
            }
        }
    }

    // ---- rows and payloads --------------------------------------------------------------------------------------------------------

    private fun insertedId() = (db.rows("SELECT last_insert_rowid()").single()[0] as Number).toLong()

    private fun insert(d: PlayDraft, rung: Rung, ref: String, createdMs: Long): Long {
        val now = kernel.now()
        when (d) {
            is PlayDraft.Act -> db.exec("INSERT INTO $ACTS(title, intent, status, trust_rung, source_ref, version, created_ms, updated_ms) VALUES (?, ?, 'active', ?, ?, 1, ?, ?)", d.title, d.intent, rung.db, ref, createdMs, now)
            is PlayDraft.Fact -> db.exec("INSERT INTO $FACTS(act_id, text, kind, trust_rung, source_ref, version, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, 1, ?, ?)", d.actId, d.text, d.factKind.db, rung.db, ref, createdMs, now)
            is PlayDraft.Rule -> db.exec("INSERT INTO $RULES(scope, predicate_kind, params_json, label, enabled, trust_rung, source_ref, version, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?)", d.scope, d.predicateKind, d.paramsJson, d.label, if (d.enabled) 1 else 0, rung.db, ref, createdMs, now)
            is PlayDraft.Person -> db.exec("INSERT INTO $PEOPLE(display_label, note, inner_circle, trust_rung, source_ref, version, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, 1, ?, ?)", d.displayLabel, d.note, if (d.innerCircle) 1 else 0, rung.db, ref, createdMs, now)
            is PlayDraft.Scene -> db.exec("INSERT INTO $SCENES(act_id, title, due_at_ms, trust_rung, source_ref, version, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, 1, ?, ?)", d.actId, d.title, d.dueAtMs, rung.db, ref, createdMs, now)
        }
        val id = insertedId()
        reindex(d, id)
        return id
    }

    private fun write(d: PlayDraft, id: Long, version: Long, rung: Rung, ref: String) {
        val now = kernel.now()
        when (d) {
            is PlayDraft.Act -> db.exec("UPDATE $ACTS SET title = ?, intent = ?, version = ?, trust_rung = ?, source_ref = ?, updated_ms = ? WHERE id = ?", d.title, d.intent, version, rung.db, ref, now, id)
            is PlayDraft.Fact -> db.exec("UPDATE $FACTS SET act_id = ?, text = ?, kind = ?, version = ?, trust_rung = ?, source_ref = ?, updated_ms = ? WHERE id = ?", d.actId, d.text, d.factKind.db, version, rung.db, ref, now, id)
            is PlayDraft.Rule -> db.exec("UPDATE $RULES SET scope = ?, predicate_kind = ?, params_json = ?, label = ?, enabled = ?, version = ?, trust_rung = ?, source_ref = ?, updated_ms = ? WHERE id = ?", d.scope, d.predicateKind, d.paramsJson, d.label, if (d.enabled) 1 else 0, version, rung.db, ref, now, id)
            is PlayDraft.Person -> db.exec("UPDATE $PEOPLE SET display_label = ?, note = ?, inner_circle = ?, version = ?, trust_rung = ?, source_ref = ?, updated_ms = ? WHERE id = ?", d.displayLabel, d.note, if (d.innerCircle) 1 else 0, version, rung.db, ref, now, id)
            is PlayDraft.Scene -> db.exec("UPDATE $SCENES SET act_id = ?, title = ?, due_at_ms = ?, version = ?, trust_rung = ?, source_ref = ?, updated_ms = ? WHERE id = ?", d.actId, d.title, d.dueAtMs, version, rung.db, ref, now, id)
        }
        reindex(d, id)
    }

    private fun reindex(d: PlayDraft, id: Long) {
        when (d) {
            is PlayDraft.Fact -> kernel.index(PlayKind.FACT, id, d.text)
            is PlayDraft.Person -> kernel.index(PlayKind.PERSON, id, d.displayLabel + " " + d.note)
            is PlayDraft.Scene -> kernel.index(PlayKind.SCENE, id, d.title)
            else -> Unit
        }
    }

    // ---- the legacy copy ---------------------------------------------------------------------------------------------------------
    // A fact moved from the old core profile keeps its row there (the list under NOW). Edit and forget on either side reach both,
    // so a forgotten fact is not left in the old table and an edited one does not read two ways.

    private fun hasLegacyTable() = db.rows("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'facts'").isNotEmpty()

    private fun syncLegacyText(factId: Long, text: String, ref: String) {
        if (!hasLegacyTable()) return
        db.exec("UPDATE facts SET text = ?, source = ? WHERE id IN (SELECT legacy_id FROM $MIGRATED WHERE fact_id = ?)", text, ref.ifBlank { ProfilePolicy.SOURCE_EDITED }, factId)
    }

    private fun dropLegacyCopy(factId: Long) {
        if (hasLegacyTable()) db.exec("DELETE FROM facts WHERE id IN (SELECT legacy_id FROM $MIGRATED WHERE fact_id = ?)", factId)
    }

    /** Deletes a card, its index entry, its copy in the old profile table and every link that touches it. Its ops stay (forget is what blanks them, by kind and id, even after the card is gone). */
    private fun remove(kind: PlayKind, id: Long) {
        db.exec("DELETE FROM $LINKS WHERE (from_kind = ? AND from_id = ?) OR (to_kind = ? AND to_id = ?)", kind.db, id, kind.db, id)
        kernel.unindex(kind, id)
        db.exec("DELETE FROM ${table(kind)} WHERE id = ?", id)
        if (kind == PlayKind.FACT) dropLegacyCopy(id)
    }

    private fun appendOp(type: String, kind: PlayKind, id: Long, basis: Long?, rung: Rung, actor: Actor, ref: String, payload: String): Long {
        db.exec(
            "INSERT INTO $OPS(op_type, entity_kind, entity_id, basis_version, trust_rung, actor, source_ref, payload_json, when_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            type, kind.db, id, basis, rung.db, actor.db, ref, payload, kernel.now(),
        )
        return insertedId()
    }

    private fun payload(d: PlayDraft): String = PlayJson.write(
        when (d) {
            is PlayDraft.Act -> mapOf("title" to d.title, "intent" to d.intent)
            is PlayDraft.Fact -> mapOf("act_id" to d.actId, "text" to d.text, "kind" to d.factKind.db)
            is PlayDraft.Rule -> mapOf("scope" to d.scope, "predicate_kind" to d.predicateKind, "params_json" to d.paramsJson, "label" to d.label, "enabled" to d.enabled)
            is PlayDraft.Person -> mapOf("display_label" to d.displayLabel, "note" to d.note, "inner_circle" to d.innerCircle)
            is PlayDraft.Scene -> mapOf("act_id" to d.actId, "title" to d.title, "due_at_ms" to d.dueAtMs)
        },
    )

    private fun linkPayload(l: PlayLink) = PlayJson.write(mapOf("from_kind" to l.fromKind.db, "from_id" to l.fromId, "rel" to l.rel, "to_kind" to l.toKind.db, "to_id" to l.toId))

    private fun undoPayload(opId: Long) = PlayJson.write(mapOf("undo_of" to opId))

    private fun linkFrom(json: String): PlayLink? {
        val m = PlayJson.parseObject(json) ?: return null
        return runCatching {
            PlayLink(
                PlayKind.of(m["from_kind"] as String), (m["from_id"] as Number).toLong(), m["rel"] as String,
                PlayKind.of(m["to_kind"] as String), (m["to_id"] as Number).toLong(),
            )
        }.getOrNull()
    }

    /** A draft read back from a payload this class wrote, or null when it is not one. */
    internal fun draftFrom(kind: PlayKind, json: String): PlayDraft? {
        val m = PlayJson.parseObject(json) ?: return null
        return runCatching<PlayDraft> {
            when (kind) {
                PlayKind.ACT -> PlayDraft.Act(m["title"] as String, m["intent"] as String)
                PlayKind.FACT -> PlayDraft.Fact((m["act_id"] as Number).toLong(), m["text"] as String, FactKind.of(m["kind"] as String))
                PlayKind.RULE -> PlayDraft.Rule(m["scope"] as String, m["predicate_kind"] as String, m["params_json"] as String, m["label"] as String, m["enabled"] as Boolean)
                PlayKind.PERSON -> PlayDraft.Person(m["display_label"] as String, m["note"] as String, m["inner_circle"] as Boolean)
                PlayKind.SCENE -> PlayDraft.Scene((m["act_id"] as Number).toLong(), m["title"] as String, (m["due_at_ms"] as Number?)?.toLong())
            }
        }.getOrNull()
    }

    companion object {
        /** The core profile's cap, re-homed here from ProfilePolicy (spec K1): Your Story holds at most this many facts. */
        const val MAX_STORY_FACTS = 40
        const val FACT_MAX = 160
        const val ACT_TITLE_MAX = 48
        const val ACT_INTENT_MAX = 160
        const val PERSON_LABEL_MAX = 48
        const val PERSON_NOTE_MAX = 120
        const val SCENE_TITLE_MAX = 80
        const val RULE_LABEL_MAX = 80
        const val RULE_PARAMS_MAX = 512
        const val KEY_MAX = 32
        const val REL_MAX = 32
        const val WHY_MAX = 120

        /** The proposals tray holds at most this many suggestions. */
        const val MAX_PROPOSALS = 50
    }
}
