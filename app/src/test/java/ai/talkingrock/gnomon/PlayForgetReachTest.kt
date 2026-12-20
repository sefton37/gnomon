package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.Actor
import ai.talkingrock.gnomon.play.PlayDraft
import ai.talkingrock.gnomon.play.PlayKind
import ai.talkingrock.gnomon.play.PlayRecall
import ai.talkingrock.gnomon.play.Rung
import ai.talkingrock.gnomon.play.ShareThrottle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Spec K1 (S31), code-review rework 3: a forget has to reach every place the words went. A recalled card is stored in the chat
 * as the assistant's line, an Act's earlier (deleted or undone) children are still in the log, and the share sheet is rate limited.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayForgetReachTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun harness() = PlayHarness(tmp.newFolder()).also {
        // The chat's own tables, as MemoryStore makes them in the same file.
        it.db.exec("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, session_id INTEGER NOT NULL, role TEXT NOT NULL, text TEXT NOT NULL, when_ms INTEGER NOT NULL)")
        it.db.exec("CREATE VIRTUAL TABLE msg_fts USING fts5(words, tokenize = 'porter unicode61 remove_diacritics 2')")
    }

    private fun say(h: PlayHarness, role: String, text: String): Long {
        h.db.exec("INSERT INTO messages(session_id, role, text, when_ms) VALUES (1, ?, ?, 1)", role, text)
        val id = (h.db.rows("SELECT last_insert_rowid()").single()[0] as Number).toLong()
        h.db.exec("INSERT INTO msg_fts(rowid, words) VALUES (?, ?)", id, text)
        return id
    }

    private fun messageCount(h: PlayHarness) = h.db.count("messages")

    @Test
    fun forgetDeletesTheStoredAnswerThatQuotedTheCard() {
        val h = harness()
        val card = h.referee.signedFact("My locker code is zxqcanary7")
        val recalled = PlayRecall(h.kernel).candidates("what is my locker code", Locale.ENGLISH)
        assertEquals("the card is recalled", 1, recalled.size)
        // What the chat stores after the model points at it: the card's words as the assistant's line.
        val answer = say(h, "assistant", recalled.single().text)
        val keptAnswer = say(h, "assistant", "I only answer from what you have told me.")
        val question = say(h, "user", "what is my locker code")
        var told = emptyList<Long>()
        var started = 0
        h.kernel.onForgetStart = { started++ }
        h.kernel.onAnswersForgotten = { told = it }

        h.referee.forget(PlayKind.FACT, card.entityId).accepted()

        assertEquals("the memory is told it is a forget before anything is deleted", 1, started)
        assertEquals("the open chat is told which answer went", listOf(answer), told)
        assertEquals(listOf("assistant" to "I only answer from what you have told me.", "user" to "what is my locker code"),
            h.db.rows("SELECT role, text FROM messages ORDER BY id").map { it[0] as String to it[1] as String })
        assertEquals("its full-text entry went too", 0, h.db.rows("SELECT rowid FROM msg_fts WHERE msg_fts MATCH 'zxqcanary7'").size)
        assertFalse("not in the file", h.db.fileBytes().contains("zxqcanary7"))
        assertFalse(h.db.dumpAll().contains("zxqcanary7"))
        assertTrue(keptAnswer != 0L && question != 0L)
    }

    @Test
    fun forgetAlsoDeletesAnswersThatQuotedAnEarlierWording() {
        val h = harness()
        val card = h.referee.signedFact("I keep zxqold bees")
        h.referee.update(PlayKind.FACT, card.entityId, 1L, PlayDraft.Fact(0L, "I keep zxqnew bees"), Rung.SIGNED, Actor.USER).accepted()
        say(h, "assistant", "I keep zxqold bees")
        say(h, "assistant", "I keep zxqnew bees")
        h.referee.forget(PlayKind.FACT, card.entityId).accepted()
        assertEquals(0, messageCount(h))
        assertFalse(h.db.fileBytes().contains("zxqold"))
    }

    @Test
    fun forgetOfAPersonDeletesTheAnswerThatQuotedThem() {
        val h = harness()
        val p = h.referee.create(PlayDraft.Person("Dr Quill", "zxqsurgeon", false), Rung.SIGNED, Actor.USER, "you-typed").accepted()
        say(h, "assistant", "Dr Quill: zxqsurgeon")
        h.referee.forget(PlayKind.PERSON, p.entityId).accepted()
        assertEquals(0, messageCount(h))
    }

    @Test
    fun aRefusedForgetDeletesNoAnswer() {
        val h = harness()
        say(h, "assistant", "I keep zxqbees")
        h.referee.forget(PlayKind.FACT, 9_999L)
        assertEquals(1, messageCount(h))
    }

    @Test
    fun forgetOfAnActReachesChildrenDeletedOrUndoneBefore() {
        val h = harness()
        val act = h.referee.signedAct("Garden").accepted()
        val gone = h.referee.signedFact("zxqdeleted tomato", act.entityId)
        h.referee.delete(PlayKind.FACT, gone.entityId, gone.version, Rung.SIGNED, Actor.USER).accepted()
        val undone = h.referee.signedFact("zxqundone pepper", act.entityId)
        h.referee.undo(undone.opId).accepted()
        val moved = h.referee.signedFact("zxqmoved basil", act.entityId)
        h.referee.update(PlayKind.FACT, moved.entityId, 1L, PlayDraft.Fact(0L, "zxqmoved basil is now in the story"), Rung.SIGNED, Actor.USER).accepted()
        val live = h.referee.signedFact("zxqlive mint", act.entityId)
        val other = h.referee.signedFact("I keep zxqother bees")
        say(h, "assistant", "zxqdeleted tomato")

        h.referee.forget(PlayKind.ACT, act.entityId).accepted()

        assertEquals("every payload of the Act's facts is blanked, not just the ones still alive", emptyList<String>(),
            h.kernel.ops().filter { it.kind != PlayKind.ACT && it.entityId != other.entityId && it.payloadJson != """{"redacted":true}""" }.map { it.payloadJson })
        for (w in listOf("zxqdeleted", "zxqundone", "zxqmoved", "zxqlive")) {
            assertFalse("$w is gone from the tables", h.db.dumpAll().contains(w))
            assertFalse("$w is gone from the file", h.db.fileBytes().contains(w))
        }
        assertEquals("a card of Your Story is untouched", listOf("I keep zxqother bees"), h.kernel.facts(0L).map { it.text })
        assertEquals(0, messageCount(h))
        assertTrue(live.entityId != 0L)
    }

    @Test
    fun shareSheetIsRateLimited() {
        var now = 1_000L
        val t = ShareThrottle(max = 3, windowMs = 60_000L) { now }
        assertTrue(t.allow()); assertTrue(t.allow()); assertTrue(t.allow())
        assertFalse("the fourth in the minute is refused", t.allow())
        now += 59_999L
        assertFalse(t.allow())
        now += 2L
        assertTrue("the window moved on", t.allow())
    }
}
