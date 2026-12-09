package ai.talkingrock.gnomon

import android.content.Context
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PanicWipeTest {
    private lateinit var context: Context
    private val deletedAliases = mutableListOf<String>()
    private var memoryForgot = 0

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        NotificationHub.resetForTest()
    }

    @After
    fun tearDown() {
        NotificationHub.resetForTest()
    }

    private fun panic() = Panic.forContext(
        context,
        deleteAlias = { deletedAliases += it },
        forgetMemory = { memoryForgot++ },
    )

    private fun plant() {
        val nb = context.noBackupFilesDir
        for (n in listOf("learner.bin", "learner.bin.tmp", "memory.key", "memory.key.part", "gnomon_memory.db", "gnomon_memory.db-wal", "gnomon_memory.db-shm")) {
            File(nb, n).writeText("x")
        }
        File(nb, "diag").mkdirs()
        File(nb, "diag/events.log").writeText("x")
        File(nb, "diag/crash.txt").writeText("x")
        File(context.filesDir, "stray.txt").writeText("x")
        File(context.cacheDir, "stray.tmp").writeText("x")
        context.getSharedPreferences("gnomon_era", Context.MODE_PRIVATE).edit().putString("home_layout", "enc1:abc").putString("era", "x").commit()
    }

    private fun leftovers(): List<String> =
        listOf(context.noBackupFilesDir, context.filesDir, context.cacheDir).flatMap { d -> d.walkTopDown().filter { it.isFile }.map { it.name }.toList() }

    @Test
    fun everyStoreFileDiagnosticsAndTempFileIsGone() {
        plant()
        assertTrue(leftovers().size >= 9)
        panic().wipeAll()
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun aStraySettingsFileOfAnyNameInTheSettingsFolderIsGone() {
        val dir = File(context.applicationInfo.dataDir, "shared_prefs").apply { mkdirs() }
        File(dir, "zt_plant.xml").writeText("x")
        panic().wipeAll()
        assertEquals(emptyList<String>(), dir.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun theSettingsFileHoldingTheLayoutAndEraIsCleared() {
        plant()
        panic().wipeAll()
        val prefs = context.getSharedPreferences("gnomon_era", Context.MODE_PRIVATE)
        assertEquals(null, prefs.getString("home_layout", null))
        assertEquals(null, prefs.getString("era", null))
    }

    @Test
    fun everyKeystoreAliasIncludingTheVaultWrapKeyIsDeleted() {
        panic().wipeAll()
        assertEquals(KeyPolicy.allAliases().toSet(), deletedAliases.toSet())
        assertTrue(deletedAliases.contains(KeyPolicy.VAULT_ALIAS))
        assertTrue(deletedAliases.contains(KeyPolicy.LEARNER_ALIAS))
    }

    @Test
    fun theMemoryIsForgottenAndItsKeyFileGoes() {
        plant()
        panic().wipeAll()
        assertEquals(1, memoryForgot)
        assertFalse(File(context.noBackupFilesDir, "memory.key").exists())
    }

    @Test
    fun theHubAndTheLearnerStateAreResetWithAFreshSalt() {
        NotificationHub.publish(listOf(info("k1") to null))
        val saltBefore = NotificationHub.learner.saltHex()
        assertEquals(1, NotificationHub.items.size)
        panic().wipeAll()
        assertTrue(NotificationHub.items.isEmpty())
        assertNotEquals(saltBefore, NotificationHub.learner.saltHex())
    }

    @Test
    fun theVaultIsLockedAfterwards() {
        Vault.shared.unlock(byteArrayOf(1))
        panic().wipeAll()
        assertFalse(Vault.shared.isOpen())
    }

    @Test
    fun wipingTwiceIsHarmless() {
        plant()
        val first = panic().wipeAll()
        val second = panic().wipeAll()
        assertTrue(first.failed.isEmpty())
        assertTrue(second.failed.isEmpty())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun aFailingStepNeverStopsTheLaterOnes() {
        var later = 0
        val report = Panic(listOf(Panic.Step("boom") { throw IllegalStateException("x") }, Panic.Step("after") { later++ })).wipeAll()
        assertEquals(1, later)
        assertEquals(listOf("boom"), report.failed)
        assertEquals(2, report.ran)
    }

    @Test
    fun aKeystoreFailureForOneAliasStillDeletesTheRest() {
        val seen = mutableListOf<String>()
        Panic.forContext(context, deleteAlias = { if (it == KeyPolicy.LEARNER_ALIAS) throw IllegalStateException("x") else seen += it }, forgetMemory = {}).wipeAll()
        assertTrue(seen.containsAll(KeyPolicy.allAliases() - KeyPolicy.LEARNER_ALIAS))
    }

    @Test
    fun theNotificationFloodIsBoundedBeforeAnyWork() {
        assertEquals(200, NotificationHub.MAX_ITEMS)
        NotificationHub.publish((1..500).map { info("k$it") to null })
        assertEquals(NotificationHub.MAX_ITEMS, NotificationHub.items.size)
        assertEquals(NotificationHub.MAX_FIELD_CHARS, NotificationHub.capField("y".repeat(10_000)).length)
        assertEquals("short", NotificationHub.capField("short"))
    }
}
