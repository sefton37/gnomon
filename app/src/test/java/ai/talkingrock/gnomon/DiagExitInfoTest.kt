package ai.talkingrock.gnomon

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DiagExitInfoTest {
    private lateinit var root: File
    private var nowMs = 1_700_000_000_000L

    @Before
    fun setUp() {
        root = Files.createTempDirectory("diag-exit").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun ring() = EventRing(File(root, "diag"), { nowMs })

    @Test
    fun mapsCrashAnrLowMemoryAndSignaled() {
        // The platform's ApplicationExitInfo reason numbers.
        assertEquals("crash", ExitReasons.label(4))
        assertEquals("native crash", ExitReasons.label(5))
        assertEquals("not responding", ExitReasons.label(6))
        assertEquals("low memory", ExitReasons.label(3))
        assertEquals("signaled", ExitReasons.label(2))
        assertEquals("exited by itself", ExitReasons.label(1))
        assertEquals("unknown", ExitReasons.label(0))
        assertEquals("unknown", ExitReasons.label(9999))
        assertTrue(listOf(3, 4, 5, 6, 2).all { ExitReasons.isTrouble(it) })
        assertFalse(ExitReasons.isTrouble(1))
        assertFalse(ExitReasons.isTrouble(10))
    }

    @Test
    fun recordsOnlyExitsNewerThanLastSeen() {
        val r = ring()
        val t0 = nowMs
        val rows = listOf(ExitRow(4, 100, t0 - 50_000), ExitRow(3, 400, t0 - 20_000))
        assertEquals("both are new the first time", 2, r.recordExits(rows))
        // The same history again adds nothing: the ring itself is the dedupe key.
        nowMs += 5_000
        assertEquals(0, r.recordExits(rows))
        // A newer exit is added, an older one is not.
        nowMs += 60_000
        val more = rows + ExitRow(6, 100, nowMs - 10_000) + ExitRow(2, 100, t0 - 90_000)
        assertEquals(1, r.recordExits(more))
        val exits = r.read().filter { it.ev == Ev.EXIT_SYSTEM }
        assertEquals(listOf(4L, 3L, 6L), exits.map { it.a })
        // An exit older than the retention window is never recorded as news.
        val fresh = EventRing(File(root, "diag2"), { nowMs })
        assertEquals(0, fresh.recordExits(listOf(ExitRow(4, 100, nowMs - 8L * 86_400_000L))))
    }

    @Test
    fun unavailableBeforeApi30SaysSo() {
        assertFalse(exitHistoryAvailable(29))
        assertTrue(exitHistoryAvailable(30))
        assertTrue(exitHistoryAvailable(35))
        var asked = false
        val none = readExitRows(29) { asked = true; listOf(ExitRow(4, 100, 1L)) }
        assertTrue(none.isEmpty())
        assertFalse("the platform is never asked below API 30", asked)
        assertEquals(1, readExitRows(30) { listOf(ExitRow(4, 100, 1L)) }.size)
        // A platform failure is an empty history, never a throw.
        assertTrue(readExitRows(30) { throw SecurityException("no") }.isEmpty())
        // The screen says why, in the app's own words.
        val s = ResValues.english().text(R.string.health_exit_needs_11)
        assertTrue(s, s.contains("Android 11") && s.contains("crash record still works"))
    }

    @Test
    fun exitEventCarriesOnlyNumbers() {
        val r = ring()
        r.recordExits(listOf(ExitRow(4, 100, nowMs - 1000)))
        val line = File(root, "diag/events.log").readText().trim()
        assertTrue(line, Regex("^[0-9]+,${Ev.EXIT_SYSTEM.code},4,100$").matches(line))
        val e = r.read().single()
        assertEquals(Ev.EXIT_SYSTEM, e.ev)
        // In words it reads as the reason, from a fixed table.
        assertTrue(describeEvent(EventRow(e.epochSeconds, e.ev.code, e.a, e.b)), describeEvent(EventRow(e.epochSeconds, e.ev.code, e.a, e.b)).contains("crash"))
    }
}
