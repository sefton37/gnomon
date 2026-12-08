package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class DiagReportTest {
    private val trace = "java.lang.IllegalStateException\n    at ai.talkingrock.gnomon.Thing.run(Thing.kt:12)\n    at android.os.Handler.handleCallback(Handler.java:942)"

    private fun input(
        crashSeconds: Long = 1_700_000_000L,
        trace: String = this.trace,
        events: List<EventRow> = listOf(EventRow(1_700_000_001L, Ev.APP_START.code, 0, 0), EventRow(1_700_000_002L, Ev.EXIT_SYSTEM.code, 4, 100)),
    ) = ReportInput(
        appVersion = "0.1.0", appVersionCode = 1L, androidVersion = "15", apiLevel = 35, deviceModel = "Pixel 8 Pro",
        eraIndex = 3, phaseOrdinal = 0,
        accessEnabled = true, listenerBound = true, homeRoleHeld = true,
        modelInstalled = false, modelLoaded = false, modelTokensPerSecondTenths = 0,
        filesBytes = 2048, databasesBytes = 4096, cacheBytes = 0, diagBytes = 512,
        exitHistoryAvailable = true,
        crashSeconds = crashSeconds, trace = trace, events = events,
    )

    @Test
    fun reportHasEverySection() {
        val r = buildReport(input())
        for (h in REPORT_SECTIONS) assertTrue("missing $h in:\n$r", r.lines().contains(h))
        assertEquals(listOf("## Header", "## Health", "## Last crash", "## System exits", "## Recent events"), REPORT_SECTIONS)
        // In order, with the trace and the events in it.
        val at = REPORT_SECTIONS.map { r.indexOf(it) }
        assertEquals(at.sorted(), at)
        assertTrue(r.contains("Thing.run(Thing.kt:12)"))
        assertTrue(r.contains("App started"))
        assertTrue(r.contains("field16"))
        assertTrue(r.contains("NIGHT"))
        assertTrue(r.contains("0.1.0") && r.contains("Pixel 8 Pro") && r.contains("API 35"))
        assertEquals("This report holds no notification text, chat or memory.", r.trim().lines().last())
    }

    @Test
    fun reportInputHasOnlyAllowedTextFields() {
        val allowed = setOf("appVersion", "androidVersion", "deviceModel", "trace")
        val fields = ReportInput::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertTrue(fields.isNotEmpty())
        for (f in fields) {
            val t = f.type
            val numeric = t == Int::class.javaPrimitiveType || t == Long::class.javaPrimitiveType || t == Boolean::class.javaPrimitiveType
            if (t == String::class.java) {
                assertTrue("text field ${f.name} is not allowed", f.name in allowed)
            } else if (t == List::class.java) {
                assertEquals("the one list is the event rows", "events", f.name)
            } else {
                assertTrue("${f.name} is ${t.name}, not a number or a flag", numeric)
            }
        }
        assertEquals("all four text fields exist", allowed, fields.filter { it.type == String::class.java }.map { it.name }.toSet())
        // The event row itself is four numbers.
        for (f in EventRow::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }) {
            assertTrue("${f.name} is ${f.type.name}", f.type == Int::class.javaPrimitiveType || f.type == Long::class.javaPrimitiveType)
        }
    }

    @Test
    fun reportStaysUnderSizeCap() {
        assertEquals(40_000, REPORT_MAX_CHARS)
        val many = List(5000) { EventRow(1_700_000_000L + it, Ev.EXIT_SYSTEM.code, 4, 100) }
        val r = buildReport(input(trace = "x".repeat(200_000), events = many))
        assertTrue("report is ${r.length} chars", r.length <= REPORT_MAX_CHARS)
        assertEquals("the closing line survives the cut", "This report holds no notification text, chat or memory.", r.trim().lines().last())
        assertTrue(REPORT_SECTIONS.all { r.lines().contains(it) })
    }

    @Test
    fun noCrashSaysSoPlainly() {
        val r = buildReport(input(crashSeconds = 0L, trace = ""))
        val crash = r.substringAfter("## Last crash").substringBefore("## System exits").trim()
        assertEquals("No crash recorded.", crash)
        assertFalse(r.contains("IllegalStateException"))
    }

    @Test
    fun githubUrlStaysUnderLimit() {
        val rnd = Random(657L)
        for (len in listOf(0, 1, 50, 500, 3000, 8000, 20_000, 40_000, 60_000)) {
            val sb = StringBuilder()
            while (sb.length < len) {
                sb.append("line ").append(rnd.nextInt(1_000_000)).append(" with é and & = ? # %\n")
            }
            val text = sb.toString().take(len)
            val url = githubIssueUrl(text)
            assertTrue("url for $len chars is ${url.length}", url.length <= URL_MAX_CHARS)
            assertTrue(url.startsWith("https://github.com/sefton37/gnomon/issues/new?title="))
        }
        // A real report, including one at the size cap.
        val real = buildReport(input(events = List(400) { EventRow(1_700_000_000L + it, Ev.ERA_CHANGED.code, 2, 0) }))
        assertTrue(githubIssueUrl(real).length <= URL_MAX_CHARS)
        // One long line with no break still fits.
        assertTrue(githubIssueUrl("w".repeat(60_000)).length <= URL_MAX_CHARS)
        assertEquals(3_500, URL_MAX_CHARS)
    }

    @Test
    fun githubUrlBodyIsSubsetOfReport() {
        val real = buildReport(input(events = List(60) { EventRow(1_700_000_000L + it, Ev.ERA_CHANGED.code, (it % 4).toLong(), 0) }))
        val url = githubIssueUrl(real)
        val body = percentDecode(url.substringAfter("&body="))
        val reportLines = real.lines().toSet()
        val bodyLines = body.lines().filter { it.isNotBlank() }
        assertTrue(bodyLines.isNotEmpty())
        // The one line that is not copied from the report says the body was cut.
        assertEquals(SHORTENED_NOTE, bodyLines.last())
        for (l in bodyLines.dropLast(1)) assertTrue("not in the report: '$l'", l in reportLines)
        // It holds the header and the crash, so a reader of the issue sees the fault.
        assertTrue(body, body.contains("Thing.run(Thing.kt:12)") || body.contains("IllegalStateException"))
        assertTrue(body, body.contains("0.1.0"))
        assertTrue(percentDecode(url.substringAfter("title=").substringBefore("&body=")).isNotBlank())
    }

    @Test
    fun percentEncodingRoundTrips() {
        for (s in listOf("", "abc", "a b", "line\nbreak", "x=1&y=2?z#3", "100% sure", "café 中文", "~-._ok", "\u0000\t")) {
            val enc = percentEncode(s)
            assertTrue("'$enc' has an unescaped character", enc.all { it.isLetterOrDigit() && it.code < 128 || it in "-._~%" })
            assertEquals(s, percentDecode(enc))
        }
        assertEquals("%0A", percentEncode("\n"))
        assertEquals("%20", percentEncode(" "))
        assertEquals("%26", percentEncode("&"))
    }

    @Test
    fun shareCopyLineIsExact() {
        val s = ResValues.english()
        assertEquals("Gnomon sends nothing; the app you choose sends this.", s.text(R.string.report_share_line))
        val browser = s.text(R.string.report_github_line)
        assertTrue(browser, browser.contains("shorter copy of this report"))
        assertTrue(browser, browser.contains("Nothing is submitted until you press"))
    }

    /** The inverse of [percentEncode], for the round trip. */
    private fun percentDecode(s: String): String {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            if (s[i] == '%') {
                out.write(s.substring(i + 1, i + 3).toInt(16))
                i += 3
            } else {
                out.write(s[i].code)
                i++
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
