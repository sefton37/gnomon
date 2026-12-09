package ai.talkingrock.gnomon.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.security.KeyStore

/**
 * Debug builds only: writes the Keystore aliases this app holds to the log (tag ZTALIAS) so the end to end run can check
 * that Wipe everything removed them. It lists names, a count and each alias's creation time in epoch milliseconds, never
 * key material. The creation time is what tells an old key from one the restarted app made after the wipe (the app is the
 * home screen, so the system brings it straight back and it makes a fresh learner key). The release build has no such class.
 */
class AliasListReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val names = store.aliases().toList().sorted()
        val created = names.joinToString(",") { "$it:${store.getCreationDate(it)?.time ?: 0L}" }
        Log.i("ZTALIAS", "ZT_ALIASES n=${names.size} names=${names.joinToString(",")} created=$created")
    }
}
