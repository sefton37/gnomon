package ai.talkingrock.gnomon.ui

import ai.talkingrock.gnomon.PixelButton
import ai.talkingrock.gnomon.PixelText
import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.Theme
import ai.talkingrock.gnomon.body
import ai.talkingrock.gnomon.rememberStrings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * The open-source notices, in the app where the person can read them. SQLCipher's BSD-style licence requires its
 * copyright notice and licence grant to be reproduced in a place the user can reach; llama.cpp, the chat model and the
 * Lithium-derived bridge are named with their licences. The text is a resource, kept in English as the licences are.
 */
@Composable
fun LicencesScreen(onClose: () -> Unit) {
    val strings = rememberStrings()
    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("licences_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(strings.text(R.string.licences_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                PixelButton(strings.text(R.string.button_close), "btn_close_licences", onClose, quiet = true)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                BasicText(strings.text(R.string.licences_body), style = body(Theme.FG, 11f), modifier = Modifier.testTag("licences_body"))
            }
        }
    }
}
