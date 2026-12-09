package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.memory.Admission
import ai.talkingrock.gnomon.memory.Fact
import ai.talkingrock.gnomon.memory.GatedMemory
import ai.talkingrock.gnomon.memory.Hit
import ai.talkingrock.gnomon.memory.MemoryPort
import ai.talkingrock.gnomon.memory.ProfilePolicy
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolGateTest {
    private class Recording : MemoryPort {
        var writes = 0
        override fun startSession(whenMs: Long): Long = 1L
        override fun addMessage(sessionId: Long, role: String, text: String, whenMs: Long): Long { writes++; return 7L }
        override fun search(matchExpr: String, limit: Int, excludeSession: Long?): List<Hit> = emptyList()
        override fun facts(): List<Fact> = emptyList()
        override fun addAnswer(sessionId: Long, text: String, whenMs: Long, ifGeneration: Long): Long { writes++; return 8L }
    }

    @Test
    fun aTaintedTurnCannotWriteThroughTheMemoryPort() {
        val inner = Recording()
        val gated = GatedMemory(inner)
        ToolGate.turn(tainted = true) {
            assertEquals(0L, gated.addMessage(1, "user", "x", 1))
            assertEquals(0L, gated.addAnswer(1, "x", 1, 0))
        }
        assertEquals(0, inner.writes)
    }

    @Test
    fun anUntaintedTurnWritesNormally() {
        val inner = Recording()
        val gated = GatedMemory(inner)
        ToolGate.turn(tainted = false) {
            assertEquals(7L, gated.addMessage(1, "user", "x", 1))
            assertEquals(8L, gated.addAnswer(1, "x", 1, 0))
        }
        assertEquals(2, inner.writes)
    }

    @Test
    fun readsPassThroughATaintedTurn() {
        val gated = GatedMemory(Recording())
        ToolGate.turn(tainted = true) {
            assertEquals(1L, gated.startSession(1))
            assertTrue(gated.search("q", 3, null).isEmpty())
            assertTrue(gated.facts().isEmpty())
        }
    }

    @Test
    fun theTaintEndsWithTheTurnEvenWhenItThrows() {
        try {
            ToolGate.turn(tainted = true) { throw IllegalStateException("x") }
        } catch (_: IllegalStateException) {
            // expected
        }
        assertFalse(ToolGate.isTainted())
    }

    @Test
    fun theTaintIsPerThread() {
        var other = true
        ToolGate.turn(tainted = true) {
            val t = Thread { other = ToolGate.isTainted() }
            t.start()
            t.join()
            assertTrue(ToolGate.isTainted())
        }
        assertFalse(other)
    }

    @Test
    fun factAdmissionIsRefusedInATaintedTurn() {
        val verdict = ToolGate.turn(tainted = true) { ProfilePolicy.admit(emptyList(), "I live at 1 Main St", ProfilePolicy.SOURCE_TYPED) }
        assertTrue(verdict is Admission.Tainted)
        assertTrue(ProfilePolicy.admit(emptyList(), "fine", ProfilePolicy.SOURCE_TYPED) is Admission.Ok)
    }

    @Test
    fun anActionIsNotRunInATaintedTurn() {
        var ran = 0
        assertNull(ToolGate.turn(tainted = true) { ToolGate.action("open_app") { ran++; 1 } })
        assertEquals(0, ran)
        assertEquals(1, ToolGate.turn(tainted = false) { ToolGate.action("open_app") { ran++; 1 } })
        assertEquals(1, ran)
    }

    @Test
    fun toolFactsHoldNoTextOrListField() {
        val bad = ToolFacts::class.java.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) }
            .filter { CharSequence::class.java.isAssignableFrom(it.type) || List::class.java.isAssignableFrom(it.type) || it.type == String::class.java }
        assertTrue("fields that could carry notification text: $bad", bad.isEmpty())
    }
}
