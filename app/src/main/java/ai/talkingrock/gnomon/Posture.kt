package ai.talkingrock.gnomon

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.view.accessibility.AccessibilityManager
import java.io.File

/**
 * What Gnomon can learn about its own handset with no network. Advisory only: a red line shortens the vault window and
 * shows on the Security screen, and never gates the launcher. An input that could not be read is UNKNOWN, never OK, and
 * the attestation line is always UNKNOWN here: a Keystore attestation chain could say more about the boot state, but
 * revocation cannot be known offline and Play Integrity needs the network, so no line claims what it cannot check.
 */
object Posture {
    enum class Status { OK, WARN, UNKNOWN }

    class Line(val id: String, val status: Status)

    /** Every input is nullable: null means it could not be read. */
    data class Inputs(
        val installSource: String? = null,
        val debuggable: Boolean? = null,
        val testKeys: Boolean? = null,
        val suFound: Boolean? = null,
        val deviceSecure: Boolean? = null,
    )

    const val INSTALL_SOURCE = "install_source"
    const val DEBUGGABLE = "debuggable"
    const val TEST_KEYS = "test_keys"
    const val SU_BINARY = "su_binary"
    const val SCREEN_LOCK = "screen_lock"
    const val ATTESTATION = "attestation"

    /** What an offline phone cannot know, in the order the Security screen lists it. */
    val CANNOT_KNOW = listOf("revocation", "runtime_hooking", "other_apps_grants", "network_state")

    private const val PLAY_STORE = "com.android.vending"

    private fun flag(value: Boolean?, goodWhen: Boolean): Status = when (value) {
        null -> Status.UNKNOWN
        goodWhen -> Status.OK
        else -> Status.WARN
    }

    fun assess(i: Inputs): List<Line> = listOf(
        Line(
            INSTALL_SOURCE,
            when (i.installSource) {
                null -> Status.UNKNOWN
                PLAY_STORE -> Status.OK
                else -> Status.WARN
            },
        ),
        Line(DEBUGGABLE, flag(i.debuggable, goodWhen = false)),
        Line(TEST_KEYS, flag(i.testKeys, goodWhen = false)),
        Line(SU_BINARY, flag(i.suFound, goodWhen = false)),
        Line(SCREEN_LOCK, flag(i.deviceSecure, goodWhen = true)),
        Line(ATTESTATION, Status.UNKNOWN),
    )

    /** True when any line is red: the vault then wants the credential at every open. */
    fun shortensVaultWindow(lines: List<Line>): Boolean = lines.any { it.status == Status.WARN }

    private val SU_PATHS = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/app/Superuser.apk", "/data/local/bin/su")

    fun collect(context: Context): Inputs {
        val app = context.applicationContext
        val source = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                app.packageManager.getInstallSourceInfo(app.packageName).installingPackageName.orEmpty()
            } else {
                @Suppress("DEPRECATION")
                app.packageManager.getInstallerPackageName(app.packageName).orEmpty()
            }
        } catch (_: Exception) {
            null
        }
        return Inputs(
            installSource = source,
            debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            testKeys = Build.TAGS?.contains("test-keys"),
            suFound = SU_PATHS.any { File(it).exists() },
            deviceSecure = app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure,
        )
    }
}

/** The accessibility services enabled on the phone, listed by package so the owner can see who can read the screen. */
object A11yAdvisory {
    class Service(val packageName: String, val system: Boolean)

    /** Package names of enabled services that are not part of the system image, without repeats. */
    fun nonSystem(services: List<Service>): List<String> = services.filter { !it.system }.map { it.packageName }.distinct()

    /** One line, the packages and nothing else (no labels, no names). */
    fun line(services: List<Service>): String = nonSystem(services).joinToString(", ")

    fun collect(context: Context): List<Service> {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return emptyList()
        return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).mapNotNull {
            val info = it.resolveInfo?.serviceInfo ?: return@mapNotNull null
            Service(info.packageName, (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
        }
    }
}
