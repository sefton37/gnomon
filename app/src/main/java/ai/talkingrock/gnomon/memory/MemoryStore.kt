package ai.talkingrock.gnomon.memory

import ai.talkingrock.gnomon.Segmenter
import ai.talkingrock.gnomon.TextNorm
import ai.talkingrock.gnomon.Vault
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayKernel
import ai.talkingrock.gnomon.play.PlaySchema
import ai.talkingrock.gnomon.play.SqlCipherPlayDb
import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.util.Locale

/** One chat as the knows screen lists it. */
data class SessionInfo(val id: Long, val title: String, val startedMs: Long, val messages: Int)

/** One stored message, oldest first within its chat. */
data class StoredMessage(val id: Long, val role: String, val text: String, val whenMs: Long)

/**
 * The encrypted memory: chats and messages with full-text search, and the core profile. One SQLCipher file in the app's
 * no-backup folder, locked by a key from [KeyVault]. Nothing else on the phone stores chat text. Every forget removes the
 * row, then rewrites the file so the old bytes do not linger, and forgetting everything deletes the file and the key.
 */
class MemoryStore(private val context: Context, private val vault: KeyVault = KeyVault(context)) : MemoryPort {
    private var open: OpenMemory<SQLiteDatabase>? = null
    private val file: File get() = File(context.noBackupFilesDir, DB_NAME)

    init {
        // Lock now, inactivity and the screen turning off all reach the open handle and its passphrase through the vault.
        Vault.shared.register { lockNow() }
    }

    /** Opens the memory now, so the device-credential window the owner just opened is used to unwrap (and migrate) the key. */
    @Synchronized
    fun unlock() {
        db()
    }

    /** Closes the open database handle and overwrites the passphrase it was opened with. The next use needs the vault open again. */
    @Synchronized
    fun lockNow() {
        open?.close()
        open = null
    }

