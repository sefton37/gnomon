package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EraTruthTest {
    @Test
    fun eraCarriesNoCopyBeyondItsNames() {
        // The only text an era may hold is its id, label, years and depth line.
        val stringMembers = Era::class.java.methods.filter { it.returnType == String::class.java }.map { it.name }.toSet()
        assertEquals(setOf("getId", "getLabel", "getYears", "getDepth"), stringMembers)
        val chromeStrings = Chrome::class.java.declaredFields.filter { it.type == String::class.java }
        assertTrue(chromeStrings.map { it.name }.toString(), chromeStrings.isEmpty())
        val banned = listOf("handled", "nothing", "none", "all clear", "waiting", "needs you")
        val labels = Eras.all.flatMap { listOf(it.id, it.label, it.years, it.depth) }
        for (text in labels) for (b in banned) assertFalse("$text / $b", text.lowercase().contains(b))
        assertEquals(
            listOf("1-bit, 2 colours", "4-bit, 16 colours", "8-bit, 32 colours", "16-bit, 20 colours"),
            Eras.all.map { it.depth },
        )
        assertEquals(listOf("1970s", "1980s", "1980s", "1990s"), Eras.all.map { it.years })
        // The wording of the home screen does not depend on the era: the copy objects take no era at all.
        val copyParams = Copy::class.java.methods.filter { it.declaringClass == Copy::class.java }.flatMap { it.parameterTypes.toList() }
        assertTrue(copyParams.none { Era::class.java.isAssignableFrom(it) })
    }
}
