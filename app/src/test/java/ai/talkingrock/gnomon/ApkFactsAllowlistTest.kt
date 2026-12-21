package ai.talkingrock.gnomon

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec K4-2. tools/apk_facts.py carries a strict permission allowlist (READ_CONTACTS, READ_CALENDAR, PACKAGE_USAGE_STATS and
 * nothing else). Contract under test:
 *
 *     python3 tools/apk_facts.py allowlist <manifest.xml>
 *
 * reads the uses-permission names of a plain-XML manifest, prints `ALLOWLIST=ok` and exits 0 when every one is allowed, and
 * prints `ALLOWLIST=rejected <names>` (the offending short names) and exits 1 otherwise. The release flow (`make apk-facts`)
 * applies the same check to the built APK's permission list.
 */
class ApkFactsAllowlistTest {
    private val root: File = listOf(File(".."), File(".")).first { File(it, "tools/apk_facts.py").isFile }.canonicalFile

    private fun fixture(name: String): File =
        listOf("src/test/resources/apk/$name", "app/src/test/resources/apk/$name").map(::File).first { it.isFile }.canonicalFile

    private class Result(val code: Int, val out: String)

    private fun allowlist(manifest: String): Result {
        val pb = ProcessBuilder("python3", "tools/apk_facts.py", "allowlist", fixture(manifest).path)
            .directory(root).redirectErrorStream(true)
        // apk_facts.py reads these at import time today; give it harmless values so only the allowlist path is under test.
        pb.environment()["BUILD_TOOLS"] = "/nonexistent"
        pb.environment()["RELEASE_APK"] = "/nonexistent.apk"
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue("apk_facts.py allowlist timed out", p.waitFor(60, TimeUnit.SECONDS))
        return Result(p.exitValue(), out)
    }

    @Test
    fun rejectsInternet() {
        val r = allowlist("manifest-internet.xml")
        assertEquals(r.out, 1, r.code)
        assertTrue(r.out, r.out.lines().any { it.startsWith("ALLOWLIST=rejected") && it.contains("INTERNET") })
        // The permission that is allowed beside it is not what gets reported.
        assertTrue(r.out, r.out.lines().none { it.startsWith("ALLOWLIST=rejected") && it.contains("PACKAGE_USAGE_STATS") })
        // Other permissions outside the list fail the same way.
        val q = allowlist("manifest-query-all.xml")
        assertEquals(q.out, 1, q.code)
        assertTrue(q.out, q.out.contains("QUERY_ALL_PACKAGES"))
        val a = allowlist("manifest-accessibility.xml")
        assertEquals(a.out, 1, a.code)
        assertTrue(a.out, a.out.contains("BIND_ACCESSIBILITY_SERVICE"))
    }

    @Test
    fun allowsUsageStats() {
        for (name in listOf("manifest-usage.xml", "manifest-allowed-all.xml", "manifest-none.xml")) {
            val r = allowlist(name)
            assertEquals("$name: ${r.out}", 0, r.code)
            assertTrue("$name: ${r.out}", r.out.lines().any { it == "ALLOWLIST=ok" })
            assertTrue("$name: ${r.out}", r.out.lines().none { it.startsWith("ALLOWLIST=rejected") })
        }
    }
}
