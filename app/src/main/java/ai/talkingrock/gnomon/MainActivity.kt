package ai.talkingrock.gnomon

import android.app.KeyguardManager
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
import android.widget.Toast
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.reach.ReachDevice
import ai.talkingrock.gnomon.ui.ChatController
import ai.talkingrock.gnomon.ui.ChatScreen
import ai.talkingrock.gnomon.ui.PlayScreen
import ai.talkingrock.gnomon.ui.SecureKnowsScreen
import ai.talkingrock.gnomon.play.CaptureResult
import ai.talkingrock.gnomon.play.PlayShareCapture
import ai.talkingrock.gnomon.play.ShareThrottle
import ai.talkingrock.gnomon.ui.LicencesScreen

/** The one activity: the home screen and the app drawer. It is both the launcher icon and the HOME target. */
class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)
    private var drawerOpen by mutableStateOf(false)
    private var eraOpen by mutableStateOf(false)
    private var learnedOpen by mutableStateOf(false)
    private var placeOpen by mutableStateOf(false)
    private var chatOpen by mutableStateOf(false)
    private var knowsOpen by mutableStateOf(false)
    private var playOpen by mutableStateOf(false)

    // Counts the shares captured, so an already open THE PLAY re-reads its suggestions when one arrives.
    private var playShares by mutableIntStateOf(0)
    private var licencesOpen by mutableStateOf(false)
    private var healthOpen by mutableStateOf(false)
    private var securityOpen by mutableStateOf(false)
    private var lastHomeHeld: Boolean? = null

    // The chat memory sits behind the phone lock: the credential is asked for here, then the memory is opened inside the
    // short window the unlocked key allows. Lock now, idling and the screen turning off close it again.
    private var afterUnlock: (() -> Unit)? = null
    private val unlockLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val then = afterUnlock
        afterUnlock = null
        if (result.resultCode == RESULT_OK) openMemory(then) else Toast.makeText(this, R.string.unlock_failed, Toast.LENGTH_SHORT).show()
    }
    private val wipeLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) runWipe()
    }
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            Vault.shared.onScreenOff()
        }
    }

    private fun credentialIntent(): Intent? {
        val km = getSystemService(KeyguardManager::class.java) ?: return null
        if (!km.isDeviceSecure) return null
        return km.createConfirmDeviceCredentialIntent(getString(R.string.unlock_title), getString(R.string.unlock_description))
    }

    private fun openMemory(then: (() -> Unit)?) {
        try {
            MemoryStore.forContext(this).unlock()
            Vault.shared.unlock(null)
            then?.invoke()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.unlock_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Runs [then] once the chat memory is open: at once when it already is, else after the phone lock (or at once with no lock set). */
    private fun requestMemory(then: () -> Unit) {
        if (Vault.shared.isOpen()) {
            Vault.shared.touch()
            then()
            return
        }
        val intent = credentialIntent()
        if (intent == null) {
            openMemory(then)
        } else {
            afterUnlock = then
            unlockLauncher.launch(intent)
        }
    }

    /**
     * The share sheet (ACTION_SEND, text/plain; the manifest filter needs no permission). The text goes to the Play's proposals
     * tray as an untrusted claim once the memory is open (behind the phone lock, like the chat), and THE PLAY opens so the
     * owner sees it waiting. Nothing is kept until the owner taps Keep. Other intents, and shares of any other type, do nothing.
     */
    private val shareThrottle = ShareThrottle()

    private fun handleShare(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        // A share is taken once: a launch from Recents hands back the original SEND intent, and it must not capture again.
        val again = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val shared = try { Intent(intent) } catch (_: Exception) { null }
        // Whatever happens next, this activity's own intent becomes a plain launch, so a restart cannot replay the share.
        setIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
        if (again || shared == null) return
        // Too many shares in a minute (another app flooding the sheet) are refused before the unlock prompt, and the owner is told.
        if (!shareThrottle.allow()) {
            Toast.makeText(this, R.string.play_share_throttled, Toast.LENGTH_LONG).show()
            return
        }
        requestMemory {
            try {
                val result = PlayShareCapture(MemoryStore.forContext(this).play().referee).capture(shared)
                if (result == CaptureResult.TrayFull) Toast.makeText(this, R.string.play_tray_full, Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                // A malformed extra from the sending app: nothing is captured, and the Play still opens.
            }
            playShares++
            playOpen = true
        }
    }

    private fun requestWipe() {
        val intent = credentialIntent()
        if (intent == null) runWipe() else wipeLauncher.launch(intent)
    }

    /** Wipe everything, then restart the process so nothing decrypted or cached survives in memory. */
    private fun runWipe() {
        val report = Panic.forContext(this).wipeAll()
        Toast.makeText(this, if (report.failed.isEmpty()) R.string.security_wipe_done else R.string.security_wipe_failed, Toast.LENGTH_LONG).show()
        if (report.failed.isEmpty()) {
            Handler(Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 1200)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        Vault.shared.touch()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(screenOff)
        } catch (_: IllegalArgumentException) {
            // Not registered: nothing to undo.
        }
        super.onDestroy()
    }
    private lateinit var chatController: ChatController
    private lateinit var eraStore: EraStore
    private lateinit var placeStore: PlaceStore
    private val zones: ZoneTable by lazy { ZoneTable.parse(assets.open("places_zones.tsv").bufferedReader().use { it.readText() }) }
    private val cities: CityTable by lazy { CityTable.parse(assets.open("places_cities.tsv").bufferedReader().use { it.readText() }) }
    private lateinit var layoutStore: LayoutStore
    private lateinit var appIcons: AppIcons
    private var homeRequests by mutableIntStateOf(0)
    private var layout by mutableStateOf(HomeLayout())
    private var dragging by mutableStateOf(false)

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

    /** The PHONE button: the system dialer opens with no number. A phone without one gets a single line and nothing else. */
    private fun dial() {
        if (!openDialer(this)) Toast.makeText(this, R.string.phone_missing, Toast.LENGTH_SHORT).show()
    }

    /** Keeps the new layout in memory and writes it to the phone's private settings. */
    private fun applyLayout(next: HomeLayout) {
        layout = next
        layoutStore.save(next)
    }

    /** The place the sky is drawn for: a stored pick, else the time zone's point, else none (the clock sky). */
    private fun loadPlace() {
        SkyPlace.current = Places.resolve(java.util.TimeZone.getDefault().id, placeStore.load(), zones)
    }

    /** Tells diagnostics which era and sky phase are on screen, so a crash record can name them. */
    private fun noteScene(now: LocalDateTime) {
        Diag.setScene(Eras.all.indexOf(Theme.current), skyPhase(now.hour * 60 + now.minute).ordinal)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The era is read once, before anything is drawn, so the first frame is already in the chosen era.
        eraStore = EraStore.forContext(this)
        placeStore = PlaceStore(EraStore.settingsFor(this))
        loadPlace()
        layoutStore = LayoutStore.forContext(this)
        layout = layoutStore.load()
        appIcons = AppIcons(this)
        chatController = ChatController(this)
        // The screen turning off locks the vault; the receiver is not exported, so only the system can reach it.
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenOff, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // When the vault locks (Lock now, idling, screen off) the chat and the knows screen close with it.
        uiLock = {
            Handler(Looper.getMainLooper()).post {
                chatOpen = false
                knowsOpen = false
                playOpen = false
                chatController.close()
            }
        }
        if (!lockHookRegistered) {
            lockHookRegistered = true
            Vault.shared.register { uiLock?.invoke() }
        }
        // The learner's encrypted file is opened here as well as in the listener, whichever starts first.
        NotificationHub.attach(applicationContext)
        Theme.current = eraStore.load()
        noteScene(LocalDateTime.now())
        if (savedInstanceState == null) handleShare(intent)
        // The health screen's model line: flags and one number from the chat controller, read when the screen opens.
        ModelHealthHook.provider = {
            val state = chatController.state
            ModelHealth(installed = state !is ModelState.Missing, loaded = state.canAnswer, tokensPerSecondTenths = 0)
        }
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
                    noteScene(now)
                    is24Hour = clockIs24Hour()
                    // Reading the vault state applies the idle lock, which closes the chat and the knows screen.
                    Vault.shared.isOpen()
                    delay(15_000)
                }
            }
            val apps = remember(refresh) { appIcons.refresh(); loadApps() }
            // Pins follow the installed apps: a removed app leaves the page, an updated one stays. A list without
            // Gnomon's own entry is a failed query and changes nothing.
            LaunchedEffect(apps) {
                val next = layout.reconcile(apps, packageName)
                if (next != layout) applyLayout(next)
            }
            val pager = rememberHomePagerState()
            val scope = rememberCoroutineScope()
            // The Home button always returns to the home page. The Back key and the page buttons jump (scrollToPage) rather
            // than animate: after an animated jump the accessibility tree stayed empty for tens of seconds in the e2e, and a
            // jump is also the calmer move for a person using TalkBack or a switch.
            LaunchedEffect(homeRequests) { if (homeRequests > 0) pager.scrollToPage(HOME_PAGE) }
            // Access is the setting AND the system having the listener bound. The bound flag is read here, outside
            // remember, so a revoke while Gnomon is in front recomposes the line at once instead of on the next resume.
            val bound = NotificationHub.connected
            val setup = remember(refresh, bound) { SetupState(homeHeld = homeHeld(), listenerEnabled = listenerEnabled(), connected = bound) }
            // A home app is the bottom of the stack and should never close on Back. Back only closes the drawer.
            BackHandler(enabled = true) {
                if (licencesOpen) licencesOpen = false
                else if (securityOpen) securityOpen = false
                else if (healthOpen) healthOpen = false
                else if (knowsOpen) knowsOpen = false
                else if (playOpen) playOpen = false
                else if (chatOpen) chatOpen = false
                else if (learnedOpen) learnedOpen = false
                else if (placeOpen) placeOpen = false
                else if (eraOpen) eraOpen = false
                else if (drawerOpen) drawerOpen = false
                else if (pager.currentPage != HOME_PAGE) scope.launch { pager.scrollToPage(HOME_PAGE) }
            }
            Box(Modifier.fillMaxSize().background(Color(Theme.BG)).semantics { testTagsAsResourceId = true }) {
                CompositionLocalProvider(LocalAppIcons provides appIcons) {
                    // The drawer covers the home and the pinned page. They stay composed beneath it, but their controls are
                    // hidden from the accessibility tree while it is open: a covered control must not be reachable (by a
                    // screen reader or a dump) through a gap in the drawer, as a sliver of the Set home button was.
                    Box(Modifier.fillMaxSize().then(if (drawerOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
                        HomePager(
                            state = pager,
                            home = {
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
                            onOpenPinned = { scope.launch { pager.scrollToPage(PINNED_PAGE) } },
                            onDial = ::dial,
                            onOpenChat = { requestMemory { chatOpen = true } },
                        )
                            },
                            pinned = {
                                PinnedPage(
                                    apps = apps,
                                    layout = layout,
                                    onLayoutChange = ::applyLayout,
                                    onLaunch = ::launch,
                                    onOpenDrawer = { drawerOpen = true },
                                    onOpenHome = { scope.launch { pager.scrollToPage(HOME_PAGE) } },
                                    minuteOfDay = now.hour * 60 + now.minute,
                                    openDialer = ::dial,
                                    onDragActive = { dragging = it },
                                )
                            },
                            swipeEnabled = !dragging,
                        )
                    }
                }
                if (drawerOpen) {
                    CompositionLocalProvider(LocalAppIcons provides appIcons) {
                        DrawerScreen(
                            apps = apps, ownPackage = packageName, onLaunch = ::launch, onOpenEra = { eraOpen = true },
                            onOpenLearned = { learnedOpen = true }, onClose = { drawerOpen = false },
                            onOpenSecurity = { securityOpen = true },
                            onOpenHealth = {
                                // Logged before the screen reads the events, so the list it shows holds this opening.
                                Diag.record(Ev.HEALTH_OPENED)
                                healthOpen = true
                            },
                            pinnedKeys = layout.keys.toSet(), pinnedFull = layout.isFull,
                            onPin = { applyLayout(layout.pin(it.componentKey())) },
                            onUnpin = { applyLayout(layout.unpin(it.componentKey())) },
                        )
                    }
                }
                if (eraOpen) {
                    EraScreen(
                        current = Theme.current,
                        minuteOfDay = now.hour * 60 + now.minute,
                        onPick = { era ->
                            Theme.current = era
                            eraStore.save(era)
                            val eraIndex = Eras.all.indexOf(era).toLong()
                            Diag.record(Ev.ERA_CHANGED, eraIndex)
                            noteScene(now)
                        },
                        onClose = { eraOpen = false },
                        onOpenPlace = { placeOpen = true },
                    )
                }
                if (placeOpen) {
                    PlaceScreen(
                        cities = cities,
                        current = SkyPlace.current,
                        onPick = { place ->
                            placeStore.save(place)
                            loadPlace()
                        },
                        onUseZone = {
                            placeStore.clear()
                            loadPlace()
                        },
                        onClose = { placeOpen = false },
                    )
                }
                if (learnedOpen) {
                    SecureScreen(SensitiveScreens.LEARNED) { LearnedScreen(onClose = { learnedOpen = false }) }
                }
                if (chatOpen) {
                    // The number the home screen shows for held-back notifications: the ranking's own heldBackCount.
                    val held = rankNotifications(NotificationHub.items, System.currentTimeMillis(), NotificationHub.learner).heldBackCount
                    SecureScreen(SensitiveScreens.CHAT) {
                        ChatScreen(
                            controller = chatController,
                            heldBackCount = held,
                            hasAccess = setup.hasAccess,
                            is24Hour = is24Hour,
                            onOpenPlay = { requestMemory { playOpen = true } },
                            onClose = { chatOpen = false },
                        )
                    }
                }
                if (playOpen) {
                    SecureScreen(SensitiveScreens.PLAY) {
                        PlayScreen(
                            store = MemoryStore.forContext(this@MainActivity),
                            refresh = playShares,
                            onOpenChats = { knowsOpen = true },
                            onClose = { playOpen = false },
                        )
                    }
                }
                if (knowsOpen) {
                    SecureKnowsScreen(
                        store = MemoryStore.forContext(this@MainActivity),
                        onOpenLicences = { licencesOpen = true },
                        onClose = { knowsOpen = false },
                    )
                }
                if (licencesOpen) {
                    LicencesScreen(onClose = { licencesOpen = false })
                }
                if (healthOpen) {
                    SecureScreen(SensitiveScreens.HEALTH) {
                        HealthScreen(accessEnabled = listenerEnabled(), homeHeld = homeHeld(), onClose = { healthOpen = false })
                    }
                }
                if (securityOpen) {
                    SecureScreen(SensitiveScreens.SECURITY) {
                        SecurityScreen(
                            resumes = refresh,
                            onLockNow = { Vault.shared.lockNow() },
                            onWipe = ::requestWipe,
                            onClose = { securityOpen = false },
                        )
                    }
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
        // A changed time zone is picked up on return, with no receiver.
        loadPlace()
        refresh++
        // Reach counts since the last look, off the main thread. With reach off or usage access not allowed this reads nothing.
        ReachDevice.syncAsync(applicationContext)
        // The home app role is logged as a change only: the first look and every later flip, as a 1 or a 0.
        val heldNow = homeHeld()
        if (heldNow != lastHomeHeld) {
            lastHomeHeld = heldNow
            val heldCode = if (heldNow) 1L else 0L
            Diag.record(Ev.HOME_ROLE_CHANGED, heldCode)
        }
        if (listenerEnabled()) {
            // After install or a force stop the system may not have bound the listener yet; ask it to.
            NotificationListenerService.requestRebind(ComponentName(this, GnomonListenerService::class.java))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
        // Pressing Home while already on Gnomon returns to the top of the home screen.
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            drawerOpen = false
            eraOpen = false
            placeOpen = false
            learnedOpen = false
            chatOpen = false
            knowsOpen = false
            playOpen = false
            licencesOpen = false
            healthOpen = false
            securityOpen = false
            homeRequests++
        }
    }

    private companion object {
        // One registration with the vault for the whole process; the hook it calls belongs to the live activity.
        @Volatile var uiLock: (() -> Unit)? = null
        var lockHookRegistered = false
    }
}
