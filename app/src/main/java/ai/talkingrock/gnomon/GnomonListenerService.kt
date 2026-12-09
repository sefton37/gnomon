package ai.talkingrock.gnomon

import android.app.Notification
import android.app.Person
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Reads the active notifications and hands a plain summary of each to [NotificationHub]. It never dismisses, snoozes
 * or changes a notification, and it stores no notification text: the text lives in memory while the service is bound.
 * Removal reasons (tapped, swiped away, timed out) go to the learner as a signal about the notification's channel.
 */
class GnomonListenerService : NotificationListenerService() {
    private val contacts: ContactResolver by lazy { ContactClaim.forContext(this) }

    override fun onCreate() {
        super.onCreate()
        NotificationHub.attach(applicationContext)
    }

    override fun onListenerConnected() {
        NotificationHub.onListenerConnected()
        Diag.record(Ev.LISTENER_BOUND)
        publish()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = publish()

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        // The learner reads what it tracked about this key before the list is published without it.
        if (sbn != null && sbn.packageName != packageName) NotificationHub.removed(sbn.key, reason)
        publish()
    }

    override fun onListenerDisconnected() {
        NotificationHub.onListenerDisconnected()
        Diag.record(Ev.LISTENER_UNBOUND)
    }

    private fun publish() {
        val active = try {
            activeNotifications ?: emptyArray()
        } catch (_: SecurityException) {
            emptyArray()
        }
        val ranking = try {
            currentRanking
        } catch (_: RuntimeException) {
            null
        }
        val entries = active
            // A flood is cut before any of it is parsed.
            .take(NotificationHub.MAX_ITEMS)
            .filter { it.packageName != packageName }
            .map { sbn ->
                val rank = Ranking()
                val known = ranking != null && ranking.getRanking(sbn.key, rank)
                toInfo(sbn, if (known) rank else null) to sbn.notification.contentIntent
            }
        NotificationHub.publish(entries)
    }

    /** The newest message's sender, when the notification carries a message list with Person data. */
    private fun lastMessageSender(extras: Bundle): Person? {
        @Suppress("DEPRECATION")
        val last = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? Bundle ?: return null
        @Suppress("DEPRECATION")
        return last.getParcelable("sender_person") as? Person
    }

    private fun firstPerson(extras: Bundle): Person? {
        @Suppress("DEPRECATION")
        val list = extras.getParcelableArrayList<android.os.Parcelable>(Notification.EXTRA_PEOPLE_LIST)
        return list?.firstOrNull { it is Person } as? Person
    }

    private fun toInfo(sbn: StatusBarNotification, rank: Ranking?): NotifInfo {
        val n = sbn.notification
        val extras = n.extras
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        val messaging = template.endsWith("MessagingStyle")
        // The system's own conversation flag (API 31); below it only the template says so.
        val conversation = if (rank != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) rank.isConversation else messaging
        val title = (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty()
        var text = (extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (text.isBlank()) {
            // A conversation notification may carry its text only in the message list.
            @Suppress("DEPRECATION")
            val last = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull()
            text = (last as? Bundle)?.getCharSequence("text")?.toString().orEmpty()
        }
        val progress = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 ||
            extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val person = lastMessageSender(extras) ?: firstPerson(extras)
        val sender = PersonKey.sender(person?.key, person?.uri, title, conversation)
        return NotifInfo(
            key = sbn.key,
            packageName = sbn.packageName,
            title = NotificationHub.capField(title),
            text = NotificationHub.capField(text),
            postTimeMs = sbn.postTime,
            category = n.category,
            messaging = messaging,
            ongoing = sbn.isOngoing,
            groupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
            media = template.endsWith("MediaStyle") || extras.containsKey(Notification.EXTRA_MEDIA_SESSION),
            progress = progress,
            importance = rank?.importance ?: 3,
            canReply = n.actions?.any { a -> a.remoteInputs?.isNotEmpty() == true } == true,
            channelId = n.channelId,
            conversation = conversation,
            ambient = rank?.isAmbient ?: false,
            sentiment = rank?.userSentiment ?: 0,
            sender = sender,
            // The Person URI is written by the posting app. It counts as a saved contact only when the owner's own contacts
            // lookup resolves it, which needs an opt-in this app does not ask for: until then nothing is trusted.
            contactLinked = ContactClaim.verified(person?.uri, contacts),
        )
    }
}
