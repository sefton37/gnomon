package ai.talkingrock.gnomon

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter

/**
 * Everything Gnomon holds back from the needs-you list, one row each, with the reason it is held. The count on the home
 * screen is the length of this list. Ongoing, media, progress and summary notifications are not in it (the note says
 * so). Open fires the notification's own target; Always show teaches Gnomon to list this kind of notification.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HeldBackScreen(ranked: Ranked, hasAccess: Boolean, onClose: () -> Unit) {
    val strings = rememberStrings()
    val pm = LocalContext.current.packageManager
    val bidi = BidiFormatter.getInstance(currentLocale())
    val count = if (hasAccess) ranked.held.size else 0
    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("held_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(
                    Copy.heldListTitle(strings, hasAccess, count), 3.dp, Color(Theme.SUN),
                    modifier = Modifier.weight(1f).padding(end = 8.dp).testTag("held_title"),
                )
                PixelButton(strings.text(R.string.button_close), "btn_close_held", onClose, quiet = true)
            }
            BasicText(strings.text(R.string.held_list_note), style = body(Theme.DIM, 12f), modifier = Modifier.testTag("held_note"))
            if (!hasAccess || ranked.held.isEmpty()) {
                BasicText(Copy.heldListEmpty(strings, hasAccess), style = body(Theme.FG), modifier = Modifier.testTag("held_empty"))
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(ranked.held, key = { it.key }) { n ->
                        val app = remember(n.packageName) { appLabel(pm, n.packageName) }
                        val appText = bidi.unicodeWrap(app)
                        val headline = Copy.headline(
                            strings,
                            if (n.title.isBlank()) "" else bidi.unicodeWrap(n.title),
                            if (n.text.isBlank()) "" else bidi.unicodeWrap(n.text),
                        )
                        val why = ranked.heldWhy[n.key]
                        Column(Modifier.fillMaxWidth().testTag("held_row"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(appText, style = body(Theme.DIM, 10f), maxLines = 1)
                            BasicText(headline, style = body(Theme.FG, 12.5f), maxLines = 2)
                            if (why != null) {
                                BasicText(
                                    Copy.reason(strings, why, appText, bidi.unicodeWrap(n.title)),
                                    style = body(Theme.DIM, 11f), modifier = Modifier.testTag("held_reason"),
                                )
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PixelButton(
                                    strings.text(R.string.open_label), "btn_open_held", { NotificationHub.open(n.key) }, quiet = true,
                                    description = strings.text(R.string.open_notification, appText, headline),
                                )
                                PixelButton(
                                    strings.text(R.string.button_always_show), "btn_always_show", { NotificationHub.alwaysShow(n) },
                                    description = strings.text(R.string.always_show_description, appText, headline),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
