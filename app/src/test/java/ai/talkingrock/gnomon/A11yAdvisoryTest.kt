package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yAdvisoryTest {
    @Test
    fun listsEnabledNonSystemServicesByPackageOnly() {
        val enabled = listOf(
            A11yAdvisory.Service("com.example.reader", system = false),
            A11yAdvisory.Service("com.android.talkback", system = true),
            A11yAdvisory.Service("org.example.clicker", system = false),
        )
        assertEquals(listOf("com.example.reader", "org.example.clicker"), A11yAdvisory.nonSystem(enabled))
    }

    @Test
    fun noServicesGivesAnEmptyList() {
        assertTrue(A11yAdvisory.nonSystem(emptyList()).isEmpty())
    }

    @Test
    fun theSameServiceTwiceIsListedOnce() {
        val s = A11yAdvisory.Service("com.example.reader", system = false)
        assertEquals(listOf("com.example.reader"), A11yAdvisory.nonSystem(listOf(s, s)))
    }

    @Test
    fun theLineCarriesNoLabelsOrNames() {
        val line = A11yAdvisory.line(listOf(A11yAdvisory.Service("com.example.reader", system = false)))
        assertEquals("com.example.reader", line)
    }
}
