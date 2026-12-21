package ai.talkingrock.gnomon

import android.content.Context
import android.content.SharedPreferences

/** Two methods over a settings file, so tests can stand in an in-memory fake. */
interface EraSettings {
    fun read(key: String): String?
    fun write(key: String, value: String)

    /** [write], but not returning until the value is on disk. For a value that must survive the process dying right after. */
    fun writeDurable(key: String, value: String) = write(key, value)
}

/**
 * The era store: which era the home screen is drawn in. Other settings (the home layout) pass through the same
 * [EraSettings] interface under their own keys. The value is the era's stable id and
 * nothing else. A missing, corrupt or retired value resolves to the default era and never throws.
 */
class EraStore(private val settings: EraSettings) {
    fun load(): Era {
        val stored = try {
            settings.read(KEY)
        } catch (_: RuntimeException) {
            null
        }
        return Eras.resolve(stored)
    }

    fun save(era: Era) {
        settings.write(KEY, era.id)
    }

    companion object {
        const val KEY = "era"
        private const val FILE = "gnomon_era"

        fun forContext(context: Context): EraStore = EraStore(settingsFor(context))

        /** The one settings file, for the other stores that ride the same interface (the home layout). */
        fun settingsFor(context: Context): EraSettings = PrefsSettings(context.applicationContext)
    }

    /** The device-backed settings: a private SharedPreferences file with one string key, written with apply(). */
    private class PrefsSettings(context: Context) : EraSettings {
        private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

        override fun read(key: String): String? = prefs.getString(key, null)

        override fun write(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }

        override fun writeDurable(key: String, value: String) {
            prefs.edit().putString(key, value).commit()
        }
    }
}