    @Synchronized
    private fun db(): SQLiteDatabase {
        open?.let { return it.handle }
        System.loadLibrary("sqlcipher")
        file.parentFile?.mkdirs()
        val passphrase = vault.key()
        val d = SQLiteDatabase.openOrCreateDatabase(file, passphrase, null, null, null)
        // A pragma that reports its value is a query, not a statement; its answer is not needed.
        d.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }
        d.execSQL("CREATE TABLE IF NOT EXISTS sessions(id INTEGER PRIMARY KEY AUTOINCREMENT, started_ms INTEGER NOT NULL, title TEXT NOT NULL DEFAULT '')")
        d.execSQL(
            "CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY AUTOINCREMENT, session_id INTEGER NOT NULL, role TEXT NOT NULL, " +
                "text TEXT NOT NULL, when_ms INTEGER NOT NULL)",
        )
        d.execSQL("CREATE TABLE IF NOT EXISTS facts(id INTEGER PRIMARY KEY, text TEXT NOT NULL, source TEXT NOT NULL, confidence REAL NOT NULL, created_ms INTEGER NOT NULL)")
        d.execSQL(
            "CREATE VIRTUAL TABLE IF NOT EXISTS msg_fts USING fts5(words, tokenize = 'porter unicode61 remove_diacritics 2')",
        )
        // The Play's tables live in this same file (spec K1); they are made, and Your Story seeded, on every open.
        PlaySchema.ensure(SqlCipherPlayDb(this, { d }, {}), System.currentTimeMillis())
        open = OpenMemory(d, passphrase)
        return d
    }

    /** The Play kernel (spec K1) on this store's encrypted file. Its forget runs this store's [compact]. */
    @Synchronized
    fun play(): PlayKernel =
        playKernel ?: PlayKernel(SqlCipherPlayDb(this, { db() }, ::compact), { Segmenter.words(it, Locale.ROOT) }) { System.currentTimeMillis() }
            .also {
                // A forgotten card's words may be in stored answers: the Play deletes those lines and tells this store, which tells the open chat.
                it.onForgetStart = { forgets++ }
                it.onAnswersForgotten = { ids -> ids.forEach { id -> told(Forgot.Message(id)) } }
                playKernel = it
            }

    /** One kernel per store: it asks for the database handle on every call, so it stays right across lock, unlock and wipe. */
    private var playKernel: PlayKernel? = null

    /** A query with its bound values; the platform's own no-argument form is used when there are none. */
    private fun read(sql: String, vararg args: Any): android.database.Cursor =
        if (args.isEmpty()) db().query(sql) else db().query(sql, arrayOf<Any>(*args))

    private fun scalar(sql: String, vararg args: Any): Long =
        read(sql, *args).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    @Synchronized
    override fun startSession(whenMs: Long): Long {
        db().execSQL("INSERT INTO sessions(started_ms) VALUES (?)", arrayOf<Any>(whenMs))
        return scalar("SELECT last_insert_rowid()")
    }

    @Synchronized
    override fun addMessage(sessionId: Long, role: String, text: String, whenMs: Long): Long {
        val clean = TextNorm.nfc(text)
        val d = db()
        d.beginTransaction()
        try {
            // A chat that was forgotten takes no more messages: text under a missing chat is listed nowhere and no forget reaches it.
            if (scalar("SELECT COUNT(*) FROM sessions WHERE id = ?", sessionId) == 0L) return 0L
            d.execSQL("INSERT INTO messages(session_id, role, text, when_ms) VALUES (?, ?, ?, ?)", arrayOf<Any>(sessionId, role, clean, whenMs))
            val id = scalar("SELECT last_insert_rowid()")
            d.execSQL("INSERT INTO msg_fts(rowid, words) VALUES (?, ?)", arrayOf<Any>(id, Segmenter.words(clean, Locale.ROOT)))
            if (role == "user") {
                d.execSQL("UPDATE sessions SET title = ? WHERE id = ? AND title = ''", arrayOf<Any>(titleFrom(clean), sessionId))
            }
            d.setTransactionSuccessful()
            return id
        } finally {
            d.endTransaction()
        }
    }

    private var forgets = 0L

    @Synchronized
    override fun generation(): Long = forgets

    @Synchronized
    override fun addAnswer(sessionId: Long, text: String, whenMs: Long, ifGeneration: Long): Long =
        if (forgets != ifGeneration) 0L else addMessage(sessionId, "assistant", text, whenMs)

    private val forgetListeners = java.util.concurrent.CopyOnWriteArrayList<(Forgot) -> Unit>()

    override fun onForget(listener: (Forgot) -> Unit): () -> Unit {
        forgetListeners += listener
        return { forgetListeners -= listener }
    }

    private fun told(what: Forgot) = forgetListeners.forEach { it(what) }

    /** The person's own messages that match [matchExpr] (built by toMatchExpression), best first, outside [excludeSession]. */
    @Synchronized
    override fun search(matchExpr: String, limit: Int, excludeSession: Long?): List<Hit> {
        val sql = "SELECT m.id, m.session_id, m.role, m.text, m.when_ms, s.title FROM msg_fts f " +
            "JOIN messages m ON m.id = f.rowid JOIN sessions s ON s.id = m.session_id " +
            "WHERE msg_fts MATCH ? AND m.role = 'user' AND m.session_id != ? ORDER BY bm25(msg_fts) LIMIT ?"
        return read(sql, matchExpr, excludeSession ?: -1L, limit).use { c ->
            buildList { while (c.moveToNext()) add(Hit(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getLong(4), c.getString(5))) }
        }
    }

    @Synchronized
    override fun facts(): List<Fact> =
        read("SELECT id, text, source, confidence FROM facts ORDER BY id").use { c ->
            buildList { while (c.moveToNext()) add(Fact(c.getLong(0), c.getString(1), c.getString(2), c.getDouble(3))) }
        }

    /** Adds a fact when [ProfilePolicy] allows it; the result says why not. */
    @Synchronized
    fun addFact(text: String, source: String, nowMs: Long): Admission {
        val verdict = ProfilePolicy.admit(facts(), text, source)
        if (verdict is Admission.Ok) {
            db().execSQL(
                "INSERT INTO facts(text, source, confidence, created_ms) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(verdict.text, verdict.source, verdict.confidence, nowMs),
            )
        }
        return verdict
    }

    /** Replaces a fact's text; its source becomes "edited". */
    @Synchronized
    fun editFact(id: Long, text: String): Boolean {
        val clean = ProfilePolicy.clean(text)
        if (clean.isEmpty()) return false
        db().execSQL("UPDATE facts SET text = ?, source = ? WHERE id = ?", arrayOf<Any>(clean, ProfilePolicy.SOURCE_EDITED, id))
        // Its moved copy in Your Story (if it has one) reads the same.
        play().editLegacy(id, clean)
        return true
    }

    @Synchronized
    fun sessions(): List<SessionInfo> =
        read(
            "SELECT s.id, s.title, s.started_ms, (SELECT COUNT(*) FROM messages m WHERE m.session_id = s.id) FROM sessions s " +
                "WHERE EXISTS (SELECT 1 FROM messages m WHERE m.session_id = s.id) ORDER BY s.started_ms DESC",
        ).use { c -> buildList { while (c.moveToNext()) add(SessionInfo(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3))) } }

    @Synchronized
    fun messages(sessionId: Long): List<StoredMessage> =
        read("SELECT id, role, text, when_ms FROM messages WHERE session_id = ? ORDER BY id", sessionId).use { c ->
            buildList { while (c.moveToNext()) add(StoredMessage(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3))) }
        }

    @Synchronized
    fun forgetFact(id: Long) {
        forgets++
        // The moved copy in Your Story goes with it (and its ops lose their words); that forget compacts the file itself.
        val copy = play().forgetLegacy(id)
        db().execSQL("DELETE FROM facts WHERE id = ?", arrayOf<Any>(id))
        if (copy !is Outcome.Accepted) compact()
    }

    @Synchronized
    fun forgetMessage(id: Long) {
        forgets++
        val d = db()
        val session = scalar("SELECT session_id FROM messages WHERE id = ?", id)
        d.beginTransaction()
        try {
            d.execSQL("DELETE FROM msg_fts WHERE rowid = ?", arrayOf<Any>(id))
            d.execSQL("DELETE FROM messages WHERE id = ?", arrayOf<Any>(id))
            // The chat's title is the start of its first message; it must not outlive that message.
            val first = read("SELECT text FROM messages WHERE session_id = ? AND role = 'user' ORDER BY id LIMIT 1", session)
                .use { if (it.moveToFirst()) it.getString(0) else "" }
            d.execSQL("UPDATE sessions SET title = ? WHERE id = ?", arrayOf<Any>(titleFrom(first), session))
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        compact()
        told(Forgot.Message(id))
    }

    @Synchronized
    fun forgetSession(id: Long) {
        forgets++
        val d = db()
        d.beginTransaction()
        try {
            d.execSQL("DELETE FROM msg_fts WHERE rowid IN (SELECT id FROM messages WHERE session_id = ?)", arrayOf<Any>(id))
            d.execSQL("DELETE FROM messages WHERE session_id = ?", arrayOf<Any>(id))
            d.execSQL("DELETE FROM sessions WHERE id = ?", arrayOf<Any>(id))
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        compact()
        told(Forgot.Session(id))
    }

    /** Deletes the encrypted file and the key that opens it. A new empty memory starts on the next use, under a new key. */
    @Synchronized
    fun forgetEverything() {
        forgets++
        open?.close()
        open = null
        for (suffix in listOf("", "-journal", "-wal", "-shm")) File(file.path + suffix).delete()
        vault.destroy()
        told(Forgot.Everything)
    }

    /** Rewrites the file after a delete: merges the full-text segments, then vacuums, so the removed text is not left behind. */
    internal fun compact() {
        val d = db()
        d.execSQL("INSERT INTO msg_fts(msg_fts) VALUES ('optimize')")
        d.execSQL("INSERT INTO ${PlaySchema.FTS}(${PlaySchema.FTS}) VALUES ('optimize')")
        d.execSQL("VACUUM")
    }

    @Synchronized
    fun close() {
        open?.close()
        open = null
    }

    companion object {
        const val DB_NAME = "gnomon_memory.db"
        private const val TITLE_CHARS = 48

        /** A chat's title: the start of its first message, on one line. */
        internal fun titleFrom(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(TITLE_CHARS)

        @Volatile private var shared: MemoryStore? = null

        /** The one store of the app process. */
        fun forContext(context: Context): MemoryStore =
            shared ?: synchronized(this) { shared ?: MemoryStore(context.applicationContext).also { shared = it } }
    }
}
