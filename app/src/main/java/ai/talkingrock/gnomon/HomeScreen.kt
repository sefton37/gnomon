package ai.talkingrock.gnomon

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.BidiFormatter
import java.time.LocalDateTime

internal fun body(color: Int, size: Float = 13f) =
    TextStyle(color = Color(color), fontSize = size.sp, fontFamily = FontFamily.Monospace, lineHeight = (size * 1.4f).sp)

/** The app name for a package, from the launcher query's visibility; the package's last segment when it is not visible. */
internal fun appLabel(pm: PackageManager, pkg: String): String = try {
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (_: PackageManager.NameNotFoundException) {
    pkg.substringAfterLast('.')
}

@Composable
fun HomeScreen(
    now: LocalDateTime,
    setup: SetupState,
    items: List<NotifInfo>,
    is24Hour: Boolean,
    onSetHome: () -> Unit,
    onNotificationAccess: () -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenNotification: (String) -> Unit,
    onOpenPinned: () -> Unit = {},
    onDial: () -> Unit = {},
    onOpenChat: () -> Unit = {},
) {
    val pm = LocalContext.current.packageManager
    val strings = rememberStrings()
    val locale = currentLocale()
    // App names and notification text have a direction of their own, so they are wrapped before they meet our text.
    val bidi = remember(locale) { BidiFormatter.getInstance(locale) }
    // Every teaching tap bumps the version, so the list is ranked again with what Gnomon just learned.
    val learnVersion = NotificationHub.learnVersion
    val ranked = remember(items, now.minute, now.hour, learnVersion) {
        rankNotifications(items, System.currentTimeMillis(), NotificationHub.learner)
    }
    LaunchedEffect(ranked) { NotificationHub.noteSurfaced(ranked.needsYou.map { it.key }) }
    var heldOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = heldOpen) { heldOpen = false }
    val access = setup.hasAccess
    val clock = TimeText.clock(now.hour, now.minute, is24Hour, locale)
    Box(Modifier.fillMaxSize()) {
        HomeBackdrop(now.hour * 60 + now.minute)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val ledCell = maxWidth * 0.46f / PixelFont.widthCells("00:00")
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(Modifier.fillMaxWidth()) {
                        Column {
                            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(ledCell * 2)) {
                                PixelText(
                                    clock.digits, ledCell, Color(Theme.SUN),
                                    shadow = Color(Theme.SHADOW), led = true,
                                    modifier = Modifier.testTag("led_clock"), description = clock.spoken,
                                )
                                clock.period?.let { PixelText(it, 3.dp, Color(Theme.SUN), description = null) }
                            }
                            Spacer(Modifier.height(6.dp))
                            PixelText(TimeText.dateLine(now.toLocalDate(), locale), 2.dp, Color(Theme.FG).copy(alpha = 0.85f))
                        }
                    }
                }
                // Clear sky between the clock and the panes: the sun or moon and the dither show here.
                // Two clock cells tall: the 48 dp tap targets below take more room than the old 28 dp buttons did.
                Spacer(Modifier.height(ledCell * 2))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Pane(
                        strings.text(R.string.pane_gnomon),
                        accent = Color(Theme.EMBER), titleColor = Color(Theme.EMBER), modifier = Modifier.fillMaxWidth(),
                    ) {
                        BasicText(
                            gnomonLine(strings, now.hour, now.minute, ranked.needsYou.size, ranked.heldBackCount, access, is24Hour, locale),
                            style = body(Theme.FG), modifier = Modifier.testTag("gnomon_line"),
                        )
                    }
                    if (!setup.complete) {
                        Pane(Copy.setupTitle(strings, setup.missing.size), modifier = Modifier.fillMaxWidth().testTag("setup_pane")) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (SetupStep.HOME in setup.missing) {
                                    SetupRow(strings.text(R.string.setup_home), strings.text(R.string.button_set_home), "btn_set_home", onSetHome)
                                }
                                if (SetupStep.LISTENER in setup.missing) {
                                    SetupRow(strings.text(R.string.setup_listener), strings.text(R.string.button_allow), "btn_allow_notifications", onNotificationAccess)
                                }
                            }
                        }
                    }
                    Pane(
                        Copy.needsYouTitle(strings, access, ranked.needsYou.size),
                        modifier = Modifier.fillMaxWidth().testTag("needs_pane"),
                        titleDescription = Copy.needsYouDescription(strings, access, ranked.needsYou.size),
                    ) {
                        if (ranked.needsYou.isEmpty()) {
                            BasicText(Copy.needsYouEmpty(strings, access), style = body(Theme.DIM))
                        } else {
                            // No gap between rows: each row's 48 dp button box already leaves room above and below.
                            Column {
                                for (n in ranked.needsYou) NeedRow(strings, bidi.unicodeWrap(appLabel(pm, n.packageName)), n, ranked.why[n.key], bidi, onOpenNotification)
                            }
                        }
                    }
                    Pane(
                        Copy.heldBackTitle(strings, access, ranked.heldBackCount),
                        modifier = Modifier.fillMaxWidth().testTag("held_back_pane"),
                        titleDescription = Copy.heldBackDescription(strings, access, ranked.heldBackCount),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            BasicText(
                                Copy.heldBackBody(strings, access, ranked.heldBackCount),
                                style = body(Theme.DIM, 12f),
                            )
                            if (access && ranked.heldBackCount > 0) {
                                PixelButton(
                                    strings.text(R.string.button_show_list), "btn_show_held", { heldOpen = true }, quiet = true,
                                    description = strings.text(R.string.show_list_description),
                                )
                            }
                        }
                    }
                }
                // PHONE, PINNED and CHAT share this row with the bar; the bar may shrink to 112 dp before the row would wrap.
                BottomBar(strings, onOpenDrawer, barMin = 112.dp) {
                    PixelButton(
                        strings.text(R.string.button_phone), "btn_dial", onDial, quiet = true,
                        description = strings.text(R.string.phone_description),
                    )
                    PixelButton(
                        strings.text(R.string.button_pinned), "btn_open_pinned", onOpenPinned, quiet = true,
                        description = strings.text(R.string.pinned_open_description),
                    )
                    PixelButton(
                        strings.text(R.string.button_chat), "chat_button", onOpenChat, quiet = true,
                        description = strings.text(R.string.chat_open_description),
                    )
                }
            }
        }
        if (heldOpen) HeldBackScreen(ranked, access) { heldOpen = false }
    }
}

