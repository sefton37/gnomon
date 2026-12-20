package ai.talkingrock.gnomon.play

/**
 * The Play's tables, in the memory's own database (spec K1 / S31). Everything is `IF NOT EXISTS`, so opening an existing file
 * changes nothing and a file made by an older build gains the tables. What the database enforces by itself, so a bug above it
 * cannot undo it:
 *  - no entity table can hold trust_rung = 'claim' (a CHECK); a claim lives in play_proposals only (a CHECK that it is one);
 *  - Act 0, Your Story, cannot be archived, renamed away from id 0 or deleted (triggers);
 *  - play_ops is append-only: DELETE is always refused, and UPDATE is refused unless the single scrub path has switched on
 *    play_scrub, and then only to turn payload_json into the tombstone {"redacted":true} with every other column unchanged.
 */
object PlaySchema {
    const val ACTS = "play_acts"
    const val FACTS = "play_facts"
    const val RULES = "play_rules"
    const val PEOPLE = "play_people"
    const val SCENES = "play_scenes"
    const val LINKS = "play_links"
    const val PROPOSALS = "play_proposals"
    const val OPS = "play_ops"
    const val SCRUB = "play_scrub"
    const val MIGRATED = "play_migrated"
    const val FTS = "play_fts"

    const val TOMBSTONE = """{"redacted":true}"""
    const val YOUR_STORY = "Your Story"

    private const val COMMON = "version INTEGER NOT NULL DEFAULT 1, " +
        "trust_rung TEXT NOT NULL CHECK (trust_rung IN ('signed','policy','observed')), " +
        "source_ref TEXT NOT NULL DEFAULT '', created_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL"

    private val statements = listOf(
        "CREATE TABLE IF NOT EXISTS $ACTS(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, intent TEXT NOT NULL DEFAULT '', " +
            "status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active','archived')), $COMMON)",
        "CREATE TABLE IF NOT EXISTS $FACTS(id INTEGER PRIMARY KEY AUTOINCREMENT, act_id INTEGER NOT NULL, text TEXT NOT NULL, " +
            "kind TEXT NOT NULL DEFAULT 'fact', $COMMON)",
        "CREATE TABLE IF NOT EXISTS $RULES(id INTEGER PRIMARY KEY AUTOINCREMENT, scope TEXT NOT NULL, predicate_kind TEXT NOT NULL, " +
            "params_json TEXT NOT NULL, label TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1, $COMMON)",
        "CREATE TABLE IF NOT EXISTS $PEOPLE(id INTEGER PRIMARY KEY AUTOINCREMENT, display_label TEXT NOT NULL, note TEXT NOT NULL DEFAULT '', " +
            "inner_circle INTEGER NOT NULL DEFAULT 0, $COMMON)",
        "CREATE TABLE IF NOT EXISTS $SCENES(id INTEGER PRIMARY KEY AUTOINCREMENT, act_id INTEGER NOT NULL, title TEXT NOT NULL, " +
            "due_at_ms INTEGER, $COMMON)",
        "CREATE TABLE IF NOT EXISTS $LINKS(from_kind TEXT NOT NULL, from_id INTEGER NOT NULL, rel TEXT NOT NULL, to_kind TEXT NOT NULL, " +
            "to_id INTEGER NOT NULL, trust_rung TEXT NOT NULL CHECK (trust_rung IN ('signed','policy','observed')), created_ms INTEGER NOT NULL, " +
            "PRIMARY KEY (from_kind, from_id, rel, to_kind, to_id))",
        "CREATE TABLE IF NOT EXISTS $PROPOSALS(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, payload_json TEXT NOT NULL, " +
            "trust_rung TEXT NOT NULL CHECK (trust_rung = 'claim'), source_ref TEXT NOT NULL DEFAULT '', why TEXT NOT NULL DEFAULT '', created_ms INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS $OPS(op_id INTEGER PRIMARY KEY AUTOINCREMENT, op_type TEXT NOT NULL, entity_kind TEXT NOT NULL, entity_id INTEGER NOT NULL, " +
            "basis_version INTEGER, trust_rung TEXT NOT NULL CHECK (trust_rung IN ('signed','policy','observed')), actor TEXT NOT NULL, " +
            "source_ref TEXT NOT NULL DEFAULT '', payload_json TEXT NOT NULL, when_ms INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS $SCRUB(active INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS $MIGRATED(legacy_id INTEGER PRIMARY KEY, fact_id INTEGER)",
        "CREATE VIRTUAL TABLE IF NOT EXISTS $FTS USING fts5(kind UNINDEXED, eid UNINDEXED, words, tokenize = 'porter unicode61 remove_diacritics 2')",
        // Your Story is Act 0: it stays, active, with that id.
        "CREATE TRIGGER IF NOT EXISTS play_root_no_delete BEFORE DELETE ON $ACTS WHEN OLD.id = 0 " +
            "BEGIN SELECT RAISE(ABORT, 'Your Story cannot be deleted'); END",
        "CREATE TRIGGER IF NOT EXISTS play_root_no_archive BEFORE UPDATE ON $ACTS WHEN OLD.id = 0 AND (NEW.id != 0 OR NEW.status != 'active') " +
            "BEGIN SELECT RAISE(ABORT, 'Your Story cannot be archived'); END",
        // The log only grows. The scrub path is the one UPDATE, and it can only blank a payload.
        "CREATE TRIGGER IF NOT EXISTS play_ops_no_delete BEFORE DELETE ON $OPS " +
            "BEGIN SELECT RAISE(ABORT, 'the op log is append-only'); END",
        "CREATE TRIGGER IF NOT EXISTS play_ops_scrub_only BEFORE UPDATE ON $OPS WHEN " +
            "(SELECT active FROM $SCRUB) IS NOT 1 OR NEW.payload_json != '$TOMBSTONE' OR NEW.op_id != OLD.op_id OR NEW.op_type != OLD.op_type " +
            "OR NEW.entity_kind != OLD.entity_kind OR NEW.entity_id != OLD.entity_id OR NEW.trust_rung != OLD.trust_rung OR NEW.actor != OLD.actor " +
            "OR NEW.source_ref != OLD.source_ref OR NEW.when_ms != OLD.when_ms OR IFNULL(NEW.basis_version, -1) != IFNULL(OLD.basis_version, -1) " +
            "BEGIN SELECT RAISE(ABORT, 'the op log is append-only'); END",
    )

    /** Creates what is missing and seeds Your Story. Writes nothing at all when everything is already there. */
    fun ensure(db: PlayDb, nowMs: Long) {
        for (sql in statements) db.exec(sql)
        // A file made while K1 was being built has no fact_id: add it (a pure add; nothing else is touched).
        if (db.rows("SELECT 1 FROM pragma_table_info('$MIGRATED') WHERE name = 'fact_id'").isEmpty()) db.exec("ALTER TABLE $MIGRATED ADD COLUMN fact_id INTEGER")
        if (db.rows("SELECT 1 FROM $SCRUB").isEmpty()) db.exec("INSERT INTO $SCRUB(active) VALUES (0)")
        if (db.rows("SELECT 1 FROM $ACTS WHERE id = 0").isEmpty()) {
            db.exec(
                "INSERT INTO $ACTS(id, title, intent, status, trust_rung, source_ref, version, created_ms, updated_ms) VALUES (0, ?, '', 'active', 'signed', 'seed', 1, ?, ?)",
                YOUR_STORY, nowMs, nowMs,
            )
        }
    }
}
