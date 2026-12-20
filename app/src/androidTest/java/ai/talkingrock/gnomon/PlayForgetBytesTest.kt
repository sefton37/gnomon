package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.KeyVault
import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.memory.ProfilePolicy
import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.Rung
import android.content.Context
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Spec K1 (S31), DoD-5: the Play's forget on the REAL SQLCipher file, read the way an attacker holding the key would read it: the
 * file's pages as they sit on disk, decrypted one by one (free pages, the -wal's frames and the -journal's records included).
 * A logical copy (sqlcipher_export) would hide exactly what this test is for, because it never contains a free page.
 *
 * Three controls keep the zeros honest: (1) the decrypter proves itself on page 1 (the SQLite header it must produce); (2) the
 * planted string is found in the live file before the forget; (3) on a scratch database the same decrypter finds the string in a
 * page that was freed with secure_delete OFF, and finds none after a VACUUM, so it can see what a forget could leave behind.
 * The claim is about SQLite file bytes, not flash (wear levelling can keep old blocks; this test cannot see them and says so).
 * The hit counts are sent out as PLAY_FORGET_HITS for make e2e-store to print.
 */
class PlayForgetBytesTest {
    private lateinit var context: Context
    private lateinit var store: MemoryStore
    private val planted = "zxqplayforgetcanary"

