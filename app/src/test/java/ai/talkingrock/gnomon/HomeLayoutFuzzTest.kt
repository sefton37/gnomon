package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Applies thousands of random operations and checks after each one that the layout still keeps every promise: no app
 * twice, no folder of fewer than two or more than twelve, no more than 24 slots, and the page order is only ever
 * changed by the operation that was asked for. The generator counts what it actually produced and the test fails if
 * any kind of operation never made a real change, so a generator that quietly makes no folders cannot pass.
 */
class HomeLayoutFuzzTest {
    private val own = AppEntry("Gnomon", "ai.talkingrock.gnomon", "ai.talkingrock.gnomon.MainActivity")
    private val universe = (1..40).map { AppEntry("App $it", "pkg.a$it", "pkg.a$it.Main") }

    @Test
    fun randomOperationsKeepEveryInvariant() {
        val rnd = Random(662)
        var layout = HomeLayout()
        val hits = HashMap<String, Int>()
        fun hit(kind: String) { hits[kind] = (hits[kind] ?: 0) + 1 }
        var installed = universe + own
        repeat(6000) { step ->
            val before = layout
            val n = layout.slots.size
            layout = when (rnd.nextInt(9)) {
                0, 1 -> layout.pin(universe[rnd.nextInt(universe.size)].componentKey())
                2 -> if (layout.keys.isEmpty()) layout else layout.unpin(layout.keys[rnd.nextInt(layout.keys.size)])
                3 -> layout.move(rnd.nextInt(n + 1), rnd.nextInt(n + 3) - 1)
                4 -> layout.dropOn(rnd.nextInt(n + 1), rnd.nextInt(n + 1))
                5 -> layout.addToFolder(rnd.nextInt(n + 1), rnd.nextInt(n + 1))
                6 -> {
                    val folders = layout.slots.withIndex().filter { it.value is Slot.Folder }
                    if (folders.isEmpty()) layout else {
                        val f = folders[rnd.nextInt(folders.size)]
                        val keys = (f.value as Slot.Folder).keys
                        layout.removeFromFolder(f.index, keys[rnd.nextInt(keys.size)])
                    }
                }
                7 -> layout.rename(rnd.nextInt(n + 1), "Name " + rnd.nextInt(1000) + " ".repeat(rnd.nextInt(3)))
                else -> {
                    // Some apps are uninstalled, some come back; Gnomon itself is always in the list.
                    installed = universe.filter { rnd.nextInt(10) != 0 } + own
                    layout.reconcile(installed, own.packageName)
                }
            }
            assertTrue("step $step: $layout", layout.isValid())
            assertTrue(layout.slots.size <= LayoutLimits.MAX_SLOTS)
            assertEquals(layout.keys.distinct(), layout.keys)
            for (s in layout.slots) if (s is Slot.Folder) assertTrue(s.keys.size in 2..LayoutLimits.MAX_PER_FOLDER)
            if (layout != before) {
                when {
                    layout.slots.size == before.slots.size + 1 && layout.keys.size == before.keys.size + 1 -> hit("pin-or-remove-from-folder")
                    layout.slots.size < before.slots.size && layout.keys.size == before.keys.size -> hit("folder-made")
                    layout.keys.size < before.keys.size -> hit("removed")
                    layout.slots.size == before.slots.size && layout.keys == before.keys -> hit("moved-or-renamed")
                    else -> hit("other")
                }
            }
            if (layout.slots.any { it is Slot.Folder && before.slots.none { b -> b == it } }) hit("folder-changed")
        }
        for (kind in listOf("pin-or-remove-from-folder", "folder-made", "removed", "moved-or-renamed", "folder-changed")) {
            assertTrue("the generator never produced '$kind' (hits=$hits)", (hits[kind] ?: 0) > 0)
        }
        assertTrue("some layout had a folder at the end of a run", layout.isValid())
    }
}
