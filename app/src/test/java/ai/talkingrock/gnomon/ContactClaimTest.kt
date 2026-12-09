package ai.talkingrock.gnomon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactClaimTest {
    private val uri = "content://com.android.contacts/contacts/lookup/0r1-2A/1"

    @Test
    fun aContactUriInANotificationIsNotTrustedWithoutAResolver() {
        assertTrue(PersonKey.isContactUri(uri))
        assertFalse(ContactClaim.verified(uri, ContactClaim.NONE))
    }

    @Test
    fun controlAResolverThatKnowsTheContactTrustsIt() {
        assertTrue(ContactClaim.verified(uri, ContactResolver { it == uri }))
    }

    @Test
    fun aResolverThatDoesNotKnowTheUriDoesNotTrustIt() {
        assertFalse(ContactClaim.verified(uri, ContactResolver { false }))
    }

    @Test
    fun aNonContactUriIsNeverAskedAbout() {
        var asked = 0
        val counting = ContactResolver { asked++; true }
        assertFalse(ContactClaim.verified("https://example.org/contacts/lookup/1", counting))
        assertFalse(ContactClaim.verified(null, counting))
        assertFalse(ContactClaim.verified("", counting))
        assertTrue(asked == 0)
    }

    @Test
    fun aResolverThatThrowsReadsAsNotTrusted() {
        assertFalse(ContactClaim.verified(uri, ContactResolver { throw SecurityException("no permission") }))
    }
}
