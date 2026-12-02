package ai.talkingrock.gnomon

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent

/**
 * The PHONE button. It hands over to whatever dialer the phone resolves for the dial action, with no number: the dialer
 * opens and nothing is placed until the person presses call there. Gnomon asks for no permission to do this, reads no
 * contact and no history, and stores nothing.
 */
object PhoneAction {
    /** The intent the button starts: the bare dial action, no number, no extras. */
    fun dialIntent(): Intent = Intent(Intent.ACTION_DIAL)

    /**
     * Starts the dialer through [start]. False when the phone has no dialer to hand over to. The start is guarded by
     * catching the failure, not by asking first, so the manifest needs no package-visibility entry.
     */
    fun open(start: (Intent) -> Unit): Boolean = try {
        start(dialIntent())
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/** Opens the system dialer from [context]; false when there is none. */
fun openDialer(context: Context): Boolean = PhoneAction.open { context.startActivity(it) }
