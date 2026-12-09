package ai.talkingrock.gnomon

import java.io.File
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageInventoryTest {
    private val sources: List<File> = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        .walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** File names the code builds: literals in File( calls, and the *_NAME and FILE constants. */
    private fun literals(): Set<String> {
        val found = mutableSetOf<String>()
        val fileCall = Regex("File\\([^)]*?\"([^\"]+)\"\\)")
        val constant = Regex("(?:FILE_NAME|DB_NAME|FILE|MODEL_NAME)\\s*=\\s*\"([^\"]+)\"")
        for (f in sources) {
            val text = f.readText()
            fileCall.findAll(text).forEach { found += it.groupValues[1] }
            constant.findAll(text).forEach { found += it.groupValues[1] }
        }
        return found
    }

    @Test
    fun theSourceHoldsFileNamesToCheck() {
        // Control: the scan finds the files the app is known to make, so an empty result would mean a broken scan.
        val names = literals()
        assertTrue(names.containsAll(listOf("learner.bin", "memory.key", "events.log", "crash.txt", "gnomon_memory.db")))
    }

    @Test
    fun everyFileTheCodeNamesIsOnTheAllowList() {
        val unknown = literals().filter { !StorageInventory.allowed(it) && it !in StorageInventory.SUFFIXES && !it.endsWith(".gguf") && !it.startsWith("\$MODEL_NAME") }
        assertEquals("files the app makes that are not declared in StorageInventory: $unknown", emptyList<String>(), unknown)
    }

    @Test
    fun theMemoryKeyTheMemoryFileAndTheDiagnosticsFilesAreListed() {
        for (n in listOf("memory.key", "gnomon_memory.db", "events.log", "crash.txt", "diag", "learner.bin")) assertTrue(n, StorageInventory.allowed(n))
        assertTrue(StorageInventory.allowed("gnomon_memory.db-wal"))
        assertFalse(StorageInventory.allowed("stray_notes.txt"))
    }

    @Test
    fun wipeLeavesOnlyTheModelFolder() {
        assertEquals(setOf("models"), StorageInventory.KEPT_BY_WIPE)
    }

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private class FakeSettings : EraSettings {
        val values = linkedMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
    }

    private fun sealer() = SealedText(SecureStore(null, object : KeyProvider { override fun key() = key }, "layout", 1))

    private val layout = HomeLayout(listOf(Slot.App("p.a/p.a.M"), Slot.Folder("Quarterly Secrets", listOf("p.b/p.b.M", "p.c/p.c.M"))))

    @Test
    fun theSealedLayoutHoldsNoReadableFolderNameOrPackage() {
        val settings = FakeSettings()
        LayoutStore(settings, sealer()).save(layout)
        val stored = settings.values.getValue(LayoutStore.KEY)
        assertTrue(stored.startsWith(LayoutStore.SEALED))
        assertFalse(stored.contains("Quarterly"))
        assertFalse(stored.contains("p.a"))
        assertEquals(layout, LayoutStore(settings, sealer()).load())
    }

    @Test
    fun aPlainLayoutWrittenBeforeSealingIsMigratedOnce() {
        val settings = FakeSettings()
        LayoutStore(settings).save(layout)
        assertTrue(settings.values.getValue(LayoutStore.KEY).contains("Quarterly"))
        assertEquals(layout, LayoutStore(settings, sealer()).load())
        assertFalse(settings.values.getValue(LayoutStore.KEY).contains("Quarterly"))
    }

    @Test
    fun aVersionOneLayoutIsSealedAsWrittenAndStaysVersionOneUntilAChange() {
        val settings = FakeSettings()
        val v1 = "gnomon-layout 1\nA\tp.a/p.a.M\nF\tQuarterly Secrets\tp.b/p.b.M"
        settings.values[LayoutStore.KEY] = v1
        // Loading migrates the value to sealed form, but the text inside is the old text: only a change rewrites it.
        assertEquals(2, LayoutStore(settings, sealer()).load().slots.size)
        val stored = settings.values.getValue(LayoutStore.KEY)
        assertTrue(stored.startsWith(LayoutStore.SEALED))
        assertEquals(v1, sealer().open(stored.removePrefix(LayoutStore.SEALED)))
    }

    @Test
    fun withNoKeyNothingIsWrittenNeverPlaintext() {
        val settings = FakeSettings()
        LayoutStore(settings, SealedText(SecureStore(null, object : KeyProvider { override fun key() = null }, "layout", 1))).save(layout)
        assertTrue(settings.values.isEmpty())
    }

    @Test
    fun aSealedValueFromAnotherStoreNameDoesNotOpen() {
        val settings = FakeSettings()
        LayoutStore(settings, sealer()).save(layout)
        val other = SealedText(SecureStore(null, object : KeyProvider { override fun key() = key }, "learner", 1))
        assertEquals(HomeLayout(), LayoutStore(settings, other).load())
    }
}
