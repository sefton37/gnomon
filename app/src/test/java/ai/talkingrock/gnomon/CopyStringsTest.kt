package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** A [Strings] that remembers which kind of lookup each id went through. */
private class RecordingStrings(private val inner: Strings) : Strings {
    val plain = mutableListOf<String>()
    val plural = mutableListOf<String>()

    override fun text(id: Int, vararg args: Any): String {
        plain += ResValues.stringName(id)
        return inner.text(id, *args)
    }

    override fun count(id: Int, quantity: Int, vararg args: Any): String {
        plural += ResValues.pluralName(id)
        return inner.count(id, quantity, *args)
    }
}

class CopyStringsTest {
    @Test
    fun countsComeFromPluralResources() {
        val rec = RecordingStrings(ResValues.english())
        val one = gnomonLine(rec, 19, 0, 1, 0, true, true, Locale.US)
        assertEquals("Good evening. 1 thing needs you.", one)
        val many = gnomonLine(rec, 19, 0, 2, 14, true, true, Locale.US)
        assertEquals("Good evening. 2 things need you; 14 held back.", many)
        assertTrue(rec.plural.toString(), "line_needs_you" in rec.plural && "line_needs_you_held" in rec.plural)
        // No English number word is built in code any more: digits only.
        for (word in listOf("one", "two", "fourteen", "twenty")) {
            assertFalse(many, many.lowercase().replace("needs you", "").contains(word))
        }
        val body = Copy.heldBackBody(rec, true, 7)
        assertEquals("7 more held back from this list. They stay in your notification shade.", body)
        assertTrue(rec.plural.toString(), "held_back_body" in rec.plural)
        assertEquals("1 more held back from this list. They stay in your notification shade.", Copy.heldBackBody(rec, true, 1))
        // Titles that carry a count are plurals too.
        assertEquals("Needs you 5", Copy.needsYouTitle(rec, true, 5))
        assertEquals("Held back 3", Copy.heldBackTitle(rec, true, 3))
        assertEquals("Setup 2", Copy.setupTitle(rec, 2))
        assertTrue(rec.plural.toString(), listOf("needs_you_title", "held_back_title", "setup_title").all { it in rec.plural })
        // Every plural id the code asks for exists in the resource file.
        val en = ResValues.defaultFile()
        for (name in rec.plural) assertTrue("plurals $name is not in values/strings.xml", name in en.plurals)
        for (name in rec.plain) assertTrue("string $name is not in values/strings.xml", name in en.strings)
    }
}
