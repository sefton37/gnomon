package ai.talkingrock.gnomon.ui

import ai.talkingrock.gnomon.PixelButton
import ai.talkingrock.gnomon.PixelText
import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.Strings
import ai.talkingrock.gnomon.Theme
import ai.talkingrock.gnomon.TimeText
import ai.talkingrock.gnomon.body
import ai.talkingrock.gnomon.currentLocale
import ai.talkingrock.gnomon.eraBorder
import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.memory.ProfilePolicy
import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.Outcome
import ai.talkingrock.gnomon.play.PlayAction
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayExport
import ai.talkingrock.gnomon.play.PlayFiles
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.PlayReferee
import ai.talkingrock.gnomon.play.PlayScreenState
import ai.talkingrock.gnomon.play.PlayShareCapture
import ai.talkingrock.gnomon.play.PlayTab
import ai.talkingrock.gnomon.play.Proposal
import ai.talkingrock.gnomon.play.Rejection
import ai.talkingrock.gnomon.play.Rung
import ai.talkingrock.gnomon.rememberStrings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

private fun trustLabel(s: Strings, rung: Rung): String = s.text(
    when (rung) {
        Rung.SIGNED -> R.string.play_trust_signed
        Rung.POLICY -> R.string.play_trust_policy
        else -> R.string.play_trust_observed
    },
)

/** What a pending forget points at. */
private class Target(val kind: PlayKind, val id: Long)

/** The card being edited. Suggestions and Story facts count ids separately, so the id alone could mean either. */
private data class Editing(val proposal: Boolean, val id: Long)

