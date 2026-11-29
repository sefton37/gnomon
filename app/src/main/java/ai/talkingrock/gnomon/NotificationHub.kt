package ai.talkingrock.gnomon

import android.app.PendingIntent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The live notification list, held in memory only: nothing is written to disk, logged or sent anywhere.
 * The listener service publishes here; the home screen reads. Content intents stay in a separate map so that
 * the ranking input holds no objects that can act.
 */
object NotificationHub {
    var items: List<NotifInfo> by mutableStateOf(emptyList())
        private set

    private var openers: Map<String, PendingIntent?> = emptyMap()

    fun publish(entries: List<Pair<NotifInfo, PendingIntent?>>) {
        openers = entries.associate { it.first.key to it.second }
        items = entries.map { it.first }
    }

    fun clear() {
        openers = emptyMap()
        items = emptyList()
    }

    /** Opens the notification's own target, as tapping it in the shade would. The notification itself is left alone. */
    fun open(key: String) {
        try {
            openers[key]?.send()
        } catch (_: PendingIntent.CanceledException) {
            // The sender withdrew it; there is nothing to open.
        }
    }
}
