package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayDb
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKernel
import ai.talkingrock.gnomon.play.PlayReferee
import ai.talkingrock.gnomon.play.Rung
import org.junit.Assert.fail
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/*
 * Shared kit for the Play kernel tests (spec K1 / S31). It FIXES the contract the production code must meet:
 *
 *  - package ai.talkingrock.gnomon.play holds PlayDb, PlayKernel, PlayReferee, PlayDraft, Outcome, Rejection, Rung, Actor,
 *    PlayKind and the read models (PlayAct, PlayFact, PlayRule, PlayPerson, PlayScene, PlayLink, Proposal, PlayOpRow, PlayHit),
 *    plus PlayRecall, PlayShareCapture, PlayExport, PlayScreenState.
 *  - PlayDb is the small SQL port the kernel runs on. MemoryStore's SQLCipher handle backs it on the phone (one file, one key,
 *    one compact()); the tests back it with a plain SQLite file with FTS5 (JdbcPlayDb below). The kernel never opens a database
 *    of its own.
 *  - The table names are PlayTables below. Columns the tests touch by raw SQL: trust_rung (text: signed | policy | observed |
 *    claim) and status on the entity tables, and payload_json, actor, trust_rung, op_id, entity_kind, entity_id on play_ops.
 */

/** The table names the kernel creates in the existing memory database. */
internal object PlayTables {
    const val ACTS = "play_acts"
    const val FACTS = "play_facts"
    const val RULES = "play_rules"
    const val PEOPLE = "play_people"
    const val SCENES = "play_scenes"
    const val LINKS = "play_links"
    const val PROPOSALS = "play_proposals"
    const val OPS = "play_ops"
    val ENTITIES = listOf(ACTS, FACTS, RULES, PEOPLE, SCENES)
}

/**
 * [PlayDb] over a plain SQLite file (sqlite-jdbc). Records every statement and the ToolGate taint it ran under, counts compacts,
 * and can be told to fail a statement so a transaction can be broken half way. compact() is what MemoryStore.compact() does for
 * the Play: merge every FTS5 index, then VACUUM (which, like the real thing, cannot run inside a transaction).
 */
internal class JdbcPlayDb(val file: File) : PlayDb {
    private val conn: Connection = run {
        // Not left to DriverManager's service lookup: the first test in a JVM may run before the driver is registered.
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite:" + file.path)
    }
    private var depth = 0

    val statements = mutableListOf<String>()
    val taintAtStatement = mutableListOf<Boolean>()
    var compacts = 0

    /** When set and true for a statement, that statement throws before it runs. */
    var failWhen: ((String) -> Boolean)? = null

    init {
        raw("PRAGMA secure_delete = ON")
    }

    private fun raw(sql: String) = conn.createStatement().use { it.execute(sql) }

    override fun exec(sql: String, vararg args: Any?) {
        statements += sql
        taintAtStatement += ToolGate.isTainted()
        if (failWhen?.invoke(sql) == true) throw IllegalStateException("injected failure on: $sql")
        conn.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.execute()
        }
    }

    override fun rows(sql: String, vararg args: Any?): List<List<Any?>> =
        conn.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs ->
                val n = rs.metaData.columnCount
                buildList { while (rs.next()) add((1..n).map { rs.getObject(it) }) }
            }
        }

    override fun <T> inTransaction(block: () -> T): T {
        if (depth > 0) {
            depth++
            try {
                return block()
            } finally {
                depth--
            }
        }
        raw("BEGIN")
        depth = 1
        try {
            val out = block()
            depth = 0
            raw("COMMIT")
            return out
        } catch (t: Throwable) {
            depth = 0
            runCatching { raw("ROLLBACK") }
            throw t
        }
    }

    override fun compact() {
        compacts++
        statements += "COMPACT"
        taintAtStatement += ToolGate.isTainted()
        for (name in rows("SELECT name FROM sqlite_master WHERE type = 'table' AND sql LIKE 'CREATE VIRTUAL TABLE%fts5%'")
            .map { it[0] as String }) {
            raw("INSERT INTO $name($name) VALUES ('optimize')")
        }
        raw("VACUUM")
    }

    /** Every value of every table (virtual tables' shadow tables included) as one string: what a reader of the tables could see. */
    fun dumpAll(): String = buildString {
        for (t in rows("SELECT name FROM sqlite_master WHERE type = 'table'").map { it[0] as String }) {
            for (row in rows("SELECT * FROM \"$t\"")) for (v in row) {
                append(if (v is ByteArray) String(v, Charsets.ISO_8859_1) else v.toString()).append('\u0000')
            }
        }
    }

    /** The database file and its -wal and -journal sidecars, as one string of bytes. */
    fun fileBytes(): String = listOf("", "-wal", "-journal").map { File(file.path + it) }.filter { it.exists() }
        .joinToString("") { String(it.readBytes(), Charsets.ISO_8859_1) }

    fun count(table: String): Int = (rows("SELECT COUNT(*) FROM $table").single()[0] as Number).toInt()

    fun close() = conn.close()
}

/** A kernel on a fresh database file in [dir], with a clock the test moves. */
internal class PlayHarness(dir: File, var now: Long = 1_800_000_000_000L, legacyFacts: Boolean = true) {
    val db = JdbcPlayDb(File(dir, "memory.db"))

    init {
        // MemoryStore creates this table before anything else; the migration reads it.
        if (legacyFacts) {
            db.exec("CREATE TABLE IF NOT EXISTS facts(id INTEGER PRIMARY KEY, text TEXT NOT NULL, source TEXT NOT NULL, confidence REAL NOT NULL, created_ms INTEGER NOT NULL)")
        }
    }

    val kernel = PlayKernel(db) { now }
    val referee: PlayReferee get() = kernel.referee

    /** A kernel over the same file, as after a restart. */
    fun reopen(): PlayKernel = PlayKernel(db) { now }

    fun legacyFact(text: String, source: String = "you-typed", createdMs: Long = 1_700_000_000_000L) {
        db.exec("INSERT INTO facts(text, source, confidence, created_ms) VALUES (?, ?, 1.0, ?)", text, source, createdMs)
    }
}

internal fun Outcome.accepted(): Outcome.Accepted = this as? Outcome.Accepted ?: fail("expected Accepted but got $this").let { error("unreachable") }

internal fun Outcome.rejection() = (this as? Outcome.Rejected ?: fail("expected Rejected but got $this").let { error("unreachable") }).rejection

internal fun PlayReferee.signedFact(text: String, actId: Long = 0L, source: String = "you-typed"): Outcome.Accepted =
    create(PlayDraft.Fact(actId, text), Rung.SIGNED, Actor.USER, source).accepted()

internal fun PlayReferee.signedAct(title: String, intent: String = ""): Outcome.Accepted =
    create(PlayDraft.Act(title, intent), Rung.SIGNED, Actor.USER, "you-typed").accepted()

/** Runs [block] and requires that SQL refused it (a trigger or a CHECK), whatever the message. */
internal fun assertSqlRefuses(what: String, block: () -> Unit) {
    val threw = runCatching(block).isFailure
    if (!threw) fail("expected the database to refuse: $what")
}
