package ai.talkingrock.gnomon.memory

import ai.talkingrock.gnomon.KeyPolicy
import android.content.Context
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The two Keystore keys the vault wraps with. Tests stand in plain AES keys. */
interface WrapKeys {
    /** The vault key from the key policy: user-auth bound on a phone with a screen lock. Made on first use. */
    fun current(): SecretKey

    /** The unbound wrap key Spec 655 created, or null when it does not exist. */
    fun legacy(): SecretKey?

    /** Deletes the legacy key. */
    fun dropLegacy()

    /** Deletes the vault key. */
    fun dropCurrent()
}

/** The phone's keys, from the Android Keystore under [KeyPolicy]. */
private class KeystoreWrapKeys(private val context: Context) : WrapKeys {
    override fun current(): SecretKey = KeyPolicy.obtain(KeyPolicy.vault(KeyPolicy.deviceSecure(context)))

    override fun legacy(): SecretKey? =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(KeyPolicy.LEGACY_MEMORY_ALIAS, null) as? SecretKey

    override fun dropLegacy() = KeyPolicy.delete(KeyPolicy.LEGACY_MEMORY_ALIAS)

    override fun dropCurrent() = KeyPolicy.delete(KeyPolicy.VAULT_ALIAS)
}

/**
 * The key that locks the chat memory. A random 32-byte database key is wrapped (AES-GCM) by a key that never leaves the
 * Android Keystore, and only the wrapped bytes are written, under the app's no-backup folder. The wrap key now comes from
 * [KeyPolicy] (an alias of its own, bound to the device credential with a window of at most 30 seconds on a phone with a
 * screen lock). A file wrapped the old way (Spec 655, no auth binding, no header) is read with the old key and rewrapped
 * under the new one at the first unlock, then the old key is deleted. [destroy] removes the file and every wrap key, so
 * the encrypted memory can never be read again: that is what forgetting everything rotates.
 */
class KeyVault(private val dir: File, private val keys: WrapKeys) {
    constructor(context: Context) : this(context.noBackupFilesDir, KeystoreWrapKeys(context.applicationContext))

    private val file = File(dir, "memory.key")

    /** The database key: read and unwrapped when it exists (migrating an old file), else made, wrapped and written. */
    @Synchronized
    fun key(): ByteArray {
        if (file.isFile) {
            val blob = file.readBytes()
            if (blob.size > MAGIC.size && blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
                return unwrap(keys.current(), blob, MAGIC.size)
            }
            val old = keys.legacy() ?: throw IllegalStateException("the memory key was wrapped by a key that is gone")
            val plain = unwrap(old, blob, 0)
            write(plain)
            keys.dropLegacy()
            return plain
        }
        val fresh = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        write(fresh)
        return fresh
    }

    private fun unwrap(wrapKey: SecretKey, blob: ByteArray, from: Int): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(128, blob.copyOfRange(from, from + IV_BYTES)))
        return cipher.doFinal(blob, from + IV_BYTES, blob.size - from - IV_BYTES)
    }

    private fun write(plain: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, keys.current())
        val sealed = MAGIC + cipher.iv + cipher.doFinal(plain)
        dir.mkdirs()
        val part = File(dir, "memory.key.part")
        part.writeBytes(sealed)
        check(part.renameTo(file)) { "key file could not be written" }
    }

    /** True when a wrapped key exists. */
    fun exists(): Boolean = file.isFile

    /** Removes the wrapped key and the Keystore keys: what the encrypted file held can no longer be opened. */
    @Synchronized
    fun destroy() {
        file.delete()
        File(dir, "memory.key.part").delete()
        keys.dropLegacy()
        keys.dropCurrent()
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val KEY_BYTES = 32
        val MAGIC = byteArrayOf(0x47, 0x4e, 0x4b, 0x32)
    }
}

/**
 * An open memory: the database handle and the passphrase it was opened with. Closing it closes the handle and overwrites
 * the passphrase bytes, which is what Lock now does to the chat memory.
 */
class OpenMemory<T : AutoCloseable>(val handle: T, private val passphrase: ByteArray) {
    fun close() {
        try {
            handle.close()
        } finally {
            passphrase.fill(0)
        }
    }
}
