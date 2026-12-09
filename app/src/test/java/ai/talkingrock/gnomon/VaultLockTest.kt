package ai.talkingrock.gnomon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultLockTest {
    private var now = 1_000_000L
    private val vault = Vault(clock = { now }, inactivityMs = 60_000L)

    private class Counter : Vault.Lockable {
        var locks = 0
        override fun lockNow() { locks++ }
    }

    @Test
    fun aNewVaultIsLocked() {
        assertFalse(vault.isOpen())
        assertNull(vault.key())
    }

    @Test
    fun unlockOpensAndHandsOutTheKey() {
        vault.unlock(byteArrayOf(1, 2, 3))
        assertTrue(vault.isOpen())
        assertArrayEquals(byteArrayOf(1, 2, 3), vault.key())
    }

    @Test
    fun inactivityLocksAndDropsTheKeyHandle() {
        val held = byteArrayOf(9, 9, 9)
        vault.unlock(held)
        now += 59_999
        assertTrue(vault.isOpen())
        now += 2
        assertFalse(vault.isOpen())
        assertNull(vault.key())
        assertArrayEquals(byteArrayOf(0, 0, 0), held)
    }

    @Test
    fun touchExtendsTheWindow() {
        vault.unlock(byteArrayOf(1))
        now += 50_000
        vault.touch()
        now += 50_000
        assertTrue(vault.isOpen())
    }

    @Test
    fun screenOffLocksAtOnceAndTellsTheCaches() {
        val cache = Counter()
        vault.register(cache)
        vault.unlock(byteArrayOf(1))
        vault.onScreenOff()
        assertFalse(vault.isOpen())
        assertEquals(1, cache.locks)
    }

    @Test
    fun lockNowDropsTheDecryptedCachesOnceAndIsIdempotent() {
        val a = Counter()
        val b = Counter()
        vault.register(a)
        vault.register(b)
        vault.unlock(byteArrayOf(1))
        vault.lockNow()
        vault.lockNow()
        assertEquals(1, a.locks)
        assertEquals(1, b.locks)
        assertFalse(vault.isOpen())
    }

    @Test
    fun aFailingCacheNeverStopsTheOthersFromLocking() {
        val after = Counter()
        vault.register(object : Vault.Lockable { override fun lockNow() = throw IllegalStateException("x") })
        vault.register(after)
        vault.unlock(byteArrayOf(1))
        vault.lockNow()
        assertEquals(1, after.locks)
        assertFalse(vault.isOpen())
    }

    @Test
    fun aWindowOfZeroMeansEveryOpenNeedsTheCredential() {
        val strict = Vault(clock = { now }, inactivityMs = 0L)
        strict.unlock(byteArrayOf(1))
        now += 1
        assertFalse(strict.isOpen())
    }

    // An answer being written is activity: the person is waiting, not idle. The emulator takes minutes to answer, and the
    // 60 s window used to close the chat (and free the model) in the middle of it.
    @Test
    fun anAnswerBeingWrittenHoldsTheVaultOpenPastTheWindow() {
        vault.unlock(byteArrayOf(1))
        val hold = vault.beginWork()
        now += 10 * 60_000
        assertTrue(vault.isOpen())
        assertTrue(vault.key() != null)
        vault.endWork(hold)
        // The window starts when the work ends, not when the person last touched the screen.
        now += 59_999
        assertTrue(vault.isOpen())
        now += 2
        assertFalse(vault.isOpen())
    }

    @Test
    fun theScreenTurningOffStillLocksDuringAnAnswer() {
        val cache = Counter()
        vault.register(cache)
        vault.unlock(byteArrayOf(1))
        vault.beginWork()
        vault.onScreenOff()
        assertFalse(vault.isOpen())
        assertEquals(1, cache.locks)
    }

    @Test
    fun lockNowStillLocksDuringAnAnswerAndALateEndDoesNotHoldTheNextSession() {
        vault.unlock(byteArrayOf(1))
        val old = vault.beginWork()
        vault.lockNow()
        assertFalse(vault.isOpen())
        vault.unlock(byteArrayOf(2))
        vault.endWork(old)
        now += 60_001
        assertFalse(vault.isOpen())
        // And the old hold never pinned the new session open in the first place.
        vault.unlock(byteArrayOf(3))
        now += 60_001
        assertFalse(vault.isOpen())
    }

    @Test
    fun workBegunWhileLockedHoldsNothing() {
        val hold = vault.beginWork()
        vault.unlock(byteArrayOf(1))
        now += 60_001
        assertFalse(vault.isOpen())
        vault.endWork(hold)
    }

    @Test
    fun twoAnswersInFlightHoldUntilBothEnd() {
        vault.unlock(byteArrayOf(1))
        val a = vault.beginWork()
        val b = vault.beginWork()
        vault.endWork(a)
        now += 5 * 60_000
        assertTrue(vault.isOpen())
        vault.endWork(b)
        now += 60_001
        assertFalse(vault.isOpen())
    }

    @Test
    fun aWindowOfZeroIsNotHeldOpenByAnAnswer() {
        val strict = Vault(clock = { now }, inactivityMs = 0L)
        strict.unlock(byteArrayOf(1))
        strict.beginWork()
        now += 1
        assertFalse(strict.isOpen())
    }
}
