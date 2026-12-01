package ai.talkingrock.gnomon

/**
 * The pinned page as pure data: an ordered list of slots, each one app or one folder of apps. Every operation returns a
 * new layout and never throws; an operation that cannot apply (a full page, a full folder, a slot that does not exist)
 * returns the layout unchanged. Nothing here reads a clock, a counter or the notifications: the order is the
 * person's order and nothing else.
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

/** Hard limits of the pinned page. The cap counts slots, so a folder is one slot. */
object LayoutLimits {
    const val MAX_SLOTS = 24
    const val MAX_PER_FOLDER = 12
    const val MAX_NAME_CHARS = 24
}

data class HomeLayout(val slots: List<Slot> = emptyList()) {
    /** Every app in the layout, folder members included, in page order. */
    val keys: List<String>
        get() = slots.flatMap { if (it is Slot.App) listOf(it.key) else (it as Slot.Folder).keys }

    fun contains(key: String): Boolean = key in keys

    val isFull: Boolean get() = slots.size >= LayoutLimits.MAX_SLOTS

    /** Adds [key] after the last slot. Pinning an app already on the page, or pinning to a full page, changes nothing. */
    fun pin(key: String): HomeLayout =
        if (contains(key) || isFull) this else HomeLayout(slots + Slot.App(key))

    /** Removes [key] wherever it is. A folder left with one app dissolves into that app; an empty folder disappears. */
    fun unpin(key: String): HomeLayout = HomeLayout(
        slots.mapNotNull { slot ->
            when (slot) {
                is Slot.App -> if (slot.key == key) null else slot
                is Slot.Folder -> if (key in slot.keys) tidy(slot.copy(keys = slot.keys - key)) else slot
            }
        },
    )

    /** Moves the slot at [from] so it ends at [to]; an out-of-range [to] is clamped to the first or last slot. */
    fun move(from: Int, to: Int): HomeLayout {
        if (from !in slots.indices) return this
        val target = to.coerceIn(0, slots.lastIndex)
        val list = slots.toMutableList()
        list.add(target, list.removeAt(from))
        return HomeLayout(list)
    }

    /**
     * Drops the app at slot [from] onto slot [to]. On another app both become a folder in the target's slot; on a folder
     * the app joins it. A folder dropped on anything, a drop on itself, or a folder already at its limit changes nothing.
     */
    fun dropOn(from: Int, to: Int): HomeLayout {
        if (from == to || from !in slots.indices || to !in slots.indices) return this
        val dragged = slots[from] as? Slot.App ?: return this
        val merged: Slot = when (val target = slots[to]) {
            is Slot.App -> Slot.Folder("", listOf(target.key, dragged.key))
            is Slot.Folder -> {
                if (target.keys.size >= LayoutLimits.MAX_PER_FOLDER) return this
                target.copy(keys = target.keys + dragged.key)
            }
        }
        val list = slots.toMutableList()
        list[to] = merged
        list.removeAt(from)
        return HomeLayout(list)
    }

    /** Adds the app at slot [from] to the folder at slot [folder]; the same operation as dropping it there. */
    fun addToFolder(from: Int, folder: Int): HomeLayout =
        if (slots.getOrNull(folder) is Slot.Folder) dropOn(from, folder) else this

    /**
     * Takes [key] out of the folder at slot [folder] and puts it in its own slot after the folder. A folder left with one
     * app dissolves into that app in the folder's place. Refused when the page is full, because the app needs a slot.
     */
    fun removeFromFolder(folder: Int, key: String): HomeLayout {
        val f = slots.getOrNull(folder) as? Slot.Folder ?: return this
        if (key !in f.keys || isFull) return this
        val list = slots.toMutableList()
        val rest = tidy(f.copy(keys = f.keys - key))
        list.removeAt(folder)
        list.add(folder, Slot.App(key))
        if (rest != null) list.add(folder, rest)
        return HomeLayout(list)
    }

    /** Names the folder at slot [folder]. The name is trimmed, NFC-normalised and cut to 24 characters; blank means none. */
    fun rename(folder: Int, name: String): HomeLayout {
        val f = slots.getOrNull(folder) as? Slot.Folder ?: return this
        val list = slots.toMutableList()
        list[folder] = f.copy(name = cleanName(name))
        return HomeLayout(list)
    }

    /**
     * Brings the layout in line with the apps that are installed. Apps that are gone leave the page; an app whose launcher
     * class was renamed by an update stays, as that package's first launcher entry. A list without Gnomon's own entry is a
     * failed or partial query, and then nothing changes at all.
     */
    fun reconcile(installed: List<AppEntry>, ownPackage: String): HomeLayout {
        if (installed.none { it.packageName == ownPackage }) return this
        val have = installed.map { it.componentKey() }.toSet()
        val firstOfPackage = installed.map { it.componentKey() }.sorted().groupBy { packageOfKey(it) }.mapValues { it.value.first() }
        fun survive(key: String): String? = if (key in have) key else firstOfPackage[packageOfKey(key)]
        return HomeLayout(
            slots.mapNotNull { slot ->
                when (slot) {
                    is Slot.App -> survive(slot.key)?.let { Slot.App(it) }
                    is Slot.Folder -> tidy(slot.copy(keys = slot.keys.mapNotNull { survive(it) }))
                }
            },
        ).normalized()
    }

    /**
     * The layout every operation promises: no app twice, no folder of fewer than two apps or more than twelve, no more
     * than 24 slots. Applied after reading stored text, so a damaged or hand-edited layout cannot break the page.
     */
    fun normalized(): HomeLayout {
        val seen = HashSet<String>()
        val out = ArrayList<Slot>()
        for (slot in slots) {
            when (slot) {
                is Slot.App -> if (seen.add(slot.key)) out += slot
                is Slot.Folder -> {
                    val fresh = slot.keys.filter { seen.add(it) }.take(LayoutLimits.MAX_PER_FOLDER)
                    val kept = tidy(slot.copy(name = cleanName(slot.name), keys = fresh))
                    if (kept != null) out += kept
                }
            }
        }
        return HomeLayout(out.take(LayoutLimits.MAX_SLOTS))
    }

    /** True when the layout already keeps every promise of [normalized]. */
    fun isValid(): Boolean = this == normalized()

    companion object {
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
