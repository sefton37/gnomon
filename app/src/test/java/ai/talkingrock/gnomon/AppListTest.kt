package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Test

class AppListTest {
    private val own = "ai.talkingrock.gnomon"
    private val apps = listOf(
        AppEntry("banana", "p.banana", "p.banana.Main"),
        AppEntry("Cherry", "p.cherry", "p.cherry.Main"),
        AppEntry("Apple", "p.apple", "p.apple.Main"),
        AppEntry("Gnomon", own, "$own.MainActivity"),
        AppEntry("Orange Banana Split", "p.split", "p.split.Main"),
    )

    @Test
    fun sortedCaseInsensitive() {
        val labels = drawerApps(apps, own, "").map { it.label }
        assertEquals(listOf("Apple", "banana", "Cherry", "Orange Banana Split"), labels)
    }

    @Test
    fun searchMatchesLabelSubstring() {
        assertEquals(listOf("banana", "Orange Banana Split"), drawerApps(apps, own, "NAN").map { it.label })
        assertEquals(emptyList<String>(), drawerApps(apps, own, "zzz").map { it.label })
    }

    @Test
    fun excludesOwnPackage() {
        assertEquals(false, drawerApps(apps, own, "").any { it.packageName == own })
        assertEquals(emptyList<String>(), drawerApps(apps, own, "gnomon").map { it.label })
    }
}
