package ai.talkingrock.gnomon.debug

import ai.talkingrock.gnomon.EraStore
import ai.talkingrock.gnomon.LayoutStore
import ai.talkingrock.gnomon.LearnerKeys
import ai.talkingrock.gnomon.SealedText
import ai.talkingrock.gnomon.SecureStore
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Base64

/**
 * Debug builds only: answers an ordered broadcast with the stored home layout, decrypted through the app's own path, so the
 * end to end grid judges can read what is stored now that the value is sealed (enc1:). The answer is the result data of the
 * broadcast (base64 of the layout text, one line), never a log line and never a file: this receiver writes nothing to the
 * data directory and does not rewrite the stored value (it reads the raw value and opens it, it does not call
 * [LayoutStore.load], which migrates a plain value). An empty answer means no layout is stored or it would not open. The
 * release build has no such class; the forensic row never asks for it.
 */
class LayoutDumpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val raw = EraStore.settingsFor(context).read(LayoutStore.KEY)
        val text = when {
            raw == null -> ""
            raw.startsWith(LayoutStore.SEALED) ->
                SealedText(SecureStore(null, LearnerKeys(), "layout", 1)).open(raw.removePrefix(LayoutStore.SEALED)) ?: ""
            else -> raw
        }
        setResultData(Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)))
    }
}
