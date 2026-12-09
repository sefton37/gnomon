package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.KeyVault
import ai.talkingrock.gnomon.memory.WrapKeys
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeyVaultMigrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun aes(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private class Keys(val current: SecretKey, var legacy: SecretKey?) : WrapKeys {
        var legacyDropped = 0
        var currentDropped = 0
        var currentUses = 0
        override fun current(): SecretKey { currentUses++; return current }
        override fun legacy(): SecretKey? = legacy
        override fun dropLegacy() { legacy = null; legacyDropped++ }
        override fun dropCurrent() { currentDropped++ }
    }

    /** A memory key wrapped the way Spec 655 wrapped it: IV then ciphertext, no header, under the unbound key. */
    private fun legacyBlob(wrap: SecretKey, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrap)
        return c.iv + c.doFinal(plain)
    }

    @Test
    fun aFreshVaultWrapsUnderTheCurrentKeyAndReadsBack() {
        val keys = Keys(aes(), null)
        val vault = KeyVault(tmp.root, keys)
        val k = vault.key()
        assertEquals(32, k.size)
        assertArrayEquals(k, KeyVault(tmp.root, keys).key())
        assertTrue(keys.currentUses >= 2)
    }

    @Test
    fun theWrapKeyComesFromTheKeyPolicyAliasNotTheLegacyOne() {
        assertNotEquals(KeyPolicy.LEGACY_MEMORY_ALIAS, KeyPolicy.vault(true).alias)
        assertNotEquals(KeyPolicy.learner().alias, KeyPolicy.vault(true).alias)
    }

    @Test
    fun anOldFileIsMigratedToTheCurrentKeyAndTheOldKeyIsDropped() {
        val old = aes()
        val plain = ByteArray(32).also { SecureRandom().nextBytes(it) }
        File(tmp.root, "memory.key").writeBytes(legacyBlob(old, plain))
        val keys = Keys(aes(), old)
        val got = KeyVault(tmp.root, keys).key()
        assertArrayEquals(plain, got)
        assertEquals(1, keys.legacyDropped)
        // The file is now in the new format: the old key is no longer needed to read it.
        assertArrayEquals(plain, KeyVault(tmp.root, keys).key())
        assertEquals(1, keys.legacyDropped)
    }

    @Test
    fun anOldFileWithItsKeyGoneFailsLoudlyAndIsNotReplaced() {
        File(tmp.root, "memory.key").writeBytes(legacyBlob(aes(), ByteArray(32)))
        val before = File(tmp.root, "memory.key").readBytes()
        try {
            KeyVault(tmp.root, Keys(aes(), null)).key()
            org.junit.Assert.fail("expected a failure")
        } catch (_: IllegalStateException) {
            // Right: a lost key reads as an error, never as a fresh key over the old data.
        }
        assertArrayEquals(before, File(tmp.root, "memory.key").readBytes())
    }

    @Test
    fun aMigrationThatNeedsAuthAndFailsLeavesTheOldFileAndKeyInPlace() {
        val old = aes()
        File(tmp.root, "memory.key").writeBytes(legacyBlob(old, ByteArray(32) { 5 }))
        val needsAuth = object : WrapKeys {
            override fun current(): SecretKey = throw SecurityException("user not authenticated")
            override fun legacy(): SecretKey? = old
            override fun dropLegacy() = throw AssertionError("the old key must survive a failed migration")
            override fun dropCurrent() {}
        }
        try {
            KeyVault(tmp.root, needsAuth).key()
            org.junit.Assert.fail("expected the failure to propagate")
        } catch (_: SecurityException) {
            // expected
        }
        assertTrue(File(tmp.root, "memory.key").isFile)
    }

    @Test
    fun destroyRemovesTheFileAndBothKeys() {
        val keys = Keys(aes(), aes())
        val vault = KeyVault(tmp.root, keys)
        vault.key()
        assertTrue(vault.exists())
        vault.destroy()
        assertFalse(vault.exists())
        assertEquals(1, keys.legacyDropped)
        assertEquals(1, keys.currentDropped)
    }
}
