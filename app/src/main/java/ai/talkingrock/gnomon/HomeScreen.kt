package ai.talkingrock.gnomon

import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime
import java.time.format.TextStyle as DateTextStyle
import java.util.Locale

private fun body(color: Int, size: Float = 13f) =
    TextStyle(color = Color(color), fontSize = size.sp, fontFamily = FontFamily.Monospace, lineHeight = (size * 1.4f).sp)

private fun dateLine(now: LocalDateTime): String {
    val day = now.dayOfWeek.getDisplayName(DateTextStyle.SHORT, Locale.ENGLISH)
    val month = now.month.getDisplayName(DateTextStyle.SHORT, Locale.ENGLISH)
    return "$day ${now.dayOfMonth} $month".uppercase()
}

/** The app name for a package, from the launcher query's visibility; the package's last segment when it is not visible. */
private fun appLabel(pm: PackageManager, pkg: String): String = try {
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (_: PackageManager.NameNotFoundException) {
    pkg.substringAfterLast('.')
}

@Composable
fun HomeScreen(
    now: LocalDateTime,
    setup: SetupState,
    items: List<NotifInfo>,
    onSetHome: () -> Unit,
    onNotificationAccess: () -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenNotification: (String) -> Unit,
) {
    val pm = LocalContext.current.packageManager
    val ranked = remember(items, now.minute, now.hour) { rankNotifications(items, System.currentTimeMillis()) }
    Box(Modifier.fillMaxSize()) {
        SkyCanvas(now.hour * 60 + now.minute)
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
                Column {
                    PixelText(
                        LedClock.format(now.hour, now.minute), ledCell, Color(Theme.SUN),
                        shadow = Color(0xFF3D2814), led = true, modifier = Modifier.testTag("led_clock"),
                    )
                    Spacer(Modifier.height(6.dp))
                    PixelText(dateLine(now), 2.dp, Color(Theme.FG).copy(alpha = 0.85f))
                }
                // Clear sky between the clock and the panes: the sun or moon and the dither show here.
                Spacer(Modifier.height(ledCell * 3))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Pane("GNOMON", accent = Color(Theme.EMBER), titleColor = Color(Theme.EMBER), modifier = Modifier.fillMaxWidth()) {
                        BasicText(
                            gnomonLine(now.hour, now.minute, ranked.needsYou.size, ranked.heldBackCount, setup.listenerEnabled),
                            style = body(Theme.FG), modifier = Modifier.testTag("gnomon_line"),
                        )
                    }
                    if (!setup.complete) {
                        Pane("SETUP " + setup.missing.size, modifier = Modifier.fillMaxWidth().testTag("setup_pane")) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (SetupStep.HOME in setup.missing) {
                                    SetupRow("Make Gnomon your home app.", "SET HOME", "btn_set_home", onSetHome)
                                }
                                if (SetupStep.LISTENER in setup.missing) {
                                    SetupRow("Let Gnomon read notifications, on this phone only.", "ALLOW", "btn_allow_notifications", onNotificationAccess)
                                }
                            }
                        }
                    }
                    Pane(if (setup.listenerEnabled) "NEEDS YOU " + ranked.needsYou.size else "NEEDS YOU -", modifier = Modifier.fillMaxWidth().testTag("needs_pane")) {
                        if (ranked.needsYou.isEmpty()) {
                            BasicText(Copy.needsYouEmpty(setup.listenerEnabled), style = body(Theme.DIM))
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                for (n in ranked.needsYou) NeedRow(appLabel(pm, n.packageName), n, onOpenNotification)
                            }
                        }
                    }
                    Pane(Copy.heldBackTitle(setup.listenerEnabled, ranked.heldBackCount), modifier = Modifier.fillMaxWidth().testTag("held_back_pane")) {
                        BasicText(
                            Copy.heldBackBody(setup.listenerEnabled, ranked.heldBackCount),
                            style = body(Theme.DIM, 12f),
                        )
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(Theme.PANEL))
                        .border(2.dp, Color(Theme.SUN))
                        .clickable(onClick = onOpenDrawer)
                        .testTag("prompt_bar")
                        .padding(horizontal = 9.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PixelText(">", 2.dp, Color(Theme.SAGE))
                    PixelText("APPS", 2.dp, Color(Theme.FG))
                    BasicText("search or browse", style = body(Theme.DIM, 12f))
                }
            }
        }
    }
}

@Composable
private fun SetupRow(text: String, label: String, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(text, style = body(Theme.FG, 12f), modifier = Modifier.weight(1f))
        PixelButton(label, tag, onClick)
    }
}

@Composable
private fun NeedRow(app: String, n: NotifInfo, onOpen: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag("need_row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(app, style = body(Theme.DIM, 10f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val headline = listOf(n.title, n.text).filter { it.isNotBlank() }.joinToString(": ")
            BasicText(headline.ifBlank { "New notification" }, style = body(Theme.FG, 12.5f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        PixelButton("OPEN", "btn_open", { onOpen(n.key) }, quiet = true)
    }
}
