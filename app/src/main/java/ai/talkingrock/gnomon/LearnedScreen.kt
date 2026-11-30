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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter

/**
 * What Gnomon learned: the pins and taught channels, each with an undo, the on-device tallies, and Reset learning. It
 * shows identifiers and counts only; no notification text and no person's name is ever kept to show here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LearnedScreen(onClose: () -> Unit) {
    val strings = rememberStrings()
    val pm = LocalContext.current.packageManager
    val bidi = BidiFormatter.getInstance(currentLocale())
    val version = NotificationHub.learnVersion
    val summary = remember(version) { NotificationHub.learner.summary() }
    val counters = remember(version) { NotificationHub.learner.counters() }
    var confirming by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("learned_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(strings.text(R.string.learned_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                PixelButton(strings.text(R.string.button_close), "btn_close_learned", onClose, quiet = true)
            }
            BasicText(strings.text(R.string.learned_privacy), style = body(Theme.DIM, 12f), modifier = Modifier.testTag("learned_privacy"))
            Column(Modifier.testTag("learned_stats")) {
                BasicText(strings.count(R.plurals.learned_stat_shown, counters.shown, counters.shown), style = body(Theme.FG, 12f))
                BasicText(strings.count(R.plurals.learned_stat_opened, counters.opened, counters.opened), style = body(Theme.FG, 12f))
                BasicText(strings.count(R.plurals.learned_stat_taught, counters.taught, counters.taught), style = body(Theme.FG, 12f))
            }
            if (summary.isEmpty()) {
                BasicText(strings.text(R.string.learned_empty), style = body(Theme.FG), modifier = Modifier.testTag("learned_empty"))
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(summary.entries) { _, entry ->
                    val line = Copy.learnedLine(strings, entry, bidi.unicodeWrap(appLabel(pm, entry.pkg)))
                    Column(Modifier.fillMaxWidth().testTag("learned_line")) {
                        BasicText(line, style = body(Theme.FG, 12.5f))
                        FlowRow {
                            PixelButton(
                                strings.text(R.string.button_undo), "btn_undo", { NotificationHub.undo(entry) }, quiet = true,
                                description = strings.text(R.string.undo_description, line),
                            )
                        }
                    }
                }
            }
            if (confirming) {
                BasicText(strings.text(R.string.reset_confirm_text), style = body(Theme.FG), modifier = Modifier.testTag("reset_confirm_text"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelButton(strings.text(R.string.button_confirm_reset), "btn_confirm_reset", {
                        NotificationHub.resetLearning()
                        confirming = false
                    })
                    PixelButton(strings.text(R.string.button_cancel), "btn_cancel_reset", { confirming = false }, quiet = true)
                }
            } else {
                FlowRow {
                    PixelButton(strings.text(R.string.button_reset_learning), "btn_reset_learning", { confirming = true }, quiet = true)
                }
            }
        }
    }
}
