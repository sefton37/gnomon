package ai.talkingrock.gnomon.ui

import ai.talkingrock.gnomon.PixelButton
import ai.talkingrock.gnomon.PixelText
import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.SecureScreen
import ai.talkingrock.gnomon.SensitiveScreens
import ai.talkingrock.gnomon.Strings
import ai.talkingrock.gnomon.Theme
import ai.talkingrock.gnomon.TimeText
import ai.talkingrock.gnomon.body
import ai.talkingrock.gnomon.currentLocale
import ai.talkingrock.gnomon.eraBorder
import ai.talkingrock.gnomon.memory.Admission
import ai.talkingrock.gnomon.memory.Fact
import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.memory.ProfilePolicy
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import java.time.ZoneId

private fun sourceLabel(s: Strings, source: String): String = when {
    source == ProfilePolicy.SOURCE_TYPED -> s.text(R.string.source_typed)
    source == ProfilePolicy.SOURCE_EDITED -> s.text(R.string.source_edited)
    else -> s.text(R.string.source_chat)
}

/**
 * What Gnomon knows: every profile fact with where it came from, editable and forgettable; the saved chats, each with its
 * messages and a forget for the message or the whole chat; and forget everything, which erases the encrypted file and its
 * key. Nothing is hidden from this screen: what it lists is all that is stored.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KnowsScreen(store: MemoryStore, onOpenLicences: () -> Unit, onClose: () -> Unit) {
    val strings = rememberStrings()
    val locale = currentLocale()
    val bidi = BidiFormatter.getInstance(locale)
    var version by remember { mutableIntStateOf(0) }
    var editing by remember { mutableLongStateOf(0L) }
    var editText by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf("") }
    var confirmAll by remember { mutableStateOf(false) }
    var open by remember { mutableLongStateOf(0L) }
    var note by remember { mutableStateOf<String?>(null) }
    val facts = remember(version) { store.facts() }
    val sessions = remember(version) { store.sessions() }
    val messages = remember(version, open) { if (open == 0L) emptyList() else store.messages(open) }

    @Composable
    fun Field(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Color(Theme.PANEL)).eraBorder(Color(Theme.RULE))
                .padding(horizontal = 8.dp, vertical = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = { onChange(it.take(ProfilePolicy.MAX_FACT_CHARS)) },
                textStyle = body(Theme.FG, 13f),
                cursorBrush = SolidColor(Color(Theme.SUN)),
                modifier = Modifier.fillMaxWidth().then(modifier).semantics { contentDescription = hint },
            )
            if (value.isEmpty()) BasicText(hint, style = body(Theme.DIM, 13f))
        }
    }

    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("knows_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(strings.text(R.string.knows_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                PixelButton(strings.text(R.string.button_close), "btn_close_knows", onClose, quiet = true)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicText(strings.text(R.string.knows_intro), style = body(Theme.DIM, 12f), modifier = Modifier.testTag("knows_intro"))
                BasicText(
                    strings.count(R.plurals.knows_fact_count, facts.size, facts.size, ProfilePolicy.MAX_FACTS),
                    style = body(Theme.FG, 12f), modifier = Modifier.testTag("knows_count"),
                )
                if (facts.isEmpty()) BasicText(strings.text(R.string.knows_empty), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("knows_empty"))
                for (f: Fact in facts) {
                    Column(Modifier.fillMaxWidth().testTag("knows_fact"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (editing == f.id) {
                            Field(editText, { editText = it }, strings.text(R.string.knows_add_hint), Modifier.testTag("knows_edit_input"))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PixelButton(strings.text(R.string.button_save), "btn_save_fact", {
                                    if (store.editFact(f.id, editText)) editing = 0L
                                    version++
                                })
                                PixelButton(strings.text(R.string.button_cancel), "btn_cancel_edit", { editing = 0L }, quiet = true)
                            }
                        } else {
                            BasicText(bidi.unicodeWrap(f.text), style = body(Theme.FG, 13f), modifier = Modifier.testTag("knows_fact_text"))
                            BasicText(sourceLabel(strings, f.source), style = body(Theme.DIM, 10.5f), modifier = Modifier.testTag("knows_fact_source"))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PixelButton(
                                    strings.text(R.string.button_edit), "btn_edit_fact", { editing = f.id; editText = f.text }, quiet = true,
                                    description = strings.text(R.string.edit_description, f.text),
                                )
                                PixelButton(
                                    strings.text(R.string.button_forget), "btn_forget_fact", { store.forgetFact(f.id); note = strings.text(R.string.knows_forgotten); version++ },
                                    quiet = true, description = strings.text(R.string.forget_description, f.text),
                                )
                            }
                        }
                    }
                }
                Field(adding, { adding = it }, strings.text(R.string.knows_add_hint), Modifier.testTag("knows_add_input"))
                FlowRow {
                    PixelButton(strings.text(R.string.button_add_fact), "btn_add_fact", {
                        val verdict = store.addFact(adding, ProfilePolicy.SOURCE_TYPED, System.currentTimeMillis())
                        note = if (verdict is Admission.TooMany) strings.text(R.string.chat_profile_full) else null
                        if (verdict is Admission.Ok) adding = ""
                        version++
                    })
                }
                note?.let { BasicText(it, style = body(Theme.SAGE, 12f), modifier = Modifier.testTag("knows_note")) }

                PixelText(strings.text(R.string.knows_chats_heading), 2.dp, Color(Theme.LAV))
                if (sessions.isEmpty()) BasicText(strings.text(R.string.knows_chats_empty), style = body(Theme.DIM, 12f), modifier = Modifier.testTag("knows_chats_empty"))
                for (s in sessions) {
                    val day = Instant.ofEpochMilli(s.startedMs).atZone(ZoneId.systemDefault()).toLocalDate()
                    val title = strings.text(R.string.knows_chat_line, bidi.unicodeWrap(s.title), TimeText.dateLine(day, locale))
                    Column(Modifier.fillMaxWidth().testTag("knows_chat"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(title, style = body(Theme.FG, 12.5f))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PixelButton(
                                strings.text(if (open == s.id) R.string.button_hide_messages else R.string.button_show_messages), "btn_chat_messages",
                                { open = if (open == s.id) 0L else s.id }, quiet = true,
                            )
                            PixelButton(
                                strings.text(R.string.button_forget_chat), "btn_forget_chat",
                                { store.forgetSession(s.id); if (open == s.id) open = 0L; note = strings.text(R.string.knows_forgotten); version++ },
                                quiet = true, description = strings.text(R.string.forget_description, title),
                            )
                        }
                        if (open == s.id) {
                            for (m in messages) {
                                Row(Modifier.fillMaxWidth().testTag("knows_message"), verticalAlignment = Alignment.CenterVertically) {
                                    BasicText(bidi.unicodeWrap(m.text), style = body(Theme.DIM, 11.5f), modifier = Modifier.weight(1f))
                                    PixelButton(
                                        strings.text(R.string.button_forget), "btn_forget_message",
                                        { store.forgetMessage(m.id); note = strings.text(R.string.knows_forgotten); version++ },
                                        quiet = true, description = strings.text(R.string.forget_description, m.text),
                                    )
                                }
                            }
                        }
                    }
                }

                if (confirmAll) {
                    BasicText(strings.text(R.string.forget_everything_confirm), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("forget_all_text"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PixelButton(strings.text(R.string.button_confirm_forget_everything), "btn_confirm_forget_all", {
                            store.forgetEverything()
                            confirmAll = false
                            open = 0L
                            note = strings.text(R.string.knows_forgotten)
                            version++
                        })
                        PixelButton(strings.text(R.string.button_cancel), "btn_cancel_forget_all", { confirmAll = false }, quiet = true)
                    }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PixelButton(strings.text(R.string.button_forget_everything), "btn_forget_all", { confirmAll = true }, quiet = true)
                        PixelButton(strings.text(R.string.button_licences), "btn_open_licences", onOpenLicences, quiet = true)
                    }
                }
            }
        }
    }
}

/** What Gnomon knows (saved chats, the old facts list, licences), reached from THE PLAY's NOW tab, still inside the secure-screen guard. */
@Composable
fun SecureKnowsScreen(store: MemoryStore, onOpenLicences: () -> Unit, onClose: () -> Unit) {
    SecureScreen(SensitiveScreens.KNOWS) { KnowsScreen(store, onOpenLicences, onClose) }
}
