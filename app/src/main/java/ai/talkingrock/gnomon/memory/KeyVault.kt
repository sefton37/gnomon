package ai.talkingrock.gnomon.memory

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The key that locks the chat memory. A random 32-byte database key is wrapped (AES-GCM) by a key that never leaves the
 * Android Keystore, and only the wrapped bytes are written, under the app's no-backup folder. [destroy] removes both, so
 * the encrypted file can never be read again: that is what forgetting everything rotates.
 */
class KeyVault(context: Context) {
    private val file = File(context.noBackupFilesDir, "memory.key")

    private fun store(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun wrapKey(): SecretKey {
        val ks = store()
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    /** The database key: read and unwrapped when it exists, else made, wrapped and written. */
    @Synchronized
    fun key(): ByteArray {
        if (file.isFile) {
            val blob = file.readBytes()
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, blob.copyOfRange(0, IV_BYTES)))
            return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
        }
        val fresh = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, wrapKey())
        val sealed = cipher.iv + cipher.doFinal(fresh)
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, "memory.key.part")
        part.writeBytes(sealed)
        check(part.renameTo(file)) { "key file could not be written" }
        return fresh
    }

    /** True when a wrapped key exists. */
    fun exists(): Boolean = file.isFile

    /** Removes the wrapped key and the Keystore key: what the encrypted file held can no longer be opened. */
    @Synchronized
    fun destroy() {
        file.delete()
        val ks = store()
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "gnomon_memory_wrap"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val KEY_BYTES = 32
    }
}
