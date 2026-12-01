package ai.talkingrock.gnomon

import android.content.Context

/**
 * The home layout, stored as one versioned string under one key of the settings file the era already uses. The layout
 * holds package and class names and the folder names the person typed. It stays on the phone, is not backed up and is
 * never sent. A missing, corrupt or damaged value loads as an empty layout and never throws.
 */
class LayoutStore(private val settings: EraSettings) {
    fun load(): HomeLayout = try {
        LayoutCodec.decode(settings.read(KEY))
    } catch (_: RuntimeException) {
        HomeLayout()
    }

    fun save(layout: HomeLayout) {
        settings.write(KEY, LayoutCodec.encode(layout))
    }

    companion object {
        const val KEY = "home_layout"

        fun forContext(context: Context): LayoutStore = LayoutStore(EraStore.settingsFor(context))
    }
}