/**
 * THE PLAY (spec K1 / S31): what Gnomon knows, as cards the owner can read, edit, export and forget. Four tabs (STORY, ACTS,
 * PEOPLE, NOW), a banner while suggestions wait in the tray (a tap opens the review: Keep, Edit or Drop, and nothing is kept
 * until Keep), and a footer with EXPORT and FORGET. What the tabs and the footer are is [PlayScreenState]; this file draws it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayScreen(store: MemoryStore, refresh: Int, onOpenChats: () -> Unit, onClose: () -> Unit) {
    val strings = rememberStrings()
    val locale = currentLocale()
    val bidi = BidiFormatter.getInstance(locale)
    val context = LocalContext.current
    val play = remember(store) { store.play() }
    val referee = play.referee
    var local by remember { mutableIntStateOf(0) }
    // Moving a card and keeping, dropping or forgetting one rewrite the whole encrypted file (VACUUM): that runs off the main thread.
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    // One at a time: a second tap while the file is being rewritten would find its card already gone and say "something went wrong".
    fun work(block: () -> Unit) {
        if (working) return
        working = true
        scope.launch(Dispatchers.IO) { try { block() } finally { working = false } }
    }
    // The legacy core profile moves into Your Story the first time the Play opens (and picks up anything remembered since).
    LaunchedEffect(store) {
        withContext(Dispatchers.IO) { play.migrateLegacyFacts() }
        local++
    }
    // Changes when this screen writes ([local]) and when the activity captured a share while it was open ([refresh]).
    var tab by remember { mutableStateOf(PlayTab.STORY) }
    var reviewing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Target?>(null) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var editText by remember { mutableStateOf(String()) }
    var adding by remember { mutableStateOf(String()) }
    var note by remember { mutableStateOf<String?>(null) }

    val proposals = remember(local, refresh) { play.proposals() }
    val state = PlayScreenState.from(proposals.size)
    val story = remember(local, refresh) { play.facts(0L) }
    val acts = remember(local, refresh) { play.acts().filter { it.id != 0L } }
    val allFacts = remember(local, refresh) { play.facts() }
    val people = remember(local, refresh) { play.people() }
    val scenes = remember(local, refresh) { play.scenes() }

    fun saved(text: String) { note = text; local++ }

    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PlayFiles.JSON_MIME)) { uri ->
        if (uri != null) note = strings.text(if (PlayFiles.write(context, uri, PlayExport.json(play))) R.string.play_export_done else R.string.play_export_failed)
    }
    val exportMd = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PlayFiles.MARKDOWN_MIME)) { uri ->
        if (uri != null) note = strings.text(if (PlayFiles.write(context, uri, PlayExport.markdown(play))) R.string.play_export_done else R.string.play_export_failed)
    }

    fun refusal(out: Outcome): String? = (out as? Outcome.Rejected)?.let {
        strings.text(
            when (it.rejection) {
                Rejection.TooMany -> R.string.play_keep_full
                Rejection.Empty -> R.string.play_err_empty
                Rejection.TooLong -> R.string.play_err_too_long
                is Rejection.StaleBasis -> R.string.play_err_stale
                else -> R.string.play_err_generic
            },
        )
    }

    @Composable
    fun Field(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Color(Theme.PANEL)).eraBorder(Color(Theme.RULE))
                .padding(horizontal = 8.dp, vertical = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = { onChange(it.take(PlayReferee.FACT_MAX)) },
                textStyle = body(Theme.FG, 13f),
                cursorBrush = SolidColor(Color(Theme.SUN)),
                modifier = Modifier.fillMaxWidth().then(modifier).semantics { contentDescription = hint },
            )
            if (value.isEmpty()) BasicText(hint, style = body(Theme.DIM, 13f))
        }
    }

    /** The Forget button of a card while forget mode is on. */
    @Composable
    fun ForgetCard(kind: PlayKind, id: Long) {
        if (forgetting) PixelButton(strings.text(R.string.button_forget), "play_card_forget", { confirm = Target(kind, id) }, quiet = true)
    }

    Box(Modifier.fillMaxSize().background(Color(Theme.BG).copy(alpha = 0.985f)).testTag("play_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(strings.text(R.string.play_title), 3.dp, Color(Theme.SUN), modifier = Modifier.weight(1f).padding(end = 8.dp))
                PixelButton(strings.text(R.string.button_close), "btn_close_play", onClose, quiet = true)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in state.tabs) PixelButton(strings.text(t.label), t.tag, { tab = t; reviewing = false; editing = null; adding = String() }, quiet = t != tab)
            }
            state.bannerText(strings)?.let { text ->
                // One node carries the tag, the click and the words, so a screen reader and the e2e driver read the count on the banner itself.
                BasicText(
                    text,
                    style = body(Theme.FG, 12.5f),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("play_staging_banner")
                        .clickable(role = Role.Button) { reviewing = !reviewing; editing = null }
                        .background(Color(Theme.OVER)).eraBorder(Color(Theme.SUN)).padding(10.dp),
                )
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (reviewing && proposals.isNotEmpty()) {
                    PixelText(strings.text(R.string.play_review_title), 2.dp, Color(Theme.LAV))
                    BasicText(strings.text(R.string.play_review_hint), style = body(Theme.DIM, 12f))
                    for (p: Proposal in proposals) {
                        val words = (referee.draftFrom(p.kind, p.payloadJson) as? PlayDraft.Fact)?.text.orEmpty()
                        Column(Modifier.fillMaxWidth().testTag("play_proposal"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (editing == Editing(true, p.id)) {
                                Field(editText, { editText = it }, strings.text(R.string.play_card_hint), Modifier.testTag("play_proposal_edit"))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PixelButton(strings.text(R.string.button_save), "play_btn_edit_save", {
                                        val typed = editText
                                        work {
                                            val out = referee.keep(p.id, PlayDraft.Fact(0L, typed))
                                            if (out is Outcome.Accepted) { editing = null; saved(strings.text(R.string.play_done)) } else note = refusal(out)
                                        }
                                    })
                                    PixelButton(strings.text(R.string.button_cancel), "play_btn_edit_cancel", { editing = null }, quiet = true)
                                }
                            } else {
                                BasicText(bidi.unicodeWrap(words), style = body(Theme.FG, 13f), modifier = Modifier.testTag("play_proposal_text"))
                                BasicText(
                                    strings.text(if (p.sourceRef == PlayShareCapture.SOURCE) R.string.play_proposal_share else R.string.play_proposal_other),
                                    style = body(Theme.DIM, 10.5f),
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PixelButton(strings.text(R.string.play_keep), "play_btn_keep", {
                                        work {
                                            val out = referee.keep(p.id)
                                            if (out is Outcome.Accepted) saved(strings.text(R.string.play_done)) else note = refusal(out)
                                        }
                                    })
                                    PixelButton(strings.text(R.string.button_edit), "play_btn_edit", { editing = Editing(true, p.id); editText = words }, quiet = true)
                                    PixelButton(strings.text(R.string.play_drop), "play_btn_drop", {
                                        work {
                                            referee.drop(p.id)
                                            saved(strings.text(R.string.play_done))
                                        }
                                    }, quiet = true)
                                }
                            }
                        }
                    }
                } else {
                    when (tab) {
                        PlayTab.STORY -> {
                            BasicText(strings.text(R.string.play_intro), style = body(Theme.DIM, 12f), modifier = Modifier.testTag("play_intro"))
                            BasicText(
                                strings.text(R.string.play_story_count, story.size, PlayReferee.MAX_STORY_FACTS),
                                style = body(Theme.FG, 12f), modifier = Modifier.testTag("play_story_count"),
                            )
                            if (story.isEmpty()) BasicText(strings.text(R.string.play_story_empty), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("play_story_empty"))
                            for (f in story) {
                                Column(Modifier.fillMaxWidth().testTag("play_card"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (editing == Editing(false, f.id)) {
                                        Field(editText, { editText = it }, strings.text(R.string.play_card_hint), Modifier.testTag("play_edit_input"))
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            PixelButton(strings.text(R.string.button_save), "play_btn_save_card", {
                                                val out = referee.update(PlayKind.FACT, f.id, f.version, PlayDraft.Fact(0L, editText), Rung.SIGNED, Actor.USER, ProfilePolicy.SOURCE_EDITED)
                                                if (out is Outcome.Accepted) { editing = null; saved(strings.text(R.string.play_done)) } else note = refusal(out)
                                            })
                                            PixelButton(strings.text(R.string.button_cancel), "play_btn_cancel_card", { editing = null }, quiet = true)
                                        }
                                    } else {
                                        BasicText(bidi.unicodeWrap(f.text), style = body(Theme.FG, 13f), modifier = Modifier.testTag("play_fact_text"))
                                        BasicText(trustLabel(strings, f.trust), style = body(Theme.DIM, 10.5f))
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            PixelButton(
                                                strings.text(R.string.button_edit), "play_btn_edit_card", { editing = Editing(false, f.id); editText = f.text }, quiet = true,
                                                description = strings.text(R.string.edit_description, f.text),
                                            )
                                            ForgetCard(PlayKind.FACT, f.id)
                                        }
                                    }
                                }
                            }
                            Field(adding, { adding = it }, strings.text(R.string.play_card_hint), Modifier.testTag("play_add_input"))
                            PixelButton(strings.text(R.string.play_add), "play_btn_add", {
                                val out = referee.create(PlayDraft.Fact(0L, adding), Rung.SIGNED, Actor.USER, ProfilePolicy.SOURCE_TYPED)
                                if (out is Outcome.Accepted) { adding = String(); saved(strings.text(R.string.play_done)) } else note = refusal(out)
                            })
                        }
                        PlayTab.ACTS -> {
                            if (acts.isEmpty()) BasicText(strings.text(R.string.play_acts_empty), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("play_acts_empty"))
                            for (a in acts) {
                                val own = allFacts.filter { it.actId == a.id }
                                Column(Modifier.fillMaxWidth().testTag("play_act"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    BasicText(strings.text(R.string.play_act_line, bidi.unicodeWrap(a.title), own.size), style = body(Theme.FG, 13f))
                                    if (a.intent.isNotEmpty()) BasicText(bidi.unicodeWrap(a.intent), style = body(Theme.DIM, 11.5f))
                                    for (f in own) BasicText(bidi.unicodeWrap(f.text), style = body(Theme.DIM, 11.5f), modifier = Modifier.testTag("play_act_fact_text"))
                                    ForgetCard(PlayKind.ACT, a.id)
                                }
                            }
                            Field(adding, { adding = it }, strings.text(R.string.play_act_hint), Modifier.testTag("play_add_act_input"))
                            PixelButton(strings.text(R.string.play_add), "play_btn_add_act", {
                                val out = referee.create(PlayDraft.Act(adding), Rung.SIGNED, Actor.USER, ProfilePolicy.SOURCE_TYPED)
                                if (out is Outcome.Accepted) { adding = String(); saved(strings.text(R.string.play_done)) } else note = refusal(out)
                            })
                        }
                        PlayTab.PEOPLE -> {
                            if (people.isEmpty()) BasicText(strings.text(R.string.play_people_empty), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("play_people_empty"))
                            for (p in people) {
                                Column(Modifier.fillMaxWidth().testTag("play_person"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    BasicText(bidi.unicodeWrap(p.displayLabel), style = body(Theme.FG, 13f))
                                    if (p.note.isNotEmpty()) BasicText(bidi.unicodeWrap(p.note), style = body(Theme.DIM, 11.5f))
                                    ForgetCard(PlayKind.PERSON, p.id)
                                }
                            }
                            Field(adding, { adding = it }, strings.text(R.string.play_person_hint), Modifier.testTag("play_add_person_input"))
                            PixelButton(strings.text(R.string.play_add), "play_btn_add_person", {
                                val out = referee.create(PlayDraft.Person(adding), Rung.SIGNED, Actor.USER, ProfilePolicy.SOURCE_TYPED)
                                if (out is Outcome.Accepted) { adding = String(); saved(strings.text(R.string.play_done)) } else note = refusal(out)
                            })
                        }
                        PlayTab.NOW -> {
                            if (scenes.isEmpty()) BasicText(strings.text(R.string.play_now_empty), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("play_now_empty"))
                            for (s in scenes.sortedBy { it.dueAtMs ?: Long.MAX_VALUE }) {
                                Column(Modifier.fillMaxWidth().testTag("play_scene"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    val due = s.dueAtMs?.let { TimeText.dateLine(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate(), locale) }
                                    BasicText(bidi.unicodeWrap(if (due == null) s.title else strings.text(R.string.play_scene_line, s.title, due)), style = body(Theme.FG, 13f))
                                    ForgetCard(PlayKind.SCENE, s.id)
                                }
                            }
                            PixelButton(strings.text(R.string.play_chats_and_licences), "btn_play_chats", onOpenChats, quiet = true)
                        }
                    }
                }
                note?.let { BasicText(it, style = body(Theme.SAGE, 12f), modifier = Modifier.testTag("play_note")) }
            }
            if (forgetting) BasicText(strings.text(R.string.play_forget_hint), style = body(Theme.DIM, 12f), modifier = Modifier.testTag("play_forget_hint"))
            confirm?.let { target ->
                BasicText(strings.text(R.string.play_forget_confirm), style = body(Theme.FG, 12.5f), modifier = Modifier.testTag("play_forget_text"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelButton(strings.text(R.string.play_forget_confirm_button), "play_btn_forget_confirm", {
                        confirm = null
                        work {
                            val out = referee.forget(target.kind, target.id)
                            if (out is Outcome.Accepted) {
                                saved(strings.text(R.string.play_forgotten))
                            } else {
                                val why = (out as? Outcome.Rejected)?.rejection
                                note = strings.text(if (why == Rejection.ProtectedRoot) R.string.play_forget_protected else R.string.play_err_generic)
                            }
                        }
                    })
                    PixelButton(strings.text(R.string.button_cancel), "play_btn_forget_cancel", { confirm = null }, quiet = true)
                }
            }
            if (exporting) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BasicText(strings.text(R.string.play_export_title), style = body(Theme.DIM, 12f), modifier = Modifier.padding(end = 4.dp))
                    PixelButton(strings.text(R.string.play_export_json), "play_export_json", { exporting = false; exportJson.launch(PlayFiles.JSON_NAME) }, quiet = true)
                    PixelButton(strings.text(R.string.play_export_md), "play_export_md", { exporting = false; exportMd.launch(PlayFiles.MARKDOWN_NAME) }, quiet = true)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (action in state.footer) {
                    when (action) {
                        PlayAction.EXPORT -> PixelButton(strings.text(action.label), action.tag, { exporting = !exporting }, quiet = true)
                        PlayAction.FORGET -> PixelButton(strings.text(action.label), action.tag, { forgetting = !forgetting; confirm = null }, quiet = !forgetting)
                    }
                }
            }
        }
    }
}
