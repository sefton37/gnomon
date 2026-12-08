package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.ComparisonFailure
import org.junit.Test

/** The redactor reads only class names and stack frames; every message in the chain is out of reach by construction. */
class DiagRedactTest {
    /** An exception whose every free-text channel carries [marker]. */
    private class Planted(val marker: String, cause: Throwable? = null) : RuntimeException("message $marker", cause) {
        override fun toString(): String = "toString $marker"
        override fun getLocalizedMessage(): String = "localized $marker"
    }

    private fun frame(cls: String, method: String = "run", file: String? = "Thing.kt", line: Int = 10) =
        StackTraceElement(cls, method, file, line)

    @Test
    fun dropsEveryMessage() {
        val suppressed = IllegalStateException("suppressed SUPPRESSEDMARK")
        val inner = Planted("INNERMARK")
        val outer = Planted("OUTERMARK", cause = IllegalArgumentException("cause CAUSEMARK", inner))
        outer.addSuppressed(suppressed)
        val out = redactTrace(outer)
        for (m in listOf("OUTERMARK", "INNERMARK", "CAUSEMARK", "SUPPRESSEDMARK", "message", "localized", "toString")) {
            assertFalse("leaked '$m' in:\n$out", out.contains(m))
        }
        // The class names are all there is of the exception itself.
        assertTrue(out.contains("DiagRedactTest\$Planted"))
        assertTrue(out.contains("java.lang.IllegalArgumentException"))
        assertTrue(out.lines().first().isNotBlank())
    }

    @Test
    fun keepsAllowedFramesAndClassNames() {
        val t = try {
            throw IllegalStateException("kept out")
        } catch (e: IllegalStateException) {
            e
        }
        val out = redactTrace(t)
        assertTrue(out, out.startsWith("java.lang.IllegalStateException\n"))
        assertTrue(out, out.contains("    at ai.talkingrock.gnomon.DiagRedactTest.keepsAllowedFramesAndClassNames(DiagRedactTest.kt:"))
        assertFalse(out, out.contains("kept out"))
        t.stackTrace = arrayOf(
            frame("android.os.Handler", "dispatchMessage", "Handler.java", 106),
            frame("java.lang.Thread", "run", "Thread.java", 1012),
            frame("kotlinx.coroutines.DispatchedTask", "run", "DispatchedTask.kt", 100),
            frame("com.android.internal.os.ZygoteInit", "main", "ZygoteInit.java", 1000),
            frame("android.os.Looper", "loop", null, -2),
            frame("androidx.compose.ui.platform.AndroidComposeView", "<init>", "AndroidComposeView.android.kt", 12),
        )
        val kept = redactTrace(t)
        assertTrue(kept, kept.contains("at android.os.Handler.dispatchMessage(Handler.java:106)"))
        assertTrue(kept, kept.contains("at java.lang.Thread.run(Thread.java:1012)"))
        assertTrue(kept, kept.contains("at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:1000)"))
        assertTrue(kept, kept.contains("at android.os.Looper.loop(Native Method)") || kept.contains("at android.os.Looper.loop(Unknown Source)"))
        assertTrue(kept, kept.contains("AndroidComposeView.<init>"))
        assertFalse(kept, kept.contains("[frame removed]"))
    }

    @Test
    fun removesFramesFromUnknownPackages() {
        val t = RuntimeException()
        t.stackTrace = arrayOf(
            frame("com.vendor.SecretNotificationReader", "readTitle", "Reader.kt", 3),
            frame("ai.talkingrock.gnomon.HomeScreen", "draw", "HomeScreen.kt", 5),
            frame("org.junit.runners.Foo", "run", "Foo.java", 1),
            frame("net.zetetic.database.sqlcipher.SQLiteConnection", "nativeExecute", "SQLiteConnection.java", 1),
        )
        val out = redactTrace(t)
        for (m in listOf("vendor", "SecretNotificationReader", "readTitle", "junit", "zetetic", "sqlcipher", "nativeExecute")) {
            assertFalse("leaked '$m' in:\n$out", out.contains(m))
        }
        assertEquals(3, Regex("\\[frame removed]").findAll(out).count())
        assertTrue(out.contains("ai.talkingrock.gnomon.HomeScreen.draw(HomeScreen.kt:5)"))
        // An exception class outside the known packages prints as removed.
        val foreign = redactTrace(ComparisonFailure("planted words", "e", "a"))
        assertTrue(foreign, foreign.startsWith("[class removed]"))
        assertFalse(foreign, foreign.contains("planted"))
        assertFalse(foreign, foreign.contains("junit"))
    }

