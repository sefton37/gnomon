package ai.talkingrock.gnomon

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Contrast and colour-blind distinguishability for every era. Any colour that carries text or a state must reach 4.5:1
 * on the grounds it sits on, and the state pairs must stay apart under protan, deutan and tritan simulation, so no
 * state depends on hue alone. The measured numbers are printed to stdout.
 */
class EraContrastTest {
    private fun lin(v: Int): Double {
        val s = v / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    private fun rgb(c: Int) = doubleArrayOf(lin((c shr 16) and 0xFF), lin((c shr 8) and 0xFF), lin(c and 0xFF))

    private fun lum(c: Int): Double = rgb(c).let { 0.2126 * it[0] + 0.7152 * it[1] + 0.0722 * it[2] }

    private fun contrast(a: Int, b: Int): Double {
        val x = lum(a)
        val y = lum(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    // Machado 2009, full severity, applied to linear RGB.
    private val protan = arrayOf(doubleArrayOf(0.152286, 1.052583, -0.204868), doubleArrayOf(0.114503, 0.786281, 0.099216), doubleArrayOf(-0.003882, -0.048116, 1.051998))
    private val deutan = arrayOf(doubleArrayOf(0.367322, 0.860646, -0.227968), doubleArrayOf(0.280085, 0.672501, 0.047413), doubleArrayOf(-0.011820, 0.042940, 0.968881))
    private val tritan = arrayOf(doubleArrayOf(1.255528, -0.076749, -0.178779), doubleArrayOf(-0.078411, 0.930809, 0.147602), doubleArrayOf(0.004733, 0.691367, 0.303900))

    private fun lab(l: DoubleArray): DoubleArray {
        val x = 0.4124 * l[0] + 0.3576 * l[1] + 0.1805 * l[2]
        val y = 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]
        val z = 0.0193 * l[0] + 0.1192 * l[1] + 0.9505 * l[2]
        fun f(t: Double) = if (t > 0.008856) t.pow(1.0 / 3) else 7.787 * t + 16.0 / 116
        val fx = f(x / 0.95047)
        val fy = f(y)
        val fz = f(z / 1.08883)
        return doubleArrayOf(116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
    }

    private fun simulate(c: Int, m: Array<DoubleArray>?): DoubleArray {
        val l = rgb(c)
        if (m == null) return l
        return DoubleArray(3) { i -> (m[i][0] * l[0] + m[i][1] * l[1] + m[i][2] * l[2]).coerceIn(0.0, 1.0) }
    }

    /** The smallest CIE76 distance between two colours as seen normally and under each colour-blindness. */
    private fun distinct(a: Int, b: Int): Double = listOf<Array<DoubleArray>?>(null, protan, deutan, tritan).minOf { m ->
        val p = lab(simulate(a, m))
        val q = lab(simulate(b, m))
        sqrt((0 until 3).sumOf { (p[it] - q[it]).pow(2) })
    }

    @Test
    fun textAndStateColoursReachFourPointFive() {
        for (era in Eras.all) {
            val t = era.tokens
            fun c(n: String) = t.getValue(n)
            val measured = StringBuilder(era.id)
            // Every colour that draws text or a state, on both grounds it sits on.
            for (name in listOf("fg", "dim", "sun", "ember", "sage", "coral")) for (ground in listOf("bg", "panel")) {
                val r = contrast(c(name), c(ground))
                measured.append(" $name/$ground=%.1f".format(r))
                assertTrue("${era.id} $name on $ground $r", r >= 4.5)
            }
            for (accent in listOf("sun", "ember")) {
                val r = contrast(c("bg"), c(accent))
                assertTrue("${era.id} bg ink on $accent $r", r >= 4.5)
            }
            assertTrue("${era.id} fg on over", contrast(c("fg"), c("over")) >= 4.5)
            println("ERA_CONTRAST $measured")
        }
    }

    @Test
    fun stateColoursDoNotRelyOnHueAlone() {
        for (era in Eras.all) {
            val t = era.tokens
            fun c(n: String) = t.getValue(n)
            val sageCoral = distinct(c("sage"), c("coral"))
            var line = "${era.id} sage/coral dE=%.1f".format(sageCoral)
            assertTrue("${era.id} sage vs coral dE $sageCoral", sageCoral >= 20.0)
            // A one-bit era has one hue, so its ember and coral are the same step by design; every other era keeps them apart.
            if (era.palette.size > 2) {
                val emberCoral = distinct(c("ember"), c("coral"))
                line += " ember/coral dE=%.1f".format(emberCoral)
                assertTrue("${era.id} ember vs coral dE $emberCoral", emberCoral >= 8.0)
                assertTrue("${era.id} ember differs from coral", c("ember") != c("coral"))
            }
            println("ERA_DISTINCT $line")
        }
    }
}
