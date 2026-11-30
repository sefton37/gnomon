package ai.talkingrock.gnomon

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.delay
import java.time.LocalDateTime

/** The one activity: the home screen and the app drawer. It is both the launcher icon and the HOME target. */
class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)
    private var drawerOpen by mutableStateOf(false)
    private var eraOpen by mutableStateOf(false)
    private var learnedOpen by mutableStateOf(false)
    private lateinit var eraStore: EraStore

    /** Re-reads the access state whenever the person changes the notification access setting while Gnomon is in front. */
    private val accessObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refresh++
        }
    }

    private fun listenerEnabled(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    /**
     * The phone's 12 or 24 hour setting. When the setting is unset the platform asks the locale, and for a language
     * the app has no resources for it can fail with a null locale (seen on the emulator with a per-app language that
     * the app does not list); the clock then falls back to 12 hour instead of taking the home screen down.
     */
    private fun clockIs24Hour(): Boolean = try {
        DateFormat.is24HourFormat(this)
    } catch (_: RuntimeException) {
        false
    }

    private fun homeHeld(): Boolean {
        val rm = getSystemService(RoleManager::class.java)
        return rm != null && rm.isRoleHeld(RoleManager.ROLE_HOME)
    }

    private fun loadApps(): List<AppEntry> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(query, 0)
        }
        return found.map {
            AppEntry(it.loadLabel(packageManager).toString(), it.activityInfo.packageName, it.activityInfo.name)
        }
    }

    private fun launch(app: AppEntry) {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app.packageName, app.activityClass))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            startActivity(intent)
            drawerOpen = false
        } catch (_: RuntimeException) {
            // The app was removed or is not startable; the list refreshes on the next resume.
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The era is read once, before anything is drawn, so the first frame is already in the chosen era.
        eraStore = EraStore.forContext(this)
        // The learner's encrypted file is opened here as well as in the listener, whichever starts first.
        NotificationHub.attach(applicationContext)
        Theme.current = eraStore.load()
        // Dark bar style means light icons: the sky behind the bars is dark plum or deep blue.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
            var now by remember { mutableStateOf(LocalDateTime.now()) }
            // The phone's own 12 or 24 hour setting, read again with every clock tick and every return to the app.
            var is24Hour by remember { mutableStateOf(clockIs24Hour()) }
            LaunchedEffect(refresh) {
                while (true) {
                    now = LocalDateTime.now()
                    is24Hour = clockIs24Hour()
                    delay(15_000)
                }
            }
            val apps = remember(refresh) { loadApps() }
            // Access is the setting AND the system having the listener bound. The bound flag is read here, outside
            // remember, so a revoke while Gnomon is in front recomposes the line at once instead of on the next resume.
            val bound = NotificationHub.connected
            val setup = remember(refresh, bound) { SetupState(homeHeld = homeHeld(), listenerEnabled = listenerEnabled(), connected = bound) }
            // A home app is the bottom of the stack and should never close on Back. Back only closes the drawer.
            BackHandler(enabled = true) { if (learnedOpen) learnedOpen = false else if (eraOpen) eraOpen = false else drawerOpen = false }
            Box(Modifier.fillMaxSize().background(Color(Theme.BG)).semantics { testTagsAsResourceId = true }) {
                HomeScreen(
                    now = now,
                    setup = setup,
                    items = NotificationHub.items,
                    is24Hour = is24Hour,
                    onSetHome = {
                        val rm = getSystemService(RoleManager::class.java)
                        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                            roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
                        }
                    },
                    onNotificationAccess = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                    onOpenDrawer = { drawerOpen = true },
                    onOpenNotification = { NotificationHub.open(it) },
                )
                if (drawerOpen) {
                    DrawerScreen(apps = apps, ownPackage = packageName, onLaunch = ::launch, onOpenEra = { eraOpen = true }, onOpenLearned = { learnedOpen = true }, onClose = { drawerOpen = false })
                }
                if (eraOpen) {
                    EraScreen(
                        current = Theme.current,
                        minuteOfDay = now.hour * 60 + now.minute,
                        onPick = { era ->
                            Theme.current = era
                            eraStore.save(era)
                        },
                        onClose = { eraOpen = false },
                    )
                }
                if (learnedOpen) {
                    LearnedScreen(onClose = { learnedOpen = false })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(Settings.Secure.getUriFor("enabled_notification_listeners"), false, accessObserver)
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(accessObserver)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh++
        if (listenerEnabled()) {
            // After install or a force stop the system may not have bound the listener yet; ask it to.
            NotificationListenerService.requestRebind(ComponentName(this, GnomonListenerService::class.java))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Pressing Home while already on Gnomon returns to the top of the home screen.
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            drawerOpen = false
            eraOpen = false
            learnedOpen = false
        }
    }
}
