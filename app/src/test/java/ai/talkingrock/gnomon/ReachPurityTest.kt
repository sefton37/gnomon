package ai.talkingrock.gnomon

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec K4-6 (purity half). Every file in the new reach package (ai/talkingrock/gnomon/reach) is scanned: no notification,
 * no badge, no Accessibility API and no network code. Reach and quiet discovery speak only inside THE PLAY.
 */
class ReachPurityTest {
    private val dir: File = listOf("src/main/java/ai/talkingrock/gnomon/reach", "app/src/main/java/ai/talkingrock/gnomon/reach")
        .map(::File).firstOrNull { it.isDirectory } ?: File("src/main/java/ai/talkingrock/gnomon/reach")

    private val files get() = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private val forbidden = listOf(
        "NotificationManager", "NotificationCompat", "NotificationChannel", "Notification.Builder", "notify(", "setNumber(",
        "ShortcutBadger", "setBadge", "BadgeDrawable", "BADGE_ICON", "AlarmManager", "WorkManager", "JobScheduler", "PendingIntent",
        "AccessibilityService", "AccessibilityEvent", "AccessibilityNodeInfo", "android.accessibilityservice", "BIND_ACCESSIBILITY",
        "android.permission.INTERNET", "java.net.", "javax.net.", "HttpURLConnection", "HttpsURLConnection", "okhttp", "OkHttp",
        "java.nio.channels.SocketChannel", "Socket(", "URL(", "ConnectivityManager", "WebView", "QUERY_ALL_PACKAGES",
        "getInstalledPackages", "getInstalledApplications", "Toast", "ContextCompat.startForegroundService",
    )

    @Test
    fun noNotificationBadgeA11yOrNetwork() {
        // Control: the package exists and holds the four pieces, so an empty scan cannot pass for a clean one.
        val names = files.map { it.name }.toSet()
        assertTrue("reach package files: $names", names.containsAll(listOf("ReachCounter.kt", "ReachAccess.kt", "QuietDiscovery.kt", "ReachCopy.kt")))
        val hits = files.flatMap { f ->
            val text = f.readText()
            forbidden.filter { text.contains(it) }.map { "${f.name}: $it" }
        }
        assertEquals("forbidden notification, badge, accessibility or network code: $hits", emptyList<String>(), hits)
        // Control for the scan itself: it does find a planted offence.
        assertTrue(forbidden.any { "val n = NotificationCompat.Builder(ctx)".contains(it) })
        assertTrue(forbidden.any { "import java.net.URL".contains(it) })
    }
}
