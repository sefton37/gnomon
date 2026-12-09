package ai.talkingrock.gnomon

import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SecureStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Keys(var key: SecretKey?) : KeyProvider {
        override fun key(): SecretKey? = key
    }

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val keys = Keys(newKey())
    private fun store(name: String, file: String = name) = SecureStore(File(tmp.root, file), keys, name, 1)

    @Test
    fun writeThenReadReturnsTheBytes() {
        val s = store("learner")
        assertTrue(s.write("hello".toByteArray()))
        assertArrayEquals("hello".toByteArray(), s.read())
    }

    @Test
    fun sentinelPlaintextIsAbsentFromTheBytesAndPresentInTheControl() {
        val sentinel = "SENTINEL-" + "plain-" + "0042"
        val s = store("learner")
        s.write(sentinel.toByteArray())
        val sealed = File(tmp.root, "learner").readBytes()
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains(sentinel))
        // Control: the same search finds the sentinel in a plain file, so the assertion above can fail.
        val plain = File(tmp.root, "plain.txt").also { it.writeText(sentinel) }.readBytes()
        assertTrue(String(plain, Charsets.ISO_8859_1).contains(sentinel))
    }

    @Test
    fun aFileSwappedInFromAnotherStoreOfTheSameKeyFailsTheAadCheck() {
        store("learner").write("one".toByteArray())
        store("layout").write("two".toByteArray())
        File(tmp.root, "layout").writeBytes(File(tmp.root, "learner").readBytes())
        assertNull(store("layout").read())
    }

    @Test
    fun aVersionRolledBackToAnOlderStoreVersionFailsTheAadCheck() {
        SecureStore(File(tmp.root, "f"), keys, "learner", 1).write("old".toByteArray())
        assertNull(SecureStore(File(tmp.root, "f"), keys, "learner", 2).read())
    }

    @Test
    fun truncatedAndCorruptFilesGiveFreshStateAndNeverThrow() {
        val s = store("learner")
        s.write("hello world".toByteArray())
        val f = File(tmp.root, "learner")
        val full = f.readBytes()
        f.writeBytes(full.copyOf(full.size - 3))
        assertNull(s.read())
        f.writeBytes(ByteArray(40) { 7 })
        assertNull(s.read())
        f.writeBytes(ByteArray(0))
        assertNull(s.read())
    }

    @Test
    fun aLostKeyReadsAsFreshStateAndNeverFallsBackToPlaintext() {
        val s = store("learner")
        s.write("secret".toByteArray())
        keys.key = null
        assertNull(s.read())
        assertFalse(s.write("again".toByteArray()))
        assertEquals(false, String(File(tmp.root, "learner").readBytes(), Charsets.ISO_8859_1).contains("again"))
        keys.key = newKey()
        assertNull(store("learner").read())
    }

    @Test
    fun wipeDeletesTheFileAndItsTemporary() {
        val s = store("learner")
        s.write("x".toByteArray())
        File(tmp.root, "learner.tmp").writeText("leftover")
        s.wipe()
        assertFalse(File(tmp.root, "learner").exists())
        assertFalse(File(tmp.root, "learner.tmp").exists())
        assertNotNull(s)
    }

    @Test
    fun twoWritesOfTheSameBytesUseDifferentIvs() {
        val s = store("learner")
        s.write("same".toByteArray())
        val a = File(tmp.root, "learner").readBytes()
        s.write("same".toByteArray())
        val b = File(tmp.root, "learner").readBytes()
        assertFalse(a.contentEquals(b))
    }
}
