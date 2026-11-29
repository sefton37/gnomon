package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EraRegistryTest {
    @Test
    fun registryHoldsFourPixelErasInOrder() {
        assertEquals(listOf("phosphor70", "home4", "console8", "field16"), Eras.all.map { it.id })
        assertEquals(listOf("70s PHOSPHOR", "80s 4-BIT", "80s 8-BIT", "90s 16-BIT"), Eras.all.map { it.label })
        // Fidelity rises with the era: the logical sky width never shrinks.
        val columns = Eras.all.map { it.columns }
        assertEquals(columns.sorted(), columns)
        assertEquals(columns.toSet().size, columns.size)
    }

    @Test
    fun idsAreUniqueAndStable() {
        // These strings are the stored setting: renaming one would silently reset a user's choice.
        val ids = Eras.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(setOf("phosphor70", "home4", "console8", "field16"), ids.toSet())
        assertTrue(ids.all { Regex("[a-z0-9]{1,16}").matches(it) })
    }

    @Test
    fun defaultEraIsField16() {
        assertEquals("field16", Eras.default.id)
        assertSame(Eras.default, Eras.resolve(null))
        assertSame(EraField16, Eras.default)
        assertEquals(90, Eras.default.columns)
    }

    @Test
    fun resolveUnknownOrNullGivesDefault() {
        for (bad in listOf(null, "", " ", "FIELD16", "field16 ", "phosphor", "retired99", "../x", "\u0000", "a".repeat(5000))) {
            assertSame("stored=" + bad?.take(12), Eras.default, Eras.resolve(bad))
        }
        for (era in Eras.all) assertSame(era, Eras.resolve(era.id))
    }

    @Test
    fun resolveDependsOnlyOnTheStoredId() {
        // Same id in, same era out, however often it is asked and whatever else has happened in between.
        val first = Eras.all.map { Eras.resolve(it.id) }
        val saved = Theme.current
        try {
            Theme.current = EraPhosphor70
            repeat(50) { i ->
                for (era in Eras.all) assertSame(era, Eras.resolve(era.id))
                assertSame(Eras.default, Eras.resolve("unknown$i"))
            }
        } finally {
            Theme.current = saved
        }
        assertEquals(first, Eras.all.map { Eras.resolve(it.id) })
        assertSame(Eras.default, Eras.resolve("unknown"))
        // A pure function of one string: it takes exactly one parameter.
        val resolve = Eras::class.java.methods.single { it.name == "resolve" }
        assertEquals(1, resolve.parameterCount)
    }
}
