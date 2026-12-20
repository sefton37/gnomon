package ai.talkingrock.gnomon.play

import android.content.Context
import android.net.Uri

/**
 * The export's file side (spec K1 / S31). The owner picks the file in the system file dialog (ACTION_CREATE_DOCUMENT), so
 * Gnomon needs no storage permission and sees no folder: it is handed one document to write and writes it.
 */
object PlayFiles {
    const val JSON_MIME = "application/json"
    const val MARKDOWN_MIME = "text/markdown"
    const val JSON_NAME = "gnomon-play.json"
    const val MARKDOWN_NAME = "gnomon-play.md"

    /** Writes [text] to the document at [uri], replacing what was there. False when the file could not be written. */
    fun write(context: Context, uri: Uri, text: String): Boolean = try {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
    } catch (_: java.io.IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
