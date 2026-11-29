package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    @Test
    fun paletteMatchesTokens() {
        val expected = mapOf(
            "bg" to "#140a12", "panel" to "#1f1019", "over" to "#2e1a26", "rule" to "#4a2c40",
            "fg" to "#f6e6cc", "dim" to "#a8949f", "sun" to "#ffc35c", "ember" to "#f06a2c",
            "lav" to "#aaa6dc", "sage" to "#93b07a", "coral" to "#e2503a",
        )
        assertEquals(expected.keys, Theme.TOKENS.keys)
        for ((name, hex) in expected) {
            val argb = 0xFF000000.toInt() or hex.substring(1).toInt(16)
            assertEquals(name, argb, Theme.TOKENS.getValue(name))
        }
        assertTrue(Theme.TOKENS.values.all { (it ushr 24) == 0xFF })
        assertEquals(Theme.TOKENS.getValue("bg"), Theme.BG)
        assertEquals(Theme.TOKENS.getValue("sun"), Theme.SUN)
    }
}
