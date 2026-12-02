package ai.talkingrock.gnomon

/**
 * The pinned page as pure data: a fixed grid of [GridCells.COUNT] cells, each empty, one app or one folder of apps. A
 * cell keeps its place whatever happens to the others: unpinning leaves a hole and nothing ever slides to fill it.
 * Every operation returns a new layout and never throws; an operation that cannot apply (a full page, a full folder,
 * a cell outside the grid) returns the layout unchanged. Nothing here reads a clock, a counter or the notifications:
 * the arrangement is the person's and nothing else.
 *
 * An app is named by its component key, "package/class" (see [componentKey]).
 */
sealed interface Slot {
    /** An app pinned to the page. */
    data class App(val key: String) : Slot

    /** A folder. [name] is blank when the person gave none, so the default name follows the language. */
    data class Folder(val name: String, val keys: List<String>) : Slot
}

/** The component key a layout stores for an app. */
fun AppEntry.componentKey(): String = packageName + KEY_SEPARATOR + activityClass

/** The package part of a component key. */
fun packageOfKey(key: String): String = key.substringBefore(KEY_SEPARATOR)

private const val KEY_SEPARATOR = "/"

/** The shape of the pinned grid. It is fixed, so a stored cell number means the same cell on every screen. */
object GridCells {
    const val COLUMNS = 4
    const val ROWS = 6
    const val COUNT = COLUMNS * ROWS

    fun column(cell: Int): Int = cell % COLUMNS
    fun row(cell: Int): Int = cell / COLUMNS
    fun valid(cell: Int): Boolean = cell in 0 until COUNT
}

/** Hard limits of the pinned page. The cap counts cells, so a folder is one cell. */
object LayoutLimits {
    const val MAX_SLOTS = 24
    const val MAX_PER_FOLDER = 12
    const val MAX_NAME_CHARS = 24
}

/** [slots] holds one entry per cell, cell 0 first; null is an empty cell. A run of empty cells at the end is never stored. */
data class HomeLayout(val slots: List<Slot?> = emptyList()) {
    /** The entry in [cell], or null when the cell is empty or outside the grid. */
    fun at(cell: Int): Slot? = slots.getOrNull(cell)

    /** Every app in the layout, folder members included, in cell order. */
    val keys: List<String>
        get() = slots.flatMap { if (it is Slot.App) listOf(it.key) else if (it is Slot.Folder) it.keys else emptyList() }

    fun contains(key: String): Boolean = key in keys

    /** True when no cell is empty. */
    val isFull: Boolean get() = firstEmptyCell() < 0

    /** The first empty cell, row by row, or -1 when the page is full. */
    fun firstEmptyCell(): Int = emptyCellAfter(-1)

    /** The first empty cell after [cell], wrapping round the page; -1 when none is empty. */
    private fun emptyCellAfter(cell: Int): Int {
        for (step in 1..GridCells.COUNT) {
            val c = (cell + step).mod(GridCells.COUNT)
            if (at(c) == null) return c
        }
        return -1
    }

    /** Puts [slot] in [cell] (a null empties it). The cell must be inside the grid. */
    private fun put(cell: Int, slot: Slot?): HomeLayout {
        val list = ArrayList<Slot?>(slots)
        while (list.size <= cell) list.add(null)
        list[cell] = slot
        return of(list)
    }

    /** Puts [key] in the first empty cell. Pinning an app already on the page, or pinning to a full page, changes nothing. */
    fun pin(key: String): HomeLayout {
        if (contains(key)) return this
        val cell = firstEmptyCell()
        return if (cell < 0) this else put(cell, Slot.App(key))
    }

    /**
     * Removes [key] wherever it is and leaves its cell empty; no other cell changes. A folder left with one app
     * dissolves into that app in the folder's own cell; an empty folder disappears.
     */
    fun unpin(key: String): HomeLayout = of(
        slots.map { slot ->
            when (slot) {
                is Slot.App -> if (slot.key == key) null else slot
                is Slot.Folder -> if (key in slot.keys) tidy(slot.copy(keys = slot.keys - key)) else slot
                null -> null
            }
        },
    )

    /**
     * Moves the entry in cell [from] to cell [to]. An empty [to] takes it and [from] is left empty; an occupied [to]
     * and [from] exchange places. A cell outside the grid, an empty [from] or [from] equal to [to] changes nothing.
     */
    fun move(from: Int, to: Int): HomeLayout {
        if (!GridCells.valid(from) || !GridCells.valid(to) || from == to) return this
        val moving = at(from) ?: return this
        val other = at(to)
        return put(to, moving).put(from, other)
    }

    /**
     * Drops the app in cell [from] onto cell [to] after the pause. On another app both become a folder in the target's
     * cell; on a folder the app joins it. In either case [from] is left empty. A folder dropped on anything, a drop on
     * an empty cell or on itself, or a folder already at its limit changes nothing.
     */
    fun dropOn(from: Int, to: Int): HomeLayout {
        if (from == to || !GridCells.valid(from) || !GridCells.valid(to)) return this
        val dragged = at(from) as? Slot.App ?: return this
        val merged: Slot = when (val target = at(to)) {
            is Slot.App -> Slot.Folder("", listOf(target.key, dragged.key))
            is Slot.Folder -> {
                if (target.keys.size >= LayoutLimits.MAX_PER_FOLDER) return this
                target.copy(keys = target.keys + dragged.key)
            }
            null -> return this
        }
        return put(to, merged).put(from, null)
    }

