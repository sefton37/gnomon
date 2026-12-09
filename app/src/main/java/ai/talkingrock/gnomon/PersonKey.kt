package ai.talkingrock.gnomon

import java.security.MessageDigest
import java.util.Locale

/**
 * The one place a sender string is read. A sender key identifies a person across notifications without holding a name:
 * the Person's own key or URI, or, only when the system flags the notification as a conversation, the conversation's
 * own title. It is NFC-normalised and case-folded here and hashed with a per-install salt before the learner stores
 * anything. A plain notification (no Person, not a conversation) has no sender key, so an ordinary title is never read
 * as a sender.
 */
object PersonKey {
    /** NFC, trimmed and lower-cased with the root locale, so two spellings of one key are the same key. */
    fun normalise(raw: String): String = TextNorm.nfc(raw).trim().lowercase(Locale.ROOT)

    /** The sender key for one notification, or null when it has none. Tried in order: key, URI, conversation title. */
    fun sender(personKey: String?, personUri: String?, conversationTitle: String?, isConversation: Boolean): String? {
        val candidate = personKey?.takeIf { it.isNotBlank() }
            ?: personUri?.takeIf { it.isNotBlank() }
            ?: conversationTitle?.takeIf { isConversation && it.isNotBlank() }
        return candidate?.let(::normalise)?.takeIf { it.isNotEmpty() }
    }

    /**
     * True when a URI has the shape of one into the phone's saved contacts. Shape only, and never trust: the posting app
     * writes the URI, so a claim counts only through [ContactClaim.verified].
     */
    fun isContactUri(uri: String?): Boolean = uri != null && uri.startsWith("content://com.android.contacts/")

    /** Sixteen hex characters of SHA-256 over the install's salt and the normalised key. Only this reaches storage. */
    fun hash(salt: ByteArray, normalised: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update(normalised.toByteArray(Charsets.UTF_8))
        return digest.digest().take(8).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }
}
