package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStateTest {
    @Test
    fun homeAndListenerStates() {
        assertEquals(listOf(SetupStep.HOME, SetupStep.LISTENER), SetupState(homeHeld = false, listenerEnabled = false).missing)
        assertEquals(listOf(SetupStep.LISTENER), SetupState(homeHeld = true, listenerEnabled = false).missing)
        assertEquals(listOf(SetupStep.HOME), SetupState(homeHeld = false, listenerEnabled = true).missing)
        assertTrue(SetupState(homeHeld = true, listenerEnabled = true).complete)
        assertFalse(SetupState(homeHeld = true, listenerEnabled = false).complete)
    }
}
