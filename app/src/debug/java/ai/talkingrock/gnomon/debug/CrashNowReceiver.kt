package ai.talkingrock.gnomon.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Debug builds only: throws on the main thread, with the text of the "msg" extra as the exception message, so the end to
 * end run can plant its canaries in the one place text could leak from. The release build has no such class.
 */
class CrashNowReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        throw IllegalStateException(intent.getStringExtra("msg"))
    }
}
