package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.reach.ReachCopy
import ai.talkingrock.gnomon.reach.ReachDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** What the Reach section shows, read off the phone each time it is drawn. */
internal data class ReachView(val enabled: Boolean, val granted: Boolean, val lines: List<String>)

/**
 * Reach, in the Security screen: the one place the person turns it on and off and reads what it counted. It is opt-in and off
 * by default; it speaks only here, when the screen is open (no notification, no badge). Quiet suggestions are not shown here:
 * they belong to THE PLAY's staging banner. [resumes] changes when the app returns from Android's usage access page, so the
 * section reads the answer again. The reads (encrypted files, the Keystore, app labels) run off the main thread.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReachSection(resumes: Int) {
    val context = LocalContext.current
    val strings = rememberStrings()
    var changes by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    // Until the first read lands only the title shows, so a state the phone has not confirmed is never drawn.
    val loaded by produceState<ReachView?>(null, resumes, changes) {
        value = withContext(Dispatchers.IO) {
            val access = ReachDevice.access(context)
            ReachView(
                access.enabled(), access.granted(),
                ReachDevice.latestDay(context).map { (label, row) -> ReachCopy.line(label, row.visits, row.foregroundMs) },
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("reach_section")) {
        PixelText(strings.text(R.string.reach_title), 2.dp, Color(Theme.SUN))
        val view = loaded ?: return@Column
        BasicText(
            strings.text(if (view.enabled) R.string.reach_on_note else R.string.reach_off_note),
            style = body(Theme.FG, 12f), modifier = Modifier.testTag("reach_note"),
        )
        if (view.enabled && !view.granted) {
            BasicText(strings.text(R.string.reach_needs_access), style = body(Theme.FG, 12f), modifier = Modifier.testTag("reach_needs_access"))
        }
        if (view.enabled && view.granted) {
            if (view.lines.isEmpty()) {
                BasicText(ReachCopy.empty(), style = body(Theme.FG, 12f), modifier = Modifier.testTag("reach_empty"))
            }
            for (line in view.lines) BasicText(line, style = body(Theme.FG, 12f), modifier = Modifier.testTag("reach_line"))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (view.enabled) {
                PixelButton(
                    strings.text(R.string.button_reach_off), "btn_reach_off",
                    { scope.launch { withContext(Dispatchers.IO) { ReachDevice.turnOff(context) }; changes++ } }, quiet = true, description = strings.text(R.string.reach_off_description),
                )
            } else {
                PixelButton(
                    strings.text(R.string.button_reach_on), "btn_reach_on",
                    { scope.launch { withContext(Dispatchers.IO) { ReachDevice.turnOn(context) }; changes++ } }, quiet = true, description = strings.text(R.string.reach_on_description),
                )
            }
            PixelButton(
                strings.text(R.string.button_reach_settings), "btn_reach_settings",
                {
                    try {
                        context.startActivity(ReachDevice.usageAccessSettings())
                    } catch (_: ActivityNotFoundException) {
                        // No such page on this phone: nothing to open.
                    }
                },
                quiet = true, description = strings.text(R.string.reach_settings_description),
            )
        }
    }
}
