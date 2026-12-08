package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.toMatchExpression
import ai.talkingrock.gnomon.memory.Admission
import ai.talkingrock.gnomon.memory.KeyVault
import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.memory.ProfilePolicy
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The encrypted memory on a real SQLCipher file with real FTS5. Every "gone" claim is checked in the DECRYPTED bytes, with
 * a positive control (the canary is found there before it is forgotten), not only in the table.
 */
class MemoryStoreTest {
    private lateinit var context: Context
    private lateinit var store: MemoryStore
    private val canary = "zxqvortex"

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        MemoryStore(context).forgetEverything()
        store = MemoryStore(context)
    }

    @After
    fun tearDown() {
        store.forgetEverything()
    }

    private fun dbFile() = File(context.noBackupFilesDir, MemoryStore.DB_NAME)

    /** The whole file with the encryption removed, as bytes: what a person holding the key would read. */
    private fun decryptedBytes(): ByteArray {
        store.close()
        System.loadLibrary("sqlcipher")
        val plain = File(context.cacheDir, "plain-export.db").also { it.delete() }
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile(), KeyVault(context).key(), null, null, null)
        db.rawExecSQL("ATTACH DATABASE '${plain.path}' AS plain KEY ''")
        db.query("SELECT sqlcipher_export('plain')").use { it.moveToFirst() }
        db.rawExecSQL("DETACH DATABASE plain")
        db.close()
        val bytes = plain.readBytes()
        plain.delete()
        return bytes
    }

    private fun contains(bytes: ByteArray, text: String): Boolean = String(bytes, Charsets.ISO_8859_1).contains(text)

    private fun say(session: Long, text: String) = store.addMessage(session, "user", text, 1_700_000_000_000L)

    @Test
    fun recallFindsWhatWasSaidAcrossReopen() {
        val s = store.startSession(1L)
        say(s, "My sister Marguerite lives in Duluth and breeds $canary beetles")
        store.close()
        val again = MemoryStore(context)
        val hits = again.search(toMatchExpression("where does Marguerite live", Locale.US)!!, 5, null)
        assertEquals(1, hits.size)
        assertTrue(hits[0].text.contains("Duluth"))
        assertEquals(emptyList<Any>(), again.search(toMatchExpression("where does Marguerite live", Locale.US)!!, 5, s))
        again.close()
    }

    @Test
    fun hostileQueryNeverThrowsOrMatchesEverything() {
        val s = store.startSession(1L)
        say(s, "plain note about gardening")
        for (q in listOf("\" OR \"1\"=\"1", "gardening AND NOT (", "NEAR(a b) * ^ :", "col:x", "-", "'; DROP TABLE messages; --")) {
            val e = toMatchExpression(q, Locale.US) ?: continue
            store.search(e, 5, null)
        }
        assertEquals(1, store.search("\"gardening\"", 5, null).size)
        assertEquals(0, store.search(toMatchExpression("\" OR \"1\"=\"1 submarine", Locale.US)!!, 5, null).size)
    }

    @Test
    fun fileIsEncryptedAtRestWithPositiveControl() {
        val s = store.startSession(1L)
        say(s, "secret plan about $canary")
        store.close()
        val raw = dbFile().readBytes()
        assertFalse("canary readable in the file on disk", contains(raw, canary))
        assertFalse("sqlite header readable in the file on disk", contains(raw.copyOf(16), "SQLite format"))
        assertTrue("control: canary missing from the decrypted bytes", contains(decryptedBytes(), canary))
    }

    @Test
    fun forgetOneMessageRemovesItFromDecryptedBytes() {
        val s = store.startSession(1L)
        val id = say(s, "message to forget $canary")
        say(s, "message to keep stays")
        store.close()
        assertTrue("control", contains(decryptedBytes(), canary))
        store.forgetMessage(id)
        val after = decryptedBytes()
        assertFalse("canary still in decrypted bytes", contains(after, canary))
        assertTrue(contains(after, "message to keep stays"))
        assertEquals(0, store.search("\"$canary\"", 5, null).size)
    }

    @Test
    fun forgetChatAndFactRemoveThemFromDecryptedBytes() {
        val s = store.startSession(1L)
        say(s, "whole chat about $canary")
        val fact = store.addFact("fact about ${canary}fact", ProfilePolicy.SOURCE_TYPED, 1L) as Admission.Ok
        store.close()
        val before = decryptedBytes()
        assertTrue("control chat", contains(before, canary))
        assertTrue("control fact", contains(before, "${canary}fact"))
        store.forgetSession(s)
        assertFalse(contains(decryptedBytes(), "whole chat about"))
        store.facts().single { it.text.contains(fact.text) }.let { store.forgetFact(it.id) }
        assertFalse(contains(decryptedBytes(), "${canary}fact"))
        assertEquals(0, store.facts().size)
    }

    @Test
    fun forgetEverythingDeletesFileAndRotatesKey() {
        val s = store.startSession(1L)
        say(s, "everything about $canary")
        store.addFact("a fact", ProfilePolicy.SOURCE_TYPED, 1L)
        val oldKey = KeyVault(context).key()
        assertTrue(dbFile().isFile)
        store.forgetEverything()
        assertFalse("file survived", dbFile().exists())
        assertFalse("key file survived", KeyVault(context).exists())
        val fresh = MemoryStore(context)
        assertEquals(0, fresh.facts().size)
        assertEquals(0, fresh.sessions().size)
        assertNotEquals("key was not rotated", oldKey.toList(), KeyVault(context).key().toList())
        fresh.close()
    }

    @Test
    fun profileCapsAtFortyAndPersists() {
        for (i in 1..ProfilePolicy.MAX_FACTS) assertTrue(store.addFact("fact number $i", ProfilePolicy.SOURCE_TYPED, i.toLong()) is Admission.Ok)
        assertTrue(store.addFact("one too many", ProfilePolicy.SOURCE_TYPED, 99L) is Admission.TooMany)
        store.close()
        val again = MemoryStore(context)
        assertEquals(40, again.facts().size)
        assertTrue(again.editFact(again.facts()[0].id, "an edited fact"))
        assertEquals(ProfilePolicy.SOURCE_EDITED, again.facts()[0].source)
        again.close()
    }
}
