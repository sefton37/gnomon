package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.exp
import kotlin.math.ln

/** A small JSON reader for the test resources (the plain JVM has no org.json): objects, arrays, strings, numbers. */
internal object MiniJson {
    fun parse(text: String): Any? = Reader(text).also { it.skip() }.value()

    private class Reader(val s: String) {
        var i = 0

        fun skip() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            skip()
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> {
                    val start = i
                    while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                    check(i > start) { "unexpected '$c' at $start" }
                    s.substring(start, i).toDouble()
                }
            }
        }

        fun obj(): Map<String, Any?> {
            val out = linkedMapOf<String, Any?>()
            i++
            skip()
            if (s[i] == '}') { i++; return out }
            while (true) {
                skip()
                val k = str()
                skip(); i++ // the colon
                out[k] = value()
                skip()
                if (s[i++] == '}') return out
            }
        }

        fun arr(): List<Any?> {
            val out = mutableListOf<Any?>()
            i++
            skip()
            if (s[i] == ']') { i++; return out }
            while (true) {
                out += value()
                skip()
                if (s[i++] == ']') return out
            }
        }

        fun str(): String {
            val sb = StringBuilder()
            i++
            while (s[i] != '"') {
                if (s[i] == '\\') {
                    i++
                    when (s[i]) {
                        'n' -> sb.append('\n')
                        'u' -> { sb.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                        else -> sb.append(s[i])
                    }
                } else {
                    sb.append(s[i])
                }
                i++
            }
            i++
            return sb.toString()
        }
    }
}

class EloTest {
    @Suppress("UNCHECKED_CAST")
    private val golden: Map<String, Any?> by lazy {
        val f = listOf("src/test/resources/rank/elo_golden.json", "app/src/test/resources/rank/elo_golden.json")
            .map(::File).first { it.isFile }
        MiniJson.parse(f.readText(Charsets.UTF_8)) as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun rows(name: String) = golden[name] as List<Map<String, Double>>

    private fun near(want: Double, got: Double, what: String) = assertEquals(what, want, got, 1e-9)

    @Test
    fun matchesLithiumGoldenValues() {
        val consts = golden["constants"] as Map<*, *>
        assertEquals(consts["K0"], Elo.K0)
        assertEquals(consts["K1"], Elo.K1)
        assertEquals(consts["K"], Elo.K_EXPLICIT)
        assertEquals(consts["IMPLICIT_CHANNEL"], Elo.K_IMPLICIT_CHANNEL)
        assertEquals(consts["IMPLICIT_APP"], Elo.K_IMPLICIT_APP)
        val update = rows("update")
        assertTrue("at least thirty update cases, got ${update.size}", update.size >= 30)
        for (c in update) {
            val next = Elo.update(c.getValue("rating"), c.getValue("actual"), c.getValue("k"))
            near(c.getValue("next"), next, "update $c")
            // The one difference from Lithium: it rounds to a whole number, Gnomon keeps the fraction.
            assertEquals("rounding of $c", c.getValue("lithium_rounded").toInt(), Math.floor(next + 0.5).toInt())
        }
        for (c in rows("reading")) near(c.getValue("p"), Elo.lithiumReading(c.getValue("rating")), "reading $c")
    }

    @Test
    fun shrinkageMatchesLithiumFormula() {
        val shrink = rows("shrink")
        assertTrue(shrink.size >= 8)
        for (c in shrink) {
            near(c.getValue("out"), Elo.shrink(c.getValue("raw"), c.getValue("n"), c.getValue("k"), c.getValue("parent")), "shrink $c")
        }
        // No evidence reads the parent; a great deal of evidence reads the raw value.
        near(0.7, Elo.shrink(0.1, 0.0, Elo.K0, 0.7), "n=0")
        assertEquals(0.1, Elo.shrink(0.1, 1e9, Elo.K0, 0.7), 1e-6)
    }

    @Test
    fun fixedReferenceOpponentEqualsLogisticOnline() {
        // One Elo match against the fixed 1200 reference is one online logistic step: theta = ln(10) * (r - 1200) / 400,
        // p = sigmoid(theta), theta += eta * (actual - p) with eta = K * ln(10) / 400.
        val scale = ln(10.0) / 400.0
        for (rating in listOf(900.0, 1100.0, 1200.0, 1333.0)) for (actual in listOf(0.0, 1.0)) for (k in listOf(4.0, 8.0, 32.0)) {
            val theta = scale * (rating - Elo.REFERENCE)
            val p = 1.0 / (1.0 + exp(-theta))
            val thetaNext = theta + (k * scale) * (actual - p)
            val viaLogistic = Elo.REFERENCE + thetaNext / scale
            near(viaLogistic, Elo.update(rating, actual, k), "rating=$rating actual=$actual k=$k")
        }
    }

    @Test
    fun implicitStepsAreSmallerThanExplicit() {
        assertTrue(Elo.K_IMPLICIT_CHANNEL < Elo.K_EXPLICIT)
        assertTrue(Elo.K_IMPLICIT_APP < Elo.K_IMPLICIT_CHANNEL)
        val up = Elo.update(1200.0, 1.0, Elo.K_EXPLICIT) - 1200.0
        val upImplicit = Elo.update(1200.0, 1.0, Elo.K_IMPLICIT_CHANNEL) - 1200.0
        assertTrue(up > upImplicit && upImplicit > 0.0)
    }
}
