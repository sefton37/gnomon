package ai.talkingrock.gnomon

import android.content.Context
import java.util.Base64

/** Seals one short text so it can sit in a settings value: the sealed form is plain ASCII, the text inside is not readable. */
interface TextSealer {
    fun seal(text: String): String?
    fun open(sealed: String): String?
}

/** [TextSealer] over a [SecureStore] (AES-GCM with the store's name and version as associated data). Needs no file. */
class SealedText(private val store: SecureStore) : TextSealer {
    override fun seal(text: String): String? =
        store.seal(text.toByteArray(Charsets.UTF_8))?.let { Base64.getEncoder().encodeToString(it) }

    override fun open(sealed: String): String? = try {
        store.unseal(Base64.getDecoder().decode(sealed))?.let { String(it, Charsets.UTF_8) }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * The home layout, stored as one versioned string under one key of the settings file the era already uses. The layout
 * holds package and class names and the folder names the person typed, so on the phone the value is sealed (AES-GCM under
 * the learner key from the key policy): no folder name is readable in the settings file. A plain value written before the
 * sealing existed is read once and rewritten sealed. With no key nothing is written, never plaintext. It stays on the
 * phone, is not backed up and is never sent. A missing, corrupt or damaged value loads as an empty layout and never throws.
 */
class LayoutStore(private val settings: EraSettings, private val sealer: TextSealer? = null) {
    fun load(): HomeLayout = try {
        val raw = settings.read(KEY)
        when {
            sealer == null -> LayoutCodec.decode(raw)
            raw != null && raw.startsWith(SEALED) -> LayoutCodec.decode(sealer.open(raw.removePrefix(SEALED)))
            else -> LayoutCodec.decode(raw).also { if (raw != null && it != HomeLayout()) sealAsWritten(raw) }
        }
    } catch (_: RuntimeException) {
        HomeLayout()
    }

    /** Seals a plain value exactly as written, so migrating to sealed form does not also migrate its version. */
    private fun sealAsWritten(text: String) {
        val sealed = sealer?.seal(text) ?: return
        settings.write(KEY, SEALED + sealed)
    }

    fun save(layout: HomeLayout) {
        val text = LayoutCodec.encode(layout)
        if (sealer == null) {
            settings.write(KEY, text)
        } else {
            val sealed = sealer.seal(text) ?: return
            settings.write(KEY, SEALED + sealed)
        }
    }

    companion object {
        const val KEY = "home_layout"
        const val SEALED = "enc1:"

        fun forContext(context: Context): LayoutStore =
            LayoutStore(EraStore.settingsFor(context), SealedText(SecureStore(null, LearnerKeys(), "layout", 1)))
    }
}