/**
 * The ground of the home screen in the current era: the sky with its wallpaper treatment, colour and texture. Home and
 * the pinned page both draw it, so the pinned page reads as a second page of the same home. The sky is a scene and is
 * read left to right in every language, so it does not mirror.
 */
@Composable
internal fun HomeBackdrop(minuteOfDay: Int) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        SkyCanvas(minuteOfDay)
    }
}

/**
 * The bottom row of the home and pinned pages: the drawer bar, then the page's buttons. The bar takes the room that is
 * left, but never less than [barMin] (200 dp, or less on the home page, whose row holds three buttons); when the window is narrow or the text is large the buttons wrap to a second line
 * instead of squeezing the bar into a tall, thin column.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BottomBar(strings: Strings, onOpenDrawer: () -> Unit, barMin: Dp = 200.dp, buttons: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PromptBar(strings, onOpenDrawer, Modifier.weight(1f).widthIn(min = barMin))
        buttons()
    }
}

/** The bar at the bottom of the home and pinned pages that opens the app drawer. */
@Composable
internal fun PromptBar(strings: Strings, onOpenDrawer: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .heightIn(min = 48.dp)
            .background(Color(Theme.PANEL))
            .eraBorder(Color(Theme.SUN))
            .testTag("prompt_bar")
            .clickable(role = Role.Button, onClick = onOpenDrawer)
            .semantics { contentDescription = strings.text(R.string.prompt_description) }
            .padding(horizontal = 9.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PixelText(">", 2.dp, Color(Theme.SAGE), description = null)
        PixelText(strings.text(R.string.prompt_apps), 2.dp, Color(Theme.FG), description = null)
        // One line, cut with an ellipsis when the bar is narrow: the bar stays the same height whatever else shares its row.
        // The hint may shrink: it is cut with an ellipsis, and it reports no minimum width so the row can keep the buttons on one line.
        BasicText(
            strings.text(R.string.prompt_hint), style = body(Theme.DIM, 12f), maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).reportsNoMinimumWidth(),
        )
    }
}

/**
 * Measures its content as usual but reports a minimum intrinsic width of zero. A single-line text reports its whole line as its
 * minimum, which makes a row that wraps by minimum width (FlowRow) break before the text has been asked to shrink.
 */
private fun Modifier.reportsNoMinimumWidth(): Modifier = this.then(object : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = 0
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = measurable.maxIntrinsicWidth(height)
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = measurable.minIntrinsicHeight(width)
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = measurable.maxIntrinsicHeight(width)
})

@Composable
private fun SetupRow(text: String, label: String, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(text, style = body(Theme.FG, 12f), modifier = Modifier.weight(1f))
        PixelButton(label, tag, onClick)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NeedRow(strings: Strings, app: String, n: NotifInfo, why: Reason?, bidi: BidiFormatter, onOpen: (String) -> Unit) {
    // Only text that exists is wrapped, so a blank part stays blank and the headline falls back correctly.
    val headline = Copy.headline(
        strings,
        if (n.title.isBlank()) "" else bidi.unicodeWrap(n.title),
        if (n.text.isBlank()) "" else bidi.unicodeWrap(n.text),
    )
    val marked = NotificationHub.learner.innerTag(n) == InnerTag.MARKED
    Column(Modifier.fillMaxWidth().testTag("need_row"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The text sits at the start and OPEN at the end, as before; the teaching buttons wrap on the line below.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                BasicText(app, style = body(Theme.DIM, 10f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicText(headline, style = body(Theme.FG, 12.5f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (why != null) {
                    BasicText(
                        Copy.reason(strings, why, app, if (n.title.isBlank()) "" else bidi.unicodeWrap(n.title)),
                        style = body(Theme.DIM, 11f), modifier = Modifier.testTag("need_reason"),
                    )
                }
            }
            PixelButton(
                strings.text(R.string.open_label), "btn_open", { onOpen(n.key) }, quiet = true,
                description = strings.text(R.string.open_notification, app, headline),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PixelButton(
                strings.text(R.string.button_not_important), "btn_not_important", { NotificationHub.notImportant(n) }, quiet = true,
                description = strings.text(R.string.not_important_description, app, headline),
            )
            if (n.sender != null && !marked) {
                PixelButton(
                    strings.text(R.string.button_inner_circle), "btn_inner_circle", { NotificationHub.markInner(n) }, quiet = true,
                    description = strings.text(R.string.inner_circle_description, app, headline),
                )
            }
        }
    }
}
