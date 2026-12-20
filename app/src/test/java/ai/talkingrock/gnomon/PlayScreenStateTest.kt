package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.play.PlayAction
import ai.talkingrock.gnomon.play.PlayScreenState
import ai.talkingrock.gnomon.play.PlayTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Spec K1 (S31), DoD-12: THE PLAY screen's state, without a screen. The Compose file only draws what [PlayScreenState] says, so
 * the tabs, the footer, the staging banner and the entry are all checked here. Text comes from the real English resource file.
 */
class PlayScreenStateTest {
    private val strings = ResValues.english()

    private fun srcRoot(): File = listOf("src/main/java/ai/talkingrock/gnomon", "app/src/main/java/ai/talkingrock/gnomon").map(::File).first { it.isDirectory }

    @Test
    fun tabsAreStoryActsPeopleNow() {
        val tabs = PlayScreenState.from(0).tabs
        assertEquals(listOf(PlayTab.STORY, PlayTab.ACTS, PlayTab.PEOPLE, PlayTab.NOW), tabs)
        assertEquals(listOf("STORY", "ACTS", "PEOPLE", "NOW"), tabs.map { strings.text(it.label).uppercase() })
        assertEquals("STORY is where the screen opens", PlayTab.STORY, PlayScreenState.from(0).startTab)
    }

    @Test
    fun footerHasExportAndForgetOnly() {
        val footer = PlayScreenState.from(0).footer
        assertEquals(listOf(PlayAction.EXPORT, PlayAction.FORGET), footer)
        assertEquals(listOf("EXPORT", "FORGET"), footer.map { strings.text(it.label).uppercase() })
        // WORKSHOP is K3. It is neither an action nor a word on this screen.
        assertEquals(2, PlayAction.values().size)
        val play = ResValues.defaultFile().strings.filterKeys { it.startsWith("play_") }
        assertTrue(play.isNotEmpty())
        assertTrue(play.values.none { it.contains("workshop", ignoreCase = true) })
    }

    @Test
    fun stagingBannerShowsProposalCount() {
        assertNull("no suggestions, no banner", PlayScreenState.from(0).banner)
        val three = PlayScreenState.from(3)
        assertNotNull(three.banner)
        assertEquals(3, three.banner!!.count)
        val text = three.bannerText(strings)!!
        assertTrue(text, text.contains("3"))
        val one = PlayScreenState.from(1).bannerText(strings)!!
        assertTrue(one, one.contains("1"))
        assertFalse("one is not worded as many", one == PlayScreenState.from(2).bannerText(strings)!!.replace("2", "1"))
        assertNull(PlayScreenState.from(0).bannerText(strings))
    }

    @Test
    fun entryIsInsideSecureScreen() {
        assertEquals("play", SensitiveScreens.PLAY)
        assertTrue(SensitiveScreens.PLAY in SensitiveScreens.ids)
        assertEquals(SensitiveScreens.PLAY, PlayScreenState.SENSITIVE_ID)
        // The activity opens it behind SecureScreen and the memory unlock, and no longer opens What Gnomon knows by itself.
        val activity = File(srcRoot(), "MainActivity.kt").readText()
        assertTrue(activity.contains("SecureScreen(SensitiveScreens.PLAY)"))
        assertFalse("the old entry is replaced", activity.contains("SecureScreen(SensitiveScreens.KNOWS)"))
        assertTrue("the screen opens through the memory unlock like the chat's", Regex("requestMemory\\s*\\{[^}]*playOpen\\s*=\\s*true").containsMatchIn(activity))
        // The entry's label is a resource and says THE PLAY.
        assertEquals("THE PLAY", strings.text(R.string.button_play).uppercase())
        assertTrue(File(srcRoot(), "ui/PlayScreen.kt").isFile)
    }

    @Test
    fun playScreenFileIsUnderTheI18nScan() {
        // make i18n-check scans the whole file for any string literal only for the files it lists; THE PLAY must be one of them.
        val tool = listOf("../tools/i18n_check.py", "tools/i18n_check.py").map(::File).first { it.isFile }.readText()
        assertTrue(tool.contains("\"PlayScreen.kt\""))
    }
}
