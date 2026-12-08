package ai.talkingrock.gnomon

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DiagCrashRecordTest {
    private lateinit var root: File
    private var nowMs = 1_700_000_000_000L
    private val day = 86_400_000L
    private val facts = DeviceFacts("0.1.0", 7L, "15", 35, "Pixel 8 Pro")

    @Before
    fun setUp() {
        root = Files.createTempDirectory("diag-crash").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun store() = CrashStore(File(root, "diag"), { nowMs })

    private fun thrown(message: String): Throwable = try {
        throw IllegalStateException(message)
    } catch (e: IllegalStateException) {
        e
    }

    @Test
    fun recordHoldsVersionDeviceEraPhaseTrace() {
        val s = store()
        s.write(thrown("whatever"), facts, eraIndex = 3, phaseOrdinal = SkyPhase.NIGHT.ordinal)
        val r = s.read()
        assertNotNull(r)
        r!!
        assertEquals(nowMs / 1000, r.epochSeconds)
        assertEquals("0.1.0", r.appVersion)
        assertEquals(7L, r.appVersionCode)
        assertEquals("15", r.androidRelease)
        assertEquals(35, r.apiLevel)
        assertEquals("Pixel 8 Pro", r.device)
        assertEquals("field16", r.era)
        assertEquals("NIGHT", r.phase)
        assertTrue(r.trace, r.trace.startsWith("java.lang.IllegalStateException"))
        assertTrue(r.trace, r.trace.contains("recordHoldsVersionDeviceEraPhaseTrace"))
        // The record is one small file.
        val file = File(root, "diag/crash.txt")
        assertTrue(file.length() in 1..8L * 1024)
        // The device model keeps only plain characters and at most 40 of them.
        s.write(thrown("x"), DeviceFacts("0.1.0\nINJECT", 1L, "15;", 35, "Mod<el>\n" + "z".repeat(100)), 0, 0)
        val clean = s.read()!!
        assertTrue(clean.device, clean.device.length <= 40 && clean.device.all { it.isLetterOrDigit() || it in " ._-" })
        assertFalse(clean.appVersion, clean.appVersion.contains("\n"))
        assertFalse(clean.androidRelease, clean.androidRelease.contains(";"))
    }

    @Test
    fun storedTraceIsAlreadyRedacted() {
        val s = store()
        s.write(thrown("CRASHMARKER1 secret notification title"), facts, 0, 0)
        val raw = File(root, "diag/crash.txt").readText()
        assertFalse(raw, raw.contains("CRASHMARKER1"))
        assertFalse(raw, raw.contains("secret"))
        assertEquals(redactTrace(thrown("different text")).lines().first(), s.read()!!.trace.lines().first())
    }

    @Test
    fun handlerChainsToPreviousHandler() {
        var recorded: Throwable? = null
        var chainedThread: Thread? = null
        var chained: Throwable? = null
        val previous = Thread.UncaughtExceptionHandler { t, e ->
            chainedThread = t
            chained = e
        }
        val handler = CrashHandler(previous) { recorded = it }
        val boom = IllegalStateException("boom")
        handler.uncaughtException(Thread.currentThread(), boom)
        assertSame("the crash was recorded", boom, recorded)
        assertSame("the previous handler still runs, so the process dies and the system records the crash", boom, chained)
        assertSame(Thread.currentThread(), chainedThread)
        // No previous handler: still no throw.
        CrashHandler(null) { recorded = it }.uncaughtException(Thread.currentThread(), boom)
    }

    @Test
    fun handlerSurvivesWriteFailure() {
        var chained = false
        val handler = CrashHandler(Thread.UncaughtExceptionHandler { _, _ -> chained = true }) { throw java.io.IOException("disk full") }
        handler.uncaughtException(Thread.currentThread(), RuntimeException("x"))
        assertTrue("the previous handler runs even when the write fails", chained)
        // An unwritable folder: the store swallows the failure.
        val blocker = File(root, "blocker")
        blocker.writeText("not a folder")
        val broken = CrashStore(File(blocker, "diag"), { nowMs })
        broken.write(thrown("x"), facts, 0, 0)
        assertNull(broken.read())
    }

    @Test
    fun crashRecordExpiresAfterSevenDays() {
        val s = store()
        s.write(thrown("x"), facts, 0, 0)
        nowMs += 6 * day
        assertNotNull(s.read())
        nowMs += day + 2000
        assertNull("a crash record older than seven days is gone", s.read())
        // A new crash replaces the old record.
        s.write(thrown("y"), facts, 1, 1)
        assertEquals("home4", s.read()!!.era)
        assertEquals("DAWN", s.read()!!.phase)
    }
}
