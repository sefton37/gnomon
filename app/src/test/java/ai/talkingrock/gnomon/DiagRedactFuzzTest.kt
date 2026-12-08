package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.ComparisonFailure
import org.junit.Test
import java.util.Random

/**
 * Planted-content fuzz for the trace redactor. Every generated throwable carries unique markers in the channels where user
 * text could enter: the message, the localized message, an overridden toString, cause and suppressed messages (nested up to
 * 8 deep), and the class, method and file fields of stack frames (hostile strings with spaces, punctuation and newlines,
 * and identifier-shaped text in unknown packages). The redactor must emit none of them. A control runs the same inputs
 * through the naive redactor (the platform's own stack trace text), which must leak, so the detector is shown able to see.
 *
 * Known residual, stated rather than hidden: an identifier-shaped marker placed in the class, method or file of a frame
 * whose class is inside an allowed package prefix would pass. Those names are compiled code in this app, never input text,
 * so the generator does not plant there.
 */
class DiagRedactFuzzTest {
    private class FuzzPlanted(message: String, private val toStringText: String, private val localized: String, cause: Throwable?) :
        RuntimeException(message, cause) {
        override fun toString(): String = toStringText
        override fun getLocalizedMessage(): String = localized
    }

    private class Case(val throwable: Throwable, val markers: List<String>)

    private val allowedClasses = listOf(
        "ai.talkingrock.gnomon.HomeScreen", "android.os.Handler", "java.lang.Thread", "kotlin.collections.CollectionsKt",
        "androidx.compose.runtime.Recomposer", "com.android.internal.os.ZygoteInit",
    )
    // Characters that no identifier holds. Dollar, angle brackets and the dot are left out on purpose: they are legal inside
    // class and method names, so a marker wrapped in them stays identifier-shaped (the stated residual).
    private val hostile = listOf(" ", "\n", "\t", ";", ")", "(", "\"", "'", "\\", "%", "\u0000", "‮", ":", ",", "/")

    private fun marker(rnd: Random, caseNo: Int, n: Int) = "FZMARK" + caseNo + "Q" + n + "Z" + Integer.toHexString(rnd.nextInt(0xFFFFFF))

    private fun hostileAround(rnd: Random, m: String): String {
        val pre = hostile[rnd.nextInt(hostile.size)]
        val post = hostile[rnd.nextInt(hostile.size)]
        return pre + m + post
    }

    /** One planted throwable, and the markers it carries. */
    private fun generate(rnd: Random, caseNo: Int): Case {
        val markers = mutableListOf<String>()
        fun plant(): String = marker(rnd, caseNo, markers.size).also { markers += it }
        val depth = 1 + rnd.nextInt(8)
        var cause: Throwable? = null
        for (level in 0 until depth) {
            val msg = plant()
            val t: Throwable = when (rnd.nextInt(3)) {
                0 -> FuzzPlanted("m " + msg, "ts " + plant(), "lm " + plant(), cause)
                1 -> ComparisonFailure(plant(), "e", "a").also { if (cause != null) it.initCause(cause) }
                else -> RuntimeException("msg " + msg, cause)
            }
            t.addSuppressed(IllegalStateException("suppressed " + plant()))
            t.stackTrace = frames(rnd, markers, caseNo)
            cause = t
        }
        return Case(cause!!, markers)
    }

    /** Frames mixing allowed code, unknown packages that hold a marker in every field, and hostile fields. */
    private fun frames(rnd: Random, markers: MutableList<String>, caseNo: Int): Array<StackTraceElement> {
        val count = 1 + rnd.nextInt(8)
        return Array(count) {
            when (rnd.nextInt(4)) {
                0 -> StackTraceElement(allowedClasses[rnd.nextInt(allowedClasses.size)], "run", "Thing.kt", rnd.nextInt(500))
                1 -> {
                    // An unknown package holding identifier-shaped markers in the class, method and file.
                    val c = marker(rnd, caseNo, markers.size).also { markers += it }
                    val m = marker(rnd, caseNo, markers.size).also { markers += it }
                    val f = marker(rnd, caseNo, markers.size).also { markers += it }
                    StackTraceElement("com.vendor.$c", m, "$f.kt", rnd.nextInt(500))
                }
                2 -> {
                    // An allowed prefix with a hostile string around the marker in one field.
                    val m = marker(rnd, caseNo, markers.size).also { markers += it }
                    when (rnd.nextInt(3)) {
                        0 -> StackTraceElement(allowedClasses[0], hostileAround(rnd, m), "Thing.kt", 1)
                        1 -> StackTraceElement(allowedClasses[1], "run", hostileAround(rnd, m) + ".kt", 1)
                        else -> StackTraceElement(allowedClasses[2] + hostileAround(rnd, m), "run", "Thing.java", 1)
                    }
                }
                else -> {
                    val m = marker(rnd, caseNo, markers.size).also { markers += it }
                    StackTraceElement("org.example.$m", "go", null, -2)
                }
            }
        }
    }

    private class Tally(var cases: Int = 0, var planted: Int = 0, var leaks: Int = 0, var naiveLeaks: Int = 0, var withKeptFrames: Int = 0)

    private fun run(seed: Long, n: Int): Tally {
        val rnd = Random(seed)
        val tally = Tally()
        for (i in 0 until n) {
            val c = generate(rnd, i)
            tally.cases++
            tally.planted += c.markers.size
            val out = redactTrace(c.throwable)
            if (c.markers.any { out.contains(it, ignoreCase = true) }) tally.leaks++
            // The control: the platform's own text of the same throwable. Markers show up in it wherever text can enter.
            val naive = c.throwable.stackTraceToString()
            if (c.markers.any { naive.contains(it) }) tally.naiveLeaks++
            // Shape hit: the redactor still produced something useful (a header and at least one kept or removed frame).
            if (out.isNotBlank() && out.contains("    at ")) tally.withKeptFrames++
        }
        return tally
    }

    @Test
    fun plantedContentNeverReachesTheTrace() {
        val t = run(20260808L, 3000)
        assertTrue("cases ${t.cases}", t.cases >= 2000)
        assertTrue("planted ${t.planted}", t.planted >= 2000)
        assertEquals("the redactor leaked a planted marker", 0, t.leaks)
        assertTrue("shape hits ${t.withKeptFrames}", t.withKeptFrames > 0)
        println("FUZZ_REDACT cases=${t.cases} planted=${t.planted} leaks=${t.leaks}")
    }

    @Test
    fun naiveRedactorLeaksSoTheFuzzCanSeeIt() {
        val t = run(20260808L, 3000)
        assertTrue("the naive redactor leaked only ${t.naiveLeaks}", t.naiveLeaks >= 1000)
        println("FUZZ_CONTROL naive_leaks=${t.naiveLeaks}")
    }
}
