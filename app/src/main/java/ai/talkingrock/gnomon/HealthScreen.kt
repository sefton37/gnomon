package ai.talkingrock.gnomon

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

/** The health lines in the person's own words, from the app's strings. */
class HealthLines(val listener: String, val homeRole: String, val model: String, val storage: String, val lastCrash: String)

private fun kilobytes(bytes: Long): Int = ((bytes + 1023L) / 1024L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

fun healthLines(strings: Strings, input: ReportInput): HealthLines {
    val listener = when {
        !input.accessEnabled -> strings.text(R.string.health_listener_off)
        input.listenerBound -> strings.text(R.string.health_listener_bound)
        else -> strings.text(R.string.health_listener_unbound)
    }
    val home = strings.text(if (input.homeRoleHeld) R.string.health_home_held else R.string.health_home_not_held)
    val tenths = input.modelTokensPerSecondTenths
    val model = when {
        !input.modelInstalled -> strings.text(R.string.health_model_none)
        !input.modelLoaded -> strings.text(R.string.health_model_installed)
        tenths > 0 -> strings.text(R.string.health_model_speed, tenths / 10, tenths % 10)
        else -> strings.text(R.string.health_model_loaded)
    }
    val storage = strings.text(
        R.string.health_storage,
        kilobytes(input.filesBytes), kilobytes(input.databasesBytes), kilobytes(input.cacheBytes), kilobytes(input.diagBytes),
    )
    val crash = if (input.crashSeconds <= 0L) {
        strings.text(R.string.health_no_crash)
    } else {
        val (cls, frame) = rootCause(input.trace)
        strings.text(R.string.health_last_crash, time(input.crashSeconds), cls, frame)
    }
    return HealthLines(listener, home, model, storage, crash)
}

/**
 * The health screen and, behind its button, the report screen: what Gnomon is doing, what last went wrong, the full report
 * as plain text, and two ways to hand it on (a share sheet, or a prefilled issue link in the browser). Gnomon itself
 * sends nothing; the app the person picks does.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthScreen(accessEnabled: Boolean, homeHeld: Boolean, onClose: () -> Unit) {
    val strings = rememberStrings()
    val context = LocalContext.current
    val input = remember(accessEnabled, homeHeld) { Diag.collectReportInput(context, accessEnabled, homeHeld) }
    val lines = remember(input) { healthLines(strings, input) }
    // The one report text: what is drawn on the screen is exactly what the share sheet receives.
    val report = remember(input) { buildReport(input) }
    var reportOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = reportOpen) { reportOpen = false }
    LaunchedEffect(reportOpen) { if (reportOpen) Diag.record(Ev.REPORT_OPENED) }

    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("health_screen")) {
        if (!reportOpen) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    PixelText(strings.text(R.string.health_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                    PixelButton(strings.text(R.string.button_close), "btn_close_health", onClose, quiet = true)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    BasicText(lines.listener, style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("health_listener"))
                    BasicText(lines.homeRole, style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("health_home_role"))
                    BasicText(lines.model, style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("health_model"))
                    BasicText(lines.storage, style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("health_storage"))
                    BasicText(lines.lastCrash, style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("health_last_crash"))
                    PixelText(strings.text(R.string.health_events_title), 2.dp, Color(Theme.SUN))
                    if (!input.exitHistoryAvailable) {
                        BasicText(strings.text(R.string.health_exit_needs_11), style = body(Theme.DIM, 11.5f))
                    }
                    val recent = recentEventsText(input.events, 12)
                    BasicText(
                        recent.ifEmpty { strings.text(R.string.health_events_empty) },
                        style = body(Theme.FG, 11.5f),
                        modifier = Modifier.testTag("health_events"),
                    )
                }
                FlowRow {
                    PixelButton(strings.text(R.string.button_report), "btn_report", { reportOpen = true })
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    PixelText(strings.text(R.string.report_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                    PixelButton(strings.text(R.string.button_close), "btn_close_report", { reportOpen = false }, quiet = true)
                }
                BasicText(strings.text(R.string.report_intro), style = body(Theme.DIM, 12f))
                BasicText(strings.text(R.string.report_share_line), style = body(Theme.FG, 12f), modifier = Modifier.testTag("report_share_line"))
                BasicText(strings.text(R.string.report_github_line), style = body(Theme.DIM, 11.5f), modifier = Modifier.testTag("report_github_line"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelButton(strings.text(R.string.button_share), "btn_share", {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, report)
                        }
                        try {
                            context.startActivity(Intent.createChooser(send, strings.text(R.string.report_share_chooser)))
                            Diag.record(Ev.REPORT_SHARED)
                        } catch (_: ActivityNotFoundException) {
                        }
                    })
                    PixelButton(strings.text(R.string.button_github), "btn_github", {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(githubIssueUrl(report))))
                            Diag.record(Ev.REPORT_URL_OPENED)
                        } catch (_: ActivityNotFoundException) {
                        }
                    }, quiet = true)
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    BasicText(report, style = body(Theme.FG, 11f), modifier = Modifier.testTag("report_text"))
                }
            }
        }
    }
}
