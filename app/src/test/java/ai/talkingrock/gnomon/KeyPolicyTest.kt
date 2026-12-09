package ai.talkingrock.gnomon

import android.security.keystore.StrongBoxUnavailableException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KeyPolicyTest {
    private fun aes(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun learnerKeyIsAes256GcmWithRandomisedIvRequired() {
        val p = KeyPolicy.learner()
        assertEquals(256, p.sizeBits)
        assertEquals("GCM", p.blockMode)
        assertTrue(p.randomizedEncryptionRequired)
    }

    @Test
    fun strongBoxIsRequestedFirst() {
        val asked = mutableListOf<Boolean>()
        KeyPolicy.generate(KeyPolicy.learner()) { _, strongBox -> asked += strongBox; aes() }
        assertEquals(listOf(true), asked)
    }

    @Test
    fun strongBoxUnavailableFallsBackToTheTeeOnce() {
        val asked = mutableListOf<Boolean>()
        val made = KeyPolicy.generate(KeyPolicy.learner()) { _, strongBox ->
            asked += strongBox
            if (strongBox) throw StrongBoxUnavailableException() else aes()
        }
        assertEquals(listOf(true, false), asked)
        assertEquals(KeyPolicy.Level.TEE, made.second)
    }

    @Test
    fun anyOtherFailureIsNotSwallowedByTheFallback() {
        try {
            KeyPolicy.generate(KeyPolicy.learner()) { _, _ -> throw IllegalStateException("boom") }
            fail("expected the failure to propagate")
        } catch (_: IllegalStateException) {
            // Right: only StrongBoxUnavailable earns a second try.
        }
    }

    @Test
    fun learnerKeyIsNotBoundToUnlockedDevice() {
        // The listener writes the learner file while the phone is locked, so the key must work then.
        assertFalse(KeyPolicy.learner().unlockedDeviceRequired)
        assertFalse(KeyPolicy.learner().userAuthRequired)
    }

    @Test
    fun vaultKeyIsUserAuthBoundWithAWindowOfAtMost30Seconds() {
        val p = KeyPolicy.vault(deviceSecure = true)
        assertTrue(p.userAuthRequired)
        assertTrue(p.authValiditySeconds in 1..30)
        assertTrue(KeyPolicy.VAULT_WINDOW_SECONDS <= 30)
    }

    @Test
    fun vaultKeyIsInvalidatedByNewBiometricEnrolment() {
        assertTrue(KeyPolicy.vault(deviceSecure = true).invalidatedByBiometricEnrollment)
    }

    @Test
    fun withNoScreenLockTheVaultKeyDropsAuthButStaysEncrypted() {
        val p = KeyPolicy.vault(deviceSecure = false)
        assertFalse(p.userAuthRequired)
        assertEquals(256, p.sizeBits)
    }

    @Test
    fun aliasesAreDistinctAndListedForPanic() {
        assertNotEquals(KeyPolicy.learner().alias, KeyPolicy.vault(true).alias)
        val all = KeyPolicy.allAliases()
        assertTrue(all.containsAll(listOf(KeyPolicy.learner().alias, KeyPolicy.vault(true).alias, KeyPolicy.LEGACY_MEMORY_ALIAS)))
        assertEquals(all.size, all.toSet().size)
    }
}
