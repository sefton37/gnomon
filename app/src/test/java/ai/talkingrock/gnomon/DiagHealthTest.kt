package ai.talkingrock.gnomon

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DiagHealthTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("diag-health").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        ModelHealthHook.provider = ModelHealthHook.DEFAULT
    }

    private fun input(model: ModelHealth = ModelHealthHook.provider(), crashSeconds: Long = 0L, trace: String = "") = ReportInput(
        appVersion = "0.1.0", appVersionCode = 1L, androidVersion = "15", apiLevel = 35, deviceModel = "Pixel 8 Pro",
        eraIndex = 3, phaseOrdinal = 0,
        accessEnabled = true, listenerBound = true, homeRoleHeld = true,
        modelInstalled = model.installed, modelLoaded = model.loaded, modelTokensPerSecondTenths = model.tokensPerSecondTenths,
        filesBytes = 2048, databasesBytes = 4096, cacheBytes = 1024 * 1024, diagBytes = 512,
        exitHistoryAvailable = true, crashSeconds = crashSeconds, trace = trace, events = emptyList(),
    )

    @Test
    fun modelHookDefaultsToNotInstalled() {
        val m = ModelHealthHook.provider()
        assertFalse(m.installed)
        assertFalse(m.loaded)
        assertEquals(0, m.tokensPerSecondTenths)
        val lines = healthLines(ResValues.english(), input(m))
        assertTrue(lines.model, lines.model.contains("not installed"))
    }

    @Test
    fun modelHookReportsSpeed() {
        ModelHealthHook.provider = { ModelHealth(installed = true, loaded = true, tokensPerSecondTenths = 123) }
        val lines = healthLines(ResValues.english(), input())
        assertTrue(lines.model, lines.model.contains("loaded") && lines.model.contains("12.3"))
        ModelHealthHook.provider = { ModelHealth(installed = true, loaded = false, tokensPerSecondTenths = 0) }
        val idle = healthLines(ResValues.english(), input())
        assertTrue(idle.model, idle.model.contains("not loaded") && !idle.model.contains("tokens"))
    }

    @Test
    fun modelHookCarriesNoText() {
        // Whatever the hook hands back may hold numbers and flags only: no string, no character sequence, no collection.
        val fields = ModelHealth::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertTrue(fields.isNotEmpty())
        for (f in fields) {
            val t = f.type
            val ok = t == Int::class.javaPrimitiveType || t == Long::class.javaPrimitiveType || t == Boolean::class.javaPrimitiveType
            assertTrue("${f.name} is ${t.name}", ok)
            assertFalse(CharSequence::class.java.isAssignableFrom(t) || Collection::class.java.isAssignableFrom(t))
        }
        // The hook is a function from nothing to that type, so a provider cannot be handed text either.
        val provider = ModelHealthHook::class.java.declaredFields.filter { it.name == "provider" }
        assertEquals(1, provider.size)
        assertEquals(Function0::class.java, provider.single().type)
    }

    @Test
    fun storageSizesCountFiles() {
        val dir = File(root, "d")
        File(dir, "sub").mkdirs()
        File(dir, "a.bin").writeBytes(ByteArray(1000))
        File(dir, "sub/b.bin").writeBytes(ByteArray(234))
        assertEquals(1234L, dirBytes(dir))
        assertEquals(0L, dirBytes(File(root, "missing")))
        val lonely = File(root, "one.bin")
        lonely.writeBytes(ByteArray(7))
        assertEquals(7L, dirBytes(lonely))
    }

    @Test
    fun healthLinesAreHumanReadable() {
        val s = ResValues.english()
        val none = healthLines(s, input())
        assertEquals("No crash recorded.", none.lastCrash)
        assertTrue(none.listener, none.listener.contains("bound"))
        assertTrue(none.homeRole, none.homeRole.contains("held"))
        // Sizes are in kilobytes with no raw byte counts or event codes.
        assertTrue(none.storage, none.storage.contains("2 KB") && none.storage.contains("1024 KB"))
        val trace = "java.lang.IllegalStateException\n    at ai.talkingrock.gnomon.debug.Thing.onReceive(Thing.kt:20)"
        val crashed = healthLines(s, input(crashSeconds = 1_700_000_000L, trace = trace))
        assertTrue(crashed.lastCrash, crashed.lastCrash.contains("java.lang.IllegalStateException"))
        assertTrue(crashed.lastCrash, crashed.lastCrash.contains("Thing.onReceive"))
        // Not listening, not enabled.
        val off = healthLines(s, input().copy(accessEnabled = false, listenerBound = false, homeRoleHeld = false))
        assertTrue(off.listener, off.listener.contains("off"))
        assertTrue(off.homeRole, off.homeRole.contains("not held"))
        val unbound = healthLines(s, input().copy(accessEnabled = true, listenerBound = false))
        assertTrue(unbound.listener, unbound.listener.contains("not bound"))
        for (line in listOf(none.listener, none.homeRole, none.model, none.storage, none.lastCrash)) {
            assertFalse(line, line.contains("%") || line.contains("null"))
        }
    }

    @Test
    fun crashLineNamesTheInnermostCause() {
        // The platform wraps an error thrown in a receiver; the line must name the fault underneath, not the wrapper.
        val trace = "java.lang.RuntimeException\n    at android.app.ActivityThread.handleReceiver(ActivityThread.java:4781)\n" +
            "Caused by: java.lang.IllegalStateException\n    at ai.talkingrock.gnomon.debug.Thing.onReceive(Thing.kt:20)\n    at android.os.Handler.run(Handler.java:1)"
        val line = healthLines(ResValues.english(), input(crashSeconds = 1_700_000_000L, trace = trace)).lastCrash
        assertTrue(line, line.contains("java.lang.IllegalStateException") && line.contains("Thing.onReceive(Thing.kt:20)"))
        assertFalse(line, line.contains("ActivityThread"))
    }

    @Test
    fun eraNamesMatchRegistry() {
        assertEquals(Eras.all.map { it.id }, ERA_NAMES)
        assertEquals(SkyPhase.values().map { it.name }, PHASE_NAMES)
        // An index outside the table is a plain word, never a crash.
        assertEquals("unknown", eraName(99))
        assertEquals("unknown", phaseName(-1))
        assertEquals("field16", eraName(3))
    }
}
