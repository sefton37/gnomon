package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class LearnerStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").also { it.init(256) }.generateKey()

    private class FixedKeys(private val key: SecretKey?) : KeyProvider {
        override fun key(): SecretKey? = key
    }

    private fun store(key: SecretKey? = KEY, name: String = "learner.bin") =
        LearnerStore.forFile(java.io.File(tmp.root, name), FixedKeys(key))

    private val KEY: SecretKey = newKey()

    private fun teachEverything(l: Learner, planted: NotifInfo) {
        l.observePosted(listOf(planted), NOW)
        l.onOpen(planted, NOW)
        l.onSwipe(planted)
        l.onExpire(planted)
        l.notImportant(planted)
        l.alwaysShow(planted)
        l.markInner(planted)
        l.noteSurfaced(listOf(planted.key))
    }

    @Test
    fun storedFileHoldsNoPlantedText() {
        val s = store()
        val planted = info(
            "planted", pkg = "pkg.notes", channel = "chan1", sender = "planted sender name", conversation = true,
            title = "PLANTED-TITLE-ΩΩ", text = "PLANTED-BODY-secret words",
        )
        teachEverything(Learner(s), planted)
        val raw = java.io.File(tmp.root, "learner.bin").readBytes()
        val plain = s.plaintext()
        assertTrue("a file was written", raw.isNotEmpty() && plain != null)
        for (needle in listOf("PLANTED-TITLE", "PLANTED-BODY", "secret words", "planted sender")) {
            assertFalse("file bytes hold '$needle'", String(raw, Charsets.ISO_8859_1).contains(needle))
            assertFalse("decrypted state holds '$needle'", plain!!.contains(needle))
        }
        // Ciphertext, not text: the package and channel identifiers are not readable in the file either.
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("pkg.notes"))
        assertTrue(plain!!.contains("pkg.notes"))
    }

    @Test
    fun storedSchemaHasOnlyKeysAndNumbers() {
        val s = store()
        teachEverything(Learner(s), info("p", pkg = "pkg.notes", channel = "chan1", sender = "someone", conversation = true))
        val lines = s.plaintext()!!.lines().filter { it.isNotBlank() }
        val keyColumns = mapOf("app" to 1, "chan" to 2, "person" to 3, "pin-always" to 2, "pin-inner" to 2, "counter" to 1)
        val hex = Regex("[0-9a-f]{16}")
        var records = 0
        for (line in lines.drop(1)) {
            val f = line.split('\t')
            val kind = f[0]
            if (kind == "salt") {
                assertTrue(f.size == 2 && f[1].matches(Regex("[0-9a-f]{32}")))
                continue
            }
            val keys = keyColumns[kind] ?: error("unknown record kind '$kind' in: $line")
            records++
            for ((i, field) in f.drop(1).withIndex()) {
                if (i < keys) {
                    if (kind == "person" && i == 2) assertTrue("person key is a hash: $field", hex.matches(field))
                    if (kind == "pin-inner" && i == 1) assertTrue("person key is a hash: $field", hex.matches(field))
                } else if (field != "-" && !field.contains(',')) {
                    assertTrue("'$field' in $kind is a number", field.toDoubleOrNull() != null)
                } else if (field.contains(',')) {
                    assertTrue(field.split(',').all { it.toLongOrNull() != null })
                }
            }
        }
        assertTrue("records written: $records", records >= 6)
        assertEquals("gnomon-learner\t1", lines.first())
    }

    @Test
    fun corruptOrWrongKeyFileStartsFresh() {
        val good = store()
        teachEverything(Learner(good), info("p", sender = "someone", conversation = true))
        val file = java.io.File(tmp.root, "learner.bin")
        val bytes = file.readBytes()
        val probe = info("probe", sender = "someone", conversation = true)
        val cases = mapOf(
            "garbage" to { file.writeBytes(ByteArray(300) { (it * 31).toByte() }); store() },
            "truncated" to { file.writeBytes(bytes.copyOf(bytes.size / 2)); store() },
            "empty" to { file.writeBytes(ByteArray(0)); store() },
            "flipped" to { file.writeBytes(bytes.copyOf().also { it[it.size - 3] = (it[it.size - 3] + 1).toByte() }); store() },
            "wrong key" to { file.writeBytes(bytes); store(newKey()) },
            "no key" to { file.writeBytes(bytes); store(null) },
        )
        for ((name, make) in cases) {
            val fresh = Learner(make())
            assertEquals("$name starts at the reference", Elo.REFERENCE, fresh.channelRating(probe), 0.0)
            assertTrue("$name still works", fresh.decide(probe, NOW).score in 0.0..1.0)
            fresh.onOpen(probe, NOW)
            assertTrue(fresh.channelRating(probe) > Elo.REFERENCE)
        }
    }

    @Test
    fun personHashIsSaltedPerInstall() {
        val a = store(name = "a.bin")
        val b = store(name = "b.bin")
        val la = Learner(a)
        val lb = Learner(b)
        assertNotEquals(la.saltHex(), lb.saltHex())
        val sender = PersonKey.normalise("ada")
        assertNotEquals(PersonKey.hash(la.saltBytes(), sender), PersonKey.hash(lb.saltBytes(), sender))
        assertEquals(PersonKey.hash(la.saltBytes(), sender), PersonKey.hash(la.saltBytes(), sender))
        assertTrue(PersonKey.hash(la.saltBytes(), sender).matches(Regex("[0-9a-f]{16}")))
    }

    @Test
    fun resetForgetsEverything() {
        val s = store()
        val l = Learner(s)
        val item = info("p", sender = "someone", conversation = true)
        teachEverything(l, item)
        assertTrue(java.io.File(tmp.root, "learner.bin").exists())
        val saltBefore = l.saltHex()
        l.reset()
        assertFalse("the file is gone", java.io.File(tmp.root, "learner.bin").exists())
        assertEquals(Elo.REFERENCE, l.channelRating(item), 0.0)
        assertEquals(Elo.REFERENCE, l.personRating(item), 0.0)
        assertEquals(InnerTag.NONE, l.innerTag(item))
        assertTrue(l.summary().isEmpty())
        assertEquals(0, l.counters().taught)
        assertNotEquals("a reset starts a new salt", saltBefore, l.saltHex())
        assertEquals(Elo.REFERENCE, Learner(store()).channelRating(item), 0.0)
    }

    @Test
    fun stateSurvivesRestart() {
        val l = Learner(store())
        val item = info("p", pkg = "pkg.mail", channel = "inbox", sender = "someone", conversation = true)
        l.observePosted(listOf(item), NOW)
        l.onOpen(item, NOW)
        l.alwaysShow(info("q", pkg = "pkg.shop", channel = "orders"))
        l.markInner(item)
        l.noteSurfaced(listOf("p"))
        val rating = l.channelRating(item)
        val person = l.personRating(item)
        // A new process: a new store over the same file, and a new learner over it.
        val again = Learner(store())
        assertEquals(rating, again.channelRating(item), 0.0)
        assertEquals(person, again.personRating(item), 0.0)
        assertEquals(InnerTag.MARKED, again.innerTag(item))
        assertTrue(again.decide(info("z", pkg = "pkg.shop", channel = "orders"), NOW).surface)
        assertEquals(l.saltHex(), again.saltHex())
        assertEquals(l.counters(), again.counters())
        assertEquals(l.summary(), again.summary())
    }
}
