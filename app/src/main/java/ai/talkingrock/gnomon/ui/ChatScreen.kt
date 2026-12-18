package ai.talkingrock.gnomon.ui

import ai.talkingrock.gnomon.R
import androidx.activity.compose.LocalActivity
import android.view.WindowManager
import ai.talkingrock.gnomon.PixelButton
import ai.talkingrock.gnomon.PixelText
import ai.talkingrock.gnomon.Theme
import ai.talkingrock.gnomon.TimeText
import ai.talkingrock.gnomon.body
import ai.talkingrock.gnomon.chat.ModelState
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.chat.statusText
import ai.talkingrock.gnomon.currentLocale
import ai.talkingrock.gnomon.eraBorder
import ai.talkingrock.gnomon.memory.Admission
import ai.talkingrock.gnomon.rememberStrings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Chat with Gnomon. Everything runs on this phone. [heldBackCount] is the number the home screen shows for held-back
 * notifications (the ranking's own output), so chat quotes the same number; [hasAccess] says whether that number is known.
 * Each answer carries its sources, made from the remembered messages that were put in front of the model. Every screen ends
 * with a visible Done, and nothing here nudges the person to stay.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    controller: ChatController,
    heldBackCount: Int,
    hasAccess: Boolean,
    is24Hour: Boolean,
    onOpenKnows: () -> Unit,
    onClose: () -> Unit,
) {
    val strings = rememberStrings()
    val locale = currentLocale()
    val bidi = BidiFormatter.getInstance(locale)
    var draft by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { controller.open() }
    DisposableEffect(Unit) { onDispose { controller.close() } }
    // One inset strategy: while the chat is open the window neither pans nor resizes for the keyboard, and imePadding below
    // lifts the input row above it. The activity's own mode comes back when the chat closes.
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val before = window?.attributes?.softInputMode
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        onDispose { if (before != null) window.setSoftInputMode(before) }
    }
    LaunchedEffect(controller.lines.size) {
        if (controller.lines.isNotEmpty()) list.animateScrollToItem(controller.lines.size - 1)
    }
    fun submit() {
        val text = draft.trim()
        if (text.isEmpty() || controller.busy) return
        draft = ""
        notice = null
        controller.send(text, ToolFacts(LocalDateTime.now(), is24Hour, locale, heldBackCount, hasAccess))
    }
    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("chat_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(strings.text(R.string.chat_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                PixelButton(strings.text(R.string.button_done), "btn_done_chat", onClose, quiet = true)
            }
            BasicText(strings.text(R.string.chat_local_note), style = body(Theme.DIM, 11f), modifier = Modifier.testTag("chat_local_note"))
            BasicText(strings.text(R.string.chat_scope_notice), style = body(Theme.SUN, 12f), modifier = Modifier.testTag("chat_scope_notice"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PixelButton(strings.text(R.string.button_knows), "btn_open_knows", onOpenKnows, quiet = true)
            }
            val state = controller.state
            if (state != ModelState.Ready) {
                BasicText(state.statusText(strings), style = body(Theme.SAGE, 12f), modifier = Modifier.testTag("chat_model_status"))
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(controller.lines) { _, line ->
                    Column(Modifier.fillMaxWidth().testTag(if (line.fromPerson) "chat_line_you" else "chat_line_gnomon")) {
                        BasicText(
                            strings.text(if (line.fromPerson) R.string.chat_you else R.string.chat_gnomon),
                            style = body(if (line.fromPerson) Theme.LAV else Theme.SAGE, 10f),
                        )
                        BasicText(bidi.unicodeWrap(line.text), style = body(Theme.FG, 13f))
                        for (chip in line.sources) {
                            val day = Instant.ofEpochMilli(chip.whenMs).atZone(ZoneId.systemDefault()).toLocalDate()
                            BasicText(
                                strings.text(R.string.chat_source, TimeText.dateLine(day, locale), bidi.unicodeWrap(chip.chatTitle)),
                                style = body(Theme.DIM, 11f),
                                modifier = Modifier.testTag("chat_source"),
                            )
                        }
                        if (line.fromPerson && line.messageId != 0L) {
                            FlowRow {
                                PixelButton(
                                    strings.text(R.string.button_remember), "btn_remember",
                                    {
                                        notice = strings.text(if (controller.remember(line) is Admission.TooMany) R.string.chat_profile_full else R.string.chat_remembered)
                                    },
                                    quiet = true,
                                    description = strings.text(R.string.remember_description, line.text),
                                )
                            }
                        }
                    }
                }
            }
            notice?.let { BasicText(it, style = body(Theme.SAGE, 12f), modifier = Modifier.testTag("chat_notice")) }
            if (controller.answering) {
                BasicText(strings.text(R.string.chat_thinking), style = body(Theme.DIM, 11f), modifier = Modifier.testTag("chat_busy"))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).background(Color(Theme.PANEL)).eraBorder(Color(Theme.RULE))
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = body(Theme.FG, 13f),
                        cursorBrush = SolidColor(Color(Theme.SUN)),
                        modifier = Modifier.fillMaxWidth().testTag("chat_input")
                            .semantics { contentDescription = strings.text(R.string.chat_input_description) },
                    )
                    if (draft.isEmpty()) BasicText(strings.text(R.string.chat_hint), style = body(Theme.DIM, 13f))
                }
                if (controller.answering) {
                    PixelButton(strings.text(R.string.button_stop), "btn_stop", { controller.stop() }, quiet = true, description = strings.text(R.string.stop_description))
                } else {
                    PixelButton(strings.text(R.string.button_send), "btn_send", ::submit, description = strings.text(R.string.send_description))
                }
            }
        }
    }
}
