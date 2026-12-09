package ai.talkingrock.gnomon

import android.content.Context
import android.content.pm.PackageManager

/** Answers whether a contact URI is really one of the owner's saved contacts. */
fun interface ContactResolver {
    fun resolves(uri: String): Boolean
}

/**
 * A notification's Person URI is written by the app that posted it, so a URI that merely starts with the contacts prefix
 * proves nothing: a hostile app can claim to be a saved contact. A contact claim is trusted only when an opt-in contacts
 * lookup resolves it. With no lookup (the default: Gnomon asks for no contacts permission) nothing is trusted, so the
 * saved-contact reason and its weight wait for that opt-in instead of being handed to whoever claims them.
 */
object ContactClaim {
    /** The resolver of a phone that has not opted in: nothing resolves. */
    val NONE = ContactResolver { false }

    fun verified(uri: String?, resolver: ContactResolver): Boolean {
        if (!PersonKey.isContactUri(uri)) return false
        return try {
            resolver.resolves(uri!!)
        } catch (_: RuntimeException) {
            false
        }
    }

    /** The phone's resolver: asks the contacts provider, but only when the person has granted the contacts permission. */
    fun forContext(context: Context): ContactResolver {
        val app = context.applicationContext
        return ContactResolver { uri ->
            if (app.checkSelfPermission(READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                false
            } else {
                app.contentResolver.query(android.net.Uri.parse(uri), arrayOf("_id"), null, null, null)?.use { it.count > 0 } == true
            }
        }
    }

    private const val READ_CONTACTS = "android.permission.READ_CONTACTS"
}
