package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerTextTest {
    @Test
    fun eraNamesInResourcesMatchTheRegistry() {
        val s = ResValues.english()
        assertTrue(Eras.all.isNotEmpty())
        for (era in Eras.all) {
            assertEquals("label of ${era.id}", era.label, PickerText.label(s, era))
            assertEquals("years of ${era.id}", era.years, PickerText.years(s, era))
            assertEquals("depth of ${era.id}", era.depth, PickerText.depth(s, era))
        }
        // The era picker's own text is resource text too.
        assertEquals("Era", PickerText.title(s))
        assertEquals("Close", PickerText.close(s))
    }
}
