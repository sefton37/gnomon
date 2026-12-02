package ai.talkingrock.gnomon

import android.content.ActivityNotFoundException
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Runs under Robolectric because an Intent only keeps its action and data when the platform classes are real. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneActionTest {
    @Test
    fun dialIntentIsTheBareDialAction() {
        val intent = PhoneAction.dialIntent()
        // The literal string, so changing the action to one that places a call cannot pass by changing both sides.
        assertEquals("android.intent.action.DIAL", intent.action)
        assertNull(intent.data)
        assertNull(intent.component)
        assertNull(intent.`package`)
    }

    @Test
    fun dialIntentCarriesNoNumberOrExtras() {
        val intent = PhoneAction.dialIntent()
        assertNull(intent.extras)
        assertNull(intent.data)
        assertNull(intent.type)
        assertNull(intent.categories)
        assertEquals(0, intent.flags)
    }

    @Test
    fun missingDialerIsHandledNotThrown() {
        var started: Intent? = null
        assertTrue(PhoneAction.open { started = it })
        assertEquals("android.intent.action.DIAL", started?.action)
        assertFalse(PhoneAction.open { throw ActivityNotFoundException("no dialer") })
    }
}
