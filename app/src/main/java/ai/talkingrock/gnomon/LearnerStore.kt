package ai.talkingrock.gnomon

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the encryption key comes from. A phone uses the Android Keystore; the unit tests hand in a plain AES key. */
interface KeyProvider {
    fun key(): SecretKey?
}

/**
 * The one thing besides the era that Gnomon stores: the learner's ratings and counts. One small file in the app's
 * `noBackupFilesDir` (so it is left out of backups), encrypted with AES-GCM under a key that lives in the Android
 * Keystore. It holds keys (app package, channel id, a per-install salted person hash) and numbers, never a title,
 * a body, a message or a name. A missing, corrupt or undecryptable file, or a lost key, starts a fresh state and never
 * throws; the learner then works in memory until the next write succeeds. Writes go to a temporary file and are
 * renamed over the old one. This is the only file that touches the key or the directory.
 */
class LearnerStore private constructor(private val file: File?, private val keys: KeyProvider?) {

    fun load(): LearnerState {
        val text = plaintext() ?: return fresh()
        return try {
            parse(text) ?: fresh()
        } catch (_: RuntimeException) {
            fresh()
        }
    }

    fun save(state: LearnerState) {
        val target = file ?: return
        val key = keys?.key() ?: return
        try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val body = cipher.doFinal(render(state).toByteArray(Charsets.UTF_8))
            val out = byteArrayOf(VERSION, iv.size.toByte()) + iv + body
            val tmp = File(target.path + ".tmp")
            tmp.writeBytes(out)
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        } catch (_: Exception) {
            // Out of space or a Keystore hiccup: the learner keeps working in memory.
        }
    }

    /** Deletes the file. The next load starts fresh with a new salt. */
    fun wipe() {
        file?.delete()
        file?.let { File(it.path + ".tmp").delete() }
    }

    /** The decrypted file contents, or null when there is no file, no key or the file does not decrypt. */
    internal fun plaintext(): String? {
        val source = file ?: return null
        val key = keys?.key() ?: return null
        return try {
            if (!source.isFile) return null
            val data = source.readBytes()
            if (data.size < 3 || data[0] != VERSION) return null
            val ivLen = data[1].toInt()
            if (ivLen != IV_BYTES || data.size < 2 + ivLen + 16) return null
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 2, ivLen))
            String(cipher.doFinal(data, 2 + ivLen, data.size - 2 - ivLen), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    // ---- the file's text: tab-separated records, one per line -------------------------------------------------

    private fun fresh(): LearnerState = LearnerState(ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) })

    private fun esc(s: String): String = buildString {
        for (c in s) when (c) {
            '%' -> append("%25")
            '\t' -> append("%09")
            '\n' -> append("%0A")
            '\r' -> append("%0D")
            else -> append(c)
        }
    }

    private fun unesc(s: String): String = s.replace("%09", "\t").replace("%0A", "\n").replace("%0D", "\r").replace("%25", "%")

    private fun bucketFields(b: Bucket): String = listOf(
        b.rating.toString(), b.n.toString(), b.events.toString(), b.pos.toString(), b.neg.toString(), b.opens.toString(),
        b.seen.toString(), b.lastDay.toString(), if (b.latencyMin.isEmpty()) "-" else b.latencyMin.joinToString(","),
    ).joinToString("\t")

    private fun render(s: LearnerState): String = buildString {
        append("gnomon-learner\t1\n")
        append("salt\t").append(s.salt.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }).append('\n')
        append("counter\tshown\t").append(s.shown).append('\n')
        append("counter\topened\t").append(s.opened).append('\n')
        append("counter\ttaught\t").append(s.taught).append('\n')
        for ((k, b) in s.apps) append("app\t").append(esc(k)).append('\t').append(bucketFields(b)).append('\n')
        for ((k, b) in s.channels) append("chan\t").append(k.split(SEP).joinToString("\t", transform = ::esc)).append('\t').append(bucketFields(b)).append('\n')
        for ((k, b) in s.persons) append("person\t").append(k.split(SEP).joinToString("\t", transform = ::esc)).append('\t').append(bucketFields(b)).append('\n')
        for (k in s.alwaysPins) append("pin-always\t").append(k.split(SEP).joinToString("\t", transform = ::esc)).append('\n')
        for (k in s.innerPins) append("pin-inner\t").append(k.split(SEP).joinToString("\t", transform = ::esc)).append('\n')
    }

    private fun bucketOf(f: List<String>, from: Int): Bucket {
        val lat = f[from + 8]
        return Bucket(
            rating = f[from].toDouble(), n = f[from + 1].toDouble(), events = f[from + 2].toInt(), pos = f[from + 3].toInt(),
            neg = f[from + 4].toInt(), opens = f[from + 5].toInt(), seen = f[from + 6].toInt(), lastDay = f[from + 7].toLong(),
            latencyMin = if (lat == "-") mutableListOf() else lat.split(',').map { it.toInt() }.toMutableList(),
        )
    }

    private fun parse(text: String): LearnerState? {
        val lines = text.lines().filter { it.isNotEmpty() }
        if (lines.firstOrNull() != "gnomon-learner\t1") return null
        var state: LearnerState? = null
        for (line in lines.drop(1)) {
            val f = line.split('\t')
            if (f[0] == "salt") {
                val hex = f[1]
                if (hex.length != SALT_BYTES * 2) return null
                state = LearnerState(ByteArray(SALT_BYTES) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
                continue
            }
            val s = state ?: return null
            when (f[0]) {
                "counter" -> when (f[1]) {
                    "shown" -> s.shown = f[2].toInt()
                    "opened" -> s.opened = f[2].toInt()
                    "taught" -> s.taught = f[2].toInt()
                }
                "app" -> s.apps[unesc(f[1])] = bucketOf(f, 2)
                "chan" -> s.channels[unesc(f[1]) + SEP + unesc(f[2])] = bucketOf(f, 3)
                "person" -> s.persons[unesc(f[1]) + SEP + unesc(f[2]) + SEP + unesc(f[3])] = bucketOf(f, 4)
                "pin-always" -> s.alwaysPins += unesc(f[1]) + SEP + unesc(f[2])
                "pin-inner" -> s.innerPins += unesc(f[1]) + SEP + unesc(f[2])
                else -> return null
            }
        }
        return state
    }

    companion object {
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val VERSION: Byte = 1
        private const val IV_BYTES = 12
        private const val SALT_BYTES = 16
        private const val SEP = '\u001f'
        private const val FILE_NAME = "learner.bin"

        /** A store that keeps nothing: every load is a fresh state. */
        fun inMemory(): LearnerStore = LearnerStore(null, null)

        /** A store over one file with the given key source (the tests use this with a plain AES key). */
        fun forFile(file: File, keys: KeyProvider): LearnerStore = LearnerStore(file, keys)

        /** The phone's store: `noBackupFilesDir`, with the key in the Android Keystore. */
        fun forContext(context: Context): LearnerStore =
            LearnerStore(File(context.applicationContext.noBackupFilesDir, FILE_NAME), KeystoreKeys())
    }

    /** The Keystore-backed key: created on first use, never exported. Any failure reads as "no key". */
    private class KeystoreKeys : KeyProvider {
        private var cached: SecretKey? = null

        override fun key(): SecretKey? {
            cached?.let { return it }
            return try {
                val ks = KeyStore.getInstance("AndroidKeyStore")
                ks.load(null)
                val found = ks.getKey(ALIAS, null) as? SecretKey
                (found ?: generate()).also { cached = it }
            } catch (_: Exception) {
                null
            }
        }

        private fun generate(): SecretKey {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return gen.generateKey()
        }

        private companion object {
            const val ALIAS = "gnomon_learner_v1"
        }
    }
}
