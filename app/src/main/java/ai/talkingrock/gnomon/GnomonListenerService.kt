package ai.talkingrock.gnomon

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Reads the active notifications and hands a plain summary of each to [NotificationHub]. It never dismisses, snoozes
 * or changes a notification, and it stores nothing: the text lives in memory while the service is bound.
 */
class GnomonListenerService : NotificationListenerService() {

    override fun onListenerConnected() = publish()

    override fun onNotificationPosted(sbn: StatusBarNotification?) = publish()

    override fun onNotificationRemoved(sbn: StatusBarNotification?) = publish()

    override fun onListenerDisconnected() = NotificationHub.clear()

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
            .filter { it.packageName != packageName }
            .map { sbn ->
                val rank = Ranking()
                val importance = if (ranking != null && ranking.getRanking(sbn.key, rank)) rank.importance else 3
                toInfo(sbn, importance) to sbn.notification.contentIntent
            }
        NotificationHub.publish(entries)
    }

    private fun toInfo(sbn: StatusBarNotification, importance: Int): NotifInfo {
        val n = sbn.notification
        val extras = n.extras
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        val title = (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty()
        var text = (extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (text.isBlank()) {
            // A conversation notification may carry its text only in the message list.
            @Suppress("DEPRECATION")
            val last = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull()
            text = (last as? android.os.Bundle)?.getCharSequence("text")?.toString().orEmpty()
        }
        val progress = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 ||
            extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        return NotifInfo(
            key = sbn.key,
            packageName = sbn.packageName,
            title = title,
            text = text,
            postTimeMs = sbn.postTime,
            category = n.category,
            messaging = template.endsWith("MessagingStyle"),
            ongoing = sbn.isOngoing,
            groupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
            media = template.endsWith("MediaStyle") || extras.containsKey(Notification.EXTRA_MEDIA_SESSION),
            progress = progress,
            importance = importance,
            canReply = n.actions?.any { a -> a.remoteInputs?.isNotEmpty() == true } == true,
        )
    }
}
