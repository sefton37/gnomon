package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FeaturesTest {
    @Test
    fun contactLinkedUriIsAFeatureNotAPermission() {
        assertTrue(PersonKey.isContactUri("content://com.android.contacts/contacts/lookup/0r1-2A/1"))
        assertTrue(PersonKey.isContactUri("content://com.android.contacts/contacts/5"))
        assertFalse(PersonKey.isContactUri("https://example.org/contacts/lookup/1"))
        assertFalse(PersonKey.isContactUri("tel:5550100"))
        assertFalse(PersonKey.isContactUri(null))
        assertFalse(PersonKey.isContactUri(""))
        val l = freshLearner()
        val plain = info(sender = "ada")
        val linked = info(sender = "ada", contactLinked = true)
        assertTrue("a saved-contact link raises the prior", l.score(linked, NOW) > l.score(plain, NOW))
        // It is read from the Person extra the notification already carries: the manifest asks for no contacts permission.
        val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File).first { it.isFile }
        assertFalse(manifest.readText().contains("CONTACTS"))
        // K4 adds one opt-in permission (usage access, for reach counts); nothing else may be declared.
        // An element marked tools:node="remove" strips a library's permission from the merge; it declares nothing.
        val declared = Regex("<uses-permission[^>]*>").findAll(manifest.readText()).map { it.value }
            .filter { !it.contains("tools:node=\"remove\"") }
            .map { Regex("android:name=\"([^\"]+)\"").find(it)!!.groupValues[1] }.toSet()
        assertTrue("undeclared extras: $declared", declared.all { it == "android.permission.PACKAGE_USAGE_STATS" })
    }

    @Test
    fun personKeyNormalisesNfcAndCase() {
        val composed = PersonKey.sender("\u00C9ric.Example", null, null, false)
        val decomposed = PersonKey.sender("E\u0301ric.example", null, null, false)
        assertNotNull(composed)
        assertEquals(composed, decomposed)
        assertEquals(PersonKey.normalise("  \u00C9RIC "), PersonKey.normalise("E\u0301ric"))
        // The key is preferred, then the URI, then (only for a conversation) its title.
        assertEquals("k", PersonKey.sender("K", "u", "t", true))
        assertEquals("u", PersonKey.sender(null, "U", "t", true))
        assertEquals("t", PersonKey.sender(null, null, "T", true))
        assertEquals(PersonKey.hash(byteArrayOf(1, 2), "a"), PersonKey.hash(byteArrayOf(1, 2), "a"))
    }

    @Test
    fun conversationFlagBeatsMessagingStyleAlone() {
        val l = freshLearner()
        val dressedUp = info(messaging = true, category = "msg", canReply = true)
        val real = info(messaging = true, category = "msg", conversation = true, sender = "ada")
        assertFalse("a MessagingStyle notification without the system's conversation flag does not get the person prior", l.decide(dressedUp, NOW).surface)
        assertTrue(l.decide(real, NOW).surface)
        assertTrue(l.score(real, NOW) > l.score(dressedUp, NOW))
        val f = featuresOf(dressedUp)
        assertFalse(f.conversation)
        assertTrue(f.messaging)
    }

    @Test
    fun senderKeyIsOnlyForConversationsAndPersons() {
        assertNull(PersonKey.sender(null, null, "Some title", false))
        assertNull(PersonKey.sender("", "", "Some title", false))
    }
}
