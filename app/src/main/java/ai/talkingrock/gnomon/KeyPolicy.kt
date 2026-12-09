package ai.talkingrock.gnomon

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** What one Keystore key must look like. Plain data, so the unit tests can assert it without a Keystore. */
data class KeyPlan(
    val alias: String,
    val sizeBits: Int,
    val blockMode: String,
    val randomizedEncryptionRequired: Boolean,
    val userAuthRequired: Boolean,
    val authValiditySeconds: Int,
    val invalidatedByBiometricEnrollment: Boolean,
    val unlockedDeviceRequired: Boolean,
)

/**
 * The learner key for the stores the listener and the home screen write (learner file, layout): from the key policy,
 * created on first use, never exported. Any failure reads as "no key", which the stores treat as fresh state.
 */
class LearnerKeys : KeyProvider {
    private var cached: SecretKey? = null

    @Synchronized
    override fun key(): SecretKey? {
        cached?.let { return it }
        return try {
            KeyPolicy.obtain(KeyPolicy.learner()).also { cached = it }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * The one place a Keystore key is described and made. Every key is AES-256-GCM with a random IV the platform insists on,
 * not exportable, and requested from StrongBox first with a single fall back to the TEE when the phone has none.
 *
 * Two kinds exist. The learner key is not tied to the unlocked state, because the notification listener writes the
 * learner file while the phone is locked. The vault key (it wraps the chat memory) needs the device credential within a
 * window of at most [VAULT_WINDOW_SECONDS] and dies when a new biometric is enrolled. A phone with no screen lock cannot
 * hold an auth-bound key; the vault key is then made without the binding (still encrypted, still non-exportable) and the
 * Security screen says so.
 */
object KeyPolicy {
    const val LEARNER_ALIAS = "gnomon_learner_v1"
    const val VAULT_ALIAS = "gnomon_vault_v2"

    /** The wrap key Spec 655 made: no user-auth binding. Kept only so it can be migrated from and then deleted. */
    const val LEGACY_MEMORY_ALIAS = "gnomon_memory_wrap"
    const val VAULT_WINDOW_SECONDS = 30
    private const val PROVIDER = "AndroidKeyStore"

    enum class Level { STRONGBOX, TEE }

    fun learner(): KeyPlan = KeyPlan(LEARNER_ALIAS, 256, "GCM", true, false, 0, false, false)

    fun vault(deviceSecure: Boolean): KeyPlan =
        KeyPlan(VAULT_ALIAS, 256, "GCM", true, deviceSecure, VAULT_WINDOW_SECONDS, deviceSecure, false)

    /** Every alias this app can create, for Wipe everything. */
    fun allAliases(): List<String> = listOf(LEARNER_ALIAS, VAULT_ALIAS, LEGACY_MEMORY_ALIAS)

    /** Makes the key from [factory], asking for StrongBox first and falling back to the TEE only when it is unavailable. */
    fun generate(plan: KeyPlan, factory: (KeyPlan, Boolean) -> SecretKey): Pair<SecretKey, Level> =
        try {
            factory(plan, true) to Level.STRONGBOX
        } catch (_: StrongBoxUnavailableException) {
            factory(plan, false) to Level.TEE
        }

    /** The existing key for [plan]'s alias, or a new one. Failures other than StrongBox absence propagate. */
    fun obtain(plan: KeyPlan): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(plan.alias, null) as? SecretKey)?.let { return it }
        return generate(plan, ::keystoreFactory).first
    }

    /** True when the phone has a secure screen lock, the precondition for an auth-bound key. */
    fun deviceSecure(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Deletes one alias if it exists. */
    fun delete(alias: String) {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
    }

    fun exists(alias: String): Boolean = KeyStore.getInstance(PROVIDER).apply { load(null) }.containsAlias(alias)

    /** Where the learner key really lives, read from the Keystore: STRONGBOX, TEE or SOFTWARE; null when it cannot be read. */
    fun levelOfLearnerKey(): String? = try {
        val key = obtain(learner())
        val info = javax.crypto.SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, android.security.keystore.KeyInfo::class.java)
            as android.security.keystore.KeyInfo
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> "STRONGBOX"
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
                else -> "SOFTWARE"
            }
        } else {
            @Suppress("DEPRECATION")
            if (info.isInsideSecureHardware) "TEE" else "SOFTWARE"
        }
    } catch (_: Exception) {
        null
    }

    private fun keystoreFactory(plan: KeyPlan, strongBox: Boolean): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val b = KeyGenParameterSpec.Builder(plan.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(plan.sizeBits)
            .setRandomizedEncryptionRequired(plan.randomizedEncryptionRequired)
        if (plan.userAuthRequired) {
            b.setUserAuthenticationRequired(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                b.setUserAuthenticationParameters(plan.authValiditySeconds, KeyProperties.AUTH_DEVICE_CREDENTIAL)
            } else {
                @Suppress("DEPRECATION")
                b.setUserAuthenticationValidityDurationSeconds(plan.authValiditySeconds)
            }
            b.setInvalidatedByBiometricEnrollment(plan.invalidatedByBiometricEnrollment)
        }
        if (plan.unlockedDeviceRequired && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) b.setUnlockedDeviceRequired(true)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) b.setIsStrongBoxBacked(true)
        gen.init(b.build())
        return gen.generateKey()
    }
}
