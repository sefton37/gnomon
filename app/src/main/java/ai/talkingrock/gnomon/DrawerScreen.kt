package ai.talkingrock.gnomon

import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.BidiFormatter

/** The app drawer: every launchable app except Gnomon, sorted, with a search field that matches label substrings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DrawerScreen(
    apps: List<AppEntry>,
    ownPackage: String,
    onLaunch: (AppEntry) -> Unit,
    onOpenEra: () -> Unit,
    onOpenLearned: () -> Unit,
    onClose: () -> Unit,
    onOpenHealth: () -> Unit = {},
    onOpenSecurity: () -> Unit = {},
    pinnedKeys: Set<String> = emptySet(),
    pinnedFull: Boolean = false,
    onPin: (AppEntry) -> Unit = {},
    onUnpin: (AppEntry) -> Unit = {},
) {
    var query by remember { mutableStateOf("") }
    val strings = rememberStrings()
    // App names have a direction of their own: an Arabic name in an English list, or the reverse, keeps its order.
    val bidi = BidiFormatter.getInstance(currentLocale())
    val shown = remember(apps, query) { drawerApps(apps, ownPackage, query) }
    // The app whose pin menu is open (a long press on its row), or null.
    var menuFor by remember { mutableStateOf<AppEntry?>(null) }
    BackHandler(enabled = menuFor != null) { menuFor = null }
    Box(Modifier.fillMaxSize().background(Color(Theme.BG)).testTag("drawer")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // The title sits on a line with Close, the way a header carries its dismiss action; the four screens the drawer
            // opens wrap below it in a row of their own. No line holds five buttons, so none wraps by one and leaves a gap
            // that lets the home screen under the drawer show through.
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelText(
                        strings.count(R.plurals.drawer_apps_title, shown.size, shown.size), 3.dp, Color(Theme.SUN),
                        Modifier.weight(1f),
                    )
                    PixelButton(strings.text(R.string.button_close), "btn_close_drawer", onClose, quiet = true)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PixelButton(
                        strings.text(R.string.button_learned), "drawer_learned_button", onOpenLearned, quiet = true,
                        description = strings.text(R.string.learned_description),
                    )
                    PixelButton(strings.text(R.string.button_era), "drawer_era_button", onOpenEra, quiet = true)
                    PixelButton(
                        strings.text(R.string.button_health), "drawer_health_button", onOpenHealth, quiet = true,
                        description = strings.text(R.string.health_description),
                    )
                    PixelButton(
                        strings.text(R.string.button_security), "drawer_security_button", onOpenSecurity, quiet = true,
                        description = strings.text(R.string.security_description),
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(Color(Theme.PANEL))
                    .eraBorder(Color(Theme.SUN))
                    .padding(horizontal = 9.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PixelText(">", 2.dp, Color(Theme.SAGE), description = null)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color(Theme.FG), fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(Color(Theme.SUN)),
                    modifier = Modifier.weight(1f).testTag("drawer_search"),
                )
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(shown, key = { it.packageName + "/" + it.activityClass }) { app ->
                    val label = bidi.unicodeWrap(app.label)
                    val pinLabel = strings.text(R.string.pin_description, label)
                    // The row is at least 48 dp tall and the whole row is the tap target, with the app's icon at its start.
                    // The icon is a node of its own, so the tap target is a leaf under the row's content (a leaf exposes the
                    // Button role; a node with children would not, and a node drawn over the icon would hide it from
                    // the accessibility tree). It carries the app's label as its text.
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Spacer(
                            Modifier
                                .matchParentSize()
                                .testTag("app_row")
                                .pointerInput(app) { detectTapGestures(onTap = { onLaunch(app) }, onLongPress = { menuFor = app }) }
                                .semantics {
                                    role = Role.Button
                                    text = AnnotatedString(label)
                                    onClick { onLaunch(app); true }
                                    onLongClick(label = pinLabel) { menuFor = app; true }
                                },
                        )
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AppIcon(app, 40.dp)
                            BasicText(
                                label,
                                style = TextStyle(color = Color(Theme.FG), fontSize = 16.sp),
                                modifier = Modifier.weight(1f).clearAndSetSemantics { },
                            )
                        }
                    }
                }
            }
        }
        menuFor?.let { app ->
            val label = bidi.unicodeWrap(app.label)
            val pinned = app.componentKey() in pinnedKeys
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(Theme.BG).copy(alpha = 0.9f))
                    .pointerInput(Unit) { detectTapGestures(onTap = { menuFor = null }) },
                contentAlignment = Alignment.Center,
            ) {
                Pane(
                    strings.text(R.string.pin_menu_title, label),
                    modifier = Modifier.fillMaxWidth().padding(24.dp).testTag("pin_menu").pointerInput(Unit) { detectTapGestures { } },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (pinned) {
                            PixelButton(
                                strings.text(R.string.button_unpin_app), "btn_drawer_unpin", { onUnpin(app); menuFor = null },
                                description = strings.text(R.string.unpin_description, label),
                            )
                        } else if (pinnedFull) {
                            BasicText(strings.text(R.string.pinned_full), style = body(Theme.FG, 12f), modifier = Modifier.testTag("pinned_full_note"))
                        } else {
                            PixelButton(
                                strings.text(R.string.button_pin_app), "btn_pin_app", { onPin(app); menuFor = null },
                                description = strings.text(R.string.pin_description, label),
                            )
                        }
                        PixelButton(strings.text(R.string.button_close), "btn_close_pin_menu", { menuFor = null }, quiet = true)
                    }
                }
            }
        }
    }
}
