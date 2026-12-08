package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.Forgot
import ai.talkingrock.gnomon.memory.MemoryStore
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A chat that was forgotten takes no more messages, and the store tells its listeners about each forget. Without this a message
 * written under a forgotten chat is stored, listed on no screen, and reachable by no forget (the open-chat privacy defect).
 */
class ForgottenChatStoreTest {
    private lateinit var context: Context
    private lateinit var store: MemoryStore

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        MemoryStore(context).forgetEverything()
        store = MemoryStore(context)
    }

    @After
    fun tearDown() {
        store.forgetEverything()
    }

    @Test
    fun forgottenChatTakesNoMessagesAndListenersHearEachForget() {
        val heard = mutableListOf<String>()
        val stop = store.onForget {
            heard += when (it) {
                is Forgot.Session -> "session ${it.id}"
                is Forgot.Message -> "message ${it.id}"
                Forgot.Everything -> "everything"
            }
        }
        val s = store.startSession(1L)
        val m = store.addMessage(s, "user", "kept words", 2L)
        assertTrue(m > 0)
        store.forgetMessage(m)
        store.forgetSession(s)
        assertEquals(listOf("message $m", "session $s"), heard)

        // The chat is gone: a late message is refused and nothing is stored, listed or recallable.
        assertEquals(0L, store.addMessage(s, "user", "late words zxqlate", 3L))
        assertTrue(store.sessions().isEmpty())
        assertTrue(store.messages(s).isEmpty())
        assertTrue(store.search("\"zxqlate\"", 8, null).isEmpty())

        // Ids are not reused, so a late writer holding an old id cannot land in a newer chat.
        val next = store.startSession(4L)
        assertTrue("session ids must not be reused: $s then $next", next > s)

        store.forgetEverything()
        assertEquals(listOf("message $m", "session $s", "everything"), heard)
        stop()
        store.forgetEverything()
        assertEquals(3, heard.size)
    }

    @Test
    fun answerIsRefusedWhenAForgetCameAfterTheCountWasRead() {
        val s = store.startSession(1L)
        val q = store.addMessage(s, "user", "my cat is called Pixel", 2L)
        val gen = store.generation()
        assertTrue(store.addAnswer(s, "first answer", 3L, gen) > 0)
        store.forgetMessage(q)
        assertEquals("a forget after the count was read refuses the write", 0L, store.addAnswer(s, "zxqlateanswer", 4L, gen))
        assertTrue(store.messages(s).none { it.text.contains("zxqlateanswer") })
        assertTrue(store.addAnswer(s, "fresh", 5L, store.generation()) > 0)
    }
}
