package ai.talkingrock.gnomon

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DiagRingTest {
    private lateinit var root: File
    private var nowMs = 1_700_000_000_000L
    private val day = 86_400_000L

    @Before
    fun setUp() {
        root = Files.createTempDirectory("diag-ring").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun ring(maxEvents: Int = MAX_EVENTS, maxBytes: Int = MAX_BYTES) =
        EventRing(File(root, "diag"), { nowMs }, maxEvents = maxEvents, maxBytes = maxBytes)

    @Test
    fun appendsAndReadsOldestFirst() {
        val r = ring()
        r.append(Ev.APP_START, 0, 0)
        nowMs += 1000
        r.append(Ev.ERA_CHANGED, 3, 0)
        nowMs += 1000
        r.append(Ev.EXIT_SYSTEM, 4, 100)
        val read = r.read()
        assertEquals(listOf(Ev.APP_START, Ev.ERA_CHANGED, Ev.EXIT_SYSTEM), read.map { it.ev })
        assertEquals(listOf(0L, 3L, 4L), read.map { it.a })
        assertEquals(listOf(0L, 0L, 100L), read.map { it.b })
        assertTrue(read.zipWithNext().all { (x, y) -> x.epochSeconds <= y.epochSeconds })
    }

    @Test
    fun capsEventCount() {
        assertTrue("the cap sits between 200 and 500", MAX_EVENTS in 200..500)
        val r = ring()
        for (i in 0 until 1000) {
            nowMs += 1000
            r.append(Ev.ERA_CHANGED, i.toLong(), 0)
        }
        val read = r.read()
        assertTrue("kept ${read.size}", read.size <= MAX_EVENTS)
        assertEquals("the newest event is kept", 999L, read.last().a)
        assertEquals("the oldest kept event is the newest minus the cap", (1000 - read.size).toLong(), read.first().a)
    }

    @Test
    fun capsBytesKeepingNewest() {
        // A small byte cap with a generous event cap: the byte cap decides, and the newest lines survive.
        val small = ring(maxEvents = 500, maxBytes = 512)
        for (i in 0 until 200) {
            nowMs += 1000
            small.append(Ev.ERA_CHANGED, i.toLong(), 0)
        }
        val file = File(root, "diag/events.log")
        assertTrue("file is ${file.length()} bytes", file.length() <= 512)
        assertEquals(199L, small.read().last().a)
        // The default byte cap holds even with the widest numbers, 64 byte lines, more events than the event cap.
        val wide = ring()
        for (i in 0 until 600) {
            nowMs += 1000
            wide.append(Ev.EXIT_SYSTEM, Long.MIN_VALUE + i, Long.MAX_VALUE - i)
        }
        assertTrue("file is ${file.length()} bytes", file.length() <= MAX_BYTES)
        assertTrue(wide.read().size <= MAX_EVENTS)
    }

    @Test
    fun dropsEventsOlderThanSevenDays() {
        assertEquals(7, RETENTION_DAYS)
        val r = ring()
        r.append(Ev.APP_START, 0, 0)
        nowMs += 7 * day + 1000
        // Expiry is applied on read, and on append.
        assertTrue("an event 7 days and 1 second old is gone on read", r.read().isEmpty())
        r.append(Ev.HEALTH_OPENED, 0, 0)
        assertEquals(listOf(Ev.HEALTH_OPENED), r.read().map { it.ev })
        val fileText = File(root, "diag/events.log").readText()
        assertEquals("the expired line is gone from the file too", 1, fileText.lines().count { it.isNotBlank() })
    }

    @Test
    fun keepsEventsSixDaysOld() {
        val r = ring()
        r.append(Ev.APP_START, 0, 0)
        nowMs += 6 * day
        assertEquals(listOf(Ev.APP_START), r.read().map { it.ev })
        r.append(Ev.HEALTH_OPENED, 0, 0)
        assertEquals(listOf(Ev.APP_START, Ev.HEALTH_OPENED), r.read().map { it.ev })
    }

    @Test
    fun skipsCorruptLines() {
        val dir = File(root, "diag")
        dir.mkdirs()
        val seconds = nowMs / 1000
        File(dir, "events.log").writeText("garbage\n$seconds,1,0,0\n\n$seconds,abc,0,0\n$seconds,2,5,6\n$seconds,1,2\n")
        val r = ring()
        val read = r.read()
        assertEquals(listOf(Ev.APP_START, Ev.LISTENER_BOUND), read.map { it.ev })
        // An append rewrites the file clean.
        r.append(Ev.LISTENER_UNBOUND, 0, 0)
        assertFalse(File(dir, "events.log").readText().contains("garbage"))
        assertEquals(3, r.read().size)
    }

    @Test
    fun writeFailureNeverThrows() {
        // The ring's folder sits under a plain file, so it can never be created.
        val blocker = File(root, "blocker")
        blocker.writeText("not a folder")
        val r = EventRing(File(blocker, "diag"), { nowMs })
        for (i in 0 until 5) r.append(Ev.APP_START, i.toLong(), 0)
        assertTrue(r.read().isEmpty())
        assertEquals(0L, r.sizeBytes())
    }
}
