package ai.talkingrock.gnomon.debug

import ai.talkingrock.gnomon.ScreenGuard
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import java.io.File

/**
 * Debug builds only (this file is not in the release source set). The screenshot judges of the earlier end to end runs
 * read the chat and health screens in pixels, and the secure flag blanks those. When the marker file exists the flag is
 * left off for the run; with no marker (the default) the flag is on, so the zero-trust run sees the real thing. The
 * provider is not exported and runs before the application starts, so the override is in place before any screen draws.
 * The release build has no such class and no such switch.
 */
class GuardSwitch : ContentProvider() {
    override fun onCreate(): Boolean {
        ScreenGuard.secureOverride = { !File(MARKER).exists() }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        const val MARKER = "/data/local/tmp/gnomon_secure_off"
    }
}
