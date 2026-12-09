package ai.talkingrock.gnomon

import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * One encrypted file: AES-GCM under a key from [keys], with the store's name and version bound in as associated data. A
 * file copied in from another store that shares the key, or rolled back to another version, fails to decrypt instead of
 * being read as this store's state. Layout on disk: format byte, IV length, IV, ciphertext and tag. A missing, truncated,
 * corrupt, swapped or undecryptable file, and a lost key, all read as null (fresh state); nothing here throws and there is
 * never a plaintext fallback. Writes go to a temporary file and are renamed over the old one.
 */
class SecureStore(private val file: File?, private val keys: KeyProvider?, private val name: String, private val version: Int) {

    /** The decrypted bytes, or null for anything that does not decrypt under this store's name and version. */
    fun read(): ByteArray? {
        val source = file ?: return null
        return try {
            if (!source.isFile) null else unseal(source.readBytes())
        } catch (_: Exception) {
            null
        }
    }

    /** Seals [bytes] and replaces the file. False when there is no key or the write failed; the old file is then untouched. */
    fun write(bytes: ByteArray): Boolean {
        val target = file ?: return false
        return try {
            val sealed = seal(bytes) ?: return false
            val tmp = File(target.path + ".tmp")
            tmp.writeBytes(sealed)
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** The sealed form of [bytes] (format byte, IV length, IV, ciphertext and tag), or null when there is no key. */
    fun seal(bytes: ByteArray): ByteArray? {
        val key = keys?.key() ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad())
            val iv = cipher.iv
            byteArrayOf(FORMAT, iv.size.toByte()) + iv + cipher.doFinal(bytes)
        } catch (_: Exception) {
            null
        }
    }

    /** The bytes inside [data], or null for anything that does not open under this store's key, name and version. */
    fun unseal(data: ByteArray): ByteArray? {
        val key = keys?.key() ?: return null
        return try {
            if (data.size < 2 + IV_BYTES + TAG_BYTES || data[0] != FORMAT || data[1].toInt() != IV_BYTES) return null
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data, 2, IV_BYTES))
            cipher.updateAAD(aad())
            cipher.doFinal(data, 2 + IV_BYTES, data.size - 2 - IV_BYTES)
        } catch (_: Exception) {
            null
        }
    }

    /** Deletes the file and its temporary. */
    fun wipe() {
        file?.delete()
        file?.let { File(it.path + ".tmp").delete() }
    }

    private fun aad(): ByteArray = "gnomon-store:$name:$version".toByteArray(Charsets.UTF_8)

    companion object {
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val FORMAT: Byte = 2
        private const val IV_BYTES = 12
        private const val TAG_BYTES = 16
        private const val TAG_BITS = 128
    }
}
