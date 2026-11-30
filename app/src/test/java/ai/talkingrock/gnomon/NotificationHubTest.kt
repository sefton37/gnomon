package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationHubTest {
    @Test
    fun disconnectClearsAndMarksDisconnected() {
        NotificationHub.resetForTest()
        NotificationHub.onListenerConnected()
        NotificationHub.publish(listOf(info("a") to null, info("b") to null))
        assertTrue(NotificationHub.connected)
        assertEquals(2, NotificationHub.items.size)
        NotificationHub.onListenerDisconnected()
        assertFalse(NotificationHub.connected)
        assertTrue("the list is cleared, not left stale", NotificationHub.items.isEmpty())
    }

    @Test
    fun accessNeedsBothSettingAndConnection() {
        NotificationHub.resetForTest()
        assertFalse(NotificationHub.hasAccess(settingEnabled = true))
        NotificationHub.onListenerConnected()
        assertTrue(NotificationHub.hasAccess(settingEnabled = true))
        assertFalse(NotificationHub.hasAccess(settingEnabled = false))
        NotificationHub.onListenerDisconnected()
        assertFalse(NotificationHub.hasAccess(settingEnabled = true))
        assertTrue(SetupState(homeHeld = true, listenerEnabled = true, connected = true).hasAccess)
        assertFalse(SetupState(homeHeld = true, listenerEnabled = true, connected = false).hasAccess)
        assertFalse(SetupState(homeHeld = true, listenerEnabled = false, connected = true).hasAccess)
        // Home and the listener setting alone still decide which setup steps are listed.
        assertEquals(listOf(SetupStep.LISTENER), SetupState(homeHeld = true, listenerEnabled = false, connected = true).missing)
    }
}