    // Not 0, -1 or -2: those are the runner's own pass and fail codes, and make e2e-store counts them as tests.
    private val HITS_STATUS_CODE = 3

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        MemoryStore(context).forgetEverything()
        store = MemoryStore(context)
    }

    @After
    fun tearDown() {
        store.forgetEverything()
        File(context.cacheDir, "detector.db").parentFile?.listFiles()?.filter { it.name.startsWith("detector.db") }?.forEach { it.delete() }
    }

    private fun dbFile() = File(context.noBackupFilesDir, MemoryStore.DB_NAME)

    // ---- the page reader -----------------------------------------------------------------------------------------------

    /**
     * SQLCipher 4's own layout: the key is PBKDF2-HMAC-SHA512 (256000 rounds) of the passphrase and the salt in the file's first
     * 16 bytes; a 4096-byte page keeps 80 reserved bytes at its end (16 of IV, then the HMAC); the rest is AES-256-CBC. Page 1's
     * first 16 bytes are the salt, not ciphertext.
     */
    private class Pages(private val passphrase: ByteArray) {
        private var salt: ByteArray? = null
        private var key: ByteArray? = null

        private fun keyFor(s: ByteArray): ByteArray {
            if (salt?.contentEquals(s) == true) return key!!
            val mac = Mac.getInstance("HmacSHA512").apply { init(SecretKeySpec(passphrase, "HmacSHA512")) }
            mac.update(s); mac.update(byteArrayOf(0, 0, 0, 1))
            var u = mac.doFinal()
            val t = u.copyOf()
            repeat(KDF_ROUNDS - 1) { u = mac.doFinal(u); for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte() }
            salt = s; key = t.copyOf(32)
            return key!!
        }

        /** The plain bytes of one stored page image ([page] is PAGE bytes), or the page unchanged when it is all zero (never written). */
        fun open(page: ByteArray, first: Boolean, s: ByteArray): ByteArray {
            if (page.all { it == 0.toByte() }) return page
            val from = if (first) 16 else 0
            val end = PAGE - RESERVE
            val c = Cipher.getInstance("AES/CBC/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyFor(s), "AES"), IvParameterSpec(page, end, 16))
            return c.doFinal(page, from, end - from)
        }

        /** Every page of the main file, decrypted, with page 1 checked to be a SQLite header: a wrong key or layout fails loudly, not as zero hits. */
        fun main(file: File): ByteArray {
            val raw = if (file.exists()) file.readBytes() else return ByteArray(0)
            if (raw.size < PAGE) return ByteArray(0)
            val s = raw.copyOfRange(0, 16)
            val out = java.io.ByteArrayOutputStream()
            for (n in 0 until raw.size / PAGE) {
                out.write(open(raw.copyOfRange(n * PAGE, (n + 1) * PAGE), n == 0, s).also { plain ->
                    if (n == 0) {
                        // Offsets 0..15 of the plain header were the salt; 16-17 are the page size, 20 the reserved bytes per page.
                        assertEquals("page 1 decrypts to a SQLite header (page size)", PAGE, ByteBuffer.wrap(plain, 0, 2).short.toInt() and 0xffff)
                        assertEquals("page 1 decrypts to a SQLite header (reserve)", RESERVE, plain[4].toInt() and 0xff)
                    }
                })
            }
            return out.toByteArray()
        }

        /** The -wal's frames (32-byte header, then 24 + PAGE each), every one, valid or left over from before the last checkpoint. */
        fun wal(file: File, mainFile: File): ByteArray {
            if (!file.exists() || !mainFile.exists()) return ByteArray(0)
            val raw = file.readBytes()
            val s = mainFile.inputStream().use { i -> ByteArray(16).also { i.read(it) } }
            val out = java.io.ByteArrayOutputStream()
            var at = 32
            while (at + 24 + PAGE <= raw.size) {
                val pgno = ByteBuffer.wrap(raw, at, 4).int
                out.write(open(raw.copyOfRange(at + 24, at + 24 + PAGE), pgno == 1, s))
                at += 24 + PAGE
            }
            return out.toByteArray()
        }

        /** The -journal's records (a header sector, then 4 + PAGE + 4 each). */
        fun journal(file: File, mainFile: File): ByteArray {
            if (!file.exists() || !mainFile.exists()) return ByteArray(0)
            val raw = file.readBytes()
            if (raw.size < 28) return ByteArray(0)
            val sector = ByteBuffer.wrap(raw, 20, 4).int.let { if (it in 512..65536) it else 512 }
            val s = mainFile.inputStream().use { i -> ByteArray(16).also { i.read(it) } }
            val out = java.io.ByteArrayOutputStream()
            var at = sector
            while (at + 4 + PAGE + 4 <= raw.size) {
                val pgno = ByteBuffer.wrap(raw, at, 4).int
                out.write(open(raw.copyOfRange(at + 4, at + 4 + PAGE), pgno == 1, s))
                at += 4 + PAGE + 4
            }
            return out.toByteArray()
        }

        companion object {
            const val PAGE = 4096
            const val RESERVE = 80
            const val KDF_ROUNDS = 256000
        }
    }

    private fun count(bytes: ByteArray): Int {
        val s = String(bytes, Charsets.ISO_8859_1)
        var n = 0
        var at = s.indexOf(planted)
        while (at >= 0) { n++; at = s.indexOf(planted, at + 1) }
        return n
    }

    private fun side(suffix: String) = File(dbFile().path + suffix)

    /** Hits in the main file, the -wal and the -journal as they sit on disk right now (the store stays open). */
    private fun onDisk(pages: Pages): Triple<Int, Int, Int> =
        Triple(count(pages.main(dbFile())), count(pages.wal(side("-wal"), dbFile())), count(pages.journal(side("-journal"), dbFile())))

    @Test
    fun theDetectorSeesAFreedPageAndAVacuumClearsIt() {
        System.loadLibrary("sqlcipher")
        val key = KeyVault(context).key()
        val scratch = File(context.cacheDir, "detector.db").also { f -> f.parentFile?.listFiles()?.filter { it.name.startsWith("detector.db") }?.forEach { it.delete() } }
        var d = SQLiteDatabase.openOrCreateDatabase(scratch, key, null, null, null)
        d.query("PRAGMA secure_delete = OFF").use { it.moveToFirst() }
        d.query("PRAGMA journal_mode = DELETE").use { it.moveToFirst() }
        d.execSQL("CREATE TABLE t(x TEXT)")
        d.execSQL("INSERT INTO t(x) VALUES (?)", arrayOf<Any>("remember $planted please"))
        val pages = Pages(key)
        d.close()
        assertTrue("positive control: the planted text is in a live page", count(pages.main(scratch)) > 0)
        d = SQLiteDatabase.openOrCreateDatabase(scratch, key, null, null, null)
        d.query("PRAGMA secure_delete = OFF").use { it.moveToFirst() }
        d.execSQL("DROP TABLE t")
        d.close()
        val freed = count(pages.main(scratch))
        assertTrue("the detector sees the text in a FREED page (a logical copy would not): $freed", freed > 0)
        d = SQLiteDatabase.openOrCreateDatabase(scratch, key, null, null, null)
        d.execSQL("VACUUM")
        d.close()
        assertEquals("and a VACUUM leaves none", 0, count(pages.main(scratch)))
    }

    @Test
    fun forgetLeavesNoPlantedBytesInDbWalOrJournal() {
        val play = store.play()
        val made = play.referee.create(PlayDraft.Fact(0L, "My locker code is $planted"), Rung.SIGNED, Actor.USER, "you-typed") as Outcome.Accepted
        // A second write so the words are in the log twice and in the full-text index; and a chat answer that quoted the card
        // (recall stores the card's words as the assistant's line), which the forget has to reach as well.
        play.referee.update(PlayKind.FACT, made.entityId, made.version, PlayDraft.Fact(0L, "My locker code is $planted, row 2"), Rung.SIGNED, Actor.USER) as Outcome.Accepted
        play.referee.signedStoryFactForTest("I keep bees")
        val sid = store.startSession(1L)
        store.addMessage(sid, "user", "what is my locker code", 2L)
        store.addMessage(sid, "assistant", "My locker code is $planted, row 2", 3L)
        store.addMessage(sid, "assistant", "I keep bees", 4L)

        val pages = Pages(KeyVault(context).key())
        val (b0, b1, b2) = onDisk(pages)
        val before = b0 + b1 + b2
        assertTrue("positive control: the planted string is in the file's pages before the forget (db=$b0 wal=$b1 journal=$b2)", before > 0)

        assertTrue(play.referee.forget(PlayKind.FACT, made.entityId) is Outcome.Accepted)

        val (db, wal, journal) = onDisk(pages)
        val walBytes = side("-wal").let { if (it.exists()) it.length() else 0L }
        val line = "before_db=$b0 before_wal=$b1 before_journal=$b2 after_db=$db after_wal=$wal after_journal=$journal wal_file_bytes=$walBytes " +
            "scope=sqlite-file-bytes-decrypted-page-by-page-not-flash"
        InstrumentationRegistry.getInstrumentation().sendStatus(HITS_STATUS_CODE, Bundle().apply { putString("PLAY_FORGET_HITS", line) })
        assertEquals("main file pages: $line", 0, db)
        assertEquals("-wal frames: $line", 0, wal)
        assertEquals("-journal records: $line", 0, journal)
        assertEquals("the chat answer that quoted the card is gone, the unrelated one stays",
            listOf("what is my locker code" to "user", "I keep bees" to "assistant"), store.messages(sid).map { it.text to it.role })
        assertTrue("an unrelated card survives", String(pages.main(dbFile()), Charsets.ISO_8859_1).contains("I keep bees"))
        assertEquals(0, play.search("\"$planted\"", 8).size)
    }

    @Test
    fun theKernelSharesTheStoresFileAndMigratesItsFacts() {
        // The Play lives in the chat memory's own encrypted file: one key, one compact. The legacy facts table feeds it.
        store.addFact("I live in Duluth", ProfilePolicy.SOURCE_TYPED, 1L)
        val play = store.play()
        assertEquals(1, play.migrateLegacyFacts().migrated)
        assertEquals(listOf("I live in Duluth"), play.facts(0L).map { it.text })
        assertEquals("the legacy table is kept", 1, store.facts().size)
        store.close()
        assertEquals("what was migrated is on disk, not in the object", listOf("I live in Duluth"), MemoryStore(context).play().facts(0L).map { it.text })
    }
}

/** androidTest cannot see the unit-test helpers, so the one it needs is here. */
private fun ai.talkingrock.gnomon.play.PlayReferee.signedStoryFactForTest(text: String) =
    create(PlayDraft.Fact(0L, text), Rung.SIGNED, Actor.USER, "you-typed") as Outcome.Accepted