    @Test
    fun removesHostileFrameFields() {
        val t = RuntimeException()
        t.stackTrace = arrayOf(
            frame("ai.talkingrock.gnomon.Ok", "bad method HOSTILE1", "Ok.kt", 1),
            frame("ai.talkingrock.gnomon.Ok", "run", "bad file HOSTILE2.kt", 1),
            frame("ai.talkingrock.gnomon.Ok", "run\nINJECTED HOSTILE3", "Ok.kt", 1),
            frame("ai.talkingrock.gnomon.Ok HOSTILE4", "run", "Ok.kt", 1),
            frame("ai.talkingrock.gnomon.Ok", "run", "Ok.kt)\n    at HOSTILE5", 1),
            frame("ai.talkingrock.gnomon.Ok", "run;drop", "Ok.kt", 1),
            frame("java.lang.Thread", "run", "\u0000\u0001HOSTILE6.java", 1),
            frame("java.lang.Thread", "ru‮n", "Thread.java", 1),
        )
        val out = redactTrace(t)
        assertFalse(out, out.contains("HOSTILE"))
        assertFalse(out, out.contains("INJECTED"))
        assertEquals(8, Regex("\\[frame removed]").findAll(out).count())
        // Only the header and the removed markers remain: no frame was reshaped into something partly kept.
        assertTrue(out.lines().filter { it.isNotBlank() }.drop(1).all { it.trim() == "at [frame removed]" || it.trim() == "[frame removed]" })
    }

    @Test
    fun dropsSqlAndModelExceptionText() {
        // The encrypted store and the model runtime raise exceptions whose text can hold a SQL statement with a stored chat
        // sentence or a prompt fragment. None of it may reach the trace, and a class outside the known packages is removed.
        val sql = "near \"INSERT INTO messages VALUES ('CHATSENTENCE1 my sister lives in Duluth')\": syntax error"
        val prompt = "llama_decode failed for prompt: PROMPTFRAGMENT2 user said hello"
        val fromStore = android.database.sqlite.SQLiteException(sql)
        fromStore.stackTrace = arrayOf(
            frame("net.zetetic.database.sqlcipher.SQLiteConnection", "nativeExecute", "SQLiteConnection.java", 1),
            frame("ai.talkingrock.gnomon.memory.MemoryStore", "addFact", "MemoryStore.kt", 80),
        )
        val fromModel = ComparisonFailure(prompt, "a", "b")
        fromModel.stackTrace = arrayOf(
            frame("com.llama.jni.NativeBridge", "decode", "NativeBridge.java", 9),
            frame("ai.talkingrock.gnomon.llm.LlamaCpp", "generate", "LlamaCpp.kt", 55),
        )
        fromStore.initCause(fromModel)
        val out = redactTrace(fromStore)
        for (m in listOf("CHATSENTENCE1", "PROMPTFRAGMENT2", "INSERT", "Duluth", "llama_decode", "sister", "zetetic", "NativeBridge")) {
            assertFalse("leaked '$m' in:\n$out", out.contains(m))
        }
        assertTrue(out, out.contains("[class removed]"))
        assertTrue(out, out.contains("[frame removed]"))
        assertTrue(out, out.contains("android.database.sqlite.SQLiteException"))
    }

    @Test
    fun walksCauseChainToDepthLimit() {
        var t: Throwable = IllegalStateException("level0")
        for (i in 1..12) t = RuntimeException("level$i", t)
        val out = redactTrace(t)
        val headers = out.lines().count { it.isNotBlank() && !it.startsWith("    at ") }
        assertEquals(5, headers)
        assertEquals(4, out.lines().count { it.startsWith("Caused by: ") })
        // A cause cycle stops too.
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertTrue(redactTrace(a).lines().count { it.isNotBlank() && !it.startsWith("    at ") } <= 5)
    }

    @Test
    fun ignoresSuppressedAndOverriddenToString() {
        val t = Planted("PLANTED9")
        for (i in 0 until 5) t.addSuppressed(Planted("SUPP$i"))
        val out = redactTrace(t)
        assertFalse(out, out.contains("PLANTED9"))
        assertFalse(out, out.contains("SUPP"))
        assertFalse(out, out.contains("Suppressed:"))
        // The redactor does not call the overridable text methods at all.
        var calls = 0
        val counting = object : RuntimeException("x") {
            override fun toString(): String { calls++; return "t" }
            override fun getLocalizedMessage(): String { calls++; return "l" }
            override val message: String get() { calls++; return "m" }
        }
        redactTrace(counting)
        assertEquals(0, calls)
    }

    @Test
    fun capsFramesAndBytes() {
        val t = RuntimeException()
        t.stackTrace = Array(5000) { frame("ai.talkingrock.gnomon.Deep$it", "method$it", "Deep.kt", it) }
        val out = redactTrace(t)
        assertTrue("frames ${out.lines().count { it.startsWith("    at ") }}", out.lines().count { it.startsWith("    at ") } <= 40)
        assertTrue("bytes ${out.toByteArray().size}", out.toByteArray(Charsets.UTF_8).size <= 6 * 1024)
        // Long names still stay under the byte cap.
        val long = "ai.talkingrock.gnomon." + "A".repeat(900)
        val wide = RuntimeException()
        wide.stackTrace = Array(60) { frame(long + it, "m".repeat(200), "F.kt", 1) }
        assertTrue(redactTrace(wide).toByteArray(Charsets.UTF_8).size <= 6 * 1024)
    }
}
