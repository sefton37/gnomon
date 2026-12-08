package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagEventTest {
    @Test
    fun everyEventCodeIsUniqueAndLabelled() {
        val all = Ev.values().toList()
        assertTrue("the event list is not empty", all.size >= 11)
        assertEquals("codes are unique", all.size, all.map { it.code }.toSet().size)
        assertTrue("codes are small positive numbers", all.all { it.code in 1..99 })
        assertEquals("labels are unique", all.size, all.map { it.label }.toSet().size)
        assertTrue("every label is a plain sentence", all.all { it.label.isNotBlank() && it.label.length <= 60 })
        // The stable code maps back to the same event, and an unknown code maps to nothing.
        for (ev in all) assertEquals(ev, Ev.fromCode(ev.code))
        assertNull(Ev.fromCode(0))
        assertNull(Ev.fromCode(9999))
    }

    @Test
    fun lineFormatIsNumbersOnly() {
        val numeric = Regex("^[0-9]+,[0-9]+,-?[0-9]+,-?[0-9]+$")
        for (ev in Ev.values()) {
            for ((a, b) in listOf(0L to 0L, 1L to 2L, -7L to 99L, Long.MAX_VALUE to Long.MIN_VALUE, Long.MIN_VALUE to Long.MAX_VALUE)) {
                val line = Event(1_700_000_000L, ev, a, b).line()
                assertTrue("not numbers only: $line", numeric.matches(line))
                assertTrue("line over 64 bytes: $line", line.toByteArray(Charsets.UTF_8).size <= 64)
                val back = Event.parse(line)
                assertNotNull(back)
                assertEquals(Event(1_700_000_000L, ev, a, b), back)
            }
        }
        // Anything that is not four numbers with a known code is not an event.
        for (bad in listOf("", "x", "1,2,3", "1,2,3,4,5", "a,b,c,d", "1700000000,1,0,0 ", "1700000000,9999,0,0", "1700000000,1,0,zz")) {
            assertNull("parsed: '$bad'", Event.parse(bad))
        }
    }
}
