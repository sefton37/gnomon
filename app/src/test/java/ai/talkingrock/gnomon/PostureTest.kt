package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostureTest {
    private fun status(lines: List<Posture.Line>, id: String) = lines.first { it.id == id }.status

    @Test
    fun unknownInputsReadUnknownNeverOk() {
        val lines = Posture.assess(Posture.Inputs())
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.all { it.status == Posture.Status.UNKNOWN })
        assertFalse(lines.any { it.status == Posture.Status.OK })
    }

    @Test
    fun cleanKnownInputsReadOk() {
        val lines = Posture.assess(
            Posture.Inputs(installSource = "com.android.vending", debuggable = false, testKeys = false, suFound = false, deviceSecure = true),
        )
        assertEquals(Posture.Status.OK, status(lines, Posture.INSTALL_SOURCE))
        assertEquals(Posture.Status.OK, status(lines, Posture.DEBUGGABLE))
        assertEquals(Posture.Status.OK, status(lines, Posture.TEST_KEYS))
        assertEquals(Posture.Status.OK, status(lines, Posture.SU_BINARY))
        assertEquals(Posture.Status.OK, status(lines, Posture.SCREEN_LOCK))
    }

    @Test
    fun attestationIsNeverOkOffline() {
        val lines = Posture.assess(Posture.Inputs(installSource = "com.android.vending", debuggable = false, testKeys = false, suFound = false, deviceSecure = true))
        assertEquals(Posture.Status.UNKNOWN, status(lines, Posture.ATTESTATION))
    }

    @Test
    fun aRedSignalWarnsAndShortensTheWindow() {
        assertFalse(Posture.shortensVaultWindow(Posture.assess(Posture.Inputs(testKeys = false, suFound = false))))
        for (inputs in listOf(Posture.Inputs(testKeys = true), Posture.Inputs(suFound = true), Posture.Inputs(debuggable = true), Posture.Inputs(deviceSecure = false))) {
            val lines = Posture.assess(inputs)
            assertTrue(lines.any { it.status == Posture.Status.WARN })
            assertTrue(Posture.shortensVaultWindow(lines))
        }
    }

    @Test
    fun anInstallFromElsewhereThanAStoreWarns() {
        assertEquals(Posture.Status.WARN, status(Posture.assess(Posture.Inputs(installSource = "com.example.sideload")), Posture.INSTALL_SOURCE))
        assertEquals(Posture.Status.WARN, status(Posture.assess(Posture.Inputs(installSource = "")), Posture.INSTALL_SOURCE))
    }

    @Test
    fun theCannotKnowListIsAlwaysEmitted() {
        assertTrue(Posture.CANNOT_KNOW.containsAll(listOf("revocation", "runtime_hooking", "other_apps_grants", "network_state")))
        assertEquals(Posture.CANNOT_KNOW.size, Posture.CANNOT_KNOW.toSet().size)
    }
}
