package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.OpenMemory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** What Lock now does to the open chat memory, on plain objects: the native SQLCipher library cannot load on the JVM. */
class MemoryLockTest {
    private class Handle : AutoCloseable {
        var closed = 0
        override fun close() { closed++ }
    }

    @Test
    fun closingDropsTheHandleAndZeroesThePassphrase() {
        val handle = Handle()
        val pass = byteArrayOf(1, 2, 3, 4)
        OpenMemory(handle, pass).close()
        assertEquals(1, handle.closed)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), pass)
    }

    @Test
    fun aHandleThatFailsToCloseStillLeavesNoPassphrase() {
        val pass = byteArrayOf(9, 9)
        val bad = AutoCloseable { throw IllegalStateException("x") }
        try {
            OpenMemory(bad, pass).close()
        } catch (_: IllegalStateException) {
            // expected
        }
        assertArrayEquals(byteArrayOf(0, 0), pass)
    }

    @Test
    fun theVaultLockReachesAnOpenMemory() {
        val handle = Handle()
        val pass = byteArrayOf(7, 7)
        val open = OpenMemory(handle, pass)
        val vault = Vault(clock = { 0L })
        vault.register { open.close() }
        vault.unlock(null)
        vault.lockNow()
        assertEquals(1, handle.closed)
        assertArrayEquals(byteArrayOf(0, 0), pass)
    }
}
