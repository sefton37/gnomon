package ai.talkingrock.gnomon

import android.app.PendingIntent
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The live notification list, held in memory only: no notification text is written to disk, logged or sent anywhere.
 * The listener service publishes here; the home screen reads. Content intents stay in a separate map so that
 * the ranking input holds no objects that can act. The hub also knows whether the listener is bound, and it carries
 * the person's teaching (open, Not important, Always show, Inner circle) to the [Learner].
 */
object NotificationHub {
    var items: List<NotifInfo> by mutableStateOf(emptyList())
        private set

    /** True while the system has the listener bound. Access is the setting AND this: see [hasAccess]. */
    var connected: Boolean by mutableStateOf(false)
        private set

    /** Bumped after every teaching event so the screens rank again. */
    var learnVersion: Int by mutableIntStateOf(0)
        private set

    var learner: Learner = Learner.cold()
        private set

    private var attached = false
    private var openers: Map<String, PendingIntent?> = emptyMap()

    /** Opens the learner's encrypted file once per process. Safe to call from the activity and the service. */
    @Synchronized
    fun attach(context: Context) {
        if (attached) return
        attached = true
        val app = context.applicationContext
        val hints = try {
            ChannelHints.parse(app.resources.openRawResource(R.raw.channel_hints).bufferedReader(Charsets.UTF_8).use { it.readText() })
        } catch (_: RuntimeException) {
            ChannelHints.NONE
        }
        learner = Learner(LearnerStore.forContext(app), hints)
        learnVersion++
    }

    fun onListenerConnected() {
        connected = true
    }

    fun onListenerDisconnected() {
        clear()
        connected = false
    }

    /** Whether Gnomon can really see notifications: the person turned the setting on and the system has bound the listener. */
    fun hasAccess(settingEnabled: Boolean): Boolean = settingEnabled && connected

    fun publish(all: List<Pair<NotifInfo, PendingIntent?>>) {
        // A flood is cut before any work: at most MAX_ITEMS are ever held, whatever the shade carries.
        val entries = all.take(MAX_ITEMS)
        openers = entries.associate { it.first.key to it.second }
        items = entries.map { it.first }
        learner.observePosted(items, System.currentTimeMillis())
    }

    /** Wipe everything: the in-memory list, the openers and the learner's state go, and a new empty learner (new salt) is opened. */
    @Synchronized
    fun wipeAll(context: Context?) {
        openers = emptyMap()
        items = emptyList()
        learner = Learner.cold()
        attached = false
        learnVersion++
        if (context != null) attach(context)
    }

    fun clear() {
        openers = emptyMap()
        items = emptyList()
    }

    /** A removal the system reported for one notification: a tap in the shade, a swipe, an expiry. */
    fun removed(key: String, reason: Int) {
        learner.removed(key, reason, System.currentTimeMillis())
        learnVersion++
    }

    /** Opens the notification's own target, as tapping it in the shade would. The notification itself is left alone. */
    fun open(key: String) {
        items.firstOrNull { it.key == key }?.let {
            learner.onOpen(it, System.currentTimeMillis())
            learnVersion++
        }
        try {
            openers[key]?.send()
        } catch (_: PendingIntent.CanceledException) {
            // The sender withdrew it; there is nothing to open.
        }
    }

    fun notImportant(n: NotifInfo) = teach { learner.notImportant(n) }

    fun alwaysShow(n: NotifInfo) = teach { learner.alwaysShow(n) }

    fun markInner(n: NotifInfo) = teach { learner.markInner(n) }

    fun unmarkInner(n: NotifInfo) = teach { learner.unmarkInner(n) }

    fun undo(entry: LearnedEntry) = teach { learner.undo(entry) }

    fun resetLearning() = teach { learner.reset() }

    fun noteSurfaced(keys: Collection<String>) = learner.noteSurfaced(keys)

    private inline fun teach(action: () -> Unit) {
        action()
        learnVersion++
    }

    /** The most notifications the hub holds, and the most the listener reads, per publish. */
    const val MAX_ITEMS = 200

    /** The longest title or text kept; cut before anything parses it. */
    const val MAX_FIELD_CHARS = 500

    fun capField(text: String): String = if (text.length <= MAX_FIELD_CHARS) text else text.substring(0, MAX_FIELD_CHARS)

    /** Puts the hub back to a cold, unconnected, empty state. For tests. */
    fun resetForTest() {
        openers = emptyMap()
        items = emptyList()
        connected = false
        learner = Learner.cold()
        attached = false
        learnVersion = 0
    }
}