    /** Adds the app in cell [from] to the folder in cell [folder]; the same operation as dropping it there after the pause. */
    fun addToFolder(from: Int, folder: Int): HomeLayout =
        if (at(folder) is Slot.Folder) dropOn(from, folder) else this

    /**
     * Adds the app [key] to the folder in cell [folder], from the picker. An app pinned elsewhere leaves its cell empty
     * (a folder it leaves with one app dissolves in place); an app that is not pinned is pinned straight into the folder
     * and needs no free cell. A folder already at its limit, or one that holds the app, changes nothing.
     */
    fun addAppToFolder(folder: Int, key: String): HomeLayout {
        val f = at(folder) as? Slot.Folder ?: return this
        if (key in f.keys || f.keys.size >= LayoutLimits.MAX_PER_FOLDER) return this
        val without = unpin(key)
        val here = without.at(folder) as? Slot.Folder ?: return this
        return without.put(folder, here.copy(keys = here.keys + key))
    }

    /**
     * Takes [key] out of the folder in [folder] and puts it in the next empty cell after the folder, wrapping round the
     * page. A folder left with one app dissolves into that app in the folder's own cell. Refused when no cell is empty,
     * because the app needs one.
     */
    fun removeFromFolder(folder: Int, key: String): HomeLayout {
        val f = at(folder) as? Slot.Folder ?: return this
        if (key !in f.keys) return this
        val rest = put(folder, tidy(f.copy(keys = f.keys - key)))
        val cell = rest.emptyCellAfter(folder)
        return if (cell < 0) this else rest.put(cell, Slot.App(key))
    }

    /** Names the folder in [folder]. The name is trimmed, NFC-normalised and cut to 24 characters; blank means none. */
    fun rename(folder: Int, name: String): HomeLayout {
        val f = at(folder) as? Slot.Folder ?: return this
        return put(folder, f.copy(name = cleanName(name)))
    }

    /**
     * Brings the layout in line with the apps that are installed. Apps that are gone leave their cells empty and nothing
     * moves to fill them; an app whose launcher class was renamed by an update stays, as that package's first launcher
     * entry. A list without Gnomon's own entry is a failed or partial query, and then nothing changes at all.
     */
    fun reconcile(installed: List<AppEntry>, ownPackage: String): HomeLayout {
        if (installed.none { it.packageName == ownPackage }) return this
        val have = installed.map { it.componentKey() }.toSet()
        val firstOfPackage = installed.map { it.componentKey() }.sorted().groupBy { packageOfKey(it) }.mapValues { it.value.first() }
        fun survive(key: String): String? = if (key in have) key else firstOfPackage[packageOfKey(key)]
        return HomeLayout(
            slots.map { slot ->
                when (slot) {
                    is Slot.App -> survive(slot.key)?.let { Slot.App(it) }
                    is Slot.Folder -> tidy(slot.copy(keys = slot.keys.mapNotNull { survive(it) }))
                    null -> null
                }
            },
        ).normalized()
    }

    /**
     * The layout every operation promises: no app twice, no folder of fewer than two apps or more than twelve, nothing
     * past the 24th cell, no empty run at the end. Applied after reading stored text, so a damaged or hand-edited layout
     * cannot break the page. A duplicate leaves its cell empty.
     */
    fun normalized(): HomeLayout = of(clean(slots.take(GridCells.COUNT)))

    /** True when the layout already keeps every promise of [normalized]. */
    fun isValid(): Boolean = this == normalized()

    companion object {
        /** A layout of [cells] with no empty run at the end, so two layouts that look the same are equal. */
        private fun of(cells: List<Slot?>): HomeLayout = HomeLayout(cells.dropLastWhile { it == null })

        /** [cells] with duplicates emptied, folders tidied and named; the length is not limited here. */
        private fun clean(cells: List<Slot?>): List<Slot?> {
            val seen = HashSet<String>()
            return cells.map { slot ->
                when (slot) {
                    is Slot.App -> if (seen.add(slot.key)) slot else null
                    is Slot.Folder -> {
                        val fresh = slot.keys.filter { seen.add(it) }.take(LayoutLimits.MAX_PER_FOLDER)
                        tidy(slot.copy(name = cleanName(slot.name), keys = fresh))
                    }
                    null -> null
                }
            }
        }

        /** Entries in order, packed into cells 0 up (the old list format), cleaned, the first 24 kept. */
        fun packed(entries: List<Slot>): HomeLayout = of(clean(entries).filterNotNull().take(GridCells.COUNT))

        /** A folder of no apps is gone, of one app is that app, otherwise it stays. */
        private fun tidy(folder: Slot.Folder): Slot? = when (folder.keys.size) {
            0 -> null
            1 -> Slot.App(folder.keys[0])
            else -> folder
        }

        /** What the name field shows while typing: cut to the length limit, but never trimmed, so a space can be typed. */
        fun limitNameInput(raw: String): String =
            if (raw.codePointCount(0, raw.length) <= LayoutLimits.MAX_NAME_CHARS) raw
            else raw.substring(0, raw.offsetByCodePoints(0, LayoutLimits.MAX_NAME_CHARS))

        /** Trimmed, NFC, at most [LayoutLimits.MAX_NAME_CHARS] characters (whole code points), blank as empty. */
        fun cleanName(raw: String): String {
            val t = TextNorm.nfc(raw).trim()
            if (t.codePointCount(0, t.length) <= LayoutLimits.MAX_NAME_CHARS) return t
            return t.substring(0, t.offsetByCodePoints(0, LayoutLimits.MAX_NAME_CHARS)).trim()
        }
    }
}
