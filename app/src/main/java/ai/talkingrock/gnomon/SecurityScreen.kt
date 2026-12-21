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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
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

private fun postureName(id: String): Int = when (id) {
    Posture.INSTALL_SOURCE -> R.string.posture_name_install_source
    Posture.DEBUGGABLE -> R.string.posture_name_debuggable
    Posture.TEST_KEYS -> R.string.posture_name_test_keys
    Posture.SU_BINARY -> R.string.posture_name_su_binary
    Posture.SCREEN_LOCK -> R.string.posture_name_screen_lock
    else -> R.string.posture_name_attestation
}

private fun postureStatus(s: Posture.Status): Int = when (s) {
    Posture.Status.OK -> R.string.posture_status_ok
    Posture.Status.WARN -> R.string.posture_status_warn
    Posture.Status.UNKNOWN -> R.string.posture_status_unknown
}

private fun cannotKnow(id: String): Int = when (id) {
    "revocation" -> R.string.cannot_know_revocation
    "runtime_hooking" -> R.string.cannot_know_runtime_hooking
    "other_apps_grants" -> R.string.cannot_know_other_apps_grants
    else -> R.string.cannot_know_network_state
}

private fun levelText(level: String?): Int = when (level) {
    "STRONGBOX" -> R.string.security_level_strongbox
    "TEE" -> R.string.security_level_tee
    "SOFTWARE" -> R.string.security_level_software
    else -> R.string.security_level_unknown
}

/**
 * The Security screen: what the phone shows about itself (advisory), where the keys live, which outside accessibility
 * services are on, what Gnomon cannot tell, what it cannot stop, and the two buttons that act: Lock now and Wipe
 * everything. It also holds the Reach switch (off by default). Wipe takes two taps (the second is a different button), and [onWipe] is what the caller guards with the
 * phone lock. The screen draws nothing secret.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SecurityScreen(resumes: Int, onLockNow: () -> Unit, onWipe: () -> Unit, onClose: () -> Unit) {
    val strings = rememberStrings()
    val context = LocalContext.current
    val lines = remember { Posture.assess(Posture.collect(context)) }
    val level = remember { KeyPolicy.levelOfLearnerKey() }
    val services = remember { A11yAdvisory.collect(context) }
    var confirming by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("security_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(strings.text(R.string.security_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                PixelButton(strings.text(R.string.button_close), "btn_close_security", onClose, quiet = true)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PixelText(strings.text(R.string.security_posture_title), 2.dp, Color(Theme.SUN))
                for (l in lines) {
                    BasicText(
                        strings.text(R.string.posture_line, strings.text(postureName(l.id)), strings.text(postureStatus(l.status))),
                        style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("security_posture_" + l.id),
                    )
                }
                BasicText(strings.text(R.string.security_posture_note), style = body(Theme.DIM, 11.5f))
                BasicText(
                    strings.text(R.string.security_keys_level, strings.text(levelText(level))),
                    style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("security_key_level"),
                )
                val outside = A11yAdvisory.line(services)
                BasicText(
                    if (outside.isEmpty()) strings.text(R.string.security_a11y_none) else strings.text(R.string.security_a11y_some, outside),
                    style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("security_a11y"),
                )
                BasicText(strings.text(R.string.security_a11y_note), style = body(Theme.DIM, 11.5f))
                PixelText(strings.text(R.string.security_cannot_know_title), 2.dp, Color(Theme.SUN))
                for (id in Posture.CANNOT_KNOW) BasicText(strings.text(cannotKnow(id)), style = body(Theme.FG, 12f))
                ReachSection(resumes)
                PixelText(strings.text(R.string.security_cannot_title), 2.dp, Color(Theme.SUN))
                BasicText(strings.text(R.string.security_cannot_body), style = body(Theme.FG, 12f), modifier = Modifier.testTag("security_cannot_body"))
                if (locked) BasicText(strings.text(R.string.security_locked), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("security_locked"))
            }
            if (!confirming) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PixelButton(
                        strings.text(R.string.button_lock_now), "btn_lock_now", { onLockNow(); locked = true }, quiet = true,
                        description = strings.text(R.string.lock_now_description),
                    )
                    PixelButton(
                        strings.text(R.string.button_wipe_everything), "btn_wipe_everything", { confirming = true }, quiet = true,
                        description = strings.text(R.string.wipe_description),
                    )
                }
            } else {
                SecureScreen(SensitiveScreens.WIPE) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BasicText(strings.text(R.string.security_wipe_confirm), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("wipe_confirm_text"))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            PixelButton(strings.text(R.string.button_wipe_confirm), "btn_wipe_confirm", { confirming = false; onWipe() })
                            PixelButton(strings.text(R.string.button_wipe_cancel), "btn_wipe_cancel", { confirming = false }, quiet = true)
                        }
                    }
                }
            }
        }
    }
}
