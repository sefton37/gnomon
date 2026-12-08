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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.ui.ChatController
import ai.talkingrock.gnomon.ui.ChatScreen
import ai.talkingrock.gnomon.ui.KnowsScreen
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
    private var licencesOpen by mutableStateOf(false)
    private var healthOpen by mutableStateOf(false)
    private var lastHomeHeld: Boolean? = null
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
        // The learner's encrypted file is opened here as well as in the listener, whichever starts first.
        NotificationHub.attach(applicationContext)
        Theme.current = eraStore.load()
        noteScene(LocalDateTime.now())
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
                else if (healthOpen) healthOpen = false
                else if (knowsOpen) knowsOpen = false
                else if (chatOpen) chatOpen = false
                else if (learnedOpen) learnedOpen = false
                else if (placeOpen) placeOpen = false
                else if (eraOpen) eraOpen = false
                else if (drawerOpen) drawerOpen = false
                else if (pager.currentPage != HOME_PAGE) scope.launch { pager.scrollToPage(HOME_PAGE) }
            }
            Box(Modifier.fillMaxSize().background(Color(Theme.BG)).semantics { testTagsAsResourceId = true }) {
                CompositionLocalProvider(LocalAppIcons provides appIcons) {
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
                        onOpenChat = { chatOpen = true },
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
                if (drawerOpen) {
                    CompositionLocalProvider(LocalAppIcons provides appIcons) {
                        DrawerScreen(
                            apps = apps, ownPackage = packageName, onLaunch = ::launch, onOpenEra = { eraOpen = true },
                            onOpenLearned = { learnedOpen = true }, onClose = { drawerOpen = false },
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
                    LearnedScreen(onClose = { learnedOpen = false })
                }
                if (chatOpen) {
                    // The number the home screen shows for held-back notifications: the ranking's own heldBackCount.
                    val held = rankNotifications(NotificationHub.items, System.currentTimeMillis(), NotificationHub.learner).heldBackCount
                    ChatScreen(
                        controller = chatController,
                        heldBackCount = held,
                        hasAccess = setup.hasAccess,
                        is24Hour = is24Hour,
                        onOpenKnows = { knowsOpen = true },
                        onClose = { chatOpen = false },
                    )
                }
                if (knowsOpen) {
                    KnowsScreen(
                        store = MemoryStore.forContext(this@MainActivity),
                        onOpenLicences = { licencesOpen = true },
                        onClose = { knowsOpen = false },
                    )
                }
                if (licencesOpen) {
                    LicencesScreen(onClose = { licencesOpen = false })
                }
                if (healthOpen) {
                    HealthScreen(accessEnabled = listenerEnabled(), homeHeld = homeHeld(), onClose = { healthOpen = false })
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
        // Pressing Home while already on Gnomon returns to the top of the home screen.
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            drawerOpen = false
            eraOpen = false
            placeOpen = false
            learnedOpen = false
            chatOpen = false
            knowsOpen = false
            licencesOpen = false
            healthOpen = false
            homeRequests++
        }
    }
}
