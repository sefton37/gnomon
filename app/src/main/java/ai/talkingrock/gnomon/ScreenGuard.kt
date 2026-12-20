package ai.talkingrock.gnomon

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession

/** The screens that show private things: the screens drawn inside [SecureScreen] are exactly these. */
object SensitiveScreens {
    const val SECURITY = "security"
    const val LEARNED = "learned"
    const val WIPE = "wipe"
    const val CHAT = "chat"
    const val KNOWS = "knows"
    const val HEALTH = "health"
    const val PLAY = "play"

    val ids = listOf(SECURITY, LEARNED, WIPE, CHAT, KNOWS, HEALTH, PLAY)
}

/**
 * What a sensitive screen turns on: the secure window flag (no screenshots, no screen recording, a blank recents card),
 * the obscured-touch filter (a tap that lands while another app's window covers ours is dropped) and, on API 34 and up, the
 * accessibility-data-sensitive mark. The home screen is not guarded: it shows what the notification shade already shows.
 * Nested sensitive screens are counted, so the flags stay on until the last one leaves. This file is the only place these
 * flags are named.
 */
object ScreenGuard {
    /** Debug builds install a provider here (it reads a marker file); the release build never sets it, so the flag is always on. */
    @Volatile var secureOverride: (() -> Boolean)? = null

    fun secureOn(): Boolean = secureOverride?.invoke() ?: true

    // How many sensitive screens of one activity are open. Weak, so a finished activity is not kept alive.
    private val depths = java.util.WeakHashMap<Activity, Int>()

    @Synchronized
    fun apply(activity: Activity) {
        depths[activity] = (depths[activity] ?: 0) + 1
        val window = activity.window
        if (secureOn()) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            window.decorView.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
    }

    @Synchronized
    fun clear(activity: Activity) {
        val left = ((depths[activity] ?: 0) - 1).coerceAtLeast(0)
        if (left > 0) {
            depths[activity] = left
            return
        }
        depths.remove(activity)
        val window = activity.window
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            window.decorView.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_AUTO)
        }
    }
}

/**
 * Wraps one sensitive screen. The guard is applied while the content is first composed, before its first frame is drawn,
 * and removed when the screen leaves.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SecureScreen(id: String, content: @Composable () -> Unit) {
    require(id in SensitiveScreens.ids) { "not a sensitive screen: $id" }
    val view = LocalView.current
    val activity = view.context as? Activity
    remember(id) { activity?.let(ScreenGuard::apply) != null }
    DisposableEffect(id) {
        onDispose { activity?.let(ScreenGuard::clear) }
    }
    // Every text field below asks the keyboard not to learn from what is typed (incognito for keyboards that honour it).
    InterceptPlatformTextInput(NoPersonalizedLearning, content)
}

/**
 * Asks the keyboard, for every text field drawn inside, not to learn from typing. The platform flag has no public switch
 * in this Compose version, so the editor info is adjusted when a field's input session starts. A keyboard that ignores
 * the flag still sees the keystrokes: that stays a stated residual.
 */
@OptIn(ExperimentalComposeUiApi::class)
private object NoPersonalizedLearning : PlatformTextInputInterceptor {
    override suspend fun interceptStartInputMethod(request: PlatformTextInputMethodRequest, nextHandler: PlatformTextInputSession): Nothing =
        nextHandler.startInputMethod(
            object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                    val connection = request.createInputConnection(outAttributes)
                    outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    return connection
                }
            },
        )
}
