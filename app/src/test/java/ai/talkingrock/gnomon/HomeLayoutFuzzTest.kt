package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Applies thousands of random operations and checks after each one that the layout still keeps every promise: no app
 * twice, no folder of fewer than two or more than twelve, no more than 24 cells, and an operation that only moves things
 * never loses an app. The generator counts what it actually produced and the test fails if any kind of operation never
 * made a real change, so a generator that quietly makes no folders, no swaps or no holes cannot pass.
 */
class HomeLayoutFuzzTest {
    private val own = AppEntry("Gnomon", "ai.talkingrock.gnomon", "ai.talkingrock.gnomon.MainActivity")
    private val universe = (1..40).map { AppEntry("App $it", "pkg.a$it", "pkg.a$it.Main") }

    private val kinds = listOf(
        "pin", "unpin-leaves-hole", "move-to-empty", "swap", "folder-made", "joined-folder", "removed-from-folder",
        "picked-into-folder", "renamed", "reconcile-removed", "hole-in-the-middle",
    )

    /** Half the time an app dropped on a folder, so the folder rules are met often; otherwise any two cells. */
    private fun aimed(layout: HomeLayout, rnd: Random): Pair<Int, Int?> {
        val apps = layout.slots.withIndex().filter { it.value is Slot.App }.map { it.index }
        val folders = layout.slots.withIndex().filter { it.value is Slot.Folder }.map { it.index }
        if (rnd.nextBoolean() && apps.isNotEmpty() && folders.isNotEmpty()) return apps[rnd.nextInt(apps.size)] to folders[rnd.nextInt(folders.size)]
        return rnd.nextInt(GridCells.COUNT) to rnd.nextInt(GridCells.COUNT + 1).let { if (it == GridCells.COUNT) null else it }
    }

    private fun run(): Pair<HomeLayout, Map<String, Int>> {
        val rnd = Random(682)
        var layout = HomeLayout()
        val hits = HashMap<String, Int>()
        fun hit(kind: String) { hits[kind] = (hits[kind] ?: 0) + 1 }
        repeat(8000) { step ->
            val before = layout
            var op = ""
            layout = when (rnd.nextInt(11)) {
                0, 1 -> { op = "pin"; layout.pin(universe[rnd.nextInt(universe.size)].componentKey()) }
                2 -> { op = "unpin"; if (layout.keys.isEmpty()) layout else layout.unpin(layout.keys[rnd.nextInt(layout.keys.size)]) }
                3, 4 -> { op = "move"; layout.move(rnd.nextInt(GridCells.COUNT + 2) - 1, rnd.nextInt(GridCells.COUNT + 3) - 1) }
                5 -> {
                    op = "drop"
                    val (from, to) = aimed(layout, rnd)
                    resolveDrop(layout, from, to, rnd.nextBoolean())
                }
                6 -> {
                    op = "add"
                    val (from, to) = aimed(layout, rnd)
                    layout.addToFolder(from, to ?: 0)
                }
                7 -> {
                    op = "remove"
                    val folders = layout.slots.withIndex().filter { it.value is Slot.Folder }
                    if (folders.isEmpty()) layout else {
                        val f = folders[rnd.nextInt(folders.size)]
                        val keys = (f.value as Slot.Folder).keys
                        layout.removeFromFolder(f.index, keys[rnd.nextInt(keys.size)])
                    }
                }
                8 -> {
                    op = "pick"
                    val folders = layout.slots.withIndex().filter { it.value is Slot.Folder }
                    if (folders.isEmpty()) layout else layout.addAppToFolder(folders[rnd.nextInt(folders.size)].index, universe[rnd.nextInt(universe.size)].componentKey())
                }
                9 -> { op = "rename"; layout.rename(rnd.nextInt(GridCells.COUNT), "Name " + rnd.nextInt(1000) + " ".repeat(rnd.nextInt(3))) }
                else -> {
                    // Some apps are uninstalled, some come back; Gnomon itself is always in the list.
                    op = "reconcile"
                    layout.reconcile(universe.filter { rnd.nextInt(10) != 0 } + own, own.packageName)
                }
            }
            assertTrue("step $step ($op): $layout", layout.isValid())
            assertTrue(layout.slots.size <= GridCells.COUNT)
            assertEquals(layout.keys.distinct(), layout.keys)
            for (s in layout.slots) if (s is Slot.Folder) assertTrue(s.keys.size in 2..LayoutLimits.MAX_PER_FOLDER)
            // Moving things around never loses an app.
            if (op == "move" || op == "drop") assertEquals("step $step ($op)", before.keys.sorted(), layout.keys.sorted())
            if (layout != before) {
                val moved = layout.keys.sorted() == before.keys.sorted()
                when (op) {
                    "pin" -> hit("pin")
                    "unpin" -> if (layout.slots.size >= before.slots.size - 1 && layout.keys.size < before.keys.size) hit("unpin-leaves-hole")
                    "move" -> if (moved && before.slots.indices.any { before.at(it) != null && layout.at(it) == null }) hit("move-to-empty") else if (moved) hit("swap")
                    "drop" -> if (layout.slots.count { it is Slot.Folder } > before.slots.count { it is Slot.Folder }) hit("folder-made")
                        else if (moved && layout.slots.count { it != null } < before.slots.count { it != null }) hit("joined-folder")
                    "add" -> if (moved) hit("joined-folder")
                    "remove" -> hit("removed-from-folder")
                    "pick" -> hit("picked-into-folder")
                    "rename" -> hit("renamed")
                    "reconcile" -> if (layout.keys.size < before.keys.size) hit("reconcile-removed")
                }
            }
            if (layout.slots.dropLast(1).any { it == null }) hit("hole-in-the-middle")
        }
        return layout to hits
    }

    @Test
    fun randomOperationsKeepEveryInvariant() {
        val (layout, _) = run()
        assertTrue("the layout at the end of the run is valid", layout.isValid())
    }

    @Test
    fun everyOperationKindIsExercised() {
        val (_, hits) = run()
        for (kind in kinds) assertTrue("the generator never produced '$kind' (hits=$hits)", (hits[kind] ?: 0) > 0)
    }
}
