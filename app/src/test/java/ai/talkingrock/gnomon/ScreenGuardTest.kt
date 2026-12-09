package ai.talkingrock.gnomon

import android.app.Activity
import android.view.WindowManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenGuardTest {
    @After
    fun reset() {
        ScreenGuard.secureOverride = null
    }

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).create().get()

    private fun secure(a: Activity) = (a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    @Test
    fun thePolicyListsAtLeastFourNamedSensitiveScreens() {
        val ids = SensitiveScreens.ids
        assertTrue(ids.size >= 4)
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.containsAll(listOf("security", "learned", "wipe", "chat", "knows", "health")))
    }

    @Test
    fun applySetsTheSecureFlagAndObscuredTouchFiltering() {
        val a = activity()
        assertFalse(secure(a))
        ScreenGuard.apply(a)
        assertTrue(secure(a))
        assertTrue(a.window.decorView.filterTouchesWhenObscured)
    }

    @Test
    fun leavingClearsBothAndTheHomeIsUnaffected() {
        val home = activity()
        assertFalse(secure(home))
        assertFalse(home.window.decorView.filterTouchesWhenObscured)
        val a = activity()
        ScreenGuard.apply(a)
        ScreenGuard.clear(a)
        assertFalse(secure(a))
        assertFalse(a.window.decorView.filterTouchesWhenObscured)
    }

    @Test
    fun nestedSensitiveScreensKeepTheFlagUntilTheLastOneLeaves() {
        val a = activity()
        ScreenGuard.apply(a)
        ScreenGuard.apply(a)
        ScreenGuard.clear(a)
        assertTrue(secure(a))
        ScreenGuard.clear(a)
        assertFalse(secure(a))
    }

    @Test
    fun clearingMoreOftenThanApplyingStaysClear() {
        val a = activity()
        ScreenGuard.clear(a)
        ScreenGuard.clear(a)
        ScreenGuard.apply(a)
        assertTrue(secure(a))
    }

    @Test
    fun theDebugOverrideCanTurnTheSecureFlagOffButNotTheTouchFilter() {
        ScreenGuard.secureOverride = { false }
        val a = activity()
        ScreenGuard.apply(a)
        assertFalse(secure(a))
        assertTrue(a.window.decorView.filterTouchesWhenObscured)
    }

    @Test
    fun theDefaultIsOnWithNoOverrideInstalled() {
        assertTrue(ScreenGuard.secureOn())
    }
}
